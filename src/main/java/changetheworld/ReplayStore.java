package changetheworld;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.persistence.PersistedObject;
import com.google.gson.Gson;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Project-persisted recorded exchanges. Layout under the extension data object:
 *
 * <pre>
 * changetheworld.replay.v1        child object
 *   blobs                         child object: byteArray sha256(raw response) -> gzip(raw response)
 *   c.&lt;uuid&gt;                      child object per collection
 *     name                        string: collection name
 *     e.&lt;exchange id&gt;            string: Replay.Exchange JSON
 *   s.&lt;uuid&gt;                      child object per snapshot (hidden from collections())
 *     coll                        string: owning collection's child key (c.&lt;uuid&gt;, survives rename)
 *     name, createdAt, auto       string, long, boolean
 *     e.&lt;exchange id&gt;            string: Replay.Exchange JSON (blobs shared, ref-counted)
 * </pre>
 *
 * Called from Burp HTTP threads and the background I/O worker, never the EDT.
 */
final class ReplayStore {
  static final String KEY = "changetheworld.replay.v1";
  static final int MAX_RESPONSE = 32 << 20;
  private static final long CACHE_BYTES = 32L << 20;
  private static final Gson GSON = new Gson();

  private static final int AUTO_KEEP = 10;
  private static final int EDIT_KEEP = 5;
  private static final String BEFORE_EDIT = "Before response edit";
  private static final long MAX_CLOCK_SKEW = 86_400_000L; // one day

  private record Coll(String key, PersistedObject obj, Map<String, Replay.Exchange> exchanges) {}

  private record Snap(
      String id, String coll, String name, long createdAt, boolean auto, Map<String, Replay.Exchange> exchanges) {}

  private final PersistedObject data;
  private final PersistedObject blobs;
  private final long quota;
  // concurrent so the UI can list names without waiting for the lock; writes stay synchronized
  private final Map<String, Coll> collections = new java.util.concurrent.ConcurrentHashMap<>();
  private final Map<String, Snap> snaps = new HashMap<>();
  private final Map<String, Integer> refs = new HashMap<>();
  private final Map<String, Long> blobSizes = new HashMap<>();
  private final LinkedHashMap<String, byte[]> cache = new LinkedHashMap<>(16, 0.75f, true);
  private volatile long used; // written under the lock, read lock-free by the UI
  private long cached;
  private long lastSnapshot;
  private long lastRecordedAt;

  ReplayStore(PersistedObject root, long quotaBytes) {
    this.quota = quotaBytes;
    this.data = child(root, KEY);
    this.blobs = child(data, "blobs");
    for (String hash : blobs.byteArrayKeys()) {
      ByteArray b = blobs.getByteArray(hash);
      if (b != null) blobSizes.put(hash, (long) b.length());
    }
    for (String key : data.childObjectKeys()) {
      if (!key.startsWith("c.")) continue;
      PersistedObject obj = data.getChildObject(key);
      String name = obj == null ? null : obj.getString("name");
      if (name == null || !validName(name) || collections.containsKey(name)) continue;
      Coll c = new Coll(key, obj, new HashMap<>());
      loadExchanges(obj, c.exchanges);
      collections.put(name, c);
    }
    Set<String> collKeys = new HashSet<>();
    collections.values().forEach(c -> collKeys.add(c.key));
    for (String key : data.childObjectKeys()) {
      if (!key.startsWith("s.")) continue;
      PersistedObject obj = data.getChildObject(key);
      String coll = obj == null ? null : obj.getString("coll");
      String name = obj == null ? null : obj.getString("name");
      Long at = obj == null ? null : obj.getLong("createdAt");
      Boolean auto = obj == null ? null : obj.getBoolean("auto");
      if (!collKeys.contains(coll) || name == null || at == null || auto == null) {
        data.deleteChildObject(key); // orphaned or corrupt snapshot
        continue;
      }
      Snap s = new Snap(key.substring(2), coll, name, at, auto, new HashMap<>());
      loadExchanges(obj, s.exchanges);
      snaps.put(s.id, s);
      lastSnapshot = Math.max(lastSnapshot, at);
    }
    for (String hash : List.copyOf(blobSizes.keySet())) {
      if (refs.containsKey(hash)) used += blobSizes.get(hash);
      else dropBlob(hash);
    }
  }

