import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/** Entry point: parse options, load settings, wire the manager and the UI. */
public final class Main {
    private Main() {
    }

    private record Options(boolean help, boolean version, Path home, Path config,
            Path script, Path downloadDir, long delay) {
        static Options parse(String[] args) {
            boolean help = false;
            boolean version = false;
            Path home = null;
            Path config = null;
            Path script = null;
            Path downloadDir = null;
            long delay = 0;
            for (String arg : args) {
                switch (arg) {
                    case "--help", "-h" -> help = true;
                    case "--version", "-V" -> version = true;
                    default -> {
                        if (arg.startsWith("--home=")) {
                            home = Paths.get(arg.substring(7));
                        } else if (arg.startsWith("--config=")) {
                            config = Paths.get(arg.substring(9));
                        } else if (arg.startsWith("--script=")) {
                            script = Paths.get(arg.substring(9));
                        } else if (arg.startsWith("--download-dir=")) {
                            downloadDir = Paths.get(arg.substring(15));
                        } else if (arg.startsWith("--delay=")) {
                            try {
                                delay = Long.parseLong(arg.substring(8));
                            } catch (NumberFormatException e) {
                                throw new IllegalArgumentException("--delay must be milliseconds");
                            }
                        } else {
                            throw new IllegalArgumentException("unknown option: " + arg);
                        }
                    }
                }
            }
            return new Options(help, version, home, config, script, downloadDir, delay);
        }
    }

    public static void main(String[] args) throws IOException {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("jdm: " + e.getMessage());
            printUsage();
            return;
        }
        if (options.help()) {
            printUsage();
            return;
        }
        if (options.version()) {
            System.out.println("JDM 1.0 - terminal download manager (Java "
                    + System.getProperty("java.version") + ")");
            return;
        }

        Path home = options.home() != null
                ? options.home()
                : Paths.get(System.getProperty("user.home"), ".local", "share", "jdm");
        Path configFile = options.config() != null
                ? options.config()
                : home.resolve("config.properties");
        Files.createDirectories(home);

        Config config = Config.load(configFile);
        if (options.downloadDir() != null) {
            config.downloadDir(options.downloadDir().toAbsolutePath().normalize());
        }
        if (!Files.exists(configFile)) {
            config.save(configFile); // write the defaults once, so they can be edited
        }

        DownloadManager manager = new DownloadManager(config);
        Runtime.getRuntime().addShutdownHook(new Thread(manager::shutdown, "jdm-shutdown"));
        TerminalUI ui = new TerminalUI(manager, config);

        try {
            if (options.script() != null) {
                List<String> script = Files.readAllLines(options.script(), StandardCharsets.UTF_8);
                ui.runScript(script, options.delay());
            } else {
                ui.run();
            }
        } finally {
            manager.shutdown();
        }
    }

    private static void printUsage() {
        System.out.println("""
                JDM - Java Download Manager

                Usage: java Main.java [options]

                Options:
                  --home=DIR           state directory (default ~/.local/share/jdm)
                  --download-dir=DIR   where finished files are written
                  --config=FILE        settings file (default <home>/config.properties)
                  --script=FILE        run commands from a file (demo / automation)
                  --delay=MS           pause between scripted commands
                  --version, -V        print the version
                  --help, -h           show this help

                Keys in the interactive UI:
                  a  add a link       enter  start/resume selected
                  j / down  next      k / up  previous
                  p  pause            x  cancel           d  remove
                  q  quit             ?  help
                """);
    }
}
