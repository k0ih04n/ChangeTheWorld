package changetheworld;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Portable collection bundle: a zip with {@code manifest.json}
 * ({"format":"ctw-collection","version":1,"exchanges":[Replay.Exchange…]}) and one
 * {@code responses/<sha256>} entry of raw response bytes per distinct response.
 */
final class ReplayBundle {
  static final String FORMAT = "ctw-collection";
  static final int MAX_ENTRIES = 50_000;
  static final long MAX_TOTAL = 1L << 30;
  private static final String MANIFEST = "manifest.json";
  private static final Pattern RESPONSE = Pattern.compile("responses/[0-9a-f]{64}");
  private static final Pattern SET_COOKIE = Pattern.compile("(?im)^set-cookie[ \\t]*:[^\\n]*\\n");
  private static final Gson GSON = new Gson();

  private ReplayBundle() {}

  /** Writes the exchanges (whose response is still stored) atomically; returns how many. */
  static int export(ReplayStore store, List<Replay.Exchange> exchanges, Path zip, boolean redactCookies)
      throws IOException {
    Path target = zip.toAbsolutePath();
    Path tmp = Files.createTempFile(target.getParent(), ".ctw-export", ".tmp");
    try {
      JsonArray list = new JsonArray();
      Set<String> written = new HashSet<>();
      try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tmp))) {
        for (Replay.Exchange e : exchanges) {
          byte[] raw = store.response(e.responseHash());
          if (raw == null) continue;
          if (redactCookies) raw = stripSetCookie(raw);
          String hash = sha256(raw);
          if (written.add(hash)) {
            out.putNextEntry(new ZipEntry("responses/" + hash));
            out.write(raw);
            out.closeEntry();
          }
          list.add(GSON.toJsonTree(new Replay.Exchange(e.id(), e.method(), e.scheme(), e.host(),
              e.port(), e.path(), e.requestBodyHash(), e.status(), e.contentType(), raw.length,
              hash, e.recordedAt(), e.source())));
        }
        JsonObject manifest = new JsonObject();
        manifest.addProperty("format", FORMAT);
        manifest.addProperty("version", 1);
        manifest.add("exchanges", list);
        out.putNextEntry(new ZipEntry(MANIFEST));
        out.write(GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
      try {
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (java.nio.file.AtomicMoveNotSupportedException e) {
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
      }
      return list.size();
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  /**
   * Validates the whole bundle, then adds its exchanges (creating the collection if missing).
   * Exchanges whose response entry is missing are skipped. Returns how many were added.
   */
  static int importInto(ReplayStore store, String collection, Path zip) throws IOException {
    return importInto(store, collection, zip, () -> false);
  }

  /** {@code stop} is polled per exchange so an unload ends a long import. */
  static int importInto(ReplayStore store, String collection, Path zip,
      java.util.function.BooleanSupplier stop) throws IOException {
    try (ZipFile zf = new ZipFile(zip.toFile())) {
      int entries = 0;
      for (Enumeration<? extends ZipEntry> it = zf.entries(); it.hasMoreElements(); ) {
        String name = it.nextElement().getName();
        if (++entries > MAX_ENTRIES) throw new IllegalArgumentException("Too many entries in bundle");
        if (!name.equals(MANIFEST) && !RESPONSE.matcher(name).matches())
          throw new IllegalArgumentException("Unexpected bundle entry: " + name);
      }
      ZipEntry m = zf.getEntry(MANIFEST);
      if (m == null) throw new IllegalArgumentException("Bundle has no manifest.json");
      long[] total = {0};
      List<Replay.Exchange> exchanges = new ArrayList<>();
      try {
        JsonObject manifest =
            JsonParser.parseString(new String(read(zf, m, total), StandardCharsets.UTF_8)).getAsJsonObject();
        if (!FORMAT.equals(manifest.get("format").getAsString()) || manifest.get("version").getAsInt() != 1)
          throw new IllegalArgumentException("Not a version 1 ctw-collection bundle");
        for (JsonElement e : manifest.getAsJsonArray("exchanges")) {
          Replay.Exchange x = GSON.fromJson(e, Replay.Exchange.class);
          if (x == null) throw new IllegalArgumentException("Null exchange");
          exchanges.add(x);
        }
      } catch (IllegalArgumentException e) {
        throw e;
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("Bad bundle manifest: " + e.getMessage(), e);
      }
      store.createIfAbsent(collection);
      int added = 0;
      for (Replay.Exchange x : exchanges) {
        if (stop.getAsBoolean()) break;
        ZipEntry r = zf.getEntry("responses/" + x.responseHash());
        if (r == null || !RESPONSE.matcher(r.getName()).matches()) continue;
        try {
          store.put(collection, x, read(zf, r, total));
        } catch (Replay.QuotaExceeded q) {
          throw new Replay.QuotaExceeded(q.getMessage() + "; imported " + added + " exchanges before");
        }
        added++;
      }
      return added;
    }
  }

  /** Reads one entry counting actual bytes (headers are not trusted). */
  private static byte[] read(ZipFile zf, ZipEntry entry, long[] total) throws IOException {
    try (InputStream in = zf.getInputStream(entry)) {
      byte[] b = in.readNBytes(ReplayStore.MAX_RESPONSE + 1);
      if (b.length > ReplayStore.MAX_RESPONSE)
        throw new IllegalArgumentException("Bundle entry larger than 32 MiB: " + entry.getName());
      if ((total[0] += b.length) > MAX_TOTAL)
        throw new IllegalArgumentException("Bundle larger than 1 GiB uncompressed");
      return b;
    }
  }

  /** Removes Set-Cookie header lines from the response head; the body is untouched. */
  static byte[] stripSetCookie(byte[] raw) {
    String text = new String(raw, StandardCharsets.ISO_8859_1);
    int crlf = text.indexOf("\r\n\r\n"), lf = text.indexOf("\n\n");
    int end = crlf < 0 ? (lf < 0 ? -1 : lf + 2) : lf < 0 || crlf < lf ? crlf + 4 : lf + 2;
    if (end < 0) return raw;
    String head = SET_COOKIE.matcher(text.substring(0, end)).replaceAll("");
    return (head + text.substring(end)).getBytes(StandardCharsets.ISO_8859_1);
  }

  private static String sha256(byte[] b) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