  private void loadExchanges(PersistedObject obj, Map<String, Replay.Exchange> into) {
    for (String k : obj.stringKeys()) {
      if (!k.startsWith("e.")) continue;
      try {
        Replay.Exchange e = GSON.fromJson(obj.getString(k), Replay.Exchange.class);
        if (e == null || !k.equals("e." + e.id()) || !blobSizes.containsKey(e.responseHash()))
          continue;
        into.put(e.id(), e);
        noteRecordedAt(e.recordedAt());
        refs.merge(e.responseHash(), 1, Integer::sum);
      } catch (RuntimeException ignored) {
        // one bad entry never breaks loading
      }
    }
  }

  List<String> collections() {
    List<String> names = new ArrayList<>(collections.keySet());
    names.sort(String.CASE_INSENSITIVE_ORDER);
    return names;
  }

  synchronized RecordingFilter recordingFilter(String name) {
    Coll collection = collections.get(name);
    return collection == null ? RecordingFilter.defaults()
        : RecordingFilter.fromJson(collection.obj().getString("hybridRecordingFilter"));
  }

  synchronized void setRecordingFilter(String name, RecordingFilter filter) {
    if (filter.equals(RecordingFilter.defaults())) {
      Coll collection = collections.get(name);
      if (collection != null) collection.obj().deleteString("hybridRecordingFilter");
      return;
    }
    createIfAbsent(name);
    get(name).obj().setString("hybridRecordingFilter", filter.toJson());
  }

  synchronized String recordingId(String name) {
    Coll collection = collections.get(name);
    return collection == null ? null : collection.key();
  }

  synchronized boolean addRecording(String collectionId, Replay.Draft draft) {
    for (var entry : collections.entrySet()) {
      if (entry.getValue().key().equals(collectionId)) {
        add(entry.getKey(), draft);
        return true;
      }
    }
    return false;
  }

  /** Check-and-create under one lock: recording and imports may both create the same name. */
  synchronized void createIfAbsent(String name) {
    if (!collections.containsKey(name == null ? "" : name.trim())) create(name);
  }

  synchronized void create(String name) {
    String n = checkNew(name);
    String key = "c." + UUID.randomUUID();
    PersistedObject obj = child(data, key);
    obj.setString("name", n);
    collections.put(n, new Coll(key, obj, new HashMap<>()));
  }

  synchronized void rename(String from, String to) {
    Coll c = get(from);
    String n = to == null ? "" : to.trim();
    if (n.equals(c.obj.getString("name"))) return;
    n = checkNew(to);
    c.obj.setString("name", n);
    collections.remove(from);
    collections.put(n, c);
  }

  synchronized void delete(String name) {
    Coll c = get(name);
    for (Snap s : List.copyOf(snaps.values())) if (s.coll.equals(c.key)) dropSnap(s);
    data.deleteChildObject(c.key);
    collections.remove(name);
    for (Replay.Exchange e : c.exchanges.values()) release(e.responseHash());
  }

  synchronized Replay.Snapshot snapshot(String collection, String name, boolean auto) {
    Coll c = get(collection);
    String n = name == null ? "" : name.trim();
    if (!auto && (n.isEmpty() || n.length() > 64))
      throw new IllegalArgumentException("Snapshot name must be 1-64 characters");
    Snap s = takeSnap(c, auto ? Objects.requireNonNull(name, "name") : n, auto);
    pruneAutos(c);
    return view(s);
  }

  /** Newest first. */
  synchronized List<Replay.Snapshot> snapshots(String collection) {
    Coll c = collections.get(collection);
    if (c == null) return List.of();
    return snaps.values().stream()
        .filter(s -> s.coll.equals(c.key))
        .sorted(Comparator.comparingLong(Snap::createdAt).reversed())
        .map(this::view)
        .toList();
  }

