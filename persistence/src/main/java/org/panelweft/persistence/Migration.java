package org.panelweft.persistence;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** One reviewed module migration. Versioning starts at one for each module. */
public record Migration(String module, int version, List<String> statements) {
    public Migration {
        statements = List.copyOf(statements);
        if (module.isBlank() || version < 1 || statements.isEmpty() || statements.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("invalid migration");
        }
    }

    String checksum() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (var statement : statements) {
                byte[] bytes = statement.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
