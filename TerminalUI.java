import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Simple keyboard UI for JDM.
 *
 * A plain list, a selected row, and one-line messages. No spinner, no
 * shimmer, no timers redrawing a dashboard. Arrow keys or j/k move the
 * selection; 'a' asks for a URL; Enter/p/x/d act on the selected download.
 */
public final class TerminalUI {
    private static final String CLEAR = "\033[H\033[2J";

    private final DownloadManager manager;
    private final Config config;
    private final CommandParser parser = new CommandParser();
    private final PrintStream out;
    private final InputStream in;

    private final ScheduledExecutorService refresh = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "jdm-refresh");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean running = true;
    private volatile boolean raw;
    private String savedTerminal;
    private int selected;
    private boolean adding;
    private final StringBuilder input = new StringBuilder();
    private volatile String message = "Press a to add a link.";

    public TerminalUI(DownloadManager manager, Config config) {
        this(manager, config, System.out, System.in);
    }

    public TerminalUI(DownloadManager manager, Config config, PrintStream out, InputStream in) {
        this.manager = manager;
        this.config = config;
        this.out = out;
        this.in = in;
    }

    /** Interactive mode: raw keys on a real terminal, plain lines otherwise. */
    public void run() {
        raw = enableRaw();
        if (raw) refresh.scheduleAtFixedRate(this::drawSafely, 250, 250, TimeUnit.MILLISECONDS);
        try {
            if (!raw) {
                runLines();
                return;
            }
            draw();
            while (running) {
                int c = in.read();
                if (c == -1) break;
                handleKey(c);
                if (running) draw();
            }
        } catch (IOException e) {
            out.println("Input error: " + e.getMessage());
        } finally {
            running = false;
            refresh.shutdownNow();
            if (raw) {
                out.print(CLEAR);
                out.flush();
                restoreRaw();
            }
        }
    }

    /** Scripted mode used by demo.sh and automation: one command per line. */
    public void runScript(List<String> script, long delayMillis) {
        try {
            for (String rawLine : script) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                out.println("> " + line);
                out.println(apply(parser.parse(line)));
                out.flush();
                if (delayMillis > 0) sleep(delayMillis);
            }
            long deadline = System.currentTimeMillis() + 90_000;
            while (manager.activeCount() > 0 && System.currentTimeMillis() < deadline) {
                sleep(200);
            }
            out.println(apply(new Command.Quit()));
        } finally {
            running = false;
            refresh.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ keys

    private void handleKey(int c) throws IOException {
        if (adding) {
            if (c == '\r' || c == '\n') {
                String url = input.toString().trim();
                adding = false;
                input.setLength(0);
                message = url.isEmpty() ? "Nothing entered." : apply(parser.parse("add " + url));
            } else if (c == 127 || c == '\b') {
                if (input.length() > 0) input.setLength(input.length() - 1);
            } else if (c == 27) {
                adding = false;
                input.setLength(0);
                message = "Cancelled.";
            } else if (c >= 32 && c < 127) {
                input.append((char) c);
            }
            return;
        }

        if (c == 27) { // arrow keys: ESC [ A / ESC [ B
            if (in.available() > 0 && in.read() == '[' && in.available() > 0) {
                int direction = in.read();
                if (direction == 'A') move(-1);
                else if (direction == 'B') move(1);
            }
            return;
        }

        switch (c) {
            case 'j' -> move(1);
            case 'k' -> move(-1);
            case 'g' -> selected = 0;
            case 'G' -> selected = Math.max(0, manager.size() - 1);
            case 'a', 'A' -> {
                adding = true;
                input.setLength(0);
                message = "Type a URL, then Enter.";
            }
            case '\r', '\n' -> message = selectedCommand("start");
            case 'p', 'P' -> message = selectedCommand("pause");
            case 'x', 'X' -> message = selectedCommand("cancel");
            case 'd', 'D' -> message = selectedCommand("remove");
            case '?', 'h', 'H' -> message = KEYS;
            case 'q', 'Q' -> running = false;
            default -> { /* ignore unknown keys */ }
        }
    }

    private void move(int delta) {
        int size = manager.size();
        if (size == 0) {
            selected = 0;
            return;
        }
        selected = Math.max(0, Math.min(size - 1, selected + delta));
    }

    private String selectedCommand(String verb) {
        if (manager.size() == 0) return "Nothing selected. Press a to add a link.";
        if (selected < 0 || selected >= manager.size()) selected = 0;
        int id = manager.list().get(selected).id();
        String command = switch (verb) {
            case "start" -> "start " + id;
            case "pause" -> "pause " + id;
            case "cancel" -> "cancel " + id;
            case "remove" -> "remove " + id;
            default -> verb;
        };
        String result = apply(parser.parse(command));
        int size = manager.size();
        if (size > 0) selected = Math.min(selected, size - 1);
        else selected = 0;
        return result;
    }

    // -------------------------------------------------------------- drawing

    private void drawSafely() {
        if (raw && running) {
            try {
                draw();
            } catch (RuntimeException ignored) {
                // A refresh must never kill the session.
            }
        }
    }

    private void draw() {
        StringBuilder sb = new StringBuilder(CLEAR);
        sb.append("JDM - Java Download Manager\n\n");

        List<TaskView> tasks = manager.list();
        if (tasks.isEmpty()) {
            sb.append("  No downloads yet. Press a to add a link.\n");
        } else {
            sb.append("    ID  FILE                 SIZE      PROGRESS       SPEED      STATE\n");
            for (int i = 0; i < tasks.size(); i++) {
                TaskView t = tasks.get(i);
                String marker = i == selected ? "  >" : "   ";
                String bar = bar(t);
                sb.append(String.format(Locale.ROOT, "%s %-2d %-20s %-9s %-13s %-9s %s%n",
                        marker, t.id(), shorten(t.filename(), 20),
                        ByteFormatter.bytes(t.total()),
                        bar + " " + ByteFormatter.percent(t.bytes(), t.total()),
                        ByteFormatter.speed(t.speed()), t.state().display()));
            }
        }

        if (message != null && !message.isBlank()) {
            sb.append('\n');
            for (String line : message.split("\\R")) {
                sb.append("  ").append(line).append('\n');
            }
        }
        if (adding) {
            sb.append("\n  URL> ").append(input).append('_').append('\n');
        }
        sb.append('\n').append(KEYS).append('\n');
        out.print(sb);
        out.flush();
    }

    private static final String KEYS =
            "  a add   enter start/resume   p pause   x cancel   d remove   j/k or up/down move   q quit";

    private static String bar(TaskView task) {
        int width = 8;
        int filled = task.total() > 0
                ? (int) Math.round(width * Math.min(1.0, (double) task.bytes() / task.total())) : 0;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < width; i++) sb.append(i < filled ? '#' : '-');
        return sb.append(']').toString();
    }

    private static String shorten(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "~";
    }

    // -------------------------------------------------------------- commands

    /** Apply a parsed command and return the text to show. */
    private String apply(Command command) {
        if (command == null) return "";
        return switch (command) {
            case Command.Add add -> {
                try {
                    DownloadTask task = manager.add(add.url(), add.checksum(), add.name());
                    String size = task.totalBytes() > 0
                            ? ByteFormatter.bytes(task.totalBytes()) : "unknown size";
                    yield "Added #" + task.id() + ": " + task.filename() + " (" + size + ")";
                } catch (DownloadException e) {
                    yield "Error: " + e.getMessage();
                }
            }
            case Command.ListDownloads ignored -> listText();
            case Command.Start start -> targetText(start.target(), "start");
            case Command.Pause pause -> targetText(pause.target(), "pause");
            case Command.Resume resume -> targetText(resume.target(), "resume");
            case Command.Cancel cancel -> {
                try {
                    if (cancel.target() instanceof Command.Target.All) {
                        yield "Cancelled " + manager.cancelAll(cancel.deletePartial()) + " download(s).";
                    }
                    int id = ((Command.Target.One) cancel.target()).id();
                    manager.cancel(id, cancel.deletePartial());
                    yield "Cancelled #" + id + ".";
                } catch (RuntimeException e) {
                    yield "Error: " + e.getMessage();
                }
            }
            case Command.Remove remove -> {
                try {
                    yield manager.remove(remove.id()) ? "Removed #" + remove.id() + "."
                            : "No download with id " + remove.id() + ".";
                } catch (RuntimeException e) {
                    yield "Error: " + e.getMessage();
                }
            }
            case Command.Status status -> statusText(status.id());
            case Command.History history -> historyText(history.limit());
            case Command.ConfigCmd cfg -> configText(cfg);
            case Command.Quit ignored -> {
                running = false;
                yield "Bye.";
            }
            case Command.Help ignored -> KEYS;
            case Command.Clear ignored -> "";
            case Command.Unknown unknown -> "Error: " + unknown.message();
        };
    }

    private String targetText(Command.Target target, String verb) {
        String done = switch (verb) {
            case "start" -> "Started";
            case "pause" -> "Paused";
            default -> "Resumed";
        };
        try {
            if (target instanceof Command.Target.All) {
                int count = switch (verb) {
                    case "start" -> manager.startAll();
                    case "pause" -> manager.pauseAll();
                    default -> manager.resumeAll();
                };
                return done + " " + count + " download(s).";
            }
            int id = ((Command.Target.One) target).id();
            switch (verb) {
                case "start" -> manager.start(id);
                case "pause" -> manager.pause(id);
                default -> manager.resume(id);
            }
            return done + " #" + id + ".";
        } catch (RuntimeException e) {
            return "Error: " + e.getMessage();
        }
    }

    private String listText() {
        List<TaskView> tasks = manager.list();
        if (tasks.isEmpty()) return "Queue is empty.";
        StringBuilder sb = new StringBuilder(" ID  FILE                 SIZE      STATE\n");
        for (TaskView t : tasks) {
            sb.append(String.format(Locale.ROOT, " %-3d %-20s %-9s %s%n",
                    t.id(), shorten(t.filename(), 20), ByteFormatter.bytes(t.total()), t.state().display()));
        }
        return sb.toString().stripTrailing();
    }

    private String statusText(int id) {
        TaskView t = manager.status(id).orElse(null);
        if (t == null) return "No download with id " + id + ".";
        return "File: " + t.filename() + "\n"
                + "State: " + t.state().display() + "\n"
                + "Progress: " + bar(t) + " " + ByteFormatter.percent(t.bytes(), t.total()) + "\n"
                + "Downloaded: " + ByteFormatter.bytes(t.bytes()) + " / " + ByteFormatter.bytes(t.total()) + "\n"
                + "Speed: " + ByteFormatter.speed(t.speed()) + "\n"
                + "ETA: " + ByteFormatter.eta(t.total() - t.bytes(), t.speed()) + "\n"
                + "Target: " + t.target();
    }

    private String historyText(int limit) {
        List<HistoryEntry> entries = manager.history(limit);
        if (entries.isEmpty()) return "History is empty.";
        StringBuilder sb = new StringBuilder(" WHEN                ID  STATE      FILE\n");
        for (HistoryEntry e : entries) {
            sb.append(String.format(Locale.ROOT, " %-19s %-3d %-10s %s%n",
                    e.at().toString().replace('T', ' ').substring(0, 19),
                    e.id(), e.state(), shorten(e.filename(), 20)));
        }
        return sb.toString().stripTrailing();
    }

    private String configText(Command.ConfigCmd cfg) {
        if (cfg.key().isEmpty()) {
            StringBuilder sb = new StringBuilder("Settings:\n");
            config.asMap().forEach((key, value) -> sb.append("  ").append(key).append(" = ").append(value).append('\n'));
            return sb.toString().stripTrailing();
        }
        String key = cfg.key().get();
        if (cfg.value().isEmpty()) {
            return key + " = " + config.asMap().getOrDefault(key, "<unknown>");
        }
        try {
            if (!config.set(key, cfg.value().get())) return "Unknown setting: " + key;
            manager.applyConfigChanges();
            return "Updated " + key + ".";
        } catch (IllegalArgumentException e) {
            return "Error: " + e.getMessage();
        }
    }

    // ------------------------------------------------------ line-mode fallback

    private void runLines() throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while (running && (line = reader.readLine()) != null) {
            out.println(apply(parser.parse(line)));
            out.flush();
        }
    }

    // ------------------------------------------------------------ raw terminal

    private boolean enableRaw() {
        String saved = capture("stty", "-g");
        if (saved == null || saved.isBlank()) return false;
        if (!run("stty", "-echo", "-icanon", "min", "1", "time", "0")) return false;
        savedTerminal = saved;
        return true;
    }

    private void restoreRaw() {
        if (savedTerminal != null) run("stty", savedTerminal);
    }

    private static boolean run(String... command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectInput(ProcessBuilder.Redirect.INHERIT)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return process.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String capture(String... command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectInput(ProcessBuilder.Redirect.INHERIT)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            return process.waitFor() == 0 ? text : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
