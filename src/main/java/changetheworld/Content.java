package changetheworld;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class Content {
  public static final int MAX_BODY = 16 * 1024 * 1024;

  private Content() {}

  public record Header(String name, String value) {}

  public record Response(int status, String reason, List<Header> headers, byte[] body) {
    public Response {
      headers = List.copyOf(headers);
      body = body.clone();
    }

    @Override
    public byte[] body() {
      return body.clone();
    }
  }

  public static byte[] readFile(Path path, int limit) throws IOException {
    if (!path.isAbsolute() || !Files.isRegularFile(path) || !Files.isReadable(path))
      throw new IOException("File missing, unreadable or not regular");
    if (Files.size(path) > limit) throw new IOException("File exceeds size limit");
    try (InputStream in = Files.newInputStream(path)) {
      byte[] data = in.readNBytes(limit + 1);
      if (data.length > limit) throw new IOException("File exceeds size limit");
      return data;
    }
  }

  public static Response parseRaw(String text) {
    return parseRaw(text, false);
  }

  static Response parseRaw(String text, boolean headRequest) {
    if (text == null || text.getBytes(StandardCharsets.UTF_8).length > MAX_BODY)
      throw new IllegalArgumentException("Raw response exceeds 16 MiB");
    int crlf = text.indexOf("\r\n\r\n"), lf = text.indexOf("\n\n");
    int boundary = crlf >= 0 && (lf < 0 || crlf < lf) ? crlf : lf;
    int width = boundary == crlf ? 4 : 2;
    if (boundary < 0 || boundary > 65536)
      throw new IllegalArgumentException(
          "Raw response needs status, headers and a blank line (headers <= 64 KiB)");
    String[] lines = text.substring(0, boundary).replace("\r\n", "\n").split("\n", -1);
    if (!lines[0].matches(
        "HTTP/(?:1\\.[01]|2(?:\\.0)?) [1-5][0-9]{2}(?: [^\\r\\n\\x00-\\x1F\\x7F]*)?"))
      throw new IllegalArgumentException("Invalid HTTP status line");
    String[] status = lines[0].split(" ", 3);
    int code = Integer.parseInt(status[1]);
    List<Header> headers =
        parseHeaders(String.join("\n", Arrays.copyOfRange(lines, 1, lines.length)), headRequest);
    // Normalize only the header section; preserve the body exactly, including its CRLFs.
    byte[] body = text.substring(boundary + width).getBytes(StandardCharsets.UTF_8);
    if (headRequest && body.length != 0)
      throw new IllegalArgumentException("A response to HEAD cannot contain a body.");
    if ((code < 200 || code == 204 || code == 205 || code == 304 || code == 206)
        && body.length != 0)
      throw new IllegalArgumentException(
          "Raw responses with this status cannot contain replacement content");
    if (code < 200 || code == 206 || code == 304)
      throw new IllegalArgumentException(
          "Raw 1xx, 206 and 304 responses are unsupported; use a complete 200 response");
    if (headers.stream().anyMatch(h -> h.name.equalsIgnoreCase("Content-Range")))
      throw new IllegalArgumentException("Raw partial-content responses are unsupported");
    return new Response(code, status.length == 3 ? status[2] : "", headers, body);
  }

  public static void validateResponseStatus(int code) {
    if (code < 200 || code > 599 || code == 206 || code == 304)
      throw new IllegalArgumentException(
          "Use status 200..599 excluding partial 206 and conditional 304");
  }

  public static List<Header> parseHeaders(String text) {
    return parseHeaders(text, false);
  }

  private static List<Header> parseHeaders(String text, boolean headRequest) {
    if (text == null || text.isBlank()) return List.of();
    if (text.length() > 65536) throw new IllegalArgumentException("Response headers exceed 64 KiB");
    List<Header> result = new ArrayList<>();
    for (String line : text.replace("\r\n", "\n").split("\n", -1)) {
      if (line.isEmpty()) continue;
      int colon = line.indexOf(':');
      if (colon < 1 || !line.substring(0, colon).matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"))
        throw new IllegalArgumentException("Invalid HTTP header name");
      String name = line.substring(0, colon), value = line.substring(colon + 1);
      if (value.chars().anyMatch(c -> (c < 32 && c != 9) || c == 127))
        throw new IllegalArgumentException("Invalid HTTP header value");
      String lower = name.toLowerCase(Locale.ROOT);
      if (lower.equals("transfer-encoding") || lower.equals("content-range")
          || (!headRequest && lower.equals("content-encoding")))
        throw new IllegalArgumentException(
            "Use an uncompressed full response without encoding or range headers");
      result.add(new Header(name, value.trim()));
    }
    return List.copyOf(result);
  }

  public static Response immediate(Rule rule, Rule.Request request) throws IOException {
    Response result;
    // HEAD uses GET representation metadata, but no message body is serialized.
    Rule.Request representation =
        new Rule.Request(request.protocol(), request.host(), request.port(), "GET", request.path());
    if (rule.type() == Rule.OverrideType.RAW_HTTP_RESPONSE) {
      result = replace(rule, representation, new Response(200, "OK", List.of(), new byte[0]));
    } else {
      List<Header> headers = new ArrayList<>(parseHeaders(rule.responseHeaders()));
      if (rule.contentType().isBlank()
          && headers.stream().noneMatch(h -> h.name.equalsIgnoreCase("Content-Type")))
        headers.add(
            new Header(
                "Content-Type",
                rule.type() == Rule.OverrideType.INLINE_BODY
                    ? "text/plain; charset=utf-8"
                    : "application/octet-stream"));
      result = replace(rule, representation, new Response(200, "OK", headers, new byte[0]));
      int status = rule.responseStatus();
      if ((status == 204 || status == 205) && result.body.length > 0)
        throw new IOException("Bodyless status requires empty replacement content");
      var normalized = new ArrayList<>(result.headers);
      if (status == 204) normalized.removeIf(h -> h.name.equalsIgnoreCase("Content-Length"));
      result = new Response(status, reason(status), normalized, result.body);
    }
    if (request.method().equalsIgnoreCase("HEAD"))
      result = new Response(result.status, result.reason, result.headers, new byte[0]);
    return result;
  }

  static String reason(int status) {
    return switch (status) {
      case 200 -> "OK";
      case 201 -> "Created";
      case 202 -> "Accepted";
      case 204 -> "No Content";
      case 205 -> "Reset Content";
      case 301 -> "Moved Permanently";
      case 302 -> "Found";
      case 400 -> "Bad Request";
      case 401 -> "Unauthorized";
      case 403 -> "Forbidden";
      case 404 -> "Not Found";
      case 500 -> "Internal Server Error";
      case 502 -> "Bad Gateway";
      case 503 -> "Service Unavailable";
      default -> "";
    };
  }

  public static final Set<String> STALE =
      Set.of(
          "content-length",
          "content-encoding",
          "transfer-encoding",
          "trailer",
          "content-range",
          "accept-ranges",
          "etag",
          "last-modified",
          "content-md5",
          "digest",
          "content-digest",
          "repr-digest",
          "age");

  private static String charset(Rule rule, String value) {
    return rule.type() == Rule.OverrideType.LOCAL_FILE
        ? value
        : value.replaceAll("(?i)(charset\\s*=\\s*)(?:\"[^\"]*\"|[^;\\s]+)", "$1utf-8");
  }

  public static Response replace(Rule rule, Rule.Request request, Response original)
      throws IOException {
    // Conservative policy: body overrides never change HEAD or special-status responses.
    if (request.method().equalsIgnoreCase("HEAD")
        || original.status < 200
        || Set.of(204, 205, 206, 304).contains(original.status))
      throw new IOException("Override skipped: HEAD or bodyless/conditional/partial status");
    Response source;
    if (rule.type() == Rule.OverrideType.RAW_HTTP_RESPONSE) source = parseRaw(rule.content());
    else
      source =
          new Response(
              original.status,
              original.reason,
              original.headers,
              rule.type() == Rule.OverrideType.LOCAL_FILE
                  ? readFile(Path.of(rule.file()), MAX_BODY)
                  : rule.content().getBytes(StandardCharsets.UTF_8));
    List<Header> headers = new ArrayList<>();
    Set<String> connectionTokens = new HashSet<>();
    source.headers.stream()
        .filter(h -> h.name.equalsIgnoreCase("Connection"))
        .forEach(
            h ->
                Arrays.stream(h.value.split(","))
                    .forEach(t -> connectionTokens.add(t.trim().toLowerCase(Locale.ROOT))));
    for (Header h : source.headers) {
      String n = h.name.toLowerCase(Locale.ROOT);
      if (STALE.contains(n)
          || connectionTokens.contains(n)
          || Set.of("connection", "keep-alive", "proxy-connection", "upgrade", "te").contains(n))
        continue;
      if (!rule.contentType().isBlank() && n.equals("content-type")) continue;
      if (rule.noCache() && Set.of("cache-control", "expires", "pragma").contains(n)) continue;
      headers.add(n.equals("content-type") ? new Header(h.name, charset(rule, h.value)) : h);
    }
    if (!rule.contentType().isBlank())
      headers.add(new Header("Content-Type", charset(rule, rule.contentType())));
    if (rule.noCache()) {
      headers.add(new Header("Cache-Control", "no-store, no-cache, must-revalidate"));
      headers.add(new Header("Pragma", "no-cache"));
      headers.add(new Header("Expires", "0"));
    }
    if (source.status != 204)
      headers.add(new Header("Content-Length", Integer.toString(source.body.length)));
    return new Response(source.status, source.reason, headers, source.body);
  }
}
