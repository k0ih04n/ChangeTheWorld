package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;

class ReplayerTest {
  MontoyaObjectFactory previous;
  ReplayStore store;
  Replayer replayer;
  List<Runnable> queued = new ArrayList<>();

  @BeforeEach
  void setup() {
    previous = ObjectFactoryLocator.FACTORY;
    MontoyaObjectFactory factory = mock(MontoyaObjectFactory.class);
    when(factory.persistedObject()).thenAnswer(i -> ReplayStoreTest.fake());
    when(factory.byteArray(any(byte[].class))).thenAnswer(i -> {
      byte[] b = ((byte[]) i.getArgument(0)).clone();
      ByteArray a = mock(ByteArray.class);
      when(a.getBytes()).thenAnswer(x -> b.clone());
      when(a.length()).thenReturn(b.length);
      return a;
    });
    ObjectFactoryLocator.FACTORY = factory;
    store = new ReplayStore(ReplayStoreTest.fake(), 1 << 20);
    store.create("shop");
    replayer = new Replayer(store, queued::add);
  }

  @AfterEach
  void restore() {
    ObjectFactoryLocator.FACTORY = previous;
  }

  static Rule.Request get(String path) {
    return new Rule.Request("https", "shop.test", 443, "GET", path);
  }

  void add(String method, String path, String body, String response) {
    store.add("shop", new Replay.Draft(method, "https", "shop.test", 443, path,
        body == null ? null : body.getBytes(StandardCharsets.UTF_8),
        response.getBytes(StandardCharsets.ISO_8859_1), "test"));
  }

  void use(Replay.Mode mode) {
    replayer.update(Replayer.Config.empty().with(mode, "shop", null, true, null));
  }

  @Test
  void keyIgnoresCacheBustersAndParameterOrder() {
    List<String> ignored = Replayer.DEFAULT_IGNORED;
    assertEquals(
        Replayer.key("GET", "https", "Shop.test", 443, "/a?b=2&a=1&_=123", ignored),
        Replayer.key("get", "HTTPS", "shop.test", 443, "/a?a=1&b=2", ignored));
    assertNotEquals(
        Replayer.key("GET", "https", "shop.test", 443, "/a?a=1", ignored),
        Replayer.key("GET", "https", "shop.test", 443, "/a?a=2", ignored));
  }

