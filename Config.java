
import java.nio.file.Path;
import java.nio.file.Paths;

/** Mutable settings object shared by the engine and the UI. */
public final class Config {
    private Path downloadDir = Paths.get(System.getProperty("user.home"), "Downloads", "jdm");
    private int maxConcurrent = 3;
    private int maxRetries = 3;
    private int timeoutSeconds = 30;
    private long speedLimitKbps = 0;
    private String theme = "aurora";

    public Path downloadDir() { return downloadDir; }
    public void downloadDir(Path value) { this.downloadDir = value; }

    public int maxConcurrent() { return maxConcurrent; }
    public void maxConcurrent(int value) { this.maxConcurrent = Math.max(1, Math.min(32, value)); }

    public int maxRetries() { return maxRetries; }
    public void maxRetries(int value) { this.maxRetries = Math.max(0, Math.min(20, value)); }

    public int timeoutSeconds() { return timeoutSeconds; }
    public void timeoutSeconds(int value) { this.timeoutSeconds = Math.max(1, Math.min(600, value)); }

    public long speedLimitKbps() { return speedLimitKbps; }
    public void speedLimitKbps(long value) { this.speedLimitKbps = Math.max(0, value); }

    public long speedLimitBytes() { return speedLimitKbps * 1024; }

    public String theme() { return theme; }
    public void theme(String value) { this.theme = value; }

    public java.util.Map<String, String> asMap() {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        map.put("download-dir", downloadDir.toString());
        map.put("max-concurrent", Integer.toString(maxConcurrent));
        map.put("max-retries", Integer.toString(maxRetries));
        map.put("timeout-seconds", Integer.toString(timeoutSeconds));
        map.put("speed-limit-kbps", Long.toString(speedLimitKbps));
        map.put("theme", theme);
        return map;
    }

    public boolean set(String key, String value) {
        return switch (key.toLowerCase()) {
            case "download-dir" -> { downloadDir(Paths.get(value).toAbsolutePath().normalize()); yield true; }
            case "max-concurrent" -> { maxConcurrent(parseInt(value)); yield true; }
            case "max-retries" -> { maxRetries(parseInt(value)); yield true; }
            case "timeout-seconds" -> { timeoutSeconds(parseInt(value)); yield true; }
            case "speed-limit-kbps" -> { speedLimitKbps(parseLong(value)); yield true; }
            case "theme" -> { theme(value); yield true; }
            default -> false;
        };
    }

    private static int parseInt(String value) {
        try { return Integer.parseInt(value.trim()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Not an integer: " + value); }
    }

    private static long parseLong(String value) {
        try { return Long.parseLong(value.trim()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Not a number: " + value); }
    }

}
