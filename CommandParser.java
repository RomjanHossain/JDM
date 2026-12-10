import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns one line of text into a Command. Bad input becomes UNKNOWN with a
 * readable message - the parser never throws.
 */
public final class CommandParser {

    /** Returns null for a blank line or a comment. */
    public Command parse(String line) {
        if (line == null) {
            return null;
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return null;
        }

        List<String> tokens = tokenize(trimmed);
        String verb = tokens.get(0).toLowerCase(Locale.ROOT);
        return switch (verb) {
            case "add", "get" -> parseAdd(tokens);
            case "list", "ls" -> Command.of(Command.Verb.LIST);
            case "start" -> target(tokens, "start", Command.Verb.START);
            case "pause" -> target(tokens, "pause", Command.Verb.PAUSE);
            case "resume" -> target(tokens, "resume", Command.Verb.RESUME);
            case "cancel", "stop" -> parseCancel(tokens);
            case "remove", "rm" -> parseId(tokens, "remove", Command.Verb.REMOVE);
            case "status", "info" -> parseId(tokens, "status", Command.Verb.STATUS);
            case "quit", "exit", "q" -> Command.of(Command.Verb.QUIT);
            case "help", "?" -> Command.of(Command.Verb.HELP);
            case "clear", "cls" -> Command.of(Command.Verb.CLEAR);
            default -> unknown("unknown command '" + verb + "' - try 'help'");
        };
    }

    private Command parseAdd(List<String> tokens) {
        if (tokens.size() < 2) {
            return unknown("usage: add <url> [--name FILE]");
        }
        URI uri;
        try {
            uri = Util.url(tokens.get(1));
        } catch (DownloadException e) {
            return unknown(e.getMessage());
        }
        String name = null;
        for (int i = 2; i < tokens.size(); i++) {
            String arg = tokens.get(i);
            if (arg.equals("--name") || arg.equals("-n")) {
                if (i + 1 >= tokens.size()) {
                    return unknown("missing value for --name");
                }
                name = tokens.get(++i);
            } else if (arg.startsWith("--name=")) {
                name = arg.substring(7);
            } else {
                return unknown("unknown add option: " + arg);
            }
        }
        return new Command(Command.Verb.ADD,
                name == null ? List.of(uri.toString()) : List.of(uri.toString(), name),
                false);
    }

    private Command parseCancel(List<String> tokens) {
        boolean delete = false;
        String id = null;
        for (int i = 1; i < tokens.size(); i++) {
            String arg = tokens.get(i);
            if (arg.equals("--delete") || arg.equals("-d")) {
                delete = true;
            } else if (id == null) {
                id = arg;
            } else {
                return unknown("usage: cancel <id|all> [--delete]");
            }
        }
        if (id == null) {
            return unknown("usage: cancel <id|all> [--delete]");
        }
        if (!isIdOrAll(id)) {
            return unknown("id must be a number or 'all'");
        }
        return new Command(Command.Verb.CANCEL, List.of(id), delete);
    }

    private Command parseId(List<String> tokens, String usage, Command.Verb verb) {
        if (tokens.size() != 2) {
            return unknown("usage: " + usage + " <id>");
        }
        try {
            Integer.parseInt(tokens.get(1));
        } catch (NumberFormatException e) {
            return unknown("id must be a number");
        }
        return new Command(verb, List.of(tokens.get(1)), false);
    }

    private Command target(List<String> tokens, String usage, Command.Verb verb) {
        if (tokens.size() != 2) {
            return unknown("usage: " + usage + " <id|all>");
        }
        if (!isIdOrAll(tokens.get(1))) {
            return unknown("id must be a number or 'all'");
        }
        return new Command(verb, List.of(tokens.get(1)), false);
    }

    private static boolean isIdOrAll(String value) {
        if (value.equalsIgnoreCase("all")) {
            return true;
        }
        try {
            return Integer.parseInt(value) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static Command unknown(String message) {
        return new Command(Command.Verb.UNKNOWN, List.of(message), false);
    }

    /** Quote-aware tokenizer: add "http://x/my file.bin" keeps the space. */
    private static List<String> tokenize(String line) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean hasContent = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()
                    && (line.charAt(i + 1) == '"' || line.charAt(i + 1) == '\\')) {
                current.append(line.charAt(++i));
                hasContent = true;
            } else if (c == '"') {
                quoted = !quoted;
                hasContent = true;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (hasContent) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    hasContent = false;
                }
            } else {
                current.append(c);
                hasContent = true;
            }
        }
        if (hasContent) {
            tokens.add(current.toString());
        }
        return tokens;
    }
}
