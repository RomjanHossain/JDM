import java.time.Instant;
import java.util.Optional;
import java.util.Properties;

/** Small sidecar file that makes an interrupted .part file resumable. */
public record ResumeState(
        int id,
        String url,
        String target,
        String partial,
        long bytesWritten,
        String etag,
        String lastModified,
        long totalSize,
        String checksum,
        String state,
        Instant created,
        Instant updated) {

    public static final String VERSION = "1";

    /** Backwards-compatible constructor (no id/state). */
    public ResumeState(String url, String target, String partial, long bytesWritten,
                       String etag, String lastModified, long totalSize, String checksum,
                       Instant created, Instant updated) {
        this(0, url, target, partial, bytesWritten, etag, lastModified, totalSize,
                checksum, "QUEUED", created, updated);
    }

    public ResumeState withProgress(long bytesWritten) {
        return new ResumeState(id, url, target, partial, bytesWritten, etag, lastModified,
                totalSize, checksum, state, created, Instant.now());
    }

    public Properties toProperties() {
        Properties p = new Properties();
        p.setProperty("version", VERSION);
        p.setProperty("id", Integer.toString(id));
        p.setProperty("url", url == null ? "" : url);
        p.setProperty("target", target == null ? "" : target);
        p.setProperty("partial", partial == null ? "" : partial);
        p.setProperty("bytesWritten", Long.toString(bytesWritten));
        p.setProperty("etag", etag == null ? "" : etag);
        p.setProperty("lastModified", lastModified == null ? "" : lastModified);
        p.setProperty("totalSize", Long.toString(totalSize));
        p.setProperty("checksum", checksum == null ? "" : checksum);
        p.setProperty("state", state == null ? "QUEUED" : state);
        p.setProperty("created", created == null ? Instant.now().toString() : created.toString());
        p.setProperty("updated", updated == null ? Instant.now().toString() : updated.toString());
        return p;
    }

    public static Optional<ResumeState> fromProperties(Properties p) {
        try {
            String url = p.getProperty("url", "");
            if (url.isBlank()) return Optional.empty();
            int id = Integer.parseInt(p.getProperty("id", "0"));
            long bytes = Long.parseLong(p.getProperty("bytesWritten", "0"));
            long total = Long.parseLong(p.getProperty("totalSize", "-1"));
            Instant created = parseInstant(p.getProperty("created"));
            Instant updated = parseInstant(p.getProperty("updated"));
            return Optional.of(new ResumeState(
                    id,
                    url,
                    blankToNull(p.getProperty("target")),
                    blankToNull(p.getProperty("partial")),
                    bytes,
                    blankToNull(p.getProperty("etag")),
                    blankToNull(p.getProperty("lastModified")),
                    total,
                    blankToNull(p.getProperty("checksum")),
                    p.getProperty("state", "QUEUED"),
                    created,
                    updated));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Instant parseInstant(String value) {
        try {
            return value == null || value.isBlank() ? Instant.now() : Instant.parse(value);
        } catch (RuntimeException e) {
            return Instant.now();
        }
    }
}
