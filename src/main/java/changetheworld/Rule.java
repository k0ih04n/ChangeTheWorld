package changetheworld;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Immutable persisted rule with precompiled request matching. */
public record Rule(
    UUID id,
    boolean enabled,
    String name,
    String protocol,
    String host,
    HostMode hostMode,
    String ports,
    String methods,
    String path,
    PathMode pathMode,
    boolean matchQuery,
    List<MatchCondition> conditions,
    boolean inScopeOnly,
    OverrideType type,
    String content,
    String file,
    String contentType,
    boolean noCache,
    ExecutionMode executionMode,
    int responseStatus,
    String responseHeaders,
    ResponseMode responseMode,
    List<ResponseTransform> responseTransforms) {
  private static final long REGEX_BUDGET_NANOS = 50_000_000L;
  private static final String METHOD_TOKEN = "[!#$%&'*+.^_`|~0-9A-Z-]+";

  public enum HostMode { EXACT, WILDCARD, REGEX }
  public enum PathMode { EXACT, PREFIX, GLOB, REGEX }

  /** Temporary UI compatibility until the schema-3 editor is built. */
  public enum MatchMode { EXACT, REGEX }

  public enum ExecutionMode {
    UPSTREAM_RESPONSE("Replace upstream response"),
    IMMEDIATE("Respond immediately");
    private final String label;
    ExecutionMode(String label) { this.label = label; }
    @Override public String toString() { return label; }
  }

  public enum ResponseMode { FULL, MATCH_REPLACE }

  public boolean mockFullResponse() { return responseMode == ResponseMode.FULL; }

  public Rule(UUID id, boolean enabled, String name, String protocol, String host, HostMode hostMode,
      String ports, String methods, String path, PathMode pathMode, boolean matchQuery,
      List<MatchCondition> conditions, boolean inScopeOnly, OverrideType type, String content,
      String file, String contentType, boolean noCache, ExecutionMode executionMode,
      int responseStatus, String responseHeaders) {
    this(id, enabled, name, protocol, host, hostMode, ports, methods, path, pathMode, matchQuery,
        conditions, inScopeOnly, type, content, file, contentType, noCache, executionMode,
        responseStatus, responseHeaders, ResponseMode.FULL, List.of());
  }

  public enum OverrideType { INLINE_BODY, LOCAL_FILE, RAW_HTTP_RESPONSE }

  /** Schema-1/UI constructor; maps the old single-value scope to schema 3. */
  public Rule(
      UUID id, boolean enabled, String name, String protocol, String host, int port,
      String method, String path, boolean matchQuery, MatchMode mode, OverrideType type,
      String content, String file, String contentType, boolean noCache) {
    this(
        id, enabled, name, protocol, host,
        mode == MatchMode.REGEX ? HostMode.REGEX : HostMode.EXACT,
        Integer.toString(port), method, path,
        mode == MatchMode.REGEX ? PathMode.REGEX : PathMode.EXACT,
        matchQuery, List.of(), false, type, content, file, contentType, noCache,
        ExecutionMode.UPSTREAM_RESPONSE, 200, "");
  }

  /** Schema-2/UI constructor retaining execution metadata. */
  public Rule(
      UUID id, boolean enabled, String name, String protocol, String host, int port,
      String method, String path, boolean matchQuery, MatchMode mode, OverrideType type,
      String content, String file, String contentType, boolean noCache,
      ExecutionMode executionMode, int responseStatus, String responseHeaders) {
    this(
        id, enabled, name, protocol, host,
        mode == MatchMode.REGEX ? HostMode.REGEX : HostMode.EXACT,
        Integer.toString(port), method, path,
        mode == MatchMode.REGEX ? PathMode.REGEX : PathMode.EXACT,
        matchQuery, List.of(), false, type, content, file, contentType, noCache,
        executionMode, responseStatus, responseHeaders);
  }

  public Rule {
    Objects.requireNonNull(id, "Rule ID");
    responseMode = Objects.requireNonNullElse(responseMode, ResponseMode.FULL);
    responseTransforms = responseTransforms == null ? List.of() : List.copyOf(responseTransforms);
    if (responseTransforms.size() > 32)
      throw new IllegalArgumentException("A rule allows at most 32 response transforms");
    hostMode = Objects.requireNonNull(hostMode, "Host mode");
    pathMode = Objects.requireNonNull(pathMode, "Path mode");
    type = Objects.requireNonNull(type, "Override type");
    executionMode = Objects.requireNonNullElse(executionMode, ExecutionMode.UPSTREAM_RESPONSE);
    if (responseStatus == 0) responseStatus = 200;
    responseHeaders = Objects.requireNonNullElse(responseHeaders, "");
    name = required(name, "Name");
    protocol = required(protocol, "Protocol").toLowerCase(Locale.ROOT);
    host = required(host, "Host");
    ports = normalizePorts(ports);
    methods = normalizeMethods(methods);
    path = required(path, "Path");
    if (!matchQuery && pathMode == PathMode.EXACT && path.contains("?"))
      path = path.substring(0, path.indexOf('?'));
    conditions = conditions == null ? List.of() : List.copyOf(conditions);
    content = Objects.requireNonNullElse(content, "");
    file = Objects.requireNonNullElse(file, "");
    contentType = Objects.requireNonNullElse(contentType, "").trim();

    if (!Set.of("http", "https", "any").contains(protocol))
      throw new IllegalArgumentException("Protocol must be http, https or any");
    if (host.length() > 1024 || path.length() > 16384 || name.length() > 256)
      throw new IllegalArgumentException("Rule field too long");
    if (conditions.size() > 32)
      throw new IllegalArgumentException("A rule allows at most 32 conditions");
    if (hostMode == HostMode.EXACT && invalidHost(host))
      throw new IllegalArgumentException("Exact rules need a hostname");
    if (hostMode == HostMode.WILDCARD) validateWildcardHost(host);
    if (pathMode != PathMode.REGEX && !path.startsWith("/"))
      throw new IllegalArgumentException("Path must begin with /");
    if (contentType.chars().anyMatch(c -> c < 32 || c == 127))
      throw new IllegalArgumentException("Invalid Content-Type");
    if (content.getBytes(StandardCharsets.UTF_8).length > Content.MAX_BODY)
      throw new IllegalArgumentException("Content exceeds 16 MiB");
    if (responseMode == ResponseMode.FULL && type == OverrideType.LOCAL_FILE && (file.isBlank() || !Path.of(file).isAbsolute()))
      throw new IllegalArgumentException("Select an absolute file path");
    if (responseMode == ResponseMode.FULL && executionMode == ExecutionMode.IMMEDIATE && containsTunnelMethod(methods))
      throw new IllegalArgumentException("Immediate rules do not support CONNECT or TRACE");
    if (responseMode == ResponseMode.FULL) {
      Content.validateResponseStatus(responseStatus);
      Content.parseHeaders(responseHeaders);
      if (type == OverrideType.RAW_HTTP_RESPONSE) Content.parseRaw(content);
    }
  }

  private static String required(String value, String field) {
    if (value == null || value.isBlank())
      throw new IllegalArgumentException(field + " is required");
    return value.trim();
  }

  private static boolean invalidHost(String value) {
    return value.chars().anyMatch(c -> Character.isWhitespace(c) || c == '/');
  }

  private static void validateWildcardHost(String value) {
    if (value.equals("*")) return;
    if (invalidHost(value)) throw new IllegalArgumentException("Invalid wildcard host");
    for (String label : value.split("\\.", -1))
      if (label.isEmpty() || (label.contains("*") && !label.equals("*")))
        throw new IllegalArgumentException("Host * must be a complete label");
  }

  private static String normalizePorts(String value) {
    value = required(value, "Ports");
    if (value.equals("*")) return value;
    String[] items = value.split(",", -1);
    if (items.length > 32) throw new IllegalArgumentException("Ports allow at most 32 items");
    List<String> normalized = new ArrayList<>();
    for (String item : items) {
      String[] range = item.trim().split("-", -1);
      if (range.length < 1 || range.length > 2)
        throw new IllegalArgumentException("Invalid port or range");
      int first = port(range[0]), last = range.length == 1 ? first : port(range[1]);
      if (first > last) throw new IllegalArgumentException("Invalid port range");
      normalized.add(first == last ? Integer.toString(first) : first + "-" + last);
    }
    return String.join(",", normalized);
  }

  private static int port(String value) {
    try {
      int result = Integer.parseInt(value.trim());
      if (result < 1 || result > 65535) throw new NumberFormatException();
      return result;
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Port must be 1..65535", e);
    }
  }

  private static String normalizeMethods(String value) {
    value = required(value, "Methods");
    if (value.equals("*")) return value;
    String[] items = value.split(",", -1);
    if (items.length > 16) throw new IllegalArgumentException("Methods allow at most 16 items");
    List<String> normalized = new ArrayList<>();
    for (String item : items) {
      String method = item.trim().toUpperCase(Locale.ROOT);
      if (!method.matches(METHOD_TOKEN)) throw new IllegalArgumentException("Invalid HTTP method");
      if (method.equals("*"))
        throw new IllegalArgumentException("Method * must be used by itself");
      normalized.add(method);
    }
    return String.join(",", normalized);
  }

  private static boolean containsTunnelMethod(String methods) {
    return !methods.equals("*")
        && Arrays.stream(methods.split(",")).anyMatch(Set.of("CONNECT", "TRACE")::contains);
  }

  public Compiled compile() {
    return compile(url -> false, ignored -> {});
  }

  Compiled compile(Predicate<String> inScope, Consumer<String> diagnostic) {
    Pattern hostPattern =
        switch (hostMode) {
          case EXACT -> null;
          case WILDCARD -> Pattern.compile(wildcardHostRegex(host), Pattern.CASE_INSENSITIVE);
          case REGEX -> Pattern.compile(host, Pattern.CASE_INSENSITIVE);
        };
    Pattern pathPattern =
        switch (pathMode) {
          case EXACT, PREFIX -> null;
          case GLOB -> Pattern.compile(globRegex(path));
          case REGEX -> Pattern.compile(path);
        };
    List<Pattern> conditionPatterns = new ArrayList<>(conditions.size());
    for (MatchCondition condition : conditions)
      conditionPatterns.add(
          condition.operator() == MatchCondition.Operator.REGEX
              ? Pattern.compile(condition.value())
              : null);
    return new Compiled(
        this,
        hostPattern,
        pathPattern,
        Collections.unmodifiableList(conditionPatterns),
        portRanges(ports),
        methods.equals("*") ? Set.of() : Set.copyOf(Arrays.asList(methods.split(","))),
        inScope,
        diagnostic);
  }

  private static List<PortRange> portRanges(String ports) {
    if (ports.equals("*")) return List.of();
    List<PortRange> result = new ArrayList<>();
    for (String item : ports.split(",")) {
      String[] range = item.split("-");
      result.add(
          new PortRange(
              Integer.parseInt(range[0]), Integer.parseInt(range[range.length - 1])));
    }
    return List.copyOf(result);
  }

  private static String wildcardHostRegex(String host) {
    if (host.equals("*")) return ".+";
    String[] labels = host.split("\\.");
    StringBuilder result = new StringBuilder();
    int first = 0;
    if (labels[0].equals("*")) {
      result.append("(?:[^.]+\\.)+");
      first = 1;
    }
    for (int i = first; i < labels.length; i++) {
      if (i > first) result.append("\\.");
      result.append(labels[i].equals("*") ? "[^.]+" : Pattern.quote(labels[i]));
    }
    return result.toString();
  }

  private static String globRegex(String glob) {
    StringBuilder result = new StringBuilder("^");
    for (int i = 0; i < glob.length(); i++) {
      char c = glob.charAt(i);
      if (c == '*') {
        if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
          result.append(".*");
          i++;
        } else result.append("[^/]*");
      } else if (c == '?') result.append("[^/]");
      else result.append(Pattern.quote(Character.toString(c)));
    }
    return result.append('$').toString();
  }

  public Rule withId(UUID newId, String newName) {
    return copy(
        newId, enabled, newName, methods, inScopeOnly, executionMode, responseStatus,
        responseHeaders);
  }

  public Rule withEnabled(boolean value) {
    return copy(
        id, value, name, methods, inScopeOnly, executionMode, responseStatus, responseHeaders);
  }

  public Rule withExecution(ExecutionMode execution, int status, String headers) {
    return copy(id, enabled, name, methods, inScopeOnly, execution, status, headers);
  }

  public Rule withMethods(String value) {
    return copy(
        id, enabled, name, value, inScopeOnly, executionMode, responseStatus, responseHeaders);
  }

  public Rule withInScopeOnly(boolean value) {
    return copy(
        id, enabled, name, methods, value, executionMode, responseStatus, responseHeaders);
  }

  private Rule copy(
      UUID copyId, boolean copyEnabled, String copyName, String copyMethods,
      boolean copyInScopeOnly, ExecutionMode copyExecution, int copyStatus,
      String copyHeaders) {
    return new Rule(
        copyId, copyEnabled, copyName, protocol, host, hostMode, ports, copyMethods, path,
        pathMode, matchQuery, conditions, copyInScopeOnly, type, content, file, contentType,
        noCache, copyExecution, copyStatus, copyHeaders, responseMode, responseTransforms);
  }

  // UI-only compatibility accessors for the existing single-value editor.
  public int port() {
    if (ports.equals("*")) return protocol.equals("http") ? 80 : 443;
    return Integer.parseInt(ports.split("[-,]", 2)[0]);
  }

  public String method() { return methods; }

  public MatchMode mode() {
    return hostMode == HostMode.REGEX && pathMode == PathMode.REGEX
        ? MatchMode.REGEX
        : MatchMode.EXACT;
  }

  private record PortRange(int first, int last) {
    boolean contains(int value) { return value >= first && value <= last; }
  }

  record MatchResult(boolean matched, String reason) {
    private static MatchResult pass() { return new MatchResult(true, "matched"); }
    private static MatchResult fail(String reason) { return new MatchResult(false, reason); }
  }

  public static final class Compiled {
    private final Rule rule;
    private final Pattern hostPattern, pathPattern;
    private final List<Pattern> conditionPatterns;
    private final List<PortRange> ports;
    private final Set<String> methods;
    private final Predicate<String> inScope;
    private final Consumer<String> diagnostic;

    private Compiled(
        Rule rule, Pattern hostPattern, Pattern pathPattern, List<Pattern> conditionPatterns,
        List<PortRange> ports, Set<String> methods, Predicate<String> inScope,
        Consumer<String> diagnostic) {
      this.rule = rule;
      this.hostPattern = hostPattern;
      this.pathPattern = pathPattern;
      this.conditionPatterns = conditionPatterns;
      this.ports = ports;
      this.methods = methods;
      this.inScope = inScope;
      this.diagnostic = diagnostic;
    }

    public Rule rule() { return rule; }

    public boolean matches(MatchInput input) { return evaluate(input).matched; }

    MatchResult evaluate(MatchInput input) {
      Request request = input.request();
      if (!rule.enabled) return MatchResult.fail("disabled");
      if (!rule.protocol.equals("any") && !rule.protocol.equalsIgnoreCase(request.protocol()))
        return MatchResult.fail("protocol " + request.protocol() + " not in " + rule.protocol);
      if (!ports.isEmpty() && ports.stream().noneMatch(range -> range.contains(request.port())))
        return MatchResult.fail("port " + request.port() + " not in " + rule.ports);
      String method = request.method().toUpperCase(Locale.ROOT);
      if (rule.mockFullResponse() && rule.executionMode == ExecutionMode.IMMEDIATE
          && Set.of("CONNECT", "TRACE").contains(method))
        return MatchResult.fail("method " + method + " unsupported for immediate response");
      if (!methods.isEmpty() && !methods.contains(method))
        return MatchResult.fail("method " + method + " not in " + rule.methods);

      MatchResult host = matchHost(request.host());
      if (!host.matched) return host;
      String target = request.path();
      if (!rule.matchQuery) {
        int query = target.indexOf('?');
        if (query >= 0) target = target.substring(0, query);
      }
      MatchResult path = matchPath(target);
      if (!path.matched) return path;

      for (int i = 0; i < rule.conditions.size(); i++) {
        MatchResult condition =
            matchCondition(rule.conditions.get(i), conditionPatterns.get(i), input);
        if (!condition.matched) return condition;
      }
      if (rule.inScopeOnly) {
        String url =
            request.protocol() + "://" + request.host() + ":" + request.port() + request.path();
        try {
          if (!inScope.test(url)) return MatchResult.fail("URL is outside Target scope");
        } catch (RuntimeException e) {
          return MatchResult.fail("Target scope check failed");
        }
      }
      return MatchResult.pass();
    }

    private MatchResult matchHost(String value) {
      if (rule.hostMode == HostMode.EXACT)
        return rule.host.equalsIgnoreCase(value)
            ? MatchResult.pass()
            : MatchResult.fail("host " + value + " does not match " + rule.host);
      return regex(hostPattern, value, "host " + value + " does not match " + rule.host, true);
    }

    private MatchResult matchPath(String value) {
      boolean matched =
          switch (rule.pathMode) {
            case EXACT -> rule.path.equals(value);
            case PREFIX -> value.startsWith(rule.path);
            case GLOB, REGEX -> false;
          };
      if (rule.pathMode == PathMode.GLOB || rule.pathMode == PathMode.REGEX)
        return regex(pathPattern, value, "path " + value + " does not match " + rule.path, true);
      return matched
          ? MatchResult.pass()
          : MatchResult.fail("path " + value + " does not match " + rule.path);
    }

    private MatchResult matchCondition(
        MatchCondition condition, Pattern pattern, MatchInput input) {
      MatchInput.Values values = input.values(condition.field(), condition.name());
      String label = condition.field().name().toLowerCase(Locale.ROOT).replace('_', ' ');
      String subject =
          condition.field() == MatchCondition.Field.BODY ? label : label + " " + condition.name();
      if (!values.available())
        return MatchResult.fail(subject + " not evaluated: no request data");
      if (values.failed()) return MatchResult.fail(subject + " unavailable");

      boolean raw;
      switch (condition.operator()) {
        case EXISTS ->
            raw =
                condition.field() == MatchCondition.Field.BODY
                    ? values.values().stream().anyMatch(value -> !value.isEmpty())
                    : !values.values().isEmpty();
        case EQUALS -> raw = values.values().stream().anyMatch(condition.value()::equals);
        case CONTAINS ->
            raw = values.values().stream().anyMatch(value -> value.contains(condition.value()));
        case REGEX -> {
          raw = false;
          for (String value : values.values()) {
            MatchResult result = regex(pattern, value, subject + " regex did not match", false);
            if (result.reason.equals("regex timeout")) return result;
            if (result.matched) {
              raw = true;
              break;
            }
          }
        }
        default -> throw new AssertionError(condition.operator());
      }
      boolean matched = condition.negate() ? !raw : raw;
      if (matched) return MatchResult.pass();
      if (condition.negate())
        return MatchResult.fail(subject + " matched but condition is negated");
      if (condition.operator() == MatchCondition.Operator.EXISTS)
        return MatchResult.fail(
            condition.field() == MatchCondition.Field.BODY ? "body empty" : subject + " missing");
      return MatchResult.fail(
          subject + " did not match " + condition.operator().name().toLowerCase(Locale.ROOT));
    }

    /** Host/path regexes must match whole values; condition regexes search (use ^...$ to anchor). */
    private MatchResult regex(Pattern pattern, String value, String mismatch, boolean whole) {
      try {
        var matcher =
            pattern.matcher(new TimedCharSequence(value, System.nanoTime() + REGEX_BUDGET_NANOS));
        boolean matched = whole ? matcher.matches() : matcher.find();
        return matched ? MatchResult.pass() : MatchResult.fail(mismatch);
      } catch (TimedCharSequence.Timeout | StackOverflowError e) {
        diagnostic.accept("regex timeout");
        return MatchResult.fail("regex timeout");
      }
    }
  }

  public record Request(String protocol, String host, int port, String method, String path) {
    public Request {
      Objects.requireNonNull(protocol, "Protocol");
      Objects.requireNonNull(host, "Host");
      Objects.requireNonNull(method, "Method");
      Objects.requireNonNull(path, "Path");
    }

    public String safeUrl() {
      int q = path.indexOf('?');
      return protocol
          + "://"
          + host
          + ":"
          + port
          + (q < 0 ? path : path.substring(0, q) + "?[redacted]");
    }
  }
}
