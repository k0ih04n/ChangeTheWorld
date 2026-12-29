package changetheworld;

import burp.api.montoya.core.ToolType;
import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Offline module: serves recorded exchanges of the active collection. Only hosts present in the
 * collection are affected, so Strict mode never blocks unrelated traffic.
 */
public final class Replayer {
  public static final List<String> DEFAULT_IGNORED =
      List.of("_", "_t", "cb", "cachebust", "nocache", "timestamp", "ts");
  private static final Gson JSON =
      new GsonBuilder().setStrictness(Strictness.STRICT).setPrettyPrinting().create();
  private static final int MAX_MISSING = 500;

  public record Config(
      int schemaVersion,
      Replay.Mode mode,
      String collection,
      List<String> tools,
      boolean recordMisses,
      List<String> ignoredParams) {
    public static final int SCHEMA_VERSION = 1;

    public Config {
      if (schemaVersion != SCHEMA_VERSION)
        throw new IllegalArgumentException("Unsupported replay schema");
      mode = Objects.requireNonNullElse(mode, Replay.Mode.OFF);
      collection = Objects.requireNonNullElse(collection, "").trim();
      if (collection.isEmpty()) collection = "Default";
      Set<String> scope = new LinkedHashSet<>();
      for (String tool : tools == null ? List.of(ToolType.PROXY.name()) : tools)
        scope.add(ToolType.valueOf(tool).name());
      tools = List.copyOf(scope);
      ignoredParams =
          ignoredParams == null
              ? DEFAULT_IGNORED
              : ignoredParams.stream().map(String::trim).filter(s -> !s.isEmpty()).distinct()
                  .limit(64).toList();
    }

    public static Config empty() {
      return new Config(SCHEMA_VERSION, Replay.Mode.OFF, "Default", null, true, null);
    }

    public Config with(Replay.Mode mode, String collection, List<String> tools,
        boolean recordMisses, List<String> ignoredParams) {
      return new Config(SCHEMA_VERSION, mode, collection, tools, recordMisses, ignoredParams);
    }

    public String toJson() {
      return JSON.toJson(this);
    }

    public static Config fromJson(String json) {
      if (json == null || json.length() > 1024 * 1024)
        throw new IllegalArgumentException("Invalid replay configuration size");
      try {
        Config result = JSON.fromJson(json, Config.class);
        if (result == null) throw new IllegalArgumentException("Empty replay configuration");
        return result;
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("Invalid replay configuration JSON", e);
      }
    }
  }

  /** What the request stage should do. */
  public sealed interface Decision {}

  public record Hit(Replay.Exchange exchange, byte[] raw) implements Decision {}

  /** Strict miss on a recorded host: answer locally, never reach the network. */
  public record Blocked(String url) implements Decision {}

  /** Hybrid miss on a recorded host: go upstream and record the response if enabled. */
  public record Fetch(boolean record, Capture capture) implements Decision {
    public Fetch(boolean record) { this(record, null); }
  }

  record Capture(String collectionId, ProxyImport.Filter filter, boolean allowNewOrigins) {}

  public record Missing(String method, String url, int count, long lastSeen) {}

  private record Snapshot(
      Config config, Map<String, List<Replay.Exchange>> index, Set<String> origins,
      List<Replay.Exchange> exchanges, Capture capture) {}

  private volatile ReplayStore store;
  private volatile Config strictStartup;
  private final Executor background;
  private final java.util.function.Predicate<String> inScope;
  private final Map<String, java.util.concurrent.atomic.LongAdder> served =
      new java.util.concurrent.ConcurrentHashMap<>();
  private final AtomicReference<Snapshot> snapshot = new AtomicReference<>();
  private final LinkedHashMap<String, Missing> missing = new LinkedHashMap<>();
  private final AtomicLong version = new AtomicLong();

  /** @param store null when project persistence is unavailable (module stays inert) */
  public Replayer(ReplayStore store, Executor background) {
    this(store, background, url -> false);
  }

  /** @param inScope Burp Target scope; Record mode also captures in-scope hosts not yet recorded */
  public Replayer(ReplayStore store, Executor background,
      java.util.function.Predicate<String> inScope) {
    this.store = store;
    this.background = background;
    this.inScope = inScope;
    snapshot.set(new Snapshot(Config.empty(), Map.of(), Set.of(), List.of(), null));
  }

