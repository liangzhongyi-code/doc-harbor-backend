package com.docharbor.credentials;

import java.util.Map;
import java.util.HashMap;
import java.util.Base64;
import java.util.HexFormat;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 環境帳密加密，金鑰只由部署秘密提供。
 */
public final class SecretCipher {
    public record Sealed(String keyVersion, String nonce, String ciphertext) {}

    private final Map<String, byte[]> keys;
    private final String activeKey;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(Map<String, byte[]> keys, String activeKey) {
        Map<String, byte[]> copy = new HashMap<>();
        keys.forEach((version, key) -> {
            if (version == null || version.isBlank() || key == null || key.length != 32) {
                throw new IllegalArgumentException("需要具版本識別的 256 位元金鑰。");
            }
            copy.put(version, key.clone());
        });
        if (!copy.containsKey(activeKey)) throw new IllegalArgumentException("找不到使用中的金鑰。");
        this.keys = Map.copyOf(copy);
        this.activeKey = activeKey;
    }

    public Sealed encrypt(String id, String projectId, String plaintext) {
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keys.get(activeKey), "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad(id, projectId));
            return new Sealed(activeKey, Base64.getEncoder().encodeToString(nonce), Base64.getEncoder().encodeToString(cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8))));
        } catch (Exception e) {
            throw new IllegalStateException("無法加密帳密。", e);
        }
    }

    public String decrypt(String id, String projectId, Sealed sealed) {
        try {
            byte[] key = keys.get(sealed.keyVersion());
            byte[] nonce = Base64.getDecoder().decode(sealed.nonce());
            if (key == null || nonce.length != 12) throw new IllegalArgumentException("無效金鑰或 nonce。");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad(id, projectId));
            return new String(cipher.doFinal(Base64.getDecoder().decode(sealed.ciphertext())), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("帳密完整性驗證失敗。", e);
        }
    }

    public String activeKeyVersion() { return activeKey; }

    public Sealed rotate(String id, String projectId, Sealed existing) {
        if (activeKey.equals(existing.keyVersion())) return existing;
        return encrypt(id, projectId, decrypt(id, projectId, existing));
    }

    public String intentHash(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keys.get(activeKey), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("docharbor-intent-v1\n" + payload).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("無法產生帳密請求指紋。", e);
        }
    }

    private byte[] aad(String id, String projectId) {
        if (id == null || projectId == null || id.contains("\n") || projectId.contains("\n")) throw new IllegalArgumentException("無效帳密歸屬。");
        return ("docharbor-credential-v1\n" + projectId + "\n" + id).getBytes(StandardCharsets.UTF_8);
    }
}
