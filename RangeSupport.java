
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Helpers for RFC 9110/RFC 7233 range handling and resource validation. */
public final class RangeSupport {
    private static final Pattern CONTENT_RANGE =
            Pattern.compile("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", Pattern.CASE_INSENSITIVE);

    private RangeSupport() {}

    public static String header(long start) {
        return "bytes=" + start + "-";
    }

    /** First byte position from Content-Range, or -1 if absent/invalid. */
    public static long startOf(String contentRange) {
        if (contentRange == null) return -1;
        Matcher m = CONTENT_RANGE.matcher(contentRange.trim());
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    /** Total size from Content-Range, or -1 if unknown/invalid. */
    public static long totalOf(String contentRange) {
        if (contentRange == null) return -1;
        Matcher m = CONTENT_RANGE.matcher(contentRange.trim());
        if (!m.find()) return -1;
        try {
            return Long.parseLong(m.group(3));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static boolean resumable(DownloadMetadata metadata) {
        return metadata != null && metadata.acceptRanges();
    }

    /**
     * Compare validators saved with the .part file against the current server state.
     * When we cannot compare, restart rather than risk a corrupt merge.
     */
    public static boolean sameResource(DownloadMetadata current, String savedEtag, String savedLastModified) {
        if (current == null) return false;

        String nowEtag = stripWeak(current.etag());
        String oldEtag = stripWeak(savedEtag);
        if (oldEtag != null && nowEtag != null) return oldEtag.equalsIgnoreCase(nowEtag);
        if (oldEtag != null && nowEtag == null) return false;

        String nowLast = current.lastModified();
        if (savedLastModified != null && nowLast != null) return savedLastModified.equalsIgnoreCase(nowLast);
        if (savedLastModified != null && nowLast == null) return false;

        return true; // neither side supplied a validator: nothing to contradict
    }

    private static String stripWeak(String etag) {
        if (etag == null || etag.isBlank()) return null;
        String value = etag.trim();
        return value.regionMatches(true, 0, "W/", 0, 2) ? value.substring(2) : value;
    }
}
