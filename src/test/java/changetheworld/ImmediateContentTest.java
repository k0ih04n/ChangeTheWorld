package changetheworld;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImmediateContentTest {
  @TempDir Path temp;

  private Rule.Request request(String method) {
    return new Rule.Request("https", "example.test", 443, method, "/app.js");
  }

  private Rule inline(int status, String headers) {
    return CoreTest.rule().withExecution(Rule.ExecutionMode.IMMEDIATE, status, headers);
  }

  private String header(Content.Response r, String key) {
    return r.headers().stream()
        .filter(h -> h.name().equalsIgnoreCase(key))
        .map(Content.Header::value)
        .findFirst()
        .orElse(null);
  }

  @Test
  void buildsConfiguredStatusHeadersAndUtf8WithoutUpstream() throws Exception {
    var response =
        Content.immediate(
            inline(
                201,
                "Content-Type: application/javascript; charset=iso-8859-1\n"
                    + "Access-Control-Allow-Origin: https://example.test\n"
                    + "Content-Length: 999\n"
                    + "ETag: stale"),
            request("GET"));
    assertEquals(201, response.status());
    assertEquals("Created", response.reason());
    assertEquals("héllo", new String(response.body(), StandardCharsets.UTF_8));
    assertEquals("6", header(response, "Content-Length"));
    assertEquals("application/javascript; charset=utf-8", header(response, "Content-Type"));
    assertNotNull(header(response, "Access-Control-Allow-Origin"));
    assertNull(header(response, "ETag"));
    assertNull(header(response, "Set-Cookie"));
  }

  @Test
  void defaultMimeTypesAndFreshBinaryFile() throws Exception {
    assertEquals(
        "text/plain; charset=utf-8",
        header(Content.immediate(inline(200, ""), request("GET")), "Content-Type"));
    Path file = temp.resolve("data.bin");
    Files.write(file, new byte[] {0, -1, 13, 10});
    Rule rule = CoreTest.local(file).withExecution(Rule.ExecutionMode.IMMEDIATE, 200, "");
    var first = Content.immediate(rule, request("GET"));
    assertArrayEquals(new byte[] {0, -1, 13, 10}, first.body());
    assertEquals("application/octet-stream", header(first, "Content-Type"));
    Files.write(file, new byte[] {4, 5});
    assertArrayEquals(new byte[] {4, 5}, Content.immediate(rule, request("GET")).body());
    Files.delete(file);
    assertThrows(java.io.IOException.class, () -> Content.immediate(rule, request("GET")));
  }

  @Test
  void headReturnsRepresentationLengthWithEmptyBody() throws Exception {
    var result = Content.immediate(inline(200, ""), request("HEAD"));
    assertEquals(0, result.body().length);
    assertEquals("6", header(result, "Content-Length"));
  }

  @Test
  void rawResponseControlsStatusAndHeaders() throws Exception {
    Rule r = CoreTest.rule();
    Rule raw =
        new Rule(
                r.id(),
                true,
                "raw",
                r.protocol(),
                r.host(),
                r.port(),
                r.method(),
                r.path(),
                true,
                r.mode(),
                Rule.OverrideType.RAW_HTTP_RESPONSE,
                "HTTP/1.1 403 Forbidden\r\n"
                    + "Content-Type: application/json\r\n"
                    + "X-Test: local\r\n\r\n"
                    + "{}",
                "",
                "",
                true)
            .withExecution(Rule.ExecutionMode.IMMEDIATE, 200, "");
    var out = Content.immediate(raw, request("GET"));
    assertEquals(403, out.status());
    assertEquals("{}", new String(out.body()));
    assertEquals("local", header(out, "X-Test"));
    assertEquals("no-store, no-cache, must-revalidate", header(out, "Cache-Control"));
  }

  @Test
  void bodylessStatusRejectsContentAndOmitsLengthFor204() throws Exception {
    assertThrows(
        java.io.IOException.class, () -> Content.immediate(inline(204, ""), request("GET")));
    Rule r = CoreTest.rule();
    Rule empty =
        new Rule(
                r.id(),
                true,
                r.name(),
                r.protocol(),
                r.host(),
                r.port(),
                r.method(),
                r.path(),
                true,
                r.mode(),
                r.type(),
                "",
                "",
                "",
                false)
            .withExecution(Rule.ExecutionMode.IMMEDIATE, 204, "");
    var out = Content.immediate(empty, request("GET"));
    assertEquals(204, out.status());
    assertEquals(0, out.body().length);
    assertNull(header(out, "Content-Length"));
  }

  @Test
  void rejectsInvalidStatusHeadersAndTunnelMethods() {
    for (int status : new int[] {101, 199, 206, 304, 600})
      assertThrows(IllegalArgumentException.class, () -> inline(status, ""));
    for (String headers :
        List.of(
            "Invalid Name: x",
            "X: secret\rvalue",
            "Content-Encoding: gzip",
            "Transfer-Encoding: chunked",
            "Content-Range: bytes 0-1/2"))
      assertThrows(IllegalArgumentException.class, () -> inline(200, headers));
    Rule r = CoreTest.rule();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Rule(
                    r.id(),
                    true,
                    r.name(),
                    r.protocol(),
                    r.host(),
                    r.port(),
                    "CONNECT",
                    r.path(),
                    true,
                    r.mode(),
                    r.type(),
                    "",
                    "",
                    "",
                    false)
                .withExecution(Rule.ExecutionMode.IMMEDIATE, 200, ""));
  }

  @Test
  void schema1MigratesWithoutEnablingImmediateAndSchema2RoundTrips() {
    String json = new Configuration(1, true, false, List.of(CoreTest.rule())).toJson();
    var root = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
    root.addProperty("schemaVersion", 1);
    var old = root.getAsJsonArray("rules").get(0).getAsJsonObject();
    old.remove("executionMode");
    old.remove("responseStatus");
    old.remove("responseHeaders");
    var migrated = Configuration.fromJson(root.toString());
    assertEquals(Configuration.SCHEMA_VERSION, migrated.schemaVersion());
    assertEquals(Rule.ExecutionMode.UPSTREAM_RESPONSE, migrated.rules().getFirst().executionMode());
    assertEquals(200, migrated.rules().getFirst().responseStatus());
    var c = new Configuration(2, true, false, List.of(inline(202, "X-Test: backup")));
    assertEquals(c, Configuration.fromJson(c.toJson()));
    assertThrows(
        IllegalArgumentException.class,
        () -> Configuration.fromJson(c.toJson().replace("IMMEDIATE", "TYPO")));
    assertEquals(
        Rule.ExecutionMode.IMMEDIATE,
        c.rules().getFirst().withId(UUID.randomUUID(), "copy").withEnabled(false).executionMode());
  }
}
