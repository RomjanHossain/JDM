import java.util.List;

/** A parsed user command: one verb, its arguments, and the --delete flag. */
public record Command(Verb verb, List<String> args, boolean deletePartial) {

    public enum Verb {
        ADD, LIST, START, PAUSE, RESUME, CANCEL, REMOVE, STATUS, QUIT, HELP, CLEAR, UNKNOWN
    }

    public static Command of(Verb verb, String... args) {
        return new Command(verb, List.of(args), false);
    }

    public String first() {
        return args.isEmpty() ? "" : args.get(0);
    }
}
