package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import burp.api.montoya.persistence.PersistedObject;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ReplayStoreTest {
  private MontoyaObjectFactory previous;
  private PersistedObject root;

  /** In-memory PersistedObject: getX/setX/deleteX/xKeys backed by one map per value type. */
  static PersistedObject fake() {
    Map<String, Map<String, Object>> maps = new HashMap<>();
    return mock(
        PersistedObject.class,
        inv -> {
          String m = inv.getMethod().getName();
          if (m.endsWith("Keys"))
            return new HashSet<>(maps.getOrDefault(m.substring(0, m.length() - 4), Map.of()).keySet());
          String type = m.replaceFirst("^(get|set|delete)", "");
          type = Character.toLowerCase(type.charAt(0)) + type.substring(1);
          Map<String, Object> map = maps.computeIfAbsent(type, t -> new HashMap<>());
          if (m.startsWith("get")) return map.get((String) inv.getArgument(0));
          if (m.startsWith("set")) map.put(inv.getArgument(0), inv.getArgument(1));
          else if (m.startsWith("delete")) map.remove((String) inv.getArgument(0));
          return null;
        });
  }

  @BeforeEach
  void installFactory() {
    previous = ObjectFactoryLocator.FACTORY;
    MontoyaObjectFactory factory = mock(MontoyaObjectFactory.class);
    when(factory.persistedObject()).thenAnswer(i -> fake());
    when(factory.byteArray(any(byte[].class)))
        .thenAnswer(
            i -> {
              byte[] b = ((byte[]) i.getArgument(0)).clone();
              ByteArray a = mock(ByteArray.class);
              when(a.getBytes()).thenAnswer(x -> b.clone());
              when(a.length()).thenReturn(b.length);
              return a;
            });
    ObjectFactoryLocator.FACTORY = factory;
    root = fake();
  }

  @AfterEach
  void restoreFactory() {
    ObjectFactoryLocator.FACTORY = previous;
  }

  static Replay.Draft draft(String path, String response) {
    return new Replay.Draft(
        "GET", "https", "example.com", 443, path, null,
        response.getBytes(StandardCharsets.ISO_8859_1), "test");
  }

  static final String OK =
      "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}";

  @Test
  void addAndReloadRoundtrip() throws Exception {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("  api  ");
    Replay.Exchange a = store.add("api", draft("/a?x=1", OK));
    Thread.sleep(2);
    Replay.Exchange b = store.add("api", draft("/b", "garbage"));
    assertEquals(200, a.status());
    assertEquals("application/json", a.contentType());
    assertEquals(OK.length(), a.size());
    assertEquals("", a.requestBodyHash());
    assertEquals(0, b.status());
    assertEquals("", b.contentType());

    ReplayStore reloaded = new ReplayStore(root, 1 << 20);
    assertEquals(List.of("api"), reloaded.collections());
    assertEquals(List.of(a, b), reloaded.exchanges("api"));
    assertEquals(store.usedBytes(), reloaded.usedBytes());
    assertArrayEquals(OK.getBytes(StandardCharsets.ISO_8859_1), reloaded.response(a.responseHash()));
    assertNull(reloaded.response("missing"));
  }

  @Test
  void inlineSaveSnapshotsTheOldResponseAndRejectsStaleEdits() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("api");
    Replay.Exchange before = store.add("api", draft("/a", OK));
    byte[] edited = OfflineResponsePanel.serialize("HTTP/1.1 200 OK\nContent-Type: text/plain\n\nTiếng", "GET");

    Replay.Exchange after = store.saveEditedResponse("api", before, edited);
    assertEquals(before.id(), after.id());
    assertArrayEquals(edited, store.response(after.responseHash()));
    var snapshot = store.snapshots("api").getFirst();
    assertEquals("Before response edit", snapshot.name());
    assertEquals(List.of(before), store.snapshotExchanges(snapshot.id()));
    assertThrows(IllegalStateException.class, () -> store.saveEditedResponse("api", before, edited));
    assertEquals(1, store.snapshots("api").size());

    store.restore("api", snapshot.id());
    assertEquals(before.responseHash(), store.exchanges("api").getFirst().responseHash());
    assertArrayEquals(OK.getBytes(StandardCharsets.UTF_8), store.response(before.responseHash()));
  }

  @Test
  void inlineEditsKeepTheirOwnUndoBudgetAndQuotaFailuresTakeNoSnapshot() {
    ReplayStore store = new ReplayStore(root, 1 << 16);
    store.create("api");
    Replay.Exchange exchange = store.add("api", draft("/a", OK));
    var deletion = store.snapshot("api", "Before delete", true);
    var importing = store.snapshot("api", "Before import", true);
    for (int i = 0; i < 12; i++) {
      byte[] raw = ("HTTP/1.1 200 OK\r\n\r\n" + i).getBytes(StandardCharsets.UTF_8);
      exchange = store.saveEditedResponse("api", exchange, raw);
    }
    var snapshots = store.snapshots("api");
    assertEquals(7, snapshots.size());
    assertTrue(snapshots.containsAll(List.of(deletion, importing)));
    byte[] tooLarge = new byte[1 << 17];
    new Random(13).nextBytes(tooLarge);
    Replay.Exchange current = exchange;
    assertThrows(Replay.QuotaExceeded.class, () -> store.saveEditedResponse("api", current, tooLarge));
    assertEquals(snapshots, store.snapshots("api"));
    assertEquals(List.of(current), store.exchanges("api"));
  }

  @Test
  void sameResponseInTwoCollectionsIsStoredOnce() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("one");
    store.create("two");
    Replay.Exchange a = store.add("one", draft("/a", OK));
    long used = store.usedBytes();
    Replay.Exchange b = store.add("two", draft("/b", OK));
    assertEquals(a.responseHash(), b.responseHash());
    assertEquals(used, store.usedBytes());
    assertEquals(1, root.getChildObject(ReplayStore.KEY).getChildObject("blobs").byteArrayKeys().size());

    store.delete("one");
    assertEquals(used, store.usedBytes()); // still referenced by "two"
    store.delete("two");
    assertEquals(0, store.usedBytes());
    assertNull(store.response(a.responseHash()));
    assertEquals(List.of(), store.collections());
  }

  @Test
  void sameRequestReplacesOlderEntry() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    Replay.Exchange old = store.add("c", draft("/a", OK));
    Replay.Exchange other = store.add("c", draft("/a", OK.replace("{}", "[]")));
    assertEquals(List.of(other), store.exchanges("c"));
    assertNull(store.response(old.responseHash()));
    Replay.Exchange post =
        store.add("c", new Replay.Draft("POST", "https", "example.com", 443, "/a", new byte[] {1}, OK.getBytes(), ""));
    assertEquals(2, store.count("c"));
    assertEquals(64, post.requestBodyHash().length());
    assertEquals(2, new ReplayStore(root, 1 << 20).count("c"));
  }

  @Test
  void keepingAnExistingRecordingNeverWritesAnUnusedReplacementBlob() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    Replay.Exchange saved = store.add("c", draft("/a", OK));
    long used = store.usedBytes();
    assertNull(store.add("c", draft("/a", OK.replace("{}", "[]")), true));
    assertEquals(List.of(saved), store.exchanges("c"));
    assertEquals(used, store.usedBytes());
    assertEquals(1, root.getChildObject(ReplayStore.KEY).getChildObject("blobs").byteArrayKeys().size());
  }

  @Test
  void selectedProxyImportRechecksExistingRowsAndSupportsSnapshotUndo() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    var item = ProxyImportTest.item(1, 100, "/data", 200, "chosen");
    var preview = ProxyImport.collect(ProxyImportTest.api(List.of(item)), ProxyImport.Options.defaults(),
        List.of(), () -> false);
    Replay.Draft before = new Replay.Draft("GET", "https", "api.test", 443, "/data", null,
        OK.getBytes(StandardCharsets.UTF_8), "record");
    Replay.Exchange savedAfterPreview = store.add("c", before);
    var kept = ProxyImport.writeSelection(store, "c", preview.matches(), true, () -> false);
    assertEquals(0, kept.added());
    assertEquals(1, kept.kept());
    assertEquals(List.of(savedAfterPreview), store.exchanges("c"));
    var imported = ProxyImport.writeSelection(store, "c", preview.matches(), false, () -> false);
    assertEquals(1, imported.added());
    assertTrue(new String(store.response(store.exchanges("c").getFirst().responseHash()),
        StandardCharsets.UTF_8).endsWith("chosen"));
    assertEquals(List.of(savedAfterPreview), store.snapshotExchanges(store.snapshots("c").getFirst().id()));
    store.restore("c", store.snapshots("c").getFirst().id());
    assertEquals(List.of(savedAfterPreview), store.exchanges("c"));
    var cancelled = ProxyImport.writeSelection(store, "c", preview.matches(), false, () -> true);
    assertEquals(0, cancelled.added());
    assertEquals(List.of(savedAfterPreview), store.exchanges("c"));
  }

  @Test
  void importProgressCountsCompletedItemsAndCancelPreservesThePartialResult() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    var preview = ProxyImport.collect(ProxyImportTest.api(List.of(
        ProxyImportTest.item(1, 100, "/one", 200, "one"),
        ProxyImportTest.item(2, 200, "/two", 200, "two"))),
        ProxyImport.Options.defaults(), List.of(), () -> false);
    var cancel = new java.util.concurrent.atomic.AtomicBoolean();
    var events = new ArrayList<ProxyImport.WriteProgress>();
    var result = ProxyImport.writeSelection(store, "c", preview.matches(), false, cancel::get, event -> {
      events.add(event);
      if (event.added() == 1) cancel.set(true);
    });
    assertEquals(new ProxyImport.ImportResult(1, 0, 0, "cancelled"), result);
    assertEquals(new ProxyImport.WriteProgress(1, 2, 1, 0, 0), events.getLast());
    assertEquals(1, store.count("c"));
  }

  @Test
  void proxyImportCreatesItsDestinationInAnEmptyProject() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    var preview = ProxyImport.collect(ProxyImportTest.api(List.of(
        ProxyImportTest.item(1, 100, "/data", 200, "chosen"))),
        ProxyImport.Options.defaults(), List.of(), () -> false);
    assertTrue(store.collections().isEmpty());
    var cancelled = ProxyImport.writeSelection(store, "Default", preview.matches(), true, () -> true);
    assertEquals("cancelled", cancelled.stopped());
    assertTrue(store.collections().isEmpty());
    var result = ProxyImport.writeSelection(store, "Default", preview.matches(), true, () -> false);
    assertEquals(1, result.added());
    assertEquals(List.of("Default"), store.collections());
    assertEquals(1, store.count("Default"));
  }

  static java.util.stream.Stream<Arguments> equivalentReplayRequests() {
    return java.util.stream.Stream.of(
        Arguments.of("GET", "/data?_=1", "/data?_=2", "/data?_=3", "", "", "", 200L),
        Arguments.of("GET", "/data?b=2&a=1", "/data?a=1&b=2", "/data?b=2&a=1", "", "", "", 200L),
        Arguments.of("POST", "/data", "/data", "/data", "old-body", "new-body", "other-body", 200L),
        Arguments.of("GET", "/data?_=1", "/data?_=2", "/data?_=3", "", "", "", 100L));
  }

  @ParameterizedTest
  @MethodSource("equivalentReplayRequests")
  void proxyImportsPreserveCaptureOrderForEquivalentReplayKeys(String method, String oldPath,
      String newPath, String lookup, String oldBody, String newBody, String lookupBody, long newerTime) {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    var older = ProxyImportTest.item(1, 100, oldPath, 200, "older");
    var newer = ProxyImportTest.item(2, newerTime, newPath, 200, "newer");
    var oldRequest = older.finalRequest();
    var newRequest = newer.finalRequest();
    when(oldRequest.method()).thenReturn(method);
    when(newRequest.method()).thenReturn(method);
    doReturn(ProxyImportTest.bytes(oldBody.getBytes(StandardCharsets.UTF_8))).when(oldRequest).body();
    doReturn(ProxyImportTest.bytes(newBody.getBytes(StandardCharsets.UTF_8))).when(newRequest).body();
    var preview = ProxyImport.collect(ProxyImportTest.api(List.of(older, newer)),
        ProxyImport.Options.defaults(), List.of(), () -> false);
    assertEquals(List.of(2, 1), preview.matches().stream().map(ProxyImport.Candidate::id).toList());
    ProxyImport.writeSelection(store, "c", preview.matches(), false, () -> false);
    var exchanges = store.exchanges("c");
    var oldExchange = exchanges.stream().filter(e -> new String(store.response(e.responseHash()),
        StandardCharsets.UTF_8).endsWith("older")).findFirst().orElseThrow();
    var newExchange = exchanges.stream().filter(e -> new String(store.response(e.responseHash()),
        StandardCharsets.UTF_8).endsWith("newer")).findFirst().orElseThrow();
    assertTrue(newExchange.recordedAt() > oldExchange.recordedAt(), "Storage order must follow capture time and history ID");
    ReplayStore reloaded = new ReplayStore(root, 1 << 20);
    Replayer replayer = new Replayer(reloaded, Runnable::run);
    replayer.update(Replayer.Config.empty().with(Replay.Mode.STRICT, "c", null, true, null));
    var hit = assertInstanceOf(Replayer.Hit.class, replayer.decide(
        new Rule.Request("https", "api.test", 443, method, lookup),
        burp.api.montoya.core.ToolType.PROXY, () -> lookupBody.getBytes(StandardCharsets.UTF_8)));
    assertTrue(new String(hit.raw(), StandardCharsets.UTF_8).endsWith("newer"));
    var later = reloaded.add("c", draft("/later", OK));
    assertTrue(later.recordedAt() > newExchange.recordedAt(), "Ordering must remain stable after reload");
  }

  @Test
  void removeCollectsUnreferencedBlobs() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    Replay.Exchange a = store.add("c", draft("/a", OK));
    Replay.Exchange b = store.add("c", draft("/b", OK));
    Replay.Exchange c = store.add("c", draft("/c", "HTTP/1.1 404 Not Found\r\n\r\n"));
    store.remove("c", List.of(a.id(), c.id()));
    assertEquals(List.of(b), store.exchanges("c"));
    assertNotNull(store.response(a.responseHash()));
    assertNull(store.response(c.responseHash()));
    store.remove("c", List.of(b.id()));
    assertEquals(0, store.usedBytes());
    assertEquals(0, new ReplayStore(root, 1 << 20).count("c"));
  }

  @Test
  void quotaAndSizeLimits() {
    ReplayStore store = new ReplayStore(root, 40);
    store.create("c");
    assertThrows(Replay.QuotaExceeded.class, () -> store.add("c", draft("/a", OK)));
    assertEquals(0, store.count("c"));
    assertEquals(40, store.quota());
    assertThrows(
        IllegalArgumentException.class,
        () -> store.add("c", new Replay.Draft("GET", "http", "h", 80, "/", null, new byte[ReplayStore.MAX_RESPONSE + 1], "")));
  }

  @Test
  void corruptEntriesAreSkipped() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    Replay.Exchange a = store.add("c", draft("/a", OK));
    PersistedObject data = root.getChildObject(ReplayStore.KEY);
    PersistedObject coll =
        data.getChildObject(data.childObjectKeys().stream().filter(k -> k.startsWith("c.")).findFirst().orElseThrow());
    coll.setString("e.bad", "{not json");
    coll.setString("e.null", "{\"id\":\"null\"}");
    data.setChildObject("c.noname", fake());

    ReplayStore reloaded = new ReplayStore(root, 1 << 20);
    assertEquals(List.of("c"), reloaded.collections());
    assertEquals(List.of(a), reloaded.exchanges("c"));
  }

  @Test
  void snapshotRestoreAndReload() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    Replay.Exchange a = store.add("c", draft("/a", OK));
    Replay.Snapshot snap = store.snapshot("c", "  v1 ", false);
    assertEquals(new Replay.Snapshot(snap.id(), "c", "v1", snap.createdAt(), false, 1), snap);
    assertEquals(List.of("c"), store.collections()); // snapshots are hidden
    assertThrows(IllegalArgumentException.class, () -> store.snapshot("c", " ", false));

    Replay.Exchange b = store.add("c", draft("/a", OK.replace("{}", "[]"))); // replaces a
    store.add("c", draft("/z", "HTTP/1.1 404 X\r\n\r\n"));
    assertNotNull(store.response(a.responseHash())); // still held by the snapshot
    store.restore("c", snap.id());
    assertEquals(List.of(a), store.exchanges("c"));
    List<Replay.Snapshot> snaps = store.snapshots("c");
    assertEquals(List.of("Before restore", "v1"), snaps.stream().map(Replay.Snapshot::name).toList());
    assertTrue(snaps.get(0).auto());
    assertEquals(2, snaps.get(0).count());
    assertTrue(store.snapshotExchanges(snaps.get(0).id()).contains(b));

    store.rename("c", "d");
    ReplayStore reloaded = new ReplayStore(root, 1 << 20);
    assertEquals(List.of("d"), reloaded.collections());
    assertEquals(store.snapshots("d"), reloaded.snapshots("d"));
    assertEquals("d", reloaded.snapshots("d").get(0).collection());
    assertEquals(store.usedBytes(), reloaded.usedBytes());
    assertEquals(List.of(a), reloaded.snapshotExchanges(snap.id()));

    store.create("other");
    assertThrows(IllegalArgumentException.class, () -> store.restore("other", snap.id()));
    store.deleteSnapshot(snaps.get(0).id()); // only holder of b and the 404
    assertNull(store.response(b.responseHash()));
    store.delete("d");
    assertEquals(0, store.usedBytes());
    assertEquals(List.of(), store.snapshotExchanges(snap.id()));
    PersistedObject data = root.getChildObject(ReplayStore.KEY);
    assertTrue(data.childObjectKeys().stream().noneMatch(k -> k.startsWith("s.")));
  }

  @Test
  void autoSnapshotsArePrunedToTen() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    store.snapshot("c", "manual", false);
    for (int i = 0; i < 11; i++) {
      store.add("c", draft("/a", OK.replace("{}", "{\"i\":" + i + "}")));
      store.snapshot("c", "auto " + i, true);
    }
    List<Replay.Snapshot> snaps = store.snapshots("c");
    assertEquals(11, snaps.size());
    assertEquals("auto 10", snaps.get(0).name());
    assertEquals("auto 1", snaps.get(9).name());
    assertEquals("manual", snaps.get(10).name());
    // blob of "auto 0" (i=0) was only referenced by the pruned snapshot
    assertNull(store.response(ReplayBundleTest.sha(OK.replace("{}", "{\"i\":0}"))));
    assertEquals(11, new ReplayStore(root, 1 << 20).snapshots("c").size());
  }

  @Test
  void replaceResponseAndPut() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("c");
    Replay.Exchange a = store.add("c", draft("/a", OK));
    byte[] edited = "HTTP/1.1 418 Teapot\r\nContent-Type: text/plain\r\n\r\nhi".getBytes();
    Replay.Exchange e = store.replaceResponse("c", a.id(), edited);
    assertEquals(List.of(e), store.exchanges("c"));
    assertEquals(Replay.key(a), Replay.key(e));
    assertEquals(418, e.status());
    assertEquals("text/plain", e.contentType());
    assertEquals(edited.length, e.size());
    assertEquals("edited", e.source());
    assertNull(store.response(a.responseHash()));
    store.replaceResponse("c", e.id(), edited); // same bytes: blob must survive
    assertArrayEquals(edited, store.response(e.responseHash()));

    byte[] raw = OK.getBytes(StandardCharsets.ISO_8859_1);
    Replay.Exchange meta = new Replay.Exchange("x", "GET", "https", "example.com", 443, "/a", "",
        0, "", 0, ReplayBundleTest.sha(OK), 1234, "har");
    assertThrows(IllegalArgumentException.class, () -> store.put("c", meta, "other".getBytes()));
    Replay.Exchange p = store.put("c", meta, raw);
    assertEquals(List.of(p), store.exchanges("c")); // replaced the edited one (same identity)
    assertEquals(1234, p.recordedAt());
    assertEquals("har", p.source());
    assertEquals(200, p.status());
    assertEquals(new ReplayStore(root, 1 << 20).usedBytes(), store.usedBytes());
    ReplayStore tiny = new ReplayStore(fake(), 10);
    tiny.create("c");
    assertThrows(Replay.QuotaExceeded.class, () -> tiny.put("c", meta, raw));
  }

  @Test
  void renameAndNameValidation() {
    ReplayStore store = new ReplayStore(root, 1 << 20);
    store.create("a");
    store.create("b");
    Replay.Exchange e = store.add("a", draft("/x", OK));
    assertThrows(IllegalArgumentException.class, () -> store.create(" a "));
    assertThrows(IllegalArgumentException.class, () -> store.create(" "));
    assertThrows(IllegalArgumentException.class, () -> store.create("x".repeat(65)));
    assertThrows(IllegalArgumentException.class, () -> store.rename("a", "b"));
    store.rename("a", " renamed ");
    assertEquals(List.of("b", "renamed"), store.collections());
    ReplayStore reloaded = new ReplayStore(root, 1 << 20);
    assertEquals(List.of("b", "renamed"), reloaded.collections());
    assertEquals(List.of(e), reloaded.exchanges("renamed"));
  }

  @Test
  void bogusImportedTimestampDoesNotBreakLaterWrites() {
    PersistedObject root = fake();
    ReplayStore store = new ReplayStore(root, 1L << 26);
    store.create("Default");
    byte[] raw = "HTTP/1.1 200 OK\r\n\r\nx".getBytes(StandardCharsets.UTF_8);
    store.put("Default", new Replay.Exchange("a", "GET", "https", "api.test", 443, "/a", "", 200, "",
        raw.length, ReplayStore.sha256(raw), Long.MAX_VALUE, "history"), raw);
    Replay.Draft draft = new Replay.Draft("GET", "https", "api.test", 443, "/b", new byte[0], raw, "history");
    long limit = System.currentTimeMillis() + 60_000;
    assertTrue(store.add("Default", draft).recordedAt() < limit);
    // The bogus time is persisted, so loading must ignore it too.
    assertTrue(new ReplayStore(root, 1L << 26).add("Default", draft).recordedAt() < limit);
  }
}
