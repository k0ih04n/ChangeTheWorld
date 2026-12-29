package changetheworld;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/** Bounded Proxy history selection. Called on the workspace worker, never on the EDT. */
final class ProxyImport {
  static final int MAX_ITEMS = ReplayImport.MAX_HAR_ENTRIES;
  private static final int BODY_LIMIT = MatchInput.MAX_BODY_BYTES;
  private static final long REGEX_BUDGET_NANOS = 50_000_000L;
  private static final Gson JSON = new Gson();

  enum Field {
    HOST("Request host"), URL("Request URL"), PATH("Request path/query"), METHOD("Request method"),
    REQUEST_HEADER("Request header"), QUERY_PARAM("Query parameter"), COOKIE("Request cookie"),
    REQUEST_BODY("Request body"), RESPONSE_STATUS("Response status"),
    CONTENT_TYPE("Response Content-Type"), RESPONSE_HEADER("Response header"), RESPONSE_BODY("Response body");
    private final String label;
    Field(String label) { this.label = label; }
    boolean named() {
      return this == REQUEST_HEADER || this == RESPONSE_HEADER || this == QUERY_PARAM || this == COOKIE;
    }
    @Override public String toString() { return label; }
  }

  enum Policy {
    PREFER_SUCCESS("Prefer 2xx with body"), NEWEST("Newest matching response"),
    OLDEST("Oldest matching response"), MANUAL("Select manually");
    private final String label;
    Policy(String label) { this.label = label; }
    @Override public String toString() { return label; }
  }

  record Rule(Field field, String name, MatchCondition.Operator operator, String value, boolean negate) {
    Rule {
      Objects.requireNonNull(field, "Rule field");
      Objects.requireNonNull(operator, "Rule operator");
      name = Objects.requireNonNullElse(name, "").trim();
      value = Objects.requireNonNullElse(value, "");
      if (field.named() && name.isEmpty()) throw new IllegalArgumentException("Header/parameter name is required");
      if (name.length() > 256 || value.length() > 4096) throw new IllegalArgumentException("Import rule too long");
    }
  }

  record Options(List<Rule> rules, boolean matchAny, Policy policy, boolean keepExisting,
      boolean inScopeOnly, boolean staticAssets, boolean includeHtml) {
    Options(List<Rule> rules, boolean matchAny, Policy policy, boolean keepExisting, boolean inScopeOnly) {
      this(rules, matchAny, policy, keepExisting, inScopeOnly, false, false);
    }
    Options {
      rules = List.copyOf(Objects.requireNonNull(rules, "Import rules"));
      Objects.requireNonNull(policy, "Duplicate policy");
      if (rules.size() > 32) throw new IllegalArgumentException("At most 32 import rules");
    }
    static Options defaults() {
      return new Options(List.of(), false, Policy.PREFER_SUCCESS, true, false);
    }
    String toJson() {
      var root = new com.google.gson.JsonObject();
      root.addProperty("schema", 1);
      root.add("options", JSON.toJsonTree(this));
      return JSON.toJson(root);
    }
    static Options fromJson(String json) {
      var root = JsonParser.parseString(json).getAsJsonObject();
      if (!root.has("schema") || root.get("schema").getAsInt() != 1)
        throw new IllegalArgumentException("Unsupported Proxy import settings schema");
      return Objects.requireNonNull(JSON.fromJson(root.get("options"), Options.class), "Import settings");
    }
  }

  record Key(String method, String scheme, String host, int port, String path, String bodyHash) {
    Key {
      scheme = scheme.toLowerCase(Locale.ROOT);
      host = host.toLowerCase(Locale.ROOT);
    }
    static Key of(Replay.Exchange exchange) {
      return new Key(exchange.method(), exchange.scheme(), exchange.host(), exchange.port(),
          exchange.path(), exchange.requestBodyHash());
    }
  }

  record Candidate(int id, Instant time, HttpRequest request, HttpResponse response, Key key) {
    Replay.Draft draft() {
      ByteArray raw = response.toByteArray();
      if (raw.length() > ReplayStore.MAX_RESPONSE)
        throw new IllegalArgumentException("Response larger than 32 MiB");
      return new Replay.Draft(key.method(), key.scheme(), key.host(), key.port(), key.path(),
          request.body().getBytes(), raw.getBytes(), "history");
    }
    int quality() {
      boolean success = response.statusCode() >= 200 && response.statusCode() < 300;
      return success ? response.body().length() > 0 ? 2 : 1 : 0;
    }
  }

