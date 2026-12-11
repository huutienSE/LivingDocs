package com.livingdocs.analysis.util;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Deterministic length-prefixed SHA-256 hashing shared across S03 analysis components. */
public final class AnalysisHashing {

	private AnalysisHashing() {
	}

	public static String sha256LengthPrefixed(List<String> parts) {
		Objects.requireNonNull(parts, "parts");
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			ByteArrayOutputStream buffer = new ByteArrayOutputStream();
			writeInt32(buffer, parts.size());
			for (String part : parts) {
				byte[] bytes = Objects.requireNonNull(part, "part").getBytes(StandardCharsets.UTF_8);
				writeInt32(buffer, bytes.length);
				buffer.writeBytes(bytes);
			}
			return HexFormat.of().formatHex(digest.digest(buffer.toByteArray()));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	private static void writeInt32(ByteArrayOutputStream buffer, int value) {
		buffer.write((value >>> 24) & 0xFF);
		buffer.write((value >>> 16) & 0xFF);
		buffer.write((value >>> 8) & 0xFF);
		buffer.write(value & 0xFF);
	}
}