  public ReplayStore store() {
    return store;
  }

  void attachStore(ReplayStore persisted) {
    store = persisted;
  }

  /** Installed before the HTTP handler is registered. The index is still absent at this point. */
  void guardStrictStartup(Config saved) {
    if (saved.mode() == Replay.Mode.STRICT) strictStartup = saved;
  }

  public Config config() {
    return snapshot.get().config;
  }

  /** Increments whenever the index or missing list changes; the UI polls it. */
  public long version() {
    return version.get();
  }

  /** Activates a configuration and rebuilds the index. Call off the EDT. */
  public synchronized void update(Config config) { // I/O and recording threads both rebuild
    List<Replay.Exchange> exchanges = List.of();
    if (store != null && store.collections().contains(config.collection()))
      exchanges = store.exchanges(config.collection());
    Map<String, List<Replay.Exchange>> index = new HashMap<>();
    Set<String> origins = new HashSet<>();
    for (Replay.Exchange e : exchanges) {
      index.computeIfAbsent(
              key(e.method(), e.scheme(), e.host(), e.port(), e.path(), config.ignoredParams()),
              k -> new ArrayList<>())
          .add(e);
      origins.add(origin(e.scheme(), e.host(), e.port()));
    }
    // Newest first so a lookup without a body match takes the latest recording.
    index.values().forEach(list -> list.sort(
        Comparator.comparingLong(Replay.Exchange::recordedAt).reversed()));
    Capture capture = null;
    if (config.mode() == Replay.Mode.HYBRID && store != null) {
      String collectionId = store.recordingId(config.collection());
      if (collectionId != null) {
        RecordingFilter filter = store.recordingFilter(config.collection());
        capture = new Capture(collectionId, filter.compile(), filter.allowNewOrigins());
      }
    }
    snapshot.set(new Snapshot(config, Map.copyOf(index), Set.copyOf(origins), List.copyOf(exchanges), capture));
    // A failed store load cannot turn a saved Strict mode into network passthrough.
    if (store != null || config.mode() != Replay.Mode.STRICT) strictStartup = null;
    version.incrementAndGet();
  }

  /** The active collection as of the last index build; lock-free, safe on the EDT. */
  public List<Replay.Exchange> exchanges() {
    return snapshot.get().exchanges();
  }

  record CollectionView(String name, List<Replay.Exchange> exchanges) {}

  CollectionView collectionView() {
    Snapshot current = snapshot.get();
    return new CollectionView(current.config().collection(), current.exchanges());
  }

  /** Re-reads the active collection after imports, deletes or recordings. Call off the EDT. */
  public synchronized void reindex() { // reads config() under the lock so it cannot undo an update
    update(config());
  }

  public Decision decide(Rule.Request request, ToolType tool, Supplier<byte[]> body) {
    Config loading = strictStartup;
    if (loading != null && tool != null && loading.tools().contains(tool.name()))
      return new Blocked(request.safeUrl());
    Snapshot current = snapshot.get();
    Config config = current.config;
    if (config.mode() == Replay.Mode.OFF || store == null || tool == null
        || !config.tools().contains(tool.name()))
      return null;
    boolean known = current.origins.contains(origin(request.protocol(), request.host(), request.port()));
    if (config.mode() == Replay.Mode.RECORD) {
      if (known) return new Fetch(true);
      try {
        return inScope.test(request.protocol() + "://" + request.host() + ":" + request.port()
            + request.path()) ? new Fetch(true) : null;
      } catch (RuntimeException e) {
        return null;
      }
    }
    if (!known) {
      Capture capture = current.capture;
      return config.mode() == Replay.Mode.HYBRID && config.recordMisses() && capture != null
          && capture.allowNewOrigins() ? new Fetch(true, capture) : null;
    }
    String method = request.method().toUpperCase(Locale.ROOT);
    String lookup = method.equals("HEAD") ? "GET" : method;
    List<Replay.Exchange> candidates =
        current.index.get(
            key(lookup, request.protocol(), request.host(), request.port(), request.path(),
                config.ignoredParams()));
    if (candidates == null && method.equals("HEAD"))
      candidates = current.index.get(
          key("HEAD", request.protocol(), request.host(), request.port(), request.path(),
              config.ignoredParams()));
    if (candidates != null) {
      Replay.Exchange chosen = candidates.getFirst();
      if (candidates.size() > 1) {
        String hash = sha256(body.get());
        chosen = candidates.stream().filter(e -> e.requestBodyHash().equals(hash)).findFirst()
            .orElse(chosen);
      }
      byte[] raw = store.response(chosen.responseHash());
      if (raw != null) {
        served.computeIfAbsent(chosen.id(), id -> new java.util.concurrent.atomic.LongAdder())
            .increment();
        version.incrementAndGet();
        return new Hit(chosen, raw);
      }
    }
    if (config.mode() == Replay.Mode.STRICT) {
      String url = request.safeUrl();
      synchronized (missing) {
        Missing old = missing.remove(method + " " + url);
        missing.put(method + " " + url, new Missing(method, url,
            old == null ? 1 : old.count() + 1, System.currentTimeMillis()));
        if (missing.size() > MAX_MISSING) missing.remove(missing.keySet().iterator().next());
      }
      version.incrementAndGet();
      return new Blocked(url);
    }
    return new Fetch(config.recordMisses(), current.capture);
  }

