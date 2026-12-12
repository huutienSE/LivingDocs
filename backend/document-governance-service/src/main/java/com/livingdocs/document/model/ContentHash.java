package com.livingdocs.document.model;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** F3 hashes the exact stored text and declared format; provider blob IDs remain separate evidence. */
public final class ContentHash {
    public static final String ALGORITHM = "LD-CONTENT-v1/SHA-256";

    private ContentHash() {}

    public static String digest(ContentFormat format, String content) {
        if (format == null || content == null) throw new IllegalArgumentException("Canonical content and format are required");
        try {
            byte[] name = format.name().getBytes(StandardCharsets.UTF_8);
            ByteBuffer text = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(content));
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            hash.update("LD-CONTENT-v1\0".getBytes(StandardCharsets.US_ASCII));
            hash.update(ByteBuffer.allocate(4).putInt(name.length).array());
            hash.update(name);
            hash.update(ByteBuffer.allocate(8).putLong(text.remaining()).array());
            hash.update(text);
            return HexFormat.of().formatHex(hash.digest());
        } catch (CharacterCodingException invalid) {
            throw new InvalidContentEncodingException();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required", unavailable);
        }
    }
}
