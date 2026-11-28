package app.stereoshift.quest;

import android.content.res.AssetManager;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;

final class LocalPages {
  static final String HOST = "start.e3d.invalid", HOME = "https://" + HOST + "/";
  private static final Map<String, String> TYPES =
      Map.of(
          "home.html",
          "text/html",
          "sample.html",
          "text/html",
          "rover-detail.jpg",
          "image/jpeg",
          "photo.html",
          "text/html",
          "video.html",
          "text/html",
          "jezero.jpg",
          "image/jpeg",
          "descent.mp4",
          "video/mp4");

  static boolean local(Uri uri) {
    return "https".equals(uri.getScheme())
        && (HOST.equals(uri.getHost())
            || "start.pane.invalid".equals(uri.getHost())
            || "home.stereoshift.invalid".equals(uri.getHost()));
  }

  static boolean matchesPath(String url, String path) {
    Uri uri = Uri.parse(url);
    return local(uri) && path.equals(uri.getPath());
  }

  static WebResourceResponse serve(AssetManager assets, WebResourceRequest req) {
    Uri uri = req.getUrl();
    if (!local(uri)) return null;
    String name = "/".equals(uri.getPath()) ? "home.html" : uri.getPath().substring(1);
    if (!TYPES.containsKey(name)) return error(404, "Not Found");
    try {
      var input = assets.open(name);
      String range =
          req.getRequestHeaders().entrySet().stream()
              .filter(e -> e.getKey().equalsIgnoreCase("Range"))
              .map(Map.Entry::getValue)
              .findFirst()
              .orElse("");
      if (range.isEmpty())
        return new WebResourceResponse(
            TYPES.get(name), null, 200, "OK", Map.of("Accept-Ranges", "bytes"), input);
      byte[] data;
      try (input) {
        data = readBytes(input);
      }
      if (!range.matches("bytes=[0-9]+-[0-9]*")) return error(416, "Range Not Satisfiable");
      String[] parts = range.substring(6).split("-", -1);
      int start = Integer.parseInt(parts[0]);
      int end =
          parts[1].isEmpty()
              ? data.length - 1
              : Math.min(Integer.parseInt(parts[1]), data.length - 1);
      if (start > end) return error(416, "Range Not Satisfiable");
      var headers =
          Map.of(
              "Content-Range",
              String.format(Locale.ROOT, "bytes %d-%d/%d", start, end, data.length),
              "Content-Length",
              String.valueOf(end - start + 1),
              "Accept-Ranges",
              "bytes");
      return new WebResourceResponse(
          TYPES.get(name),
          null,
          206,
          "Partial Content",
          headers,
          new ByteArrayInputStream(data, start, end - start + 1));
    } catch (IOException | NumberFormatException e) {
      return error(404, "Not Found");
    }
  }

  static byte[] readBytes(java.io.InputStream input) throws IOException {
    var out = new java.io.ByteArrayOutputStream();
    byte[] buffer = new byte[16384];
    int n;
    while ((n = input.read(buffer)) != -1) out.write(buffer, 0, n);
    return out.toByteArray();
  }

  private static WebResourceResponse error(int code, String text) {
    return new WebResourceResponse(
        "text/plain", "UTF-8", code, text, Map.of(), new ByteArrayInputStream(new byte[0]));
  }
}
