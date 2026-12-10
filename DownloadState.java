/** The lifecycle of one download. DownloadManager drives the transitions. */
public enum DownloadState {
    QUEUED("QUEUED"),
    CONNECTING("CONNECT"),
    DOWNLOADING("DOWNLOAD"),
    PAUSED("PAUSED"),
    RETRYING("RETRY"),
    COMPLETED("DONE"),
    FAILED("FAILED"),
    CANCELLED("CANCEL");

    private final String display;

    DownloadState(String display) {
        this.display = display;
    }

    public String display() {
        return display;
    }

    public boolean isActive() {
        return this == CONNECTING || this == DOWNLOADING;
    }

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
