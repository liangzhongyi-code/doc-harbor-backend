package com.docharbor.content;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.DataInputStream;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;

/**
 * 依實際圖片格式驗證尺寸並重新編碼，避免公開原始中繼資料。
 */
public class ImageService {
    public record ProcessedImage(byte[] bytes, String mime, String filename, int width, int height) {}
    private final long maxBytes;
    private final long maxPixels;
    private final Semaphore decoder = new Semaphore(1);

    public ImageService() { this(32L * 1024 * 1024, 40_000_000); }
    public ImageService(long maxBytes, long maxPixels) {
        if (maxBytes <= 0 || maxBytes > Integer.MAX_VALUE - 8 || maxPixels <= 0) throw new IllegalArgumentException("圖片限制無效。");
        this.maxBytes = maxBytes;
        this.maxPixels = maxPixels;
    }

    public ProcessedImage process(Path path, String declaredMime, String filename, boolean allowGif) {
        return admitted(null, path, declaredMime, filename, allowGif);
    }

    public ProcessedImage process(byte[] bytes, String declaredMime, String filename, boolean allowGif) {
        return admitted(bytes, null, declaredMime, filename, allowGif);
    }

    private ProcessedImage admitted(byte[] bytes, Path path, String declaredMime, String filename, boolean allowGif) {
        if (!decoder.tryAcquire()) throw new ContentException(429, "IMAGE_DECODER_BUSY", "圖片處理中，請稍後重試。");
        try { return decode(bytes, path, declaredMime, filename, allowGif); }
        catch (IOException | IndexOutOfBoundsException exception) { throw invalid("圖片毀損或無法完整解碼。"); }
        finally { decoder.release(); }
    }

