import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * A plain keyboard UI: one list, one selected row, one-line messages.
 * When the input is not a real terminal it falls back to reading lines.
 */
public final class TerminalUI {
    private static final String CLEAR = "\033[H\033[2J";
    private static final String KEYS =
            "  a add   enter start/resume   p pause   x cancel   d remove   j/k or up/down move   q quit";

    private final DownloadManager manager;
    private final Config config;
    private final CommandParser parser = new CommandParser();
    private final PrintStream out;
    private final InputStream in;

    private final ScheduledExecutorService refresh =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "jdm-refresh");
                thread.setDaemon(true);
                return thread;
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
        if (raw) {
            refresh.scheduleAtFixedRate(this::drawSafely, 250, 250, TimeUnit.MILLISECONDS);
        }
        try {
            if (!raw) {
                runLines();
                return;
            }
            draw();
            while (running) {
                int c = in.read();
                if (c == -1) {
                    break;
                }
                handleKey(c);
                if (running) {
                    draw();
                }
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

    /** Script mode for the demo and for automation: one command per line. */
    public void runScript(List<String> script, long delayMillis) {
        try {
            for (String rawLine : script) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                out.println("> " + line);
                out.println(apply(parser.parse(line)));
                out.flush();
                if (delayMillis > 0) {
                    sleep(delayMillis);
                }
            }
            long deadline = System.currentTimeMillis() + 90_000;
            while (manager.activeCount() > 0 && System.currentTimeMillis() < deadline) {
                sleep(200);
            }
            out.println(apply(Command.of(Command.Verb.QUIT)));
        } finally {
            running = false;
            refresh.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ keys

    /** Mutates the UI state; synchronized so the refresh thread never reads it halfway. */
    private synchronized void handleKey(int c) throws IOException {
        if (adding) {
            if (c == '\r' || c == '\n') {
                String url = input.toString().trim();
                adding = false;
                input.setLength(0);
                message = url.isEmpty() ? "Nothing entered." : apply(parser.parse("add " + url));
            } else if (c == 127 || c == '\b') {
                if (input.length() > 0) {
                    input.setLength(input.length() - 1);
                }
            } else if (c == 27) {
                adding = false;
                input.setLength(0);
                message = "Cancelled.";
            } else if (c >= 32 && c < 127) {
                input.append((char) c);
            }
            return;
        }

        if (c == 27) { // arrow keys arrive as ESC [ A / ESC [ B
            if (in.available() > 0 && in.read() == '[' && in.available() > 0) {
                int direction = in.read();
                if (direction == 'A') {
                    move(-1);
                } else if (direction == 'B') {
                    move(1);
                }
            }
            return;
        }

        switch (c) {
            case 'j' -> move(1);
            case 'k' -> move(-1);
            case 'g' -> selected = 0;
            case 'G' -> selected = Math.max(0, manager.list().size() - 1);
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
            default -> {
                // Unknown keys are ignored on purpose.
            }
        }
    }

    private void move(int delta) {
        int size = manager.list().size();
        if (size == 0) {
            selected = 0;
            return;
        }
        selected = Math.max(0, Math.min(size - 1, selected + delta));
    }

    private String selectedCommand(String verb) {
        List<DownloadTask.View> tasks = manager.list();
        if (tasks.isEmpty()) {
            return "Nothing selected. Press a to add a link.";
        }
        selected = Math.max(0, Math.min(selected, tasks.size() - 1));
        int id = tasks.get(selected).id();
        String result = apply(parser.parse(verb + " " + id));
        int size = manager.list().size();
        selected = size == 0 ? 0 : Math.min(selected, size - 1);
        return result;
    }

    // --------------------------------------------------------------- drawing

    private void drawSafely() {
        if (!raw || !running) {
            return;
        }
        try {
            draw();
        } catch (RuntimeException ignored) {
            // A background repaint must never kill the session.
        }
    }

    /** Called from the key loop and the refresh thread, so it shares the lock. */
    private synchronized void draw() {
        StringBuilder sb = new StringBuilder(CLEAR);
        sb.append("JDM - Java Download Manager\n\n");
        sb.append("  Download folder: ").append(config.downloadDir()).append("\n\n");

        List<DownloadTask.View> tasks = manager.list();
        if (tasks.isEmpty()) {
            sb.append("  No downloads yet. Press a to add a link.\n");
        } else {
            sb.append("    ID  FILE                 SIZE      PROGRESS       SPEED      STATE\n");
            for (int i = 0; i < tasks.size(); i++) {
                DownloadTask.View task = tasks.get(i);
                String marker = i == selected ? "  >" : "   ";
                sb.append(String.format(Locale.ROOT, "%s %-2d %-20s %-9s %-13s %-9s %s%n",
                        marker, task.id(), shorten(task.filename(), 20),
                        Util.bytes(task.total()),
                        bar(task) + " " + Util.percent(task.bytes(), task.total()),
                        Util.speed(task.speed()), task.state().display()));
            }
        }

        if (message != null && !message.isBlank()) {
            sb.append('\n');
            for (String line : message.split("\\R")) {
                sb.append("  ").append(line).append('\n');
            }
        }
        if (adding) {
            sb.append("\n  URL> ").append(input).append("_\n");
        }
        sb.append('\n').append(KEYS).append('\n');
        out.print(sb);
        out.flush();
    }

    private static String bar(DownloadTask.View task) {
        int width = 8;
        int filled = task.total() > 0
                ? (int) Math.round(width * Math.min(1.0, (double) task.bytes() / task.total()))
                : 0;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < width; i++) {
            sb.append(i < filled ? '#' : '-');
        }
        return sb.append(']').toString();
    }

    private static String shorten(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "~";
    }

    // -------------------------------------------------------------- commands

    /** Apply a parsed command and return the text to display. */
    private String apply(Command command) {
        if (command == null) {
            return "";
        }
        try {
            return switch (command.verb()) {
                case ADD -> {
                    Optional<String> name = command.args().size() > 1
                            ? Optional.of(command.args().get(1))
                            : Optional.empty();
                    DownloadTask task = manager.add(URI.create(command.first()), name);
                    String size = task.total() > 0 ? Util.bytes(task.total()) : "unknown size";
                    yield "Added #" + task.id() + ": " + task.filename() + " (" + size + ")";
                }
                case LIST -> listText();
                case START -> targetText(command, "start");
                case PAUSE -> targetText(command, "pause");
                case RESUME -> targetText(command, "resume");
                case CANCEL -> cancelText(command);
                case REMOVE -> manager.remove(parseId(command.first()))
                        ? "Removed #" + command.first()
                        : "No download with id " + command.first();
                case STATUS -> statusText(command.first());
                case QUIT -> {
                    running = false;
                    yield "Bye.";
                }
                case HELP -> KEYS;
                case CLEAR -> "";
                case UNKNOWN -> "Error: " + command.first();
            };
        } catch (RuntimeException | DownloadException e) {
            return "Error: " + e.getMessage();
        }
    }

    private String targetText(Command command, String verb) {
        String id = command.first();
        if (id.equalsIgnoreCase("all")) {
            int count = switch (verb) {
                case "start" -> manager.startAll();
                case "pause" -> manager.pauseAll();
                default -> manager.resumeAll();
            };
            return switch (verb) {
                case "start" -> "Started " + count + " download(s).";
                case "pause" -> "Paused " + count + " download(s).";
                default -> "Resumed " + count + " download(s).";
            };
        }
        int number = parseId(id);
        switch (verb) {
            case "start" -> manager.start(number);
            case "pause" -> manager.pause(number);
            default -> manager.resume(number);
        }
        return switch (verb) {
            case "start" -> "Started #" + number + ".";
            case "pause" -> "Paused #" + number + ".";
            default -> "Resumed #" + number + ".";
        };
    }

    private String cancelText(Command command) {
        String id = command.first();
        if (id.equalsIgnoreCase("all")) {
            return "Cancelled " + manager.cancelAll(command.deletePartial()) + " download(s).";
        }
        int number = parseId(id);
        manager.cancel(number, command.deletePartial());
        return "Cancelled #" + number + ".";
    }

    private int parseId(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("id must be a number: " + value);
        }
    }

    private String listText() {
        List<DownloadTask.View> tasks = manager.list();
        if (tasks.isEmpty()) {
            return "Queue is empty.";
        }
        StringBuilder sb = new StringBuilder(" ID  FILE                 SIZE      STATE\n");
        for (DownloadTask.View task : tasks) {
            sb.append(String.format(Locale.ROOT, " %-3d %-20s %-9s %s%n",
                    task.id(), shorten(task.filename(), 20),
                    Util.bytes(task.total()), task.state().display()));
        }
        return sb.toString().stripTrailing();
    }

    private String statusText(String id) {
        int number = parseId(id);
        DownloadTask.View task = manager.status(number).orElse(null);
        if (task == null) {
            return "No download with id " + number + ".";
        }
        long remaining = Math.max(0, task.total() - task.bytes());
        return "File:       " + task.filename() + "\n"
                + "State:      " + task.state().display() + "\n"
                + "Progress:   " + bar(task) + " " + Util.percent(task.bytes(), task.total()) + "\n"
                + "Downloaded: " + Util.bytes(task.bytes()) + " / " + Util.bytes(task.total()) + "\n"
                + "Speed:      " + Util.speed(task.speed()) + "\n"
                + "ETA:        " + Util.eta(remaining, task.speed());
    }

    // -------------------------------------------------------- line fallback

    private void runLines() throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while (running && (line = reader.readLine()) != null) {
            out.println(apply(parser.parse(line)));
            out.flush();
        }
    }

    // ------------------------------------------------------- raw terminal

    private boolean enableRaw() {
        String saved = capture("stty", "-g");
        if (saved == null || saved.isBlank()) {
            return false;
        }
        if (!run("stty", "-echo", "-icanon", "min", "1", "time", "0")) {
            return false;
        }
        savedTerminal = saved;
        return true;
    }

    private void restoreRaw() {
        if (savedTerminal != null) {
            run("stty", savedTerminal);
        }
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
            String text = new String(process.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8).trim();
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
