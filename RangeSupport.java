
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
    return parseGroup(contentRange, 1);
  }

  /** Last byte position from Content-Range, or -1 if absent/invalid. */
  public static long endOf(String contentRange) {
    return parseGroup(contentRange, 2);
  }

  private static long parseGroup(String contentRange, int group) {
    if (contentRange == null) return -1;
    Matcher m = CONTENT_RANGE.matcher(contentRange.trim());
    if (!m.find()) return -1;
    try {
      return Long.parseLong(m.group(group));
    } catch (NumberFormatException e) {
      // A server can send any digits it likes; never let that crash a task.
      return -1;
    }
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

    String nowEtag = strongEtag(current.etag());
    String oldEtag = strongEtag(savedEtag);
    if (oldEtag != null && nowEtag != null) return oldEtag.equals(nowEtag);
    if (oldEtag != null || nowEtag != null) return false; // one side changed or vanished

    String nowLast = current.lastModified();
    if (savedLastModified != null && nowLast != null) {
      return savedLastModified.equalsIgnoreCase(nowLast);
    }
    // Nothing to validate against: a changed resource would silently corrupt
    // the resumed file, so start over.
    return false;
  }

  /**
  * A strong ETag, or null. Weak ETags ("W/...") cannot validate a range
  * (RFC 9110 §13.1.5), so they are treated as absent.
  */
  public static String strongEtag(String etag) {
    if (etag == null || etag.isBlank()) return null;
    String value = etag.trim();
    return value.regionMatches(true, 0, "W/", 0, 2) ? null : value;
  }
}
