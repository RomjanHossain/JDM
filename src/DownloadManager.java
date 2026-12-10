import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

public class DownloadManager {

    static final int DEFAULT_THREADS = 4;
    static final int CHUNKS_PER_THREAD = 2;

    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);

        System.out.println("===== Java Download Manager =====");
        System.out.print("Enter URL: ");
        String link = sc.nextLine().trim();

        System.out.print("Number of threads (default " + DEFAULT_THREADS + "): ");
        String input = sc.nextLine().trim();
        int threads = input.isEmpty() ? DEFAULT_THREADS : Integer.parseInt(input);

        try {
            new DownloadManager().start(link, threads);
        } catch (Exception e) {
            System.out.println("\nError: " + e.getMessage());
        }
    }

    public void start(String link, int threadCount) throws Exception {
        URL url = followRedirects(URI.create(link).toURL());

        HttpURLConnection head = (HttpURLConnection) url.openConnection();
        head.setRequestMethod("HEAD");
        head.setRequestProperty("User-Agent", "JavaDownloader/1.0");
        head.connect();

        long fileSize = head.getContentLengthLong();
        boolean rangeSupported = "bytes".equalsIgnoreCase(head.getHeaderField("Accept-Ranges")) && fileSize > 0;
        String fileName = getFileName(url, head.getHeaderField("Content-Disposition"));
        fileName = addExtension(fileName, head.getContentType());
        head.disconnect();

        System.out.println("File name : " + fileName);
        System.out.println("File size : " + (fileSize > 0 ? ProgressTracker.formatSize(fileSize) : "unknown"));
        System.out.println("Resumable : " + (rangeSupported ? "yes" : "no"));

        File output = new File(fileName);

        if (!rangeSupported) {
            System.out.println("Server doesn't support ranges, using a single thread.");
            singleDownload(url, output, fileSize);
            System.out.println("Saved to " + output.getAbsolutePath());
            return;
        }

        int totalChunks = threadCount * CHUNKS_PER_THREAD;
        if (fileSize < totalChunks) {
            totalChunks = 1;
        }
        List<Chunk> chunks = makeChunks(fileSize, totalChunks, fileName);
        System.out.println("Chunks    : " + chunks.size() + " (" + threadCount + " threads)");

        // give each thread its chunks, e.g. with 4 threads: thread 0 -> chunk 0 and 4
        List<List<Chunk>> jobs = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            jobs.add(new ArrayList<>());
        }
        for (Chunk c : chunks) {
            jobs.get(c.index % threadCount).add(c);
        }

        ProgressTracker progress = new ProgressTracker(fileSize);
        for (Chunk c : chunks) {
            if (c.partFile.exists()) {
                progress.add(Math.min(c.partFile.length(), c.size()));
            }
        }

        List<ChunkDownloader> workers = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            if (!jobs.get(i).isEmpty()) {
                workers.add(new ChunkDownloader("Thread-" + i, url, jobs.get(i), progress));
            }
        }

        long startTime = System.currentTimeMillis();
        progress.start();
        for (ChunkDownloader w : workers) {
            w.start();
        }
        for (ChunkDownloader w : workers) {
            w.join();
        }
        progress.finish();

        for (ChunkDownloader w : workers) {
            if (w.hasFailed()) {
                throw new IOException("some chunks failed. Run again to resume.");
            }
        }

        System.out.println("Merging chunks...");
        FileMerger.merge(chunks, output);

        double secs = (System.currentTimeMillis() - startTime) / 1000.0;
        System.out.printf("Done in %.2f seconds%n", secs);
        System.out.println("Saved to " + output.getAbsolutePath());
    }

    private List<Chunk> makeChunks(long fileSize, int count, String fileName) {
        List<Chunk> list = new ArrayList<>();
        long size = fileSize / count;
        for (int i = 0; i < count; i++) {
            long start = i * size;
            long end = (i == count - 1) ? fileSize - 1 : start + size - 1;
            list.add(new Chunk(i, start, end, new File(fileName + ".part" + i)));
        }
        return list;
    }

    private void singleDownload(URL url, File output, long fileSize) throws IOException {
        ProgressTracker progress = new ProgressTracker(fileSize);
        progress.start();

        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestProperty("User-Agent", "JavaDownloader/1.0");
        try (InputStream in = conn.getInputStream();
             FileOutputStream out = new FileOutputStream(output)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                progress.add(n);
            }
        } finally {
            conn.disconnect();
            progress.finish();
        }
    }

    // java doesn't follow http -> https redirects by itself
    private URL followRedirects(URL url) throws Exception {
        for (int i = 0; i < 5; i++) {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("HEAD");
            conn.setRequestProperty("User-Agent", "JavaDownloader/1.0");
            int code = conn.getResponseCode();
            String location = conn.getHeaderField("Location");
            conn.disconnect();

            if (code >= 300 && code < 400 && location != null) {
                url = url.toURI().resolve(location).toURL();
            } else {
                break;
            }
        }
        return url;
    }

    private String getFileName(URL url, String disposition) {
        if (disposition != null && disposition.contains("filename=")) {
            String name = disposition.substring(disposition.indexOf("filename=") + 9);
            name = name.replace("\"", "").split(";")[0].trim();
            if (!name.isEmpty()) {
                return new File(name).getName();
            }
        }

        String path = url.getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        try {
            name = URLDecoder.decode(name, "UTF-8");
        } catch (Exception e) {
            // keep the raw name
        }
        return name.isEmpty() ? "download" : new File(name).getName();
    }

    private String addExtension(String name, String contentType) {
        int dot = name.lastIndexOf('.');
        if (dot > 0 && name.length() - dot <= 6) {
            return name; // already has an extension
        }
        String ext = extensionFor(contentType);
        return name + (ext != null ? ext : ".bin");
    }

    private String extensionFor(String contentType) {
        if (contentType == null) {
            return null;
        }
        String type = contentType.split(";")[0].trim().toLowerCase();

        switch (type) {
            case "video/mp4": return ".mp4";
            case "video/x-matroska": return ".mkv";
            case "video/webm": return ".webm";
            case "video/x-msvideo": return ".avi";
            case "video/quicktime": return ".mov";
            case "image/jpeg": return ".jpeg";
            case "image/png": return ".png";
            case "image/gif": return ".gif";
            case "image/webp": return ".webp";
            case "audio/mpeg": return ".mp3";
            case "audio/wav": return ".wav";
            case "application/pdf": return ".pdf";
            case "application/zip": return ".zip";
            case "application/vnd.rar": return ".rar";
            case "application/vnd.android.package-archive": return ".apk";
            case "application/x-msdownload": return ".exe";
            case "text/plain": return ".txt";
            default: return null;
        }
    }
}