  synchronized List<Replay.Exchange> snapshotExchanges(String snapshotId) {
    Snap s = snaps.get(snapshotId);
    if (s == null) return List.of();
    List<Replay.Exchange> list = new ArrayList<>(s.exchanges.values());
    list.sort(Comparator.comparingLong(Replay.Exchange::recordedAt));
    return list;
  }

  /** Imports a frozen snapshot without changing the collection's current recordings. */
  synchronized void importSnapshot(String collection, String name, boolean auto,
      List<Replay.Exchange> exchanges, java.util.function.Function<String, byte[]> bytes) {
    Coll c = get(collection);
    Map<String, Replay.Exchange> imported = new HashMap<>();
    for (Replay.Exchange e : exchanges) {
      byte[] raw = bytes.apply(e.responseHash());
      if (raw == null || !sha256(raw).equals(e.responseHash()))
        throw new IllegalArgumentException("Snapshot response missing or corrupt");
      if (!blobSizes.containsKey(e.responseHash())) {
        byte[] gz = gzip(raw);
        if (used + gz.length > quota) throw new Replay.QuotaExceeded("Offline quota exceeded");
        blobs.setByteArray(e.responseHash(), burp.api.montoya.core.ByteArray.byteArray(gz));
        blobSizes.put(e.responseHash(), (long) gz.length);
        used += gz.length;
      }
      String importedId = UUID.randomUUID().toString();
      imported.put(importedId, new Replay.Exchange(importedId, e.method(), e.scheme(), e.host(),
          e.port(), e.path(), e.requestBodyHash(), e.status(), e.contentType(), e.size(),
          e.responseHash(), e.recordedAt(), e.source()));
    }
    lastSnapshot = Math.max(System.currentTimeMillis(), lastSnapshot + 1);
    String id = UUID.randomUUID().toString();
    Snap s = new Snap(id, c.key, name, lastSnapshot, auto, imported);
    PersistedObject obj = child(data, "s." + id);
    obj.setString("coll", c.key);
    obj.setString("name", name);
    obj.setLong("createdAt", s.createdAt);
    obj.setBoolean("auto", auto);
    for (Replay.Exchange e : imported.values()) {
      obj.setString("e." + e.id(), GSON.toJson(e));
      refs.merge(e.responseHash(), 1, Integer::sum);
    }
    snaps.put(id, s);
    pruneAutos(c);
  }

  /** Auto-snapshots the collection as "Before restore", then makes it equal to the snapshot. */
  synchronized void restore(String collection, String snapshotId) {
    Coll c = get(collection);
    Snap s = snaps.get(snapshotId);
    if (s == null || !s.coll.equals(c.key))
      throw new IllegalArgumentException("No snapshot " + snapshotId + " in " + collection);
    takeSnap(c, "Before restore", true);
    // reference the target blobs first so clearing the collection never drops them
    s.exchanges.values().forEach(e -> refs.merge(e.responseHash(), 1, Integer::sum));
    for (Replay.Exchange e : List.copyOf(c.exchanges.values())) removeEntry(c, e);
    for (Replay.Exchange e : s.exchanges.values()) {
      c.obj.setString("e." + e.id(), GSON.toJson(e));
      c.exchanges.put(e.id(), e);
    }
    pruneAutos(c); // after restoring, so pruning can never drop the snapshot being restored
  }

  synchronized void deleteSnapshot(String snapshotId) {
    Snap s = snaps.get(snapshotId);
    if (s != null) dropSnap(s);
  }

  synchronized List<Replay.Exchange> exchanges(String collection) {
    Coll c = collections.get(collection);
    if (c == null) return List.of();
    List<Replay.Exchange> list = new ArrayList<>(c.exchanges.values());
    list.sort(Comparator.comparingLong(Replay.Exchange::recordedAt));
    return list;
  }

  synchronized int count(String collection) {
    Coll c = collections.get(collection);
    return c == null ? 0 : c.exchanges.size();
  }

  synchronized Replay.Exchange add(String collection, Replay.Draft d) {
    return add(collection, d, false);
  }

