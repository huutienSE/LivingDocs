package com.livingdocs.identity.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.livingdocs.identity.config.OAuthProperties;
import com.livingdocs.identity.exception.OAuthException;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

import javax.crypto.*;
import javax.crypto.spec.*;

/** Explicit JSON under AES-GCM; ciphertext is bound to its context UUID. */
public class OAuthContextCodec {
    private final byte[] key;
    private final ObjectMapper json = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    public OAuthContextCodec(OAuthProperties p) throws Exception {
        key = Files.readAllBytes(Path.of(p.getKeyPath()));
        if (key.length != 32)
            throw new IllegalStateException("OAuth key must contain 32 binary bytes");
    }

    public static String secret() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String hash(String v) {
        if (v == null || v.length() > 4096) throw OAuthException.invalid();
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(v.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public String seal(UUID id, Object value) {
        try {
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, nonce));
            c.updateAAD(id.toString().getBytes(StandardCharsets.US_ASCII));
            return "v1."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce)
                    + "."
                    + Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(c.doFinal(json.writeValueAsBytes(value)));
        } catch (Exception e) {
            throw new IllegalStateException("OAuth context encryption unavailable");
        }
    }

    public <T> T open(UUID id, String value, Class<T> type) {
        try {
            String[] parts = value.split("\\.");
            if (parts.length != 3 || !parts[0].equals("v1")) throw OAuthException.invalid();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, Base64.getUrlDecoder().decode(parts[1])));
            c.updateAAD(id.toString().getBytes(StandardCharsets.US_ASCII));
            return json.readValue(c.doFinal(Base64.getUrlDecoder().decode(parts[2])), type);
        } catch (Exception e) {
            throw OAuthException.invalid();
        }
    }
}