  /** Queued recordings hold their bytes: past this backlog new ones are dropped and counted. */
  static final long MAX_QUEUED_BYTES = 64L << 20;
  private final java.util.concurrent.atomic.AtomicLong queuedBytes = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicInteger dropped = new java.util.concurrent.atomic.AtomicInteger();

  /** Records an upstream response in the background; bounded by the store quota and backlog. */
  public void record(Rule.Request request, byte[] requestBody, byte[] rawResponse,
      Diagnostics diagnostics) {
    record(request, requestBody, rawResponse, diagnostics, null);
  }

  void record(Rule.Request request, byte[] requestBody, byte[] rawResponse,
      Diagnostics diagnostics, Capture capture) {
    String collection = config().collection();
    long size = (long) requestBody.length + rawResponse.length;
    if (queuedBytes.addAndGet(size) > MAX_QUEUED_BYTES) {
      queuedBytes.addAndGet(-size);
      dropped.incrementAndGet();
      return;
    }
    try {
    background.execute(
        () -> {
          try {
            int lost = dropped.getAndSet(0);
            if (lost > 0)
              diagnostics.message(lost + " responses not recorded: recording backlog over 64 MiB", true);
            Replay.Draft draft = new Replay.Draft(request.method(), request.protocol(),
                request.host(), request.port(), request.path(), requestBody, rawResponse,
                "record");
            if (capture == null) {
              // Record mode may start from an empty project.
              store.createIfAbsent(collection);
              store.add(collection, draft);
              if (config().collection().equals(collection)) reindex();
            } else if (store.addRecording(capture.collectionId(), draft)
                && capture.collectionId().equals(store.recordingId(config().collection()))) {
              reindex();
            }
          } catch (Replay.QuotaExceeded e) {
            diagnostics.message("Offline storage full; response not recorded: " + e.getMessage(), true);
          } catch (RuntimeException e) {
            diagnostics.message(
                "Recording failed (" + e.getClass().getSimpleName() + ")", true);
          } finally {
            queuedBytes.addAndGet(-size);
          }
        });
    } catch (java.util.concurrent.RejectedExecutionException e) {
      queuedBytes.addAndGet(-size); // unloading
    }
  }

  /** How often a recording was served this session (coverage). */
  public long served(String exchangeId) {
    var count = served.get(exchangeId);
    return count == null ? 0 : count.sum();
  }

  public List<Missing> missing() {
    synchronized (missing) {
      List<Missing> list = new ArrayList<>(missing.values());
      Collections.reverse(list);
      return list;
    }
  }

  public void clearMissing() {
    synchronized (missing) {
      missing.clear();
    }
    version.incrementAndGet();
  }

  /** Hosts of the active collection, for offline DNS pinning. */
  public Set<String> hosts() {
    Set<String> hosts = new TreeSet<>();
    snapshot.get().index.values().forEach(list -> list.forEach(e -> hosts.add(e.host())));
    return hosts;
  }

  static String origin(String scheme, String host, int port) {
    return scheme.toLowerCase(Locale.ROOT) + "://" + host.toLowerCase(Locale.ROOT) + ":" + port;
  }

