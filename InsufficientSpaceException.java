
public class InsufficientSpaceException extends DownloadException {
    public InsufficientSpaceException(long needed, long free, String path) {
        super("Not enough disk space: need " + needed + " bytes, " + free + " bytes available",
                null, "path=" + path, null);
    }
}
