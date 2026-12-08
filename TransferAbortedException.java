
import java.io.IOException;

/** Cooperative stop signal raised inside the byte pump. */
public class TransferAbortedException extends IOException {
    public enum Reason { PAUSE, CANCEL, SHUTDOWN }

    private final Reason reason;

    public TransferAbortedException(Reason reason) {
        super("Transfer stopped: " + reason);
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
