
import java.net.URI;
import java.util.Optional;

/** Sealed command hierarchy; the UI handles each variant with pattern matching. */
public sealed interface Command {

    record Add(URI url, Optional<String> checksum, Optional<String> name) implements Command {}
    record ListDownloads() implements Command {}
    record Start(Target target) implements Command {}
    record Pause(Target target) implements Command {}
    record Resume(Target target) implements Command {}
    record Cancel(Target target, boolean deletePartial) implements Command {}
    record Remove(int id) implements Command {}
    record Status(int id) implements Command {}
    record History(int limit) implements Command {}
    record ConfigCmd(Optional<String> key, Optional<String> value) implements Command {}
    record Quit() implements Command {}
    record Help() implements Command {}
    record Clear() implements Command {}
    record Unknown(String message) implements Command {}

    sealed interface Target {
        record One(int id) implements Target {}
        enum All implements Target { INSTANCE }
    }
}
