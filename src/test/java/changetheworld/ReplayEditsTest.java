package changetheworld;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReplayEditsTest {
  @TempDir Path dir;

  static Replay.Exchange exchange(String path, String type) {
    return new Replay.Exchange("0123456789ab", "GET", "https", "shop.test", 443, path, "", 200,
        type, 1, "h", 0, "test");
  }

  @Test
  void gzipBodyIsEditedAsPlainTextAndSavedBackWithALength() throws Exception {
    var gz = new ByteArrayOutputStream();
    try (var out = new GZIPOutputStream(gz)) {
      out.write("var a=1;".getBytes(StandardCharsets.UTF_8));
    }
    byte[] head = ("HTTP/1.1 200 OK\r\nContent-Type: application/javascript\r\n"
        + "Content-Encoding: gzip\r\nContent-Length: " + gz.size() + "\r\n\r\n")
        .getBytes(StandardCharsets.ISO_8859_1);
    byte[] raw = new byte[head.length + gz.size()];
    System.arraycopy(head, 0, raw, 0, head.length);
    System.arraycopy(gz.toByteArray(), 0, raw, head.length, gz.size());

    ReplayEdits edits = new ReplayEdits(dir);
    Path file = edits.open("shop", exchange("/static/app?v=2", "application/javascript"), raw);
    assertEquals("shop.test-01234567-app.txt", file.getFileName().toString());
    assertEquals("var a=1;", Files.readString(file));
    assertTrue(edits.poll().isEmpty());

    Files.writeString(file, "var a=2;");
    Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000));
    var changes = edits.poll();
    assertEquals(1, changes.size());
    assertEquals("HTTP/1.1 200 OK\r\nContent-Type: application/javascript\r\n"
        + "Content-Length: 8\r\n\r\nvar a=2;",
        new String(changes.getFirst().raw(), StandardCharsets.ISO_8859_1));
    assertTrue(edits.poll().isEmpty());
    edits.moved(file, "new-id");
    Files.delete(file);
    edits.poll();
    assertTrue(edits.isEmpty());
  }

  @Test
  void fileNamesAreSafe() {
    assertEquals("shop.test-01234567-index.json", ReplayEdits.fileName(exchange("/", "application/json; charset=utf-8")));
    assertEquals("shop.test-01234567-b_20c.bin", ReplayEdits.fileName(exchange("/a/b%20c", "")));
    // a hostile server must not choose an executable or script extension
    assertEquals("shop.test-01234567-x.hta.bin", ReplayEdits.fileName(exchange("/x.hta", "")));
    assertEquals("shop.test-01234567-run.bat.txt", ReplayEdits.fileName(exchange("/run.bat", "text/plain")));
    assertEquals("shop.test-01234567-app.txt", ReplayEdits.fileName(exchange("/app", "application/javascript")));
    assertEquals("shop.test-01234567-p.svg.txt", ReplayEdits.fileName(exchange("/p.svg", "image/svg+xml")));
    assertEquals("shop.test-01234567-data.json", ReplayEdits.fileName(exchange("/data.json", "application/json")));
  }
}