  /** Method + origin + path + query with ignored parameters removed and the rest sorted. */
  static String key(String method, String scheme, String host, int port, String path,
      List<String> ignored) {
    int q = path.indexOf('?');
    String base = q < 0 ? path : path.substring(0, q);
    int hash = base.indexOf('#');
    if (hash >= 0) base = base.substring(0, hash);
    List<String> params = new ArrayList<>();
    if (q >= 0)
      for (String pair : path.substring(q + 1).split("&")) {
        if (pair.isEmpty()) continue;
        int eq = pair.indexOf('=');
        if (!ignored.contains(eq < 0 ? pair : pair.substring(0, eq))) params.add(pair);
      }
    Collections.sort(params);
    return method.toUpperCase(Locale.ROOT) + " " + origin(scheme, host, port) + base
        + (params.isEmpty() ? "" : "?" + String.join("&", params));
  }

  static String sha256(byte[] data) {
    if (data == null || data.length == 0) return "";
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** "Offline: no recording for …" local answer used in Strict mode. */
  static Content.Response blocked(String method, String url) {
    byte[] body = ("ChangeTheWorld offline (Strict): no recorded response for " + method + " "
        + url + "\nImport it from Proxy history or switch the collection to Hybrid.\n")
        .getBytes(StandardCharsets.UTF_8);
    if (method.equalsIgnoreCase("HEAD")) body = new byte[0];
    return new Content.Response(504, "Gateway Timeout",
        List.of(new Content.Header("Content-Type", "text/plain; charset=utf-8"),
            new Content.Header("Cache-Control", "no-store"),
            new Content.Header("X-CTW-Offline", "miss"),
            new Content.Header("Content-Length", Integer.toString(
                method.equalsIgnoreCase("HEAD") ? 0 : body.length))),
        body);
  }

  /**
   * Recordings keep upstream bytes; a chunked body is decoded at serve time so the spoofed
   * message has a plain Content-Length. Anything unparsable is served unchanged.
   */
  static byte[] normalize(byte[] raw) {
    int end = indexOf(raw, new byte[] {'\r', '\n', '\r', '\n'}, 0);
    if (end < 0) return raw;
    String head = new String(raw, 0, end, StandardCharsets.ISO_8859_1);
    String[] lines = head.split("\r\n");
    boolean chunked = false;
    for (int i = 1; i < lines.length; i++) {
      String l = lines[i].toLowerCase(Locale.ROOT);
      if (l.startsWith("transfer-encoding:") && l.contains("chunked")) chunked = true;
    }
    if (!chunked) return raw;
    try {
      var body = new java.io.ByteArrayOutputStream();
      int pos = end + 4;
      while (true) {
        int lineEnd = indexOf(raw, new byte[] {'\r', '\n'}, pos);
        if (lineEnd < 0) return raw;
        String size = new String(raw, pos, lineEnd - pos, StandardCharsets.ISO_8859_1);
        int semi = size.indexOf(';');
        int n = Integer.parseInt((semi < 0 ? size : size.substring(0, semi)).trim(), 16);
        pos = lineEnd + 2;
        if (n == 0) break;
        if (n < 0 || pos + n > raw.length) return raw;
        body.write(raw, pos, n);
        pos += n + 2;
      }
      StringBuilder out = new StringBuilder(lines[0]).append("\r\n");
      for (int i = 1; i < lines.length; i++) {
        String l = lines[i].toLowerCase(Locale.ROOT);
        if (!l.startsWith("transfer-encoding:") && !l.startsWith("content-length:"))
          out.append(lines[i]).append("\r\n");
      }
      out.append("Content-Length: ").append(body.size()).append("\r\n\r\n");
      byte[] h = out.toString().getBytes(StandardCharsets.ISO_8859_1), b = body.toByteArray();
      byte[] result = Arrays.copyOf(h, h.length + b.length);
      System.arraycopy(b, 0, result, h.length, b.length);
      return result;
    } catch (RuntimeException e) {
      return raw;
    }
  }

  private static int indexOf(byte[] data, byte[] needle, int from) {
    outer:
    for (int i = from; i <= data.length - needle.length; i++) {
      for (int j = 0; j < needle.length; j++) if (data[i + j] != needle[j]) continue outer;
      return i;
    }
    return -1;
  }
}
