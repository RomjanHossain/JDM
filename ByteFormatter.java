
import java.util.Locale;

/** Human readable sizes, speeds, percentages and ETAs. */
public final class ByteFormatter {
    private static final String[] UNITS = {"B", "KB", "MB", "GB", "TB", "PB"};

    private ByteFormatter() {}

    public static String bytes(long value) {
        if (value < 0) return "--";
        if (value < 1024) return value + " B";
        double v = value;
        int unit = 0;
        while (v >= 1024 && unit < UNITS.length - 1) {
            v /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, "%.1f %s", v, UNITS[unit]);
    }

    public static String speed(double bytesPerSecond) {
        if (bytesPerSecond <= 0) return "0 B/s";
        return bytes(Math.round(bytesPerSecond)) + "/s";
    }

    public static String eta(long remainingBytes, double bytesPerSecond) {
        if (remainingBytes <= 0) return "00:00:00";
        if (bytesPerSecond <= 0) return "--:--:--";
        long seconds = (long) Math.ceil(remainingBytes / bytesPerSecond);
        if (seconds > 99 * 3600) return "--:--:--";
        return String.format(Locale.ROOT, "%02d:%02d:%02d",
                seconds / 3600, (seconds % 3600) / 60, seconds % 60);
    }

    public static String percent(long done, long total) {
        if (total <= 0) return "   --";
        int p = (int) Math.min(100, Math.max(0, done * 100 / total));
        return String.format(Locale.ROOT, "%3d%%", p);
    }

    public static String duration(long millis) {
        if (millis < 0) millis = 0;
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%02d:%02d:%02d",
                seconds / 3600, (seconds % 3600) / 60, seconds % 60);
    }
}
