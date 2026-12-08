

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Hand-written parser: no Picocli dependency, quotes and --flags supported. */
public final class CommandParser {

    /** @return null for a blank line or comment. */
    public Command parse(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null;

        List<String> tokens = tokenize(trimmed);
        String verb = tokens.get(0).toLowerCase();

        return switch (verb) {
            case "add", "get" -> parseAdd(tokens);
            case "list", "ls" -> new Command.ListDownloads();
            case "start" -> targetCommand(tokens, "start", Command.Start::new);
            case "pause" -> targetCommand(tokens, "pause", Command.Pause::new);
            case "resume" -> targetCommand(tokens, "resume", Command.Resume::new);
            case "cancel", "stop" -> parseCancel(tokens);
            case "remove", "rm" -> parseId(tokens, "remove", Command.Remove::new);
            case "status", "info" -> parseId(tokens, "status", Command.Status::new);
            case "history" -> parseHistory(tokens);
            case "config", "settings" -> parseConfig(tokens);
            case "quit", "exit", "q" -> new Command.Quit();
            case "help", "?" -> new Command.Help();
            case "clear", "cls" -> new Command.Clear();
            default -> unknown("unknown command '" + verb + "' — try 'help'");
        };
    }

    private Command parseAdd(List<String> tokens) {
        if (tokens.size() < 2) return unknown("usage: add <url> [--name FILE] [--checksum SHA256]");
        URI uri;
        try {
            uri = UrlValidator.validate(tokens.get(1));
        } catch (InvalidUrlException e) {
            return unknown(e.getMessage());
        }
        Optional<String> name = Optional.empty();
        Optional<String> checksum = Optional.empty();
        for (int i = 2; i < tokens.size(); i++) {
            String arg = tokens.get(i);
            try {
                if (arg.equals("--name") || arg.equals("-n")) {
                    name = Optional.of(next(tokens, ++i, "--name"));
                } else if (arg.startsWith("--name=")) {
                    name = Optional.of(arg.substring(7));
                } else if (arg.equals("--checksum") || arg.equals("-c")) {
                    checksum = Optional.of(next(tokens, ++i, "--checksum"));
                } else if (arg.startsWith("--checksum=")) {
                    checksum = Optional.of(arg.substring(11));
                } else {
                    return unknown("unknown add option: " + arg);
                }
            } catch (IllegalArgumentException e) {
                return unknown(e.getMessage());
            }
        }
        return new Command.Add(uri, checksum, name);
    }

    private Command parseCancel(List<String> tokens) {
        boolean delete = false;
        String idArg = null;
        for (int i = 1; i < tokens.size(); i++) {
            String arg = tokens.get(i);
            if (arg.equals("--delete") || arg.equals("-d")) delete = true;
            else if (idArg == null) idArg = arg;
            else return unknown("unknown cancel option: " + arg);
        }
        if (idArg == null) return unknown("usage: cancel <id|all> [--delete]");
        Command.Target target;
        try {
            target = target(idArg);
        } catch (IllegalArgumentException e) {
            return unknown(e.getMessage());
        }
        return new Command.Cancel(target, delete);
    }

    private Command parseId(List<String> tokens, String usage, java.util.function.IntFunction<Command> factory) {
        if (tokens.size() != 2) return unknown("usage: " + usage + " <id>");
        try {
            return factory.apply(Integer.parseInt(tokens.get(1)));
        } catch (NumberFormatException e) {
            return unknown("id must be an integer");
        }
    }

    private Command parseHistory(List<String> tokens) {
        int limit = 10;
        if (tokens.size() == 2) {
            try {
                limit = Integer.parseInt(tokens.get(1).replaceFirst("^--limit=", ""));
            } catch (NumberFormatException e) {
                return unknown("limit must be an integer");
            }
        } else if (tokens.size() > 2) {
            return unknown("usage: history [--limit N]");
        }
        return new Command.History(limit);
    }

    private Command parseConfig(List<String> tokens) {
        return switch (tokens.size()) {
            case 1 -> new Command.ConfigCmd(Optional.empty(), Optional.empty());
            case 2 -> new Command.ConfigCmd(Optional.of(tokens.get(1)), Optional.empty());
            case 3 -> new Command.ConfigCmd(Optional.of(tokens.get(1)), Optional.of(tokens.get(2)));
            default -> unknown("usage: config [key] [value]");
        };
    }

    private Command targetCommand(List<String> tokens, String usage,
                                  java.util.function.Function<Command.Target, Command> factory) {
        if (tokens.size() != 2) return unknown("usage: " + usage + " <id|all>");
        try {
            return factory.apply(target(tokens.get(1)));
        } catch (IllegalArgumentException e) {
            return unknown(e.getMessage());
        }
    }

    private static Command.Target target(String value) {
        if (value.equalsIgnoreCase("all")) return Command.Target.All.INSTANCE;
        try {
            int id = Integer.parseInt(value);
            if (id < 1) throw new NumberFormatException();
            return new Command.Target.One(id);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("expected a positive id or 'all', got: " + value);
        }
    }

    private static String next(List<String> tokens, int index, String flag) {
        if (index >= tokens.size() || tokens.get(index).startsWith("--")) {
            throw new IllegalArgumentException("missing value for " + flag);
        }
        return tokens.get(index);
    }

    private static Command.Unknown unknown(String message) {
        return new Command.Unknown(message);
    }

    /** Quote-aware tokenizer. */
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
        if (hasContent) tokens.add(current.toString());
        return tokens;
    }
}
