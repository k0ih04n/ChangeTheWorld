package changetheworld;

import burp.api.montoya.http.message.responses.HttpResponse;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Decodes HTTP bodies with bounded output for inspection or replacement. */
public final class BodyDecoder {
  private BodyDecoder() {}

  public static byte[] decode(HttpResponse response) throws IOException {
    var body = response.body();
    if (body.length() > Content.MAX_BODY) throw new IOException("Response body exceeds 16 MiB");
    return decode(body.getBytes(), response.headerValue("Content-Encoding"));
  }

  /** Decodes a body with the given Content-Encoding header value (null = none). */
  public static byte[] decode(byte[] bytes, String contentEncoding) throws IOException {
    return decode(bytes, contentEncoding, Content.MAX_BODY);
  }

  static byte[] decode(byte[] bytes, String contentEncoding, int limit) throws IOException {
    String encoding =
        Objects.requireNonNullElse(contentEncoding, "").trim().toLowerCase(Locale.ROOT);
    if (encoding.isEmpty() || encoding.equals("identity")) {
      if (bytes.length > limit) throw new IOException("Body exceeds the size limit");
      return bytes;
    }
    // Montoya exposes wire bytes; accept only encodings supported by the JDK.
    try (InputStream in =
        switch (encoding) {
          case "gzip", "x-gzip" -> new GZIPInputStream(new ByteArrayInputStream(bytes));
          case "deflate" -> new InflaterInputStream(new ByteArrayInputStream(bytes));
          default ->
              throw new IOException(
                  "Cannot export encoded "
                      + encoding.replaceAll("[^a-z0-9,-]", "")
                      + " body. Capture an uncompressed response instead.");
        }) {
      byte[] decoded = in.readNBytes(limit + 1);
      if (decoded.length > limit) throw new IOException("Decoded body exceeds the size limit");
      return decoded;
    }
  }
}
