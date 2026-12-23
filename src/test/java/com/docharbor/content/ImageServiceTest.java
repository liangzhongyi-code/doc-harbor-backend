package com.docharbor.content;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImageServiceTest {
    @TempDir Path directory;
    private byte[] png(int width, int height) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    @Test
    void C11_acceptsDecodedPngAndRejectsMimeSpoofing() throws Exception {
        var service = new ImageService(1024 * 1024, 1000);
        byte[] bytes = png(10, 5);
        var result = service.process(bytes, "image/png", "screen.png", false);
        assertEquals(10, result.width());
        assertEquals(5, result.height());
        assertEquals("image/png", result.mime());
        assertThrows(ContentException.class, () -> service.process(bytes, "image/jpeg", "screen.jpg", false));
        assertThrows(ContentException.class, () -> service.process("<svg><script/></svg>".getBytes(StandardCharsets.UTF_8), "image/png", "fake.png", false));
    }

    @Test
    void C11_pixelAndByteLimitsAreEnforcedBeforeDecode() throws Exception {
        byte[] bytes = png(20, 20);
        assertEquals(413, assertThrows(ContentException.class, () -> new ImageService(1024 * 1024, 399).process(bytes, "image/png", "x.png", false)).status());
        assertEquals(413, assertThrows(ContentException.class, () -> new ImageService(1, 1000).process(bytes, "image/png", "x.png", false)).status());
    }

    @Test
    void C11_reencodingDropsTrailingPayload() throws Exception {
        byte[] image = png(2, 2);
        var out = new ByteArrayOutputStream();
        out.write(image);
        out.write("PRIVATE_METADATA".getBytes(StandardCharsets.UTF_8));
        var result = new ImageService().process(out.toByteArray(), "image/png", "../screen.png", false);
        assertFalse(new String(result.bytes(), StandardCharsets.ISO_8859_1).contains("PRIVATE_METADATA"));
        assertFalse(result.filename().contains("/"));
    }

    @Test
    void C04_gifIsRichtextOnlyAndCommentMetadataIsRemoved() throws Exception {
        var generated = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "gif", generated);
        byte[] gif = generated.toByteArray();
        var source = new ByteArrayOutputStream();
        source.write(gif, 0, gif.length - 1);
        source.write(new byte[]{0x21, (byte) 0xfe, 6});
        source.write("SECRET".getBytes(StandardCharsets.US_ASCII));
        source.write(new byte[]{0, 0x3b});
        var service = new ImageService();
        assertThrows(ContentException.class, () -> service.process(source.toByteArray(), "image/gif", "x.gif", false));
        var result = service.process(source.toByteArray(), "image/gif", "x.gif", true);
        assertFalse(new String(result.bytes(), StandardCharsets.ISO_8859_1).contains("SECRET"));
        assertNotNull(ImageIO.read(new ByteArrayInputStream(result.bytes())));
    }

    @Test
    void C12_privatePathDecodesWithoutChangingSourceAndReleasesAdmissionAfterFailure() throws Exception {
        byte[] bytes=png(10,5);
        Path path=directory.resolve("image.bin");Files.write(path,bytes);
        var service=new ImageService();
        assertThrows(ContentException.class,()->service.process(path,"image/jpeg","fake.jpg",false));
        var result=service.process(path,"image/png","screen.png",false);
        assertEquals(10,result.width());
        assertArrayEquals(bytes,Files.readAllBytes(path));
        assertEquals(413,assertThrows(ContentException.class,()->new ImageService(bytes.length-1,1000).process(path,"image/png","x.png",false)).status());
    }
}
