package changetheworld;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpRequestResponse;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import java.io.ByteArrayOutputStream;
import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Converts Burp traffic and HAR 1.2 files into {@link Replay.Draft}s. */
final class ReplayImport {
  static final long MAX_HAR_CHARS = 256L * 1024 * 1024;
  static final int MAX_HAR_ENTRIES = 20_000;
  private static final Set<String> DROPPED =
      Set.of("content-encoding", "transfer-encoding", "content-length");

  private ReplayImport() {}

  /** Returns null when the item has no response. */
  static Replay.Draft fromTraffic(HttpRequestResponse item, String source) {
    if (item == null || item.request() == null || !item.hasResponse() || item.response() == null) {
      return null;
    }
    HttpService service = item.httpService() != null ? item.httpService() : item.request().httpService();
    if (service == null) return null;
    // skipped like a missing response: never copy a body over 32 MiB (the store refuses such responses)
    if (item.response().body().length() > ReplayStore.MAX_RESPONSE
        || item.request().body().length() > ReplayStore.MAX_RESPONSE) return null;
    return new Replay.Draft(
        item.request().method(),
        service.secure() ? "https" : "http",
        service.host(),
        service.port(),
        item.request().path(),
        item.request().body().getBytes(),
        item.response().toByteArray().getBytes(),
        source);
  }

  /**
   * Parses log.entries of a HAR 1.2 file. Skips entries without a response, with status 0 or a
   * non-http(s) URL; stops after {@link #MAX_HAR_ENTRIES} drafts.
   *
   * @throws IllegalArgumentException when the file is not a HAR or exceeds {@link #MAX_HAR_CHARS}
   */
  static List<Replay.Draft> fromHar(Reader reader) throws IOException {
    List<Replay.Draft> drafts = new ArrayList<>();
    try (JsonReader json = new JsonReader(new Limited(reader))) {
      json.beginObject();
      while (json.hasNext()) {
        if (!json.nextName().equals("log")) {
          json.skipValue();
          continue;
        }
        json.beginObject();
        while (json.hasNext()) {
          if (!json.nextName().equals("entries")) {
            json.skipValue();
            continue;
          }
          json.beginArray();
          while (json.hasNext()) {
            JsonElement entry = JsonParser.parseReader(json);
            Replay.Draft draft;
            try {
              draft = entry.isJsonObject() ? entry(entry.getAsJsonObject()) : null;
            } catch (RuntimeException malformedEntry) {
              draft = null; // e.g. non-numeric status: skip the entry, keep the import
            }
            if (draft != null && drafts.add(draft) && drafts.size() >= MAX_HAR_ENTRIES) return drafts;
          }
          return drafts;
        }
        return drafts;
      }
      throw new IllegalArgumentException("Not a HAR file: no log.entries");
    } catch (IllegalStateException | com.google.gson.JsonParseException e) {
      throw new IllegalArgumentException("Invalid HAR file: " + e.getMessage(), e);
    }
  }

  private static Replay.Draft entry(JsonObject entry) {
    JsonObject request = object(entry, "request");
    JsonObject response = object(entry, "response");
    if (request == null || response == null) return null;
    int status = response.has("status") && response.get("status").isJsonPrimitive()
        ? response.get("status").getAsInt() : 0;
    if (status < 100 || status > 999) return null;
    String url = string(request, "url");
    int sep = url.indexOf("://");
    if (sep < 0) return null;
    String scheme = url.substring(0, sep).toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https")) return null;
    String rest = url.substring(sep + 3);
    int fragment = rest.indexOf('#');
    if (fragment >= 0) rest = rest.substring(0, fragment);
    int pathStart = indexOfAny(rest, "/?");
    String authority = pathStart < 0 ? rest : rest.substring(0, pathStart);
    String path = pathStart < 0 ? "/" : rest.substring(pathStart);
    if (path.startsWith("?")) path = "/" + path;
    authority = authority.substring(authority.lastIndexOf('@') + 1);
    String host = authority;
    int port = scheme.equals("https") ? 443 : 80;
    int colon = authority.lastIndexOf(':');
    if (colon > authority.lastIndexOf(']')) {
      host = authority.substring(0, colon);
      try {
        port = Integer.parseInt(authority.substring(colon + 1));
      } catch (NumberFormatException e) {
        return null;
      }
      if (port < 1 || port > 65535) return null;
    }
    if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
    // HAR files come from other people: keep host and method to plain token characters
    if (!host.matches("[A-Za-z0-9._:-]{1,253}")) return null;
    String method = string(request, "method");
    if (!method.matches("[A-Za-z]{1,20}")) return null;
    JsonObject postData = object(request, "postData");
    byte[] requestBody = postData == null ? new byte[0] : string(postData, "text").getBytes(StandardCharsets.UTF_8);
    return new Replay.Draft(method, scheme, host.toLowerCase(Locale.ROOT), port, path, requestBody,
        rawResponse(response, status), "har");
  }

  private static byte[] rawResponse(JsonObject response, int status) {
    JsonObject content = object(response, "content");
    String text = content == null ? "" : string(content, "text");
    byte[] body;
    try {
      body = content != null && "base64".equalsIgnoreCase(string(content, "encoding"))
          ? Base64.getMimeDecoder().decode(text)
          : text.getBytes(StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      body = text.getBytes(StandardCharsets.UTF_8);
    }
    StringBuilder head = new StringBuilder("HTTP/1.1 ").append(status).append(' ')
        .append(clean(string(response, "statusText"))).append("\r\n");
    JsonElement headers = response.get("headers");
    if (headers != null && headers.isJsonArray()) {
      for (JsonElement h : (JsonArray) headers) {
        if (!h.isJsonObject()) continue;
        String name = string(h.getAsJsonObject(), "name");
        String value = string(h.getAsJsonObject(), "value");
        // HAR text is already decoded; HTTP/2 pseudo headers are not valid in HTTP/1.1.
        if (name.isBlank() || name.startsWith(":") || DROPPED.contains(name.toLowerCase(Locale.ROOT))
            || !clean(name).equals(name) || !clean(value).equals(value)) continue;
        head.append(name).append(": ").append(value).append("\r\n");
      }
    }
    head.append("Content-Length: ").append(body.length).append("\r\n\r\n");
    ByteArrayOutputStream out = new ByteArrayOutputStream(head.length() + body.length);
    out.writeBytes(head.toString().getBytes(StandardCharsets.ISO_8859_1));
    out.writeBytes(body);
    return out.toByteArray();
  }

  private static String clean(String s) {
    return s.replace("\r", "").replace("\n", "");
  }

  private static int indexOfAny(String s, String chars) {
    for (int i = 0; i < s.length(); i++) if (chars.indexOf(s.charAt(i)) >= 0) return i;
    return -1;
  }

  private static JsonObject object(JsonObject o, String key) {
    JsonElement e = o.get(key);
    return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
  }

  private static String string(JsonObject o, String key) {
    JsonElement e = o.get(key);
    return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
  }

  /** Fails once more than {@link #MAX_HAR_CHARS} characters have been read. */
  private static final class Limited extends FilterReader {
    private long count;

    Limited(Reader in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      int c = super.read();
      if (c >= 0) check(1);
      return c;
    }

    @Override
    public int read(char[] buf, int off, int len) throws IOException {
      int n = super.read(buf, off, len);
      if (n > 0) check(n);
      return n;
    }

    private void check(int n) {
      count += n;
      if (count > MAX_HAR_CHARS) throw new IllegalArgumentException("HAR file exceeds 256 MiB");
    }
  }
}