    private ProcessedImage decode(byte[] bytes, Path path, String declaredMime, String filename, boolean allowGif) throws IOException {
        byte[] prefix;
        if (path != null) {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw invalid("圖片檔案無效。");
            if (Files.size(path) > maxBytes) throw tooLarge();
            try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { prefix = input.readNBytes(12); }
        } else {
            if (bytes == null || bytes.length == 0) throw invalid("圖片不可為空。");
            if (bytes.length > maxBytes) throw tooLarge();
            prefix = bytes;
        }
        String mime = detectMime(prefix);
        if (mime == null || !mime.equals(declaredMime) || (!allowGif && mime.equals("image/gif"))) {
            throw invalid("圖片實際格式與宣告格式不符，或不支援此格式。");
        }
        ImageReader reader = null;
        try (ImageInputStream input = path == null ? new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes)) : new FileImageInputStream(path.toFile())) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid("圖片無法解碼。");
            reader = readers.next();
            reader.setInput(input, false, true);
            int width = reader.getWidth(0), height = reader.getHeight(0);
            checkPixels(width, height);
            int frames = reader.getNumImages(true);
            if (frames < 1 || frames > 200) throw tooLarge();
            long totalPixels = 0;
            BufferedImage first = null;
            long started = System.nanoTime();
            for (int frame = 0; frame < frames; frame++) {
                int frameWidth = reader.getWidth(frame), frameHeight = reader.getHeight(frame);
                checkPixels(frameWidth, frameHeight);
                totalPixels += (long) frameWidth * frameHeight;
                if (totalPixels > maxPixels || System.nanoTime() - started > 10_000_000_000L) throw tooLarge();
                BufferedImage decoded = reader.read(frame);
                if (decoded == null) throw invalid("圖片無法完整解碼。");
                if (frame == 0) first = decoded;
                else decoded.flush();
            }
            String outputMime = mime.equals("image/webp") ? "image/png" : mime;
            byte[] output;
            if (mime.equals("image/gif")) {
                try (InputStream gif = path == null ? new ByteArrayInputStream(bytes) : Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { output = cleanGif(gif); }
            }
            else {
                if (frames != 1) throw invalid("此圖片格式不接受動畫。");
                var buffer = new LimitedOutput();
                String format = outputMime.equals("image/jpeg") ? "jpeg" : "png";
                if (!ImageIO.write(first, format, buffer)) throw invalid("圖片無法重新編碼。");
                output = buffer.toByteArray();
            }
            if (first != null) first.flush();
            if (output.length > maxBytes) throw tooLarge();
            String extension = switch (outputMime) { case "image/jpeg" -> ".jpg"; case "image/gif" -> ".gif"; default -> ".png"; };
            String safeName = filename == null ? "image" : filename.replace('\\', '/');
            safeName = safeName.substring(safeName.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}<>:\"|?*]", "_");
            safeName = safeName.replaceAll("\\.[^.]*$", "");
            if (safeName.isBlank()) safeName = "image";
            if (safeName.length() > 120) safeName = safeName.substring(0, 120);
            return new ProcessedImage(output, outputMime, safeName + extension, width, height);
        } finally {
            if (reader != null) reader.dispose();
        }
    }

    static String detectMime(byte[] data) {
        if (data.length >= 8 && Arrays.equals(Arrays.copyOf(data, 8), new byte[]{(byte)137,80,78,71,13,10,26,10})) return "image/png";
        if (data.length >= 3 && (data[0]&255) == 255 && (data[1]&255) == 216 && (data[2]&255) == 255) return "image/jpeg";
        if (data.length >= 6) {
            String header = new String(data, 0, 6, StandardCharsets.US_ASCII);
            if (header.equals("GIF87a") || header.equals("GIF89a")) return "image/gif";
        }
        if (data.length >= 12 && new String(data, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
                && new String(data, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) return "image/webp";
        return null;
    }

    private void checkPixels(int width, int height) {
        if (width <= 0 || height <= 0 || (long) width * height > maxPixels) throw tooLarge();
    }

    private byte[] cleanGif(InputStream source) throws IOException {
        DataInputStream data = new DataInputStream(source);
        var out = new LimitedOutput();
        byte[] header = data.readNBytes(13);
        if (header.length != 13) throw invalid("GIF 標頭不完整。");
        out.writeBytes(header);
        if ((header[10] & 128) != 0) copy(data, out, 3 * (1 << ((header[10] & 7) + 1)));
        while (true) {
            int kind = data.readUnsignedByte();
            if (kind == 0x3b) { out.write(kind); return out.toByteArray(); }
            if (kind == 0x2c) {
                out.write(kind);
                byte[] descriptor = data.readNBytes(9);
                if (descriptor.length != 9) throw invalid("GIF 圖片區塊不完整。");
                out.writeBytes(descriptor);
                if ((descriptor[8] & 128) != 0) copy(data, out, 3 * (1 << ((descriptor[8] & 7) + 1)));
                out.write(data.readUnsignedByte());
                copyBlocks(data, out);
            } else if (kind == 0x21) {
                int label = data.readUnsignedByte();
                if (label == 0xf9) {
                    if (data.readUnsignedByte() != 4) throw invalid("GIF 控制區塊無效。");
                    out.write(kind); out.write(label); out.write(4); copy(data, out, 4);
                    if (data.readUnsignedByte() != 0) throw invalid("GIF 控制區塊無效。");
                    out.write(0);
                } else if (label == 0xff) {
                    int length = data.readUnsignedByte();
                    byte[] application = data.readNBytes(length);
                    if (application.length != length) throw invalid("GIF 區塊不完整。");
                    if (length == 11 && new String(application, StandardCharsets.US_ASCII).equals("NETSCAPE2.0")) {
                        int size = data.readUnsignedByte();
                        byte[] loop = data.readNBytes(size);
                        if (size != 3 || loop.length != 3 || loop[0] != 1 || data.readUnsignedByte() != 0) throw invalid("GIF 動畫循環區塊無效。");
                        out.write(kind); out.write(label); out.write(11); out.writeBytes(application); out.write(3); out.writeBytes(loop); out.write(0);
                    } else if (length != 0) copyBlocks(data, null);
                } else copyBlocks(data, null);
            } else throw invalid("GIF 區塊格式無效。");
        }
    }

    private void copyBlocks(DataInputStream input, LimitedOutput output) throws IOException {
        while (true) {
            int size = input.readUnsignedByte();
            if (output != null) output.write(size);
            if (size == 0) return;
            copy(input, output, size);
        }
    }

    private void copy(DataInputStream input, LimitedOutput output, int size) throws IOException {
        byte[] block = input.readNBytes(size);
        if (block.length != size) throw invalid("GIF 區塊不完整。");
        if (output != null) output.writeBytes(block);
    }

    private final class LimitedOutput extends ByteArrayOutputStream {
        @Override public synchronized void write(int value) {
            if (count >= maxBytes) throw tooLarge();
            super.write(value);
        }
        @Override public synchronized void write(byte[] bytes, int offset, int length) {
            if (length > maxBytes - count) throw tooLarge();
            super.write(bytes, offset, length);
        }
    }

    private static ContentException invalid(String message) { return new ContentException(422, "INVALID_IMAGE", message); }
    private static ContentException tooLarge() { return new ContentException(413, "IMAGE_TOO_LARGE", "圖片大小、像素數或動畫影格超出限制。"); }
}