  @Test
  void hitsMissesAndUnrelatedHosts() {
    add("GET", "/app.js?v=1", null, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok");
    use(Replay.Mode.OFF);
    assertNull(replayer.decide(get("/app.js?v=1"), ToolType.PROXY, () -> new byte[0]));

    use(Replay.Mode.STRICT);
    var hit = replayer.decide(get("/app.js?v=1&_=99"), ToolType.PROXY, () -> new byte[0]);
    assertInstanceOf(Replayer.Hit.class, hit);
    assertInstanceOf(Replayer.Hit.class,
        replayer.decide(new Rule.Request("https", "shop.test", 443, "HEAD", "/app.js?v=1"),
            ToolType.PROXY, () -> new byte[0]));
    assertNull(replayer.decide(get("/app.js?v=1"), ToolType.REPEATER, () -> new byte[0]));
    assertNull(replayer.decide(new Rule.Request("https", "other.test", 443, "GET", "/"),
        ToolType.PROXY, () -> new byte[0]));
    assertInstanceOf(Replayer.Blocked.class,
        replayer.decide(get("/missing?token=x"), ToolType.PROXY, () -> new byte[0]));
    replayer.decide(get("/missing?token=y"), ToolType.PROXY, () -> new byte[0]);
    assertEquals(1, replayer.missing().size());
    assertEquals(2, replayer.missing().getFirst().count());
    assertTrue(replayer.missing().getFirst().url().endsWith("?[redacted]"));

    use(Replay.Mode.HYBRID);
    var fetch = assertInstanceOf(Replayer.Fetch.class,
        replayer.decide(get("/missing"), ToolType.PROXY, () -> new byte[0]));
    assertTrue(fetch.record());
    assertFalse(fetch.capture().filter().restricted());
  }

  @Test
  void hybridNewHostsRequireAnExplicitFilterAndKeepTheOriginalCollection() {
    var request = new Rule.Request("https", "cdn.test", 443, "GET", "/styles?v=1");
    use(Replay.Mode.HYBRID);
    assertNull(replayer.decide(request, ToolType.PROXY, () -> new byte[0]));
    assertThrows(IllegalArgumentException.class,
        () -> new RecordingFilter(List.of(), false, false, false, true));
    var filter = new RecordingFilter(List.of(), false, true, false, true);
    store.setRecordingFilter("shop", filter);
    replayer.reindex();
    var fetch = assertInstanceOf(Replayer.Fetch.class,
        replayer.decide(request, ToolType.PROXY, () -> new byte[0]));
    assertTrue(fetch.record());
    assertNull(replayer.decide(request, ToolType.REPEATER, () -> new byte[0]));

    store.rename("shop", "renamed");
    assertEquals(filter, store.recordingFilter("renamed"));
    store.create("other");
    replayer.update(replayer.config().with(Replay.Mode.HYBRID, "other", null, true, null));
    replayer.record(request, new byte[0],
        "HTTP/1.1 200 OK\r\nContent-Type: text/css\r\n\r\nbody{}".getBytes(StandardCharsets.UTF_8),
        new Diagnostics(mock(burp.api.montoya.logging.Logging.class)), fetch.capture());
    queued.forEach(Runnable::run);
    assertEquals(1, store.count("renamed"));
    assertEquals(0, store.count("other"));
  }

  @Test
  void requestBodySelectsAmongPostRecordings() {
    add("POST", "/api", "{\"q\":1}", "HTTP/1.1 200 OK\r\n\r\none");
    add("POST", "/api", "{\"q\":2}", "HTTP/1.1 200 OK\r\n\r\ntwo");
    use(Replay.Mode.STRICT);
    var request = new Rule.Request("https", "shop.test", 443, "POST", "/api");
    var hit = (Replayer.Hit) replayer.decide(request, ToolType.PROXY,
        () -> "{\"q\":1}".getBytes(StandardCharsets.UTF_8));
    assertTrue(new String(hit.raw(), StandardCharsets.ISO_8859_1).endsWith("one"));
  }

  @Test
  void hybridRecordingIsAddedInTheBackground() {
    add("GET", "/", null, "HTTP/1.1 200 OK\r\n\r\nhome");
    use(Replay.Mode.HYBRID);
    replayer.record(get("/new"), new byte[0],
        "HTTP/1.1 200 OK\r\n\r\nnew".getBytes(StandardCharsets.ISO_8859_1),
        new Diagnostics(mock(burp.api.montoya.logging.Logging.class)));
    assertInstanceOf(Replayer.Fetch.class, replayer.decide(get("/new"), ToolType.PROXY, () -> new byte[0]));
    queued.forEach(Runnable::run);
    assertInstanceOf(Replayer.Hit.class, replayer.decide(get("/new"), ToolType.PROXY, () -> new byte[0]));
    assertEquals("record", store.exchanges("shop").stream()
        .filter(e -> e.path().equals("/new")).findFirst().orElseThrow().source());
  }

  @Test
  void recordingBacklogIsBoundedInBytes() {
    use(Replay.Mode.HYBRID);
    var logging = mock(burp.api.montoya.logging.Logging.class);
    Diagnostics diagnostics = new Diagnostics(logging);
    byte[] big = new byte[(int) (Replayer.MAX_QUEUED_BYTES / 2 + 1)];
    replayer.record(get("/a"), new byte[0], big, diagnostics);
    replayer.record(get("/b"), new byte[0], big, diagnostics); // would exceed the backlog: dropped
    assertEquals(1, queued.size());
    queued.removeFirst().run(); // releases its budget (store refuses it: quota), so the next fits
    replayer.record(get("/c"), new byte[0], new byte[10], diagnostics);
    assertEquals(1, queued.size());
    queued.removeFirst().run();
    verify(logging).logToError(contains("1 responses not recorded"));
  }

  @Test
  void chunkedRecordingsAreServedWithContentLength() {
    byte[] raw = ("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nX-A: 1\r\n\r\n"
        + "3\r\nabc\r\n2;ext=1\r\nde\r\n0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1);
    assertEquals("HTTP/1.1 200 OK\r\nX-A: 1\r\nContent-Length: 5\r\n\r\nabcde",
        new String(Replayer.normalize(raw), StandardCharsets.ISO_8859_1));
    byte[] plain = "HTTP/1.1 200 OK\r\n\r\nx".getBytes(StandardCharsets.ISO_8859_1);
    assertSame(plain, Replayer.normalize(plain));
    byte[] broken = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n".getBytes(StandardCharsets.ISO_8859_1);
    assertSame(broken, Replayer.normalize(broken));
  }

  @Test
  void configRoundTrip() {
    var c = Replayer.Config.empty().with(Replay.Mode.STRICT, "shop", List.of("PROXY", "REPEATER"),
        false, List.of(" ts ", "", "ts", "cb"));
    assertEquals(List.of("ts", "cb"), c.ignoredParams());
    assertEquals(c, Replayer.Config.fromJson(c.toJson()));
    assertEquals(Replay.Mode.OFF, Replayer.Config.empty().mode());
    assertThrows(IllegalArgumentException.class, () -> Replayer.Config.fromJson("{\"schemaVersion\":9}"));
  }

  @Test
  void recordModeFetchesKnownAndInScopeHostsAndCoverageCountsHits() {
    add("GET", "/", null, "HTTP/1.1 200 OK\r\n\r\nhome");
    Replayer scoped = new Replayer(store, queued::add, url -> url.startsWith("https://api.test"));
    scoped.update(Replayer.Config.empty().with(Replay.Mode.RECORD, "shop", null, true, null));
    assertEquals(new Replayer.Fetch(true), scoped.decide(get("/"), ToolType.PROXY, () -> new byte[0]));
    assertEquals(new Replayer.Fetch(true), scoped.decide(
        new Rule.Request("https", "api.test", 443, "GET", "/v1"), ToolType.PROXY, () -> new byte[0]));
    assertNull(scoped.decide(
        new Rule.Request("https", "cdn.test", 443, "GET", "/x"), ToolType.PROXY, () -> new byte[0]));

    use(Replay.Mode.STRICT);
    var hit = (Replayer.Hit) replayer.decide(get("/"), ToolType.PROXY, () -> new byte[0]);
    replayer.decide(get("/"), ToolType.PROXY, () -> new byte[0]);
    assertEquals(2, replayer.served(hit.exchange().id()));
    assertEquals(0, replayer.served("other"));
  }
}
