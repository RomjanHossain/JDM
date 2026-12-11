import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

public class SequentialChunked {

  public static void main(String[] args) throws Exception {
    URL url = URI.create(args[0]).toURL();
    String fileName = "download.bin";

    HttpURLConnection head = (HttpURLConnection) url.openConnection();
    head.setRequestMethod("HEAD");
    head.setRequestProperty("User-Agent", "JavaDownloader/1.0");
    head.connect();
    long fileSize = head.getContentLengthLong();
    head.disconnect();

    if (fileSize <= 0) {
      System.out.println("Server did not tell us the file size.");
      return;
    }

    int chunkCount = 8;
    List<Chunk> chunks = makeChunks(fileSize, chunkCount, fileName);

    for (Chunk c : chunks) {
      downloadChunk(url, c);
      System.out.println(c + " done");
    }

    FileMerger.merge(chunks, new File(fileName));
    System.out.println("Saved to " + fileName);
  }

  private static List<Chunk> makeChunks(long fileSize, int count, String fileName) {
    List<Chunk> list = new ArrayList<>();
    long size = fileSize / count;
    for (int i = 0; i < count; i++) {
      long start = i * size;
      long end = (i == count - 1) ? fileSize - 1 : start + size - 1;
      list.add(new Chunk(i, start, end, new File(fileName + ".part" + i)));
    }
    return list;
  }

  private static void downloadChunk(URL url, Chunk chunk) throws IOException {
    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
    conn.setRequestProperty("Range", "bytes=" + chunk.start + "-" + chunk.end);
    conn.setRequestProperty("User-Agent", "JavaDownloader/1.0");

    if (conn.getResponseCode() != 206) {
      int code = conn.getResponseCode();
      conn.disconnect();
      throw new IOException("expected 206 but got " + code);
    }

    try (InputStream in = conn.getInputStream();
        FileOutputStream out = new FileOutputStream(chunk.partFile)) {
      byte[] buffer = new byte[8192];
      long left = chunk.size();
      int n;
      while (left > 0 && (n = in.read(buffer, 0, (int) Math.min(buffer.length, left))) != -1) {
        out.write(buffer, 0, n);
        left -= n;
      }
      if (left > 0) {
        throw new IOException("connection closed early");
      }
    } finally {
      conn.disconnect();
    }
  }
}
