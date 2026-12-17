package changetheworld;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectBundleTest {
  @TempDir Path dir;

  @Test void readsSelectedComponentsAndRejectsCorruptResponse() throws Exception {
    byte[] response = "HTTP/1.1 200 OK\r\n\r\nhello".getBytes(StandardCharsets.ISO_8859_1);
    String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(response));
    Replay.Exchange exchange = new Replay.Exchange("a", "GET", "https", "example.com", 443,
        "/", "", 200, "text/plain", response.length, hash, 1, "test");
    JsonObject manifest = new JsonObject();
    manifest.addProperty("format", "ctw-project"); manifest.addProperty("version", 1);
    manifest.add("mock", JsonParser.parseString(Configuration.empty().toJson()));
    manifest.add("workspaces", JsonParser.parseString(Profiles.Library.empty().toJson()));
    manifest.add("offlineSettings", JsonParser.parseString(Replayer.Config.empty().toJson()));
    manifest.add("collections", JsonParser.parseString(new com.google.gson.Gson().toJson(
        Map.of("Test", new ProjectBundle.CollectionData(List.of(exchange),
            List.of(new ProjectBundle.SnapshotData("Saved", false, List.of(exchange))))))));
    manifest.add("fileHashes", new JsonObject());
    Path zip = dir.resolve("project.ctw-project.zip");
    write(zip, manifest.toString(), "responses/" + hash, response);
    ProjectBundle.Data data = ProjectBundle.read(zip);
    assertEquals(1, data.collections().get("Test").exchanges().size());
    assertEquals(1, data.collections().get("Test").snapshots().size());
    assertArrayEquals(response, data.responses().get(hash));
    write(zip, manifest.toString(), "responses/" + hash, "corrupt".getBytes(StandardCharsets.UTF_8));
    assertThrows(IOException.class, () -> ProjectBundle.read(zip));
  }

  private static void write(Path zip, String manifest, String name, byte[] body) throws IOException {
    try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
      out.putNextEntry(new ZipEntry(name)); out.write(body); out.closeEntry();
      out.putNextEntry(new ZipEntry("manifest.json"));
      out.write(manifest.getBytes(StandardCharsets.UTF_8)); out.closeEntry();
    }
  }
}
