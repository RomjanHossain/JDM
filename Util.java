import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Small helpers used everywhere: human-readable numbers, URL validation and
 * turning untrusted text into a safe filename.
 */
public final class Util {
    private static final String[] UNITS = {"B", "KB", "MB", "GB", "TB", "PB"};
    private static final Pattern BAD_NAME = Pattern.compile("[\\p{Cntrl}<>:\"|?*]");
    private static final Pattern CD_STAR =
            Pattern.compile("filename\\*\\s*=\\s*([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CD_PLAIN =
            Pattern.compile("filename\\s*=\\s*(\"[^\"]*\"|[^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Set<String> RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private Util() {
    }

    // ---------------------------------------------------------------- numbers

    public static String bytes(long value) {
        if (value < 0) {
            return "--";
        }
        if (value < 1024) {
            return value + " B";
        }
        double size = value;
        int unit = 0;
        while (size >= 1024 && unit < UNITS.length - 1) {
            size /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, "%.1f %s", size, UNITS[unit]);
    }

    public static String speed(double perSecond) {
        return perSecond <= 0 ? "0 B/s" : bytes(Math.round(perSecond)) + "/s";
    }

    public static String percent(long done, long total) {
        if (total <= 0) {
            return "  --";
        }
        int value = (int) Math.min(100, Math.max(0, done * 100 / total));
        return String.format(Locale.ROOT, "%3d%%", value);
    }

    public static String eta(long remaining, double perSecond) {
        if (remaining <= 0) {
            return "00:00:00";
        }
        if (perSecond <= 0) {
            return "--:--:--";
        }
        long seconds = (long) Math.ceil(remaining / perSecond);
        return String.format(Locale.ROOT, "%02d:%02d:%02d",
                seconds / 3600, (seconds % 3600) / 60, seconds % 60);
    }

    // ------------------------------------------------------------------- URLs

    /** Validate a user-supplied URL and return it as a URI. */
    public static URI url(String raw) throws DownloadException {
        if (raw == null || raw.isBlank()) {
            throw new DownloadException("URL is empty");
        }
        String value = raw.trim();
        if (value.chars().anyMatch(Character::isWhitespace)) {
            throw new DownloadException("URL contains whitespace");
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new DownloadException("Malformed URL: " + e.getReason());
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new DownloadException("Only http and https URLs are supported");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new DownloadException("URL has no host");
        }
        return uri;
    }

    public static boolean validUrl(String raw) {
        try {
            url(raw);
            return true;
        } catch (DownloadException e) {
            return false;
        }
    }

    // -------------------------------------------------------------- filenames

    /** Turn any untrusted string into a safe, single path segment. */
    public static String safeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "download";
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = BAD_NAME.matcher(name).replaceAll("_");
        name = name.replaceAll("\\s+", " ").trim();
        while (name.startsWith(".") && name.length() > 1) {
            name = name.substring(1);
        }
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            return "download";
        }
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && name.length() - dot <= 12) {
                name = name.substring(0, 120 - (name.length() - dot)) + name.substring(dot);
            } else {
                name = name.substring(0, 120);
            }
        }
        if (name.endsWith(".") || name.endsWith(" ")) {
            name = name + "_";
        }
        int dot = name.indexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        if (RESERVED.contains(stem.toUpperCase(Locale.ROOT))) {
            name = "_" + name;
        }
        return name;
    }

    public static String nameFromUri(URI uri) {
        String path = uri.getPath();
        if (path == null || path.isBlank()) {
            return "download";
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        return safeName(decode(last));
    }

    /** Prefer RFC 5987 filename*=UTF-8''... over plain filename="...". */
    public static Optional<String> nameFromDisposition(String header) {
        if (header == null || header.isBlank()) {
            return Optional.empty();
        }
        Matcher star = CD_STAR.matcher(header);
        if (star.find()) {
            String value = star.group(1).trim();
            int sep = value.indexOf("''");
            if (sep >= 0) {
                value = value.substring(sep + 2);
            }
            String decoded = decode(value);
            if (!decoded.isBlank()) {
                return Optional.of(safeName(decoded));
            }
        }
        Matcher plain = CD_PLAIN.matcher(header);
        if (plain.find()) {
            String value = plain.group(1).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1).replace("\\\"", "\"");
            }
            if (!value.isBlank()) {
                return Optional.of(safeName(decode(value)));
            }
        }
        return Optional.empty();
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }
}