  /** Null means an existing recording was protected; the check and insertion share the store lock. */
  synchronized Replay.Exchange add(String collection, Replay.Draft d, boolean keepExisting) {
    Coll c = get(collection);
    String bodyHash = d.requestBody().length == 0 ? "" : sha256(d.requestBody());
    if (keepExisting && c.exchanges.values().stream().anyMatch(e ->
        e.method().equals(d.method()) && e.scheme().equalsIgnoreCase(d.scheme())
            && e.host().equalsIgnoreCase(d.host()) && e.port() == d.port()
            && e.path().equals(d.path()) && e.requestBodyHash().equals(bodyHash))) return null;
    return insert(c, exchange(UUID.randomUUID().toString(), d.method(), d.scheme(), d.host(),
        d.port(), d.path(), bodyHash, d.rawResponse(), nextRecordedAt(), d.source()));
  }

  /** Imports a recording keeping its identity, time and source; raw must hash to responseHash. */
  synchronized Replay.Exchange put(String collection, Replay.Exchange m, byte[] raw) {
    Coll c = get(collection);
    if (!sha256(raw).equals(m.responseHash()))
      throw new IllegalArgumentException("Response does not match its SHA-256");
    return insert(c, exchange(UUID.randomUUID().toString(), m.method(), m.scheme(), m.host(),
        m.port(), m.path(), m.requestBodyHash(), raw, m.recordedAt(), m.source()));
  }

  /** Checks the loaded revision and takes a snapshot before storing an inline edit. */
  synchronized Replay.Exchange saveEditedResponse(String collection, Replay.Exchange expected,
      byte[] raw) {
    Coll c = get(collection);
    Replay.Exchange current = c.exchanges.get(expected.id());
    if (current == null || !current.responseHash().equals(expected.responseHash()))
      throw new IllegalStateException("The recording changed. Cancel and reopen it before saving.");
    if (raw.length > MAX_RESPONSE) throw new IllegalArgumentException("Response larger than 32 MiB");
    String hash = sha256(raw);
    if (current.responseHash().equals(hash)) return current;
    if (!blobSizes.containsKey(hash) && gzip(raw).length > quota - used)
      throw new Replay.QuotaExceeded("Offline quota exceeded");
    Snap backup = takeSnap(c, BEFORE_EDIT, true);
    Replay.Exchange edited;
    try {
      edited = replaceResponse(collection, current.id(), raw);
    } catch (RuntimeException failure) {
      try { dropSnap(backup); }
      catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
      throw failure;
    }
    pruneAutos(c);
    return edited;
  }

  /** Swaps the stored response of one recording (same id and request), marked "edited". */
  synchronized Replay.Exchange replaceResponse(String collection, String exchangeId, byte[] raw) {
    Coll c = get(collection);
    Replay.Exchange old = c.exchanges.get(exchangeId);
    if (old == null) throw new IllegalArgumentException("No exchange " + exchangeId);
    Replay.Exchange e = exchange(old.id(), old.method(), old.scheme(), old.host(), old.port(),
        old.path(), old.requestBodyHash(), raw, nextRecordedAt(), "edited");
    try {
      c.obj.setString("e." + e.id(), GSON.toJson(e));
    } catch (RuntimeException failure) {
      if (!refs.containsKey(e.responseHash())) {
        try {
          long size = blobSizes.get(e.responseHash());
          dropBlob(e.responseHash());
          used -= size;
        } catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
      }
      throw failure;
    }
    c.exchanges.put(e.id(), e);
    refs.merge(e.responseHash(), 1, Integer::sum);
    release(old.responseHash());
    return e;
  }

  /** Stores the blob (size and quota checked) and builds metadata parsed from the raw response. */
  private Replay.Exchange exchange(String id, String method, String scheme, String host, int port,
      String path, String bodyHash, byte[] raw, long at, String source) {
    if (raw.length > MAX_RESPONSE) throw new IllegalArgumentException("Response larger than 32 MiB");
    String hash = sha256(raw);
    if (!blobSizes.containsKey(hash)) {
      byte[] gz = gzip(raw);
      if (used + gz.length > quota)
        throw new Replay.QuotaExceeded(
            "Replay storage quota exceeded (" + (used + gz.length) + " > " + quota + " bytes)");
      blobs.setByteArray(hash, ByteArray.byteArray(gz));
      blobSizes.put(hash, (long) gz.length);
      used += gz.length;
    }
    String[] head = head(raw);
    return new Replay.Exchange(id, method, scheme, host, port, path, bodyHash, status(head[0]),
        head[1], raw.length, hash, at, source);
  }

