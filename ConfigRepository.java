
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Loads and saves settings as a portable .properties file, no external deps. */
public final class ConfigRepository {
    private final Path file;
    private Config config;

    public ConfigRepository(Path file) {
        this.file = file;
        this.config = new Config();
    }

    public Config load() {
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                Properties props = new Properties();
                props.load(in);
                apply(props);
            } catch (IOException | RuntimeException e) {
                System.err.println("Warning: could not read config " + file + ": " + e.getMessage());
            }
        }
        return config;
    }

    public Config config() { return config; }

    public Path file() { return file; }

    public void save() throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Properties props = new Properties();
        config.asMap().forEach(props::setProperty);
        try (OutputStream out = Files.newOutputStream(file)) {
            props.store(out, "JDM settings");
        }
    }

    private void apply(Properties props) {
        props.forEach((k, v) -> {
            try {
                config.set(k.toString(), v.toString());
            } catch (RuntimeException e) {
                System.err.println("Warning: ignoring config key " + k + ": " + e.getMessage());
            }
        });
    }
}
