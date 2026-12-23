package com.docharbor.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PrivateObjectStoreTest {
    @TempDir Path directory;

    @Test
    void B10_originalBytesAndHashSurviveRestart() throws Exception {
        byte[] bytes = "原件\r\nbytes".getBytes(StandardCharsets.UTF_8);
        var store = new PrivateObjectStore(directory, 1024, 0);
        var object = store.put(new ByteArrayInputStream(bytes), 1024);
        assertEquals(bytes.length, object.bytes());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), object.hash());
        try (InputStream input = new PrivateObjectStore(directory, 1024, 0).read(object.key())) {
            assertArrayEquals(bytes, input.readAllBytes());
        }
        assertTrue(store.writable());
    }

    @Test
    void C12_actualBytesLimitCleansTemporaryFile() throws Exception {
        var store = new PrivateObjectStore(directory, 1024, 0);
        assertEquals(413, assertThrows(StorageException.class, () -> store.put(new ByteArrayInputStream(new byte[11]), 10)).status());
        try (var files = Files.walk(directory)) {
            assertEquals(0, files.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void C12_interruptedStreamDoesNotLeaveObject() throws Exception {
        var store = new PrivateObjectStore(directory, 1024, 0);
        InputStream broken = new InputStream() {
            public int read() throws IOException { throw new IOException("disconnected"); }
        };
        assertThrows(StorageException.class, () -> store.put(broken, 100));
        try (var files = Files.walk(directory)) {
            assertEquals(0, files.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void B10_rejectsTraversalAndNeverDeletesUnrelatedFiles() throws Exception {
        var store = new PrivateObjectStore(directory, 1024, 0);
        Path unrelated = directory.resolve("outside.txt");
        Files.writeString(unrelated, "keep");
        assertThrows(StorageException.class, () -> store.read("../outside.txt"));
        assertThrows(StorageException.class, () -> store.delete("outside.txt"));
        assertEquals("keep", Files.readString(unrelated));
    }

    @Test
    void C12_reservedSpaceIsNotAvailableToUploads() {
        var store = new PrivateObjectStore(directory, 1024, Long.MAX_VALUE);
        assertEquals(507, assertThrows(StorageException.class, () -> store.put(new ByteArrayInputStream(new byte[1]), 10)).status());
    }
}