  private Replay.Exchange insert(Coll c, Replay.Exchange e) {
    c.obj.setString("e." + e.id(), GSON.toJson(e));
    c.exchanges.put(e.id(), e);
    noteRecordedAt(e.recordedAt());
    refs.merge(e.responseHash(), 1, Integer::sum);
    // newest wins: drop older recordings of the same request in this collection
    for (Replay.Exchange old : List.copyOf(c.exchanges.values())) {
      if (old != e && sameRequest(old, e)) removeEntry(c, old);
    }
    return e;
  }

  /** Imported times are untrusted: one far in the future must not exhaust or skew the clock. */
  private void noteRecordedAt(long at) {
    if (at <= System.currentTimeMillis() + MAX_CLOCK_SKEW) lastRecordedAt = Math.max(lastRecordedAt, at);
  }

  /** Preserve add/edit order even within one millisecond and after reopening the project. */
  private long nextRecordedAt() {
    lastRecordedAt = Math.max(System.currentTimeMillis(), lastRecordedAt + 1);
    return lastRecordedAt;
  }

  private Snap takeSnap(Coll c, String name, boolean auto) {
    // strictly increasing so "newest first" is stable within one millisecond and across reloads
    lastSnapshot = Math.max(System.currentTimeMillis(), lastSnapshot + 1);
    Snap s = new Snap(UUID.randomUUID().toString(), c.key, name, lastSnapshot, auto,
        new HashMap<>(c.exchanges));
    PersistedObject obj = child(data, "s." + s.id);
    obj.setString("coll", c.key);
    obj.setString("name", name);
    obj.setLong("createdAt", s.createdAt);
    obj.setBoolean("auto", auto);
    for (Replay.Exchange e : s.exchanges.values()) {
      obj.setString("e." + e.id(), GSON.toJson(e));
      refs.merge(e.responseHash(), 1, Integer::sum);
    }
    snaps.put(s.id, s);
    return s;
  }

  private void pruneAutos(Coll c) {
    pruneAutos(c, false, AUTO_KEEP);
    pruneAutos(c, true, EDIT_KEEP);
  }

  private void pruneAutos(Coll c, boolean edits, int keep) {
    snaps.values().stream()
        .filter(s -> s.auto && s.coll.equals(c.key) && s.name.equals(BEFORE_EDIT) == edits)
        .sorted(Comparator.comparingLong(Snap::createdAt).reversed())
        .skip(keep)
        .toList()
        .forEach(this::dropSnap);
  }

  private void dropSnap(Snap s) {
    data.deleteChildObject("s." + s.id);
    snaps.remove(s.id);
    for (Replay.Exchange e : s.exchanges.values()) release(e.responseHash());
  }

  private Replay.Snapshot view(Snap s) {
    String name = "";
    for (Map.Entry<String, Coll> e : collections.entrySet())
      if (e.getValue().key.equals(s.coll)) name = e.getKey();
    return new Replay.Snapshot(s.id, name, s.name, s.createdAt, s.auto, s.exchanges.size());
  }

  synchronized void remove(String collection, Collection<String> ids) {
    Coll c = collections.get(collection);
    if (c == null) return;
    for (String id : ids) {
      Replay.Exchange e = c.exchanges.get(id);
      if (e != null) removeEntry(c, e);
    }
  }