  record Preview(List<Candidate> matches, Set<Integer> selectedIds, Set<Key> existingKeys,
      int scanned, int filtered, int unusable, int regexTimeouts, boolean capped) {
    Preview {
      matches = List.copyOf(matches);
      selectedIds = Set.copyOf(selectedIds);
      existingKeys = Set.copyOf(existingKeys);
    }
  }

  record ImportResult(int added, int kept, int skipped, String stopped) {}
  record ScanProgress(int scanned, int matched, int filtered, int unusable, int regexTimeouts) {}
  record WriteProgress(int processed, int total, int added, int kept, int skipped) {}

  static ImportResult writeSelection(ReplayStore store, String collection, List<Candidate> selected,
      boolean keepExisting, BooleanSupplier cancelled) {
    return writeSelection(store, collection, selected, keepExisting, cancelled, progress -> {});
  }

  static ImportResult writeSelection(ReplayStore store, String collection, List<Candidate> selected,
      boolean keepExisting, BooleanSupplier cancelled, Consumer<WriteProgress> progress) {
    progress.accept(new WriteProgress(0, selected.size(), 0, 0, 0));
    if (cancelled.getAsBoolean()) return new ImportResult(0, 0, 0, "cancelled");
    Set<Key> unique = new HashSet<>();
    for (Candidate candidate : selected)
      if (!unique.add(candidate.key())) throw new IllegalArgumentException("Choose one response per request");
    store.createIfAbsent(collection);
    int added = 0, kept = 0, skipped = 0;
    boolean snapshot = false;
    Set<Key> existing = new HashSet<>();
    if (keepExisting) store.exchanges(collection).forEach(e -> existing.add(Key.of(e)));
    // Preview is newest-first, but replay falls back to the most recently stored recording.
    List<Candidate> ordered = selected.stream().sorted(
        Comparator.comparing(Candidate::time).thenComparingInt(Candidate::id)).toList();
    for (Candidate candidate : ordered) {
      if (cancelled.getAsBoolean()) return new ImportResult(added, kept, skipped, "cancelled");
      try {
        if (keepExisting && existing.contains(candidate.key())) { kept++; continue; }
        Replay.Draft draft;
        try { draft = candidate.draft(); }
        catch (RuntimeException unusable) { skipped++; continue; }
        if (cancelled.getAsBoolean()) return new ImportResult(added, kept, skipped, "cancelled");
        if (!snapshot) {
          // Abort on snapshot failure rather than overwrite recordings without the promised undo point.
          if (store.count(collection) > 0) store.snapshot(collection, "Before Proxy history import", true);
          snapshot = true;
        }
        if (cancelled.getAsBoolean()) return new ImportResult(added, kept, skipped, "cancelled");
        try {
          if (store.add(collection, draft, keepExisting) == null) kept++;
          else added++;
        } catch (Replay.QuotaExceeded full) {
          return new ImportResult(added, kept, skipped, "storage full");
        } catch (RuntimeException unusable) { skipped++; }
      } finally {
        progress.accept(new WriteProgress(added + kept + skipped, selected.size(), added, kept, skipped));
      }
    }
    return new ImportResult(added, kept, skipped, null);
  }

  static final class Filter {
    private final List<Compiled> rules;
    private final boolean any, assets, html;

    Filter(List<Rule> rules, boolean any, boolean assets, boolean html) {
      this.rules = rules.stream().map(rule -> new Compiled(rule,
          rule.operator() == MatchCondition.Operator.REGEX ? Pattern.compile(rule.value()) : null)).toList();
      this.any = any;
      this.assets = assets;
      this.html = html;
    }

    boolean restricted() { return assets || !rules.isEmpty(); }

    boolean matches(HttpRequest request, HttpResponse response) {
      return matches(new Input(request, response));
    }

    FilterCheck recordingMatch(HttpRequest request, HttpResponse response) {
      Input input = new Input(request, response);
      input.regexDeadline = System.nanoTime() + REGEX_BUDGET_NANOS;
      boolean matched = matches(input);
      return new FilterCheck(matched, input.regexTimedOut);
    }

    FilterCheck couldRecord(changetheworld.Rule.Request request) {
      if (rules.isEmpty()) return new FilterCheck(true, false);
      long deadline = System.nanoTime() + REGEX_BUDGET_NANOS;
      boolean pendingResponse = false;
      boolean timedOut = false;
      for (Compiled rule : rules) {
        String value = switch (rule.rule().field()) {
          case HOST -> request.host();
          case PATH -> request.path();
          case METHOD -> request.method();
          default -> null;
        };
        if (value == null) {
          pendingResponse = true;
          continue;
        }
        boolean matched = false;
        try {
          matched = rule.matches(List.of(value), deadline);
        } catch (TimedCharSequence.Timeout | StackOverflowError timeout) {
          timedOut = true;
        }
        if (matched == any) return new FilterCheck(any, timedOut);
      }
      return new FilterCheck(!any || pendingResponse, timedOut);
    }

