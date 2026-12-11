import java.io.File;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;

public class Inspector {
  public static void main(String[] args) throws Exception {

    URL url = followRedirects(URI.create(args[0]).toURL());

    HttpURLConnection head = (HttpURLConnection) url.openConnection();
    head.setRequestMethod("HEAD");
    head.setRequestProperty("User-Agent", "JavaDownloader/1.0");
    head.connect();

    long size = head.getContentLengthLong();
    String acceptRanges = head.getHeaderField("Accept-Ranges");
    String disposition = head.getHeaderField("Content-Disposition");
    String contentType = head.getContentType();

    String name = getFileName(url, disposition);
    name = addExtension(name, contentType);

    System.out.println("URL       : " + url);
    System.out.println("File name : " + name);
    System.out.println("Size      : " + (size > 0 ? size + " bytes" : "unknown"));
    System.out.println("Type      : " + contentType);
    System.out.println("Ranges    : " + acceptRanges);
    System.out.println("Resumable : " + ("bytes".equalsIgnoreCase(acceptRanges) && size > 0));

    head.disconnect();

  }

  private static String addExtension(String name, String contentType) {
    if (contentType == null) {
      return null;
    }

    String type = contentType.split(";")[0].trim().toLowerCase();
    switch (type) {
      case "video/mp4":
        return ".mp4";
      case "image/jpeg":
        return ".jpeg";
      case "image/png":
        return ".png";
      case "application/pdf":
        return ".pdf";
      case "application/zip":
        return ".zip";
      case "text/plain":
        return ".txt";
      default:
        return null;
    }
  }

  private static String getFileName(URL url, String disposition) {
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

  private static URL followRedirects(URL url) throws Exception {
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

}
