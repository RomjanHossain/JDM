import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

public class ChunkDownloader extends Thread {

    private static final int MAX_RETRY = 3;

    private URL url;
    private List<Chunk> chunks;
    private ProgressTracker progress;
    private volatile boolean failed = false;

    public ChunkDownloader(String name, URL url, List<Chunk> chunks, ProgressTracker progress) {
        super(name);
        this.url = url;
        this.chunks = chunks;
        this.progress = progress;
    }

    @Override
    public void run() {
        for (Chunk chunk : chunks) {
            if (!tryDownload(chunk)) {
                failed = true;
                System.out.println("\n" + getName() + ": failed to download " + chunk);
                return;
            }
        }
    }

    public boolean hasFailed() {
        return failed;
    }

    private boolean tryDownload(Chunk chunk) {
        for (int i = 1; i <= MAX_RETRY; i++) {
            try {
                download(chunk);
                return true;
            } catch (IOException e) {
                System.out.println("\n" + getName() + ": " + e.getMessage() + ", retry " + i + "/" + MAX_RETRY);
                try {
                    Thread.sleep(1000 * i);
                } catch (InterruptedException ex) {
                    return false;
                }
            }
        }
        return false;
    }

    private void download(Chunk chunk) throws IOException {
        long existing = chunk.partFile.exists() ? chunk.partFile.length() : 0;
        if (existing == chunk.size()) {
            return;
        }
        if (existing > chunk.size()) {
            chunk.partFile.delete();
            progress.add(-existing);
            existing = 0;
        }

        // resume from where we stopped last time
        long from = chunk.start + existing;

        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestProperty("Range", "bytes=" + from + "-" + chunk.end);
        conn.setRequestProperty("User-Agent", "JavaDownloader/1.0");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);

        if (conn.getResponseCode() != 206) {
            int code = conn.getResponseCode();
            conn.disconnect();
            throw new IOException("expected 206 but got " + code);
        }

        try (InputStream in = conn.getInputStream();
             FileOutputStream out = new FileOutputStream(chunk.partFile, true)) {
            byte[] buffer = new byte[8192];
            long left = chunk.end - from + 1;
            int n;
            while (left > 0 && (n = in.read(buffer, 0, (int) Math.min(buffer.length, left))) != -1) {
                out.write(buffer, 0, n);
                left -= n;
                progress.add(n);
            }
            if (left > 0) {
                throw new IOException("connection closed early");
            }
        } finally {
            conn.disconnect();
        }
    }
}