    private boolean matches(Input input) {
      if (assets && !staticAsset(input.response.headerValue("Content-Type"), html)) return false;
      if (rules.isEmpty()) return true;
      return any ? rules.stream().anyMatch(r -> r.matches(input))
          : rules.stream().allMatch(r -> r.matches(input));
    }
  }

  record FilterCheck(boolean matched, boolean timedOut) {}

  private static final Set<String> ASSET_TYPES = Set.of("text/css", "text/javascript",
      "application/javascript", "application/x-javascript", "application/ecmascript", "text/ecmascript",
      "application/vnd.ms-fontobject", "application/wasm");

  static boolean staticAsset(String contentType, boolean html) {
    String mime = Objects.requireNonNullElse(contentType, "").split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    return ASSET_TYPES.contains(mime) || mime.startsWith("image/") || mime.startsWith("font/")
        || mime.startsWith("application/font-") || mime.startsWith("application/x-font-")
        || (html && (mime.equals("text/html") || mime.equals("application/xhtml+xml")));
  }

  private record Compiled(Rule rule, Pattern pattern) {
    boolean matches(Input input) {
      try {
        List<String> values = input.values(rule.field(), rule.name());
        // Import charges time after reading potentially expensive bodies. Live filters share one deadline.
        long deadline = input.regexDeadline != 0 ? input.regexDeadline
            : System.nanoTime() + REGEX_BUDGET_NANOS;
        return matches(values, deadline);
      } catch (TimedCharSequence.Timeout | StackOverflowError timeout) {
        input.regexTimedOut = true;
        return false; // A timeout must not become a match through NOT.
      } catch (IOException | RuntimeException unavailable) {
        // Missing native data and unsupported encodings never pass via NOT.
        return false;
      }
    }

    private boolean matches(List<String> values, long deadline) {
      boolean hit = switch (rule.operator()) {
        case EXISTS -> rule.field() == Field.REQUEST_BODY || rule.field() == Field.RESPONSE_BODY
            ? values.stream().anyMatch(value -> !value.isEmpty()) : !values.isEmpty();
        case EQUALS -> values.stream().anyMatch(rule.value()::equals);
        case CONTAINS -> values.stream().anyMatch(value -> value.contains(rule.value()));
        case REGEX -> values.stream().anyMatch(value ->
            pattern.matcher(new TimedCharSequence(value, deadline)).find());
      };
      return rule.negate() != hit;
    }
  }

  static Preview collect(MontoyaApi api, Options options, List<Replay.Exchange> existing,
      BooleanSupplier cancelled) {
    return collect(api, options, existing, cancelled, progress -> {});
  }

