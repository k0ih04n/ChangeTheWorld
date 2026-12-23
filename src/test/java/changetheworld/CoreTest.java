package changetheworld;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class CoreTest {
  @TempDir Path temp;

  static Rule rule() {
    return new Rule(
        UUID.randomUUID(),
        true,
        "test",
        "https",
        "example.test",
        443,
        "GET",
        "/app.js?v=1",
        true,
        Rule.MatchMode.EXACT,
        Rule.OverrideType.INLINE_BODY,
        "héllo",
        "",
        "",
        false);
  }

  static Rule.Request request(String method, String host, int port, String path) {
    return new Rule.Request("https", host, port, method, path);
  }

  static Content.Response response(int status) {
    return new Content.Response(
        status,
        "OK",
        List.of(
            new Content.Header("Content-Type", "text/javascript"),
            new Content.Header("Content-Encoding", "gzip"),
            new Content.Header("Transfer-Encoding", "chunked"),
            new Content.Header("ETag", "old"),
            new Content.Header("Content-Length", "999"),
            new Content.Header("Set-Cookie", "a=b"),
            new Content.Header("Content-Security-Policy", "default-src 'self'")),
        new byte[] {1});
  }

  static Rule local(Path file) {
    var r = rule();
    return new Rule(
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
        Rule.OverrideType.LOCAL_FILE,
        "",
        file.toString(),
        "",
        false);
  }

  @Test
  void exactAndScope() {
    var c = rule().compile();
    assertTrue(c.matches(new MatchInput(request("GET", "EXAMPLE.TEST", 443, "/app.js?v=1"))));
    for (var r :
        List.of(
            request("POST", "example.test", 443, "/app.js?v=1"),
            request("GET", "other.test", 443, "/app.js?v=1"),
            request("GET", "example.test", 80, "/app.js?v=1"),
            request("GET", "example.test", 443, "/app.js?v=2"),
            new Rule.Request("http", "example.test", 443, "GET", "/app.js?v=1")))
      assertFalse(c.matches(new MatchInput(r)));
  }

  @Test
  void regexAndQuery() {
    var r = rule();
    var c =
        new Rule(
                r.id(),
                true,
                "regex",
                "https",
                ".*\\.test",
                443,
                "GET",
                "/app\\.js",
                false,
                Rule.MatchMode.REGEX,
                r.type(),
                "x",
                "",
                "",
                false)
            .compile();
    assertTrue(c.matches(new MatchInput(request("GET", "example.test", 443, "/app.js?anything=2"))));
    assertFalse(c.matches(new MatchInput(request("GET", "example.test", 443, "/app.jsx"))));
  }

  @Test
  void exactWithoutQuery() {
    var r = rule();
    var c =
        new Rule(
                r.id(),
                true,
                r.name(),
                r.protocol(),
                r.host(),
                r.port(),
                r.method(),
                "/app.js",
                false,
                r.mode(),
                r.type(),
                r.content(),
                "",
                "",
                false)
            .compile();
    assertTrue(c.matches(new MatchInput(request("GET", "example.test", 443, "/app.js?x=1"))));
  }

  @Test
  void disabledAndOrder() {
    var e = new RuleEngine();
    var a = rule();
    var b = a.withId(UUID.randomUUID(), "second");
    e.update(new Configuration(1, true, false, List.of(a, b)));
    assertEquals(
        a, e.match(new MatchInput(request("GET", "example.test", 443, a.path()))).orElseThrow());
    e.update(new Configuration(1, true, false, List.of(a.withEnabled(false), b)));
    assertEquals(
        b, e.match(new MatchInput(request("GET", "example.test", 443, a.path()))).orElseThrow());
    e.update(new Configuration(1, false, false, List.of(b)));
    assertTrue(e.match(new MatchInput(request("GET", "example.test", 443, a.path()))).isEmpty());
  }

  @Test
  void inlineAndHeaderNormalization() throws Exception {
    var out = Content.replace(rule(), request("GET", "example.test", 443, "/"), response(200));
    assertEquals("héllo", new String(out.body(), java.nio.charset.StandardCharsets.UTF_8));
    assertTrue(out.headers().contains(new Content.Header("Content-Length", "6")));
    assertTrue(out.headers().contains(new Content.Header("Set-Cookie", "a=b")));
    assertTrue(out.headers().stream().anyMatch(h -> h.name().equals("Content-Security-Policy")));
    assertFalse(
        out.headers().stream()
            .anyMatch(
                h -> Set.of("Content-Encoding", "Transfer-Encoding", "ETag").contains(h.name())));
  }

  @Test
  void binaryAndFileChanges() throws Exception {
    Path p = temp.resolve("app.js");
    byte[] bytes = {0, -1, 13, 10, 4};
    Files.write(p, bytes);
    assertArrayEquals(
        bytes,
        Content.replace(local(p), request("GET", "example.test", 443, "/"), response(200)).body());
    Files.writeString(p, "updated");
    assertEquals(
        "updated",
        new String(
            Content.replace(local(p), request("GET", "example.test", 443, "/"), response(200))
                .body()));
  }

  @Test
  void missingAndNonRegular() {
    assertThrows(java.io.IOException.class, () -> Content.readFile(temp.resolve("missing"), 20));
    assertThrows(java.io.IOException.class, () -> Content.readFile(temp, 20));
  }

  @Test
  void oversizedFile() throws Exception {
    Path p = temp.resolve("large");
    Files.write(p, new byte[21]);
    assertThrows(java.io.IOException.class, () -> Content.readFile(p, 20));
  }

  @Test
  void rawValidation() {
    for (String text :
        List.of(
            "no",
            "HTTP/1.1 999 Bad\r\n\r\n",
            "HTTP/1.1 200 OK\r\nBad Header: x\r\n\r\nbody",
            "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\n\r\nbody",
            "HTTP/1.1 304 Not Modified\r\n\r\n",
            "HTTP/1.1 200 OK\r\nX: bad\u0000value\r\n\r\n"))
      assertThrows(IllegalArgumentException.class, () -> Content.parseRaw(text));
    var r = Content.parseRaw("HTTP/1.1 201 Created\r\nContent-Type: text/plain\r\n\r\nx\r\ny");
    assertEquals(201, r.status());
    assertArrayEquals("x\r\ny".getBytes(), r.body());
  }

  @Test
  void specialStatusesAndHead() {
    for (int status : List.of(101, 204, 205, 206, 304))
      assertThrows(
          java.io.IOException.class,
          () ->
              Content.replace(rule(), request("GET", "example.test", 443, "/"), response(status)));
    assertThrows(
        java.io.IOException.class,
        () -> Content.replace(rule(), request("HEAD", "example.test", 443, "/"), response(200)));
  }

  @Test
  void persistenceRoundTrip() {
    var c = new Configuration(1, true, true, List.of(rule(), local(temp.resolve("file"))));
    assertEquals(c, Configuration.fromJson(c.toJson()));
    assertThrows(
        IllegalArgumentException.class,
        () -> Configuration.fromJson("{\"schemaVersion\":5,\"rules\":[]}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> Configuration.fromJson("{\"schemaVersion\":1,\"rules\":[{}]}"));
  }

  @Test
  void concurrentSnapshots() {
    var e = new RuleEngine();
    var a = rule();
    IntStream.range(0, 10000)
        .parallel()
        .forEach(
            i -> {
              if (i % 7 == 0) e.update(new Configuration(1, true, false, List.of(a)));
              e.match(new MatchInput(request("GET", "example.test", 443, a.path())))
                  .ifPresent(r -> assertEquals(a, r));
            });
  }

  @Test
  void invalidRegexAndDuplicateId() {
    var r = rule();
    assertThrows(
        java.util.regex.PatternSyntaxException.class,
        () ->
            new Rule(
                    r.id(),
                    true,
                    "bad",
                    "https",
                    "[",
                    443,
                    "GET",
                    "/",
                    true,
                    Rule.MatchMode.REGEX,
                    r.type(),
                    "",
                    "",
                    "",
                    false)
                .compile());
    assertThrows(
        IllegalArgumentException.class, () -> new Configuration(1, true, false, List.of(r, r)));
  }
}
