package org.quarkword.wpcoreassets;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The expected sums file of the extraction, and the helpers the tests share. */
final class ExpectedSums {

    /** The data root inside the jar. */
    static final String ROOT = "org/quarkword/wpcoreassets/7.1.3/";

    /** The index of the data root, relative to {@link #ROOT}. */
    static final String INDEX = "index.txt";

    private ExpectedSums() {}

    /** The file the build passes as the {@code wpcoreassets.sums} system property. */
    static Path file() {
        String property = System.getProperty("wpcoreassets.sums");
        if (property == null || property.isBlank()) {
            throw new IllegalStateException("the build passes the sums file as the wpcoreassets.sums system property");
        }
        return Path.of(property);
    }

    /** Path relative to {@link #ROOT} → lower-case hex SHA-256, sorted by path. */
    static Map<String, String> read() throws IOException {
        Map<String, String> sums = new TreeMap<>();
        for (String raw : Files.readAllLines(file(), StandardCharsets.US_ASCII)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.length() < 67 || !line.startsWith("  ", 64)) {
                throw new IOException("not a sums line: " + line);
            }
            String previous = sums.put(line.substring(66), line.substring(0, 64));
            if (previous != null) {
                throw new IOException("listed twice: " + line.substring(66));
            }
        }
        return sums;
    }

    /** The lines of an index file. */
    static List<String> indexLines(byte[] index) {
        String text = new String(index, StandardCharsets.UTF_8);
        return text.lines().toList();
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