  static Preview collect(MontoyaApi api, Options options, List<Replay.Exchange> existing,
      BooleanSupplier cancelled, Consumer<ScanProgress> progress) {
    Filter filter = new Filter(options.rules(), options.matchAny(), options.staticAssets(), options.includeHtml());
    List<Candidate> matched = new ArrayList<>();
    int[] counts = new int[4]; // scanned, filtered, unusable, items with regex timeouts
    boolean[] capped = {false};
    progress.accept(new ScanProgress(0, 0, 0, 0, 0));
    // Filter inside Burp so the complete history is never copied into a Java list.
    api.proxy().history(item -> {
      if (cancelled.getAsBoolean()) return false;
      if (matched.size() >= MAX_ITEMS) { capped[0] = true; return false; }
      counts[0]++;
      try {
        HttpRequest request = item.finalRequest();
        HttpResponse response = item.originalResponse();
        if (request == null || request.httpService() == null || response == null
            || request.body().length() > ReplayStore.MAX_RESPONSE
            || response.body().length() > ReplayStore.MAX_RESPONSE) {
          counts[2]++;
          return false;
        }
        Input input = new Input(request, response);
        boolean accepted = (!options.inScopeOnly() || api.scope().isInScope(request.url()))
            && filter.matches(input);
        if (input.regexTimedOut) counts[3]++;
        if (!accepted) {
          if (!input.regexTimedOut) counts[1]++;
          return false;
        }
        var service = request.httpService();
        var body = request.body();
        Key key = new Key(request.method(), service.secure() ? "https" : "http", service.host(),
            service.port(), request.path(), body.length() == 0 ? "" : ReplayStore.sha256(body.getBytes()));
        Instant time = item.time() == null ? Instant.EPOCH : item.time().toInstant();
        matched.add(new Candidate(item.id(), time, request, response, key));
        return true;
      } catch (RuntimeException badItem) {
        counts[2]++;
        return false;
      } finally {
        progress.accept(new ScanProgress(counts[0], matched.size(), counts[1], counts[2], counts[3]));
      }
    });
    if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
    Set<Key> existingKeys = new HashSet<>();
    existing.forEach(exchange -> existingKeys.add(Key.of(exchange)));
    Comparator<Candidate> byTime = Comparator.comparing(Candidate::time).thenComparingInt(Candidate::id);
    Comparator<Candidate> preferred = options.policy() == Policy.PREFER_SUCCESS
        ? Comparator.comparingInt(Candidate::quality).thenComparing(byTime) : byTime;
    Map<Key, Candidate> winners = new HashMap<>();
    if (options.policy() != Policy.MANUAL) {
      for (Candidate candidate : matched) {
        if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
        if (options.keepExisting() && existingKeys.contains(candidate.key())) continue;
        winners.merge(candidate.key(), candidate, (a, b) ->
            (options.policy() == Policy.OLDEST ? preferred.compare(a, b) <= 0 : preferred.compare(a, b) >= 0)
                ? a : b);
      }
    }
    Set<Integer> selected = new HashSet<>();
    winners.values().forEach(candidate -> selected.add(candidate.id()));
    matched.sort(byTime.reversed());
    return new Preview(matched, selected, existingKeys, counts[0], counts[1], counts[2], counts[3], capped[0]);
  }

  private static final class Input {
    final HttpRequest request;
    final HttpResponse response;
    final MatchInput requestInput;
    boolean regexTimedOut;
    long regexDeadline;
    private String responseBody;

    Input(HttpRequest request, HttpResponse response) {
      this.request = request;
      this.response = response;
      requestInput = new MatchInput(ResponseOverrides.request(request), request);
    }

    List<String> values(Field field, String name) throws IOException {
      return switch (field) {
        case HOST -> List.of(request.httpService().host());
        case URL -> List.of(request.url());
        case PATH -> List.of(request.path());
        case METHOD -> List.of(request.method());
        case RESPONSE_STATUS -> List.of(Short.toString(response.statusCode()));
        case CONTENT_TYPE -> optional(response.headerValue("Content-Type"));
        case RESPONSE_HEADER -> response.headers().stream().filter(h -> h.name().equalsIgnoreCase(name))
            .map(h -> h.value()).toList();
        case RESPONSE_BODY -> {
          if (responseBody == null) responseBody = responseText(response);
          yield List.of(responseBody);
        }
        default -> {
          MatchCondition.Field requestField = switch (field) {
            case QUERY_PARAM -> MatchCondition.Field.QUERY_PARAM;
            case REQUEST_HEADER -> MatchCondition.Field.HEADER;
            case COOKIE -> MatchCondition.Field.COOKIE;
            default -> MatchCondition.Field.BODY;
          };
          var values = requestInput.values(requestField, name);
          if (!values.available() || values.failed()) throw new IOException("Request data unavailable");
          yield values.values();
        }
      };
    }
  }

  private static List<String> optional(String value) { return value == null ? List.of() : List.of(value); }

  private static String responseText(HttpResponse response) throws IOException {
    ByteArray body = response.body();
    String encoding = Objects.requireNonNullElse(response.headerValue("Content-Encoding"), "")
        .trim().toLowerCase(Locale.ROOT);
    byte[] bytes;
    if (encoding.isEmpty() || encoding.equals("identity")) {
      bytes = body.length() > BODY_LIMIT ? body.subArray(0, BODY_LIMIT).getBytes() : body.getBytes();
    } else {
      try (InputStream input = switch (encoding) {
        case "gzip", "x-gzip" -> new GZIPInputStream(new ByteArrayInputStream(body.getBytes()));
        case "deflate" -> new InflaterInputStream(new ByteArrayInputStream(body.getBytes()));
        default -> throw new IOException("Unsupported body encoding");
      }) {
        bytes = input.readNBytes(BODY_LIMIT);
      }
    }
    return new String(bytes, 0, Math.min(bytes.length, BODY_LIMIT), StandardCharsets.UTF_8);
  }
}
