package com.docharbor.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 儲存不公開的原件；業務引用及永久刪除決策由資料庫交易負責。
 */
public class PrivateObjectStore {
    public record StoredObject(String key, String hash, long bytes) {}
    private static final ConcurrentHashMap<Path, Reservation> RESERVATIONS = new ConcurrentHashMap<>();
    private static final class Reservation { long bytes; }
    private final Path root;
    private final long maxBytes;
    private final long reservedFreeBytes;
    private final Reservation reservation;

    public PrivateObjectStore(Path root, long maxBytes, long reservedFreeBytes) {
        if (maxBytes <= 0 || reservedFreeBytes < 0) throw new IllegalArgumentException("儲存限制無效。");
        try {
            Path absolute = root.toAbsolutePath().normalize();
            rejectLinks(absolute);
            Files.createDirectories(absolute);
            this.root = absolute.toRealPath();
            this.maxBytes = maxBytes;
            this.reservedFreeBytes = reservedFreeBytes;
            this.reservation = RESERVATIONS.computeIfAbsent(this.root, ignored -> new Reservation());
        } catch (IOException exception) {
            throw new StorageException(507, "STORAGE_UNAVAILABLE", "私有儲存目錄無法建立。", exception);
        }
    }

    public StoredObject put(InputStream input, long limit) {
        if (input == null || limit <= 0) throw new StorageException(422, "INVALID_UPLOAD", "上傳資料或限制無效。");
        long capacity = Math.min(limit, maxBytes);
        Path temporary = null;
        boolean reserved = false;
        try {
            verifyRoot();
            synchronized (reservation) {
                long usable = Files.getFileStore(root).getUsableSpace();
                if (usable < reservedFreeBytes || usable - reservedFreeBytes < reservation.bytes
                        || usable - reservedFreeBytes - reservation.bytes < capacity) {
                    throw new StorageException(507, "INSUFFICIENT_STORAGE", "磁碟預留空間不足，請稍後再試。");
                }
                reservation.bytes = Math.addExact(reservation.bytes, capacity);
                reserved = true;
            }
            String key = UUID.randomUUID().toString().replace("-", "") + ".bin";
            temporary = root.resolve(".upload-" + key);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long count = 0;
            try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[64 * 1024];
                for (int size; (size = input.read(buffer)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("上傳已中斷。");
                    if (size == 0) continue;
                    if (size > capacity - count) throw new StorageException(413, "UPLOAD_TOO_LARGE", "上傳超出檔案大小限制。");
                    count += size;
                    digest.update(buffer, 0, size);
                    ByteBuffer block = ByteBuffer.wrap(buffer, 0, size);
                    while (block.hasRemaining()) output.write(block);
                }
                output.force(true);
            }
            verifyRoot();
            Files.move(temporary, root.resolve(key), StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
            return new StoredObject(key, HexFormat.of().formatHex(digest.digest()), count);
        } catch (StorageException exception) {
            throw exception;
        } catch (IOException | NoSuchAlgorithmException | ArithmeticException exception) {
            throw new StorageException(507, "STORAGE_WRITE_FAILED", "檔案未完成儲存，請重試。", exception);
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); }
                catch (IOException exception) { temporary.toFile().deleteOnExit(); }
            }
            if (reserved) synchronized (reservation) { reservation.bytes -= capacity; }
        }
    }

    public InputStream read(String key) {
        Path path = resolve(key);
        try {
            return Channels.newInputStream(FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
        } catch (IOException exception) {
            throw new StorageException(404, "OBJECT_NOT_FOUND", "檔案不存在或無法讀取。", exception);
        }
    }

    public Path resolve(String key) {
        Path path = keyPath(key);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new StorageException(404, "OBJECT_NOT_FOUND", "檔案不存在或無法讀取。");
        }
        return path;
    }

    public void delete(String key) {
        Path path = keyPath(key);
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            throw new StorageException(507, "STORAGE_DELETE_FAILED", "檔案清理失敗，可安全重試。", exception);
        }
    }

    public boolean writable() {
        Path probe=null;
        try {
            verifyRoot();
            synchronized(reservation){
                long usable=Files.getFileStore(root).getUsableSpace();
                if(usable<=reservedFreeBytes||usable-reservedFreeBytes<=reservation.bytes)return false;
            }
            probe=root.resolve(".health-"+UUID.randomUUID());
            try(FileChannel channel=FileChannel.open(probe,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                channel.write(ByteBuffer.wrap(new byte[]{1}));channel.force(true);
            }
            Files.delete(probe);probe=null;verifyRoot();return true;
        } catch (StorageException | IOException exception) { return false; }
        finally {if(probe!=null)try{Files.deleteIfExists(probe);}catch(IOException ignored){}}
    }

    private Path keyPath(String key) {
        if (key == null || !key.matches("[a-f0-9]{32}\\.bin")) {
            throw new StorageException(422, "INVALID_OBJECT_KEY", "儲存物件代碼無效。");
        }
        try { verifyRoot(); }
        catch (IOException exception) { throw new StorageException(507, "STORAGE_UNAVAILABLE", "私有儲存目錄無法使用。", exception); }
        Path path = root.resolve(key).normalize();
        if (!path.getParent().equals(root) || Files.isSymbolicLink(path)) {
            throw new StorageException(422, "INVALID_OBJECT_KEY", "儲存物件不可離開私有目錄。");
        }
        return path;
    }

    private void verifyRoot() throws IOException {
        rejectLinks(root);
        if (!root.toRealPath().equals(root)) throw new StorageException(507, "STORAGE_UNAVAILABLE", "私有儲存目錄已改變。");
    }

    private static void rejectLinks(Path path) {
        for (Path current = path; current != null; current = current.getParent()) {
            if (Files.isSymbolicLink(current)) throw new StorageException(422, "INVALID_STORAGE_PATH", "私有儲存路徑不可使用符號連結。");
        }
    }
}
