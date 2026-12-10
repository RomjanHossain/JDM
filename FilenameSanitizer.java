
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns untrusted names (URL path / Content-Disposition) into safe filenames. */
public final class FilenameSanitizer {
  private static final Pattern CD_STAR = Pattern.compile("filename\\*\\s*=\\s*([^;]+)", Pattern.CASE_INSENSITIVE);
  private static final Pattern CD_PLAIN = Pattern.compile("filename\\s*=\\s*(\"[^\"]*\"|[^;]+)", Pattern.CASE_INSENSITIVE);
  private static final Pattern BAD = Pattern.compile("[\\p{Cntrl}<>:\"|?*\\x00-\\x1F]");
  /** Windows device names: "CON" or "con.txt" both address the device. */
  private static final Set<String> RESERVED = Set.of(
      "CON", "PRN", "AUX", "NUL",
      "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
      "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

  private FilenameSanitizer() {}

  /** Prefer RFC 5987 filename*=UTF-8''... then plain filename="...". */
  public static Optional<String> fromContentDisposition(String header) {
    if (header == null || header.isBlank()) return Optional.empty();

    Matcher star = CD_STAR.matcher(header);
    if (star.find()) {
      String value = star.group(1).trim();
      int sep = value.indexOf("''");
      if (sep >= 0) value = value.substring(sep + 2);
      String decoded = decode(value);
      if (!decoded.isBlank()) return Optional.of(sanitize(decoded));
    }

    Matcher plain = CD_PLAIN.matcher(header);
    if (plain.find()) {
      String value = plain.group(1).trim();
      if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
        value = value.substring(1, value.length() - 1).replace("\\\"", "\"");
      }
      if (!value.isBlank()) return Optional.of(sanitize(decode(value)));
    }
    return Optional.empty();
  }

  public static String fromUri(URI uri) {
    String path = uri.getPath();
    if (path == null || path.isBlank()) return "download";
    int slash = path.lastIndexOf('/');
    String last = slash >= 0 ? path.substring(slash + 1) : path;
    return sanitize(decode(last));
  }

  /** Strip directories, control characters and reserved characters. */
  public static String sanitize(String raw) {
    if (raw == null || raw.isBlank()) return "download";
    String name = raw.replace('\\', '/');
    int slash = name.lastIndexOf('/');
    if (slash >= 0) name = name.substring(slash + 1);

    name = BAD.matcher(name).replaceAll("_");
    name = name.replaceAll("\\s+", " ").trim();
    while (name.startsWith(".") && name.length() > 1) {
      name = name.substring(1);
    }
    if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "download";

    if (name.length() > 120) {
      int dot = name.lastIndexOf('.');
      if (dot > 0 && name.length() - dot <= 12) {
        String ext = name.substring(dot);
        name = name.substring(0, 120 - ext.length()) + ext;
      } else {
        name = name.substring(0, 120);
      }
    }
    if (name.endsWith(".") || name.endsWith(" ")) name += "_";

    int dot = name.indexOf('.');
    String stem = dot > 0 ? name.substring(0, dot) : name;
    if (RESERVED.contains(stem.toUpperCase(Locale.ROOT))) name = "_" + name;
    return name;
  }

  private static String decode(String value) {
    try {
      return URLDecoder.decode(value, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return value;
    }
  }
}
