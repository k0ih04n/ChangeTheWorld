package changetheworld;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * "Edit in IDE": writes a recording's decoded body to a file and, whenever that file is saved,
 * turns it back into a recording (original head, plain body, correct Content-Length). Session only;
 * background thread only.
 */
final class ReplayEdits {
  /** A saved edit ready to be stored. */
  record Change(String collection, String exchangeId, Path file, byte[] raw) {}

  private record Watch(String collection, String exchangeId, Path file, String head, long modified) {}

  private final Path dir;
  private final Map<Path, Watch> watches = new LinkedHashMap<>();

  ReplayEdits(Path dir) {
    this.dir = dir;
  }

  synchronized boolean isEmpty() {
    return watches.isEmpty();
  }

  /** Exports the body of {@code raw} and starts watching the file. */
  synchronized Path open(String collection, Replay.Exchange e, byte[] raw) throws IOException {
    byte[] plain = Replayer.normalize(raw);
    int end = indexOfBlankLine(plain);
    if (end < 0) throw new IOException("Recorded response has no header terminator");
    String head = new String(plain, 0, end, StandardCharsets.ISO_8859_1);
    String encoding = null;
    StringBuilder kept = new StringBuilder();
    for (String line : head.split("\r\n")) {
      String lower = line.toLowerCase(Locale.ROOT);
      if (lower.startsWith("content-encoding:")) encoding = line.substring(line.indexOf(':') + 1);
      else if (!lower.startsWith("content-length:") && !lower.startsWith("transfer-encoding:"))
        kept.append(line).append("\r\n");
    }
    byte[] body =
        BodyDecoder.decode(Arrays.copyOfRange(plain, end + 4, plain.length), encoding);
    Files.createDirectories(dir);
    Path file = dir.resolve(fileName(e));
    Files.write(file, body);
    watches.put(file, new Watch(collection, e.id(), file, kept.toString(),
        Files.getLastModifiedTime(file).toMillis()));
    return file;
  }

  /** Files saved since the last poll, as raw responses. Missing files stop being watched. */
  synchronized List<Change> poll() {
    List<Change> changes = new ArrayList<>();
    for (var it = watches.entrySet().iterator(); it.hasNext(); ) {
      var entry = it.next();
      Watch w = entry.getValue();
      try {
        long modified = Files.getLastModifiedTime(w.file).toMillis();
        if (modified == w.modified) continue;
        byte[] body = Files.readAllBytes(w.file);
        byte[] head = (w.head + "Content-Length: " + body.length + "\r\n\r\n")
            .getBytes(StandardCharsets.ISO_8859_1);
        byte[] raw = Arrays.copyOf(head, head.length + body.length);
        System.arraycopy(body, 0, raw, head.length, body.length);
        changes.add(new Change(w.collection, w.exchangeId, w.file, raw));
        entry.setValue(new Watch(w.collection, w.exchangeId, w.file, w.head, modified));
      } catch (NoSuchFileException gone) {
        it.remove();
      } catch (IOException ignored) {
        // Editors may hold the file mid-save; retry on the next poll.
      }
    }
    return changes;
  }

  /** The store may give the replaced recording a new id; keep following it. */
  synchronized void moved(Path file, String newExchangeId) {
    Watch w = watches.get(file);
    if (w != null) watches.put(file, new Watch(w.collection, newExchangeId, file, w.head, w.modified));
  }

  /**
   * The server controls path and Content-Type, and the file is handed to the OS "open" action, so
   * the final extension always comes from a short allowlist of inert data types: never from the URL
   * (an .hta/.bat/.js there would run) and never .js/.html/.svg (script host or browser).
   */
  static String fileName(Replay.Exchange e) {
    String path = e.path();
    int q = path.indexOf('?');
    if (q >= 0) path = path.substring(0, q);
    String last = path.substring(path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
    if (last.isEmpty()) last = "index";
    if (last.length() > 80) last = last.substring(0, 80);
    String ext = extension(e.contentType());
    if (!last.toLowerCase(Locale.ROOT).endsWith(ext)) last += ext;
    String host = e.host().replaceAll("[^A-Za-z0-9.-]", "_");
    return host + "-" + e.id().substring(0, Math.min(8, e.id().length())) + "-" + last;
  }

  static String extension(String contentType) {
    String type = contentType.toLowerCase(Locale.ROOT);
    if (type.contains("json")) return ".json";
    if (type.contains("css")) return ".css";
    boolean text = type.startsWith("text/") || type.contains("javascript")
        || type.contains("ecmascript") || type.contains("xml") || type.contains("html");
    return text ? ".txt" : ".bin";
  }

  private static int indexOfBlankLine(byte[] data) {
    for (int i = 0; i + 3 < data.length; i++)
      if (data[i] == '\r' && data[i + 1] == '\n' && data[i + 2] == '\r' && data[i + 3] == '\n')
        return i;
    return -1;
  }
}