  synchronized byte[] response(String hash) {
    byte[] raw = cache.get(hash);
    if (raw != null) return raw;
    ByteArray b = blobSizes.containsKey(hash) ? blobs.getByteArray(hash) : null;
    if (b == null) return null;
    try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(b.getBytes()))) {
      raw = in.readAllBytes();
    } catch (IOException ex) {
      return null;
    }
    cache.put(hash, raw);
    cached += raw.length;
    for (Iterator<byte[]> it = cache.values().iterator(); cached > CACHE_BYTES && it.hasNext(); ) {
      cached -= it.next().length;
      it.remove();
    }
    return raw;
  }

  long usedBytes() {
    return used;
  }

  long quota() {
    return quota;
  }

  /** Conservative quota check before a project import changes any collection. */
  synchronized void checkImportSpace(Map<String, byte[]> responses) {
    long required = used;
    for (var entry : responses.entrySet()) if (!blobSizes.containsKey(entry.getKey())) {
      required += gzip(entry.getValue()).length;
      if (required > quota) throw new Replay.QuotaExceeded("Offline project import exceeds storage quota");
    }
  }

  private void removeEntry(Coll c, Replay.Exchange e) {
    c.obj.deleteString("e." + e.id());
    c.exchanges.remove(e.id());
    release(e.responseHash());
  }

  private void release(String hash) {
    if (refs.merge(hash, -1, Integer::sum) > 0) return;
    refs.remove(hash);
    used -= blobSizes.getOrDefault(hash, 0L);
    dropBlob(hash);
  }

  private void dropBlob(String hash) {
    blobs.deleteByteArray(hash);
    blobSizes.remove(hash);
    byte[] raw = cache.remove(hash);
    if (raw != null) cached -= raw.length;
  }

  private Coll get(String name) {
    Coll c = collections.get(name);
    if (c == null) throw new IllegalArgumentException("No collection named " + name);
    return c;
  }

  private String checkNew(String name) {
    String n = name == null ? "" : name.trim();
    // new names (typed or from an imported bundle): no markup or control characters either
    if (!validName(n) || !n.matches("[^<>\\p{Cntrl}]+")) throw new IllegalArgumentException("Collection name must be 1-64 characters, without < > or control characters");
    if (collections.containsKey(n)) throw new IllegalArgumentException("Collection exists: " + n);
    return n;
  }

  /** Load-time check: kept as loose as before, a stricter one would drop existing collections. */
  private static boolean validName(String n) {
    return !n.isEmpty() && n.length() <= 64 && n.equals(n.trim());
  }

  private static boolean sameRequest(Replay.Exchange a, Replay.Exchange b) {
    return a.port() == b.port()
        && a.method().equals(b.method())
        && a.scheme().equalsIgnoreCase(b.scheme())
        && a.host().equalsIgnoreCase(b.host())
        && a.path().equals(b.path())
        && a.requestBodyHash().equals(b.requestBodyHash());
  }

  /** Montoya: attach a fresh child, then use the instance Burp hands back. */
  private static PersistedObject child(PersistedObject parent, String key) {
    PersistedObject c = parent.getChildObject(key);
    if (c != null) return c;
    parent.setChildObject(key, PersistedObject.persistedObject());
    return parent.getChildObject(key);
  }

  /** Returns {status line, Content-Type value} from the response head; garbage yields "". */
  private static String[] head(byte[] raw) {
    String text =
        new String(raw, 0, Math.min(raw.length, 65536), StandardCharsets.ISO_8859_1);
    String[] lines = text.split("\r?\n", -1);
    String type = "";
    for (int i = 1; i < lines.length && !lines[i].isEmpty(); i++) {
      int colon = lines[i].indexOf(':');
      if (colon > 0 && lines[i].substring(0, colon).trim().equalsIgnoreCase("content-type")) {
        type = lines[i].substring(colon + 1).trim();
        break;
      }
    }
    return new String[] {lines[0], type};
  }

  private static int status(String statusLine) {
    String[] parts = statusLine.split(" ", 3);
    if (parts.length < 2 || !parts[0].startsWith("HTTP/")) return 0;
    try {
      int s = Integer.parseInt(parts[1].trim());
      return s >= 100 && s <= 999 ? s : 0;
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  static String sha256(byte[] b) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] gzip(byte[] raw) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 4 + 64);
    try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
      gz.write(raw);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out.toByteArray();
  }
}
