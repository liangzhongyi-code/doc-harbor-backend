package com.docharbor.credentials;

import org.junit.jupiter.api.Test;
import java.util.Base64;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class SecretCipherTest {
    private static final byte[] KEY = new byte[32];
    private SecretCipher cipher() { return new SecretCipher(Map.of("v1", KEY), "v1"); }

    @Test void S03_roundTripDoesNotStorePlaintext() {
        var sealed = cipher().encrypt("c1", "p1", "秘密帳號與密碼");
        assertFalse(sealed.ciphertext().contains("秘密"));
        assertEquals("秘密帳號與密碼", cipher().decrypt("c1", "p1", sealed));
        assertEquals(12, Base64.getDecoder().decode(sealed.nonce()).length);
    }

    @Test void S03_everyWriteUsesNewNonce() {
        assertNotEquals(cipher().encrypt("c1", "p1", "same").nonce(), cipher().encrypt("c1", "p1", "same").nonce());
    }

    @Test void S03_ciphertextCannotMoveBetweenRecordsOrProjects() {
        var sealed = cipher().encrypt("c1", "p1", "secret");
        assertThrows(IllegalStateException.class, () -> cipher().decrypt("c2", "p1", sealed));
        assertThrows(IllegalStateException.class, () -> cipher().decrypt("c1", "p2", sealed));
    }

    @Test void S03_badKeyAndCorruptionFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> new SecretCipher(Map.of("bad", new byte[16]), "bad"));
        var original = cipher().encrypt("c1", "p1", "secret");
        var tampered = new SecretCipher.Sealed(original.keyVersion(), original.nonce(), Base64.getEncoder().encodeToString(new byte[32]));
        assertThrows(IllegalStateException.class, () -> cipher().decrypt("c1", "p1", tampered));
    }

    @Test void S03_keyRotationKeepsOldKeyReadable() {
        byte[] nextKey = new byte[32]; nextKey[0] = 42;
        var next = new SecretCipher(Map.of("v1", KEY, "v2", nextKey), "v2");
        var old = cipher().encrypt("c1", "p1", "secret");
        assertEquals("secret", next.decrypt("c1", "p1", old));
        assertEquals("v2", next.encrypt("c1", "p1", "secret").keyVersion());
    }

    @Test void S04_intentHashIsStableAndKeyed() {
        byte[] otherKey = new byte[32]; otherKey[0] = 1;
        assertEquals(cipher().intentHash("secret"), cipher().intentHash("secret"));
        assertNotEquals(cipher().intentHash("secret"), new SecretCipher(Map.of("v1", otherKey), "v1").intentHash("secret"));
        assertNotEquals(cipher().intentHash("secret"), cipher().intentHash("other"));
    }
    @Test void S03_rotationUsesNewKeyAndNonceWithoutChangingPlaintext() {
        byte[] nextKey = new byte[32]; nextKey[0] = 42;
        SecretCipher next = new SecretCipher(Map.of("v1", KEY, "v2", nextKey), "v2");
        SecretCipher.Sealed original = cipher().encrypt("c1", "p1", "original-secret");
        SecretCipher.Sealed rotated = next.rotate("c1", "p1", original);
        assertEquals("v2", rotated.keyVersion());
        assertNotEquals(original.nonce(), rotated.nonce());
        assertEquals("original-secret", next.decrypt("c1", "p1", rotated));
    }

    @Test void S03_rotationSkipsAlreadyActiveKeyWithoutChangingNonce() {
        SecretCipher same = cipher();
        SecretCipher.Sealed original = same.encrypt("c1", "p1", "secret");
        assertSame(original, same.rotate("c1", "p1", original));
    }

    @Test void S03_rotationWithoutOldKeyFailsClosed() {
        byte[] nextKey = new byte[32]; nextKey[0] = 42;
        SecretCipher next = new SecretCipher(Map.of("v2", nextKey), "v2");
        SecretCipher.Sealed original = cipher().encrypt("c1", "p1", "secret");
        assertThrows(IllegalStateException.class, () -> next.rotate("c1", "p1", original));
    }

}
