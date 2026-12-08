

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class ChecksumVerifier {
    private static final int BUFFER = 64 * 1024;

    private ChecksumVerifier() {}

    public record Result(String expected, String actual, boolean matches) {}

    public static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
                byte[] buffer = new byte[BUFFER];
                while (in.read(buffer) != -1) {
                    // digest updated by the stream
                }
            }
            return hex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public static Result verify(Path file, String expected) throws IOException {
        String actual = sha256(file);
        String want = normalise(expected);
        return new Result(want, actual, want.equalsIgnoreCase(actual));
    }

    public static void verifyOrThrow(Path file, String expected) throws IOException, ChecksumMismatchException {
        Result result = verify(file, expected);
        if (!result.matches()) {
            throw new ChecksumMismatchException(result.expected(), result.actual(), file.toString());
        }
    }

    public static String normalise(String value) {
        return value == null ? "" : value.trim().replaceAll("(?i)^sha-?256[:=]?", "").replaceAll("[\\s:-]", "");
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}
