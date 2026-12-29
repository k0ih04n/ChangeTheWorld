package changetheworld;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

class OfflineResponsePanelTest {
  @Test
  void inlinePreviewDecodesGzipAndSavesExactUtf8WithFreshLength() throws IOException {
    var raw = new ByteArrayOutputStream();
    raw.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Encoding: gzip\r\nETag: old\r\n\r\n"
        .getBytes(StandardCharsets.ISO_8859_1));
    try (var gzip = new GZIPOutputStream(raw)) {
      gzip.write("Tiếng cũ".getBytes(StandardCharsets.UTF_8));
    }
    var view = OfflineResponsePanel.display(raw.toByteArray(), "GET");
    assertTrue(view.editable());
    assertTrue(view.text().endsWith("Tiếng cũ"));
    byte[] saved = OfflineResponsePanel.serialize(view.text().replace("cũ", "mới"), "GET");
    String wire = new String(saved, StandardCharsets.UTF_8);
    assertTrue(wire.endsWith("\r\n\r\nTiếng mới"));
    assertTrue(wire.contains("Content-Length: " + "Tiếng mới".getBytes(StandardCharsets.UTF_8).length
        + "\r\n"));
    assertFalse(wire.contains("Content-Encoding"));
    assertFalse(wire.contains("ETag"));
  }

  @Test
  void binaryIsReadOnlyAndHeadRetainsItsRepresentationLength() {
    byte[] raw = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n\r\nimage"
        .getBytes(StandardCharsets.UTF_8);
    var binary = OfflineResponsePanel.display(raw, "GET");
    assertFalse(binary.editable());
    assertTrue(binary.text().contains("Content-Type: image/png"));
    assertFalse(binary.text().endsWith("image"));

    byte[] head = "HTTP/1.1 200 OK\r\nContent-Length: 1234\r\n\r\n".getBytes(StandardCharsets.UTF_8);
    var view = OfflineResponsePanel.display(head, "HEAD");
    assertTrue(view.editable());
    assertArrayEquals(head, OfflineResponsePanel.serialize(view.text(), "HEAD"));
    assertThrows(IllegalArgumentException.class,
        () -> OfflineResponsePanel.serialize(view.text() + "body", "HEAD"));
  }

  @Test
  void nativeEditorBytesKeepUtf8BodyAndIso88591Headers() throws IOException {
    var draft = new ByteArrayOutputStream();
    draft.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nX-Note: café\r\nContent-Length: 1\r\n\r\n"
        .getBytes(StandardCharsets.ISO_8859_1));
    draft.write("Tiếng".getBytes(StandardCharsets.UTF_8));
    byte[] saved = OfflineResponsePanel.serializeEdited(draft.toByteArray(), "GET");
    var expected = new ByteArrayOutputStream();
    expected.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nX-Note: café\r\nContent-Length: "
        + "Tiếng".getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n")
        .getBytes(StandardCharsets.ISO_8859_1));
    expected.write("Tiếng".getBytes(StandardCharsets.UTF_8));
    assertArrayEquals(expected.toByteArray(), saved);
    draft.write(0xff);
    assertThrows(IllegalArgumentException.class,
        () -> OfflineResponsePanel.serializeEdited(draft.toByteArray(), "GET"));
  }
}
