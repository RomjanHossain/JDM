import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/** Startup settings, loaded from and saved to a small properties file. */
public final class Config {
    private Path downloadDir = Paths.get(System.getProperty("user.home"), "Downloads", "jdm");
    private int maxConcurrent = 2;
    private int maxRetries = 2;
    private int timeoutSeconds = 30;

    public Path downloadDir() {
        return downloadDir;
    }

    public void downloadDir(Path value) {
        this.downloadDir = value;
    }

    public int maxConcurrent() {
        return maxConcurrent;
    }

    public void maxConcurrent(int value) {
        this.maxConcurrent = Math.max(1, Math.min(8, value));
    }

    public int maxRetries() {
        return maxRetries;
    }

    public void maxRetries(int value) {
        this.maxRetries = Math.max(0, Math.min(10, value));
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    public void timeoutSeconds(int value) {
        this.timeoutSeconds = Math.max(1, Math.min(300, value));
    }

    /** Read a properties file; a missing or broken file simply keeps the defaults. */
    public static Config load(Path file) {
        Config config = new Config();
        if (!Files.exists(file)) {
            return config;
        }
        try (InputStream in = Files.newInputStream(file)) {
            Properties props = new Properties();
            props.load(in);
            props.forEach((key, value) -> {
                try {
                    config.set(key.toString(), value.toString());
                } catch (RuntimeException e) {
                    System.err.println("Ignoring config " + key + ": " + e.getMessage());
                }
            });
        } catch (IOException e) {
            System.err.println("Could not read config " + file + ": " + e.getMessage());
        }
        return config;
    }

    public void save(Path file) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Properties props = new Properties();
        asMap().forEach(props::setProperty);
        try (OutputStream out = Files.newOutputStream(file)) {
            props.store(out, "JDM settings");
        }
    }

    public Map<String, String> asMap() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("download-dir", downloadDir.toString());
        map.put("max-concurrent", Integer.toString(maxConcurrent));
        map.put("max-retries", Integer.toString(maxRetries));
        map.put("timeout-seconds", Integer.toString(timeoutSeconds));
        return map;
    }

    public boolean set(String key, String value) {
        switch (key.toLowerCase(Locale.ROOT)) {
            case "download-dir" -> {
                downloadDir = Paths.get(value).toAbsolutePath().normalize();
                return true;
            }
            case "max-concurrent" -> {
                maxConcurrent = Integer.parseInt(value.trim());
                return true;
            }
            case "max-retries" -> {
                maxRetries = Integer.parseInt(value.trim());
                return true;
            }
            case "timeout-seconds" -> {
                timeoutSeconds = Integer.parseInt(value.trim());
                return true;
            }
            default -> {
                return false;
            }
        }
    }
}
