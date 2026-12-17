package changetheworld;

import java.util.*;

/**
 * Immutable persisted route. Matching reuses {@link Rule}'s validated, precompiled matcher so
 * routes and mock rules share one match language.
 */
public record Route(
    UUID id,
    boolean enabled,
    String name,
    String protocol,
    String host,
    Rule.HostMode hostMode,
    String ports,
    String methods,
    String path,
    Rule.PathMode pathMode,
    List<MatchCondition> conditions,
    boolean inScopeOnly,
    String targetScheme,
    String targetHost,
    int targetPort,
    String pathFrom,
    String pathTo,
    HostHeader hostHeader,
    boolean stripAuth,
    boolean rewriteResponse,
    List<RequestTransform> transforms) {

  /** Compatibility constructor for existing project data and callers. */
  public Route(UUID id, boolean enabled, String name, String protocol, String host,
      Rule.HostMode hostMode, String ports, String methods, String path,
      Rule.PathMode pathMode, List<MatchCondition> conditions, boolean inScopeOnly,
      String targetScheme, String targetHost, int targetPort, String pathFrom,
      String pathTo, HostHeader hostHeader, boolean stripAuth, boolean rewriteResponse) {
    this(id, enabled, name, protocol, host, hostMode, ports, methods, path, pathMode,
        conditions, inScopeOnly, targetScheme, targetHost, targetPort, pathFrom, pathTo,
        hostHeader, stripAuth, rewriteResponse, List.of());
  }

  public enum HostHeader {
    TARGET("Target host"),
    KEEP("Keep original");
    private final String label;

    HostHeader(String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return label;
    }
  }

  public Route {
    Objects.requireNonNull(id, "Route ID");
    hostMode = Objects.requireNonNullElse(hostMode, Rule.HostMode.EXACT);
    pathMode = Objects.requireNonNullElse(pathMode, Rule.PathMode.PREFIX);
    hostHeader = Objects.requireNonNullElse(hostHeader, HostHeader.TARGET);
    protocol = Objects.requireNonNullElse(protocol, "any");
    ports = Objects.requireNonNullElse(ports, "*");
    methods = Objects.requireNonNullElse(methods, "*");
    path = Objects.requireNonNullElse(path, "/");
    conditions = conditions == null ? List.of() : List.copyOf(conditions);
    targetScheme = Objects.requireNonNullElse(targetScheme, "").trim().toLowerCase(Locale.ROOT);
    targetHost = Objects.requireNonNullElse(targetHost, "").trim();
    pathFrom = Objects.requireNonNullElse(pathFrom, "").trim();
    pathTo = Objects.requireNonNullElse(pathTo, "").trim();
    transforms = transforms == null ? List.of() : List.copyOf(transforms);
    if (transforms.size() > 64) throw new IllegalArgumentException("At most 64 request transforms per route");
    if (!Set.of("", "http", "https").contains(targetScheme))
      throw new IllegalArgumentException("Target scheme must be http, https or empty");
    if (targetHost.length() > 253
        || targetHost.chars().anyMatch(c -> c <= ' ' || "/?#@:\\".indexOf(c) >= 0))
      throw new IllegalArgumentException("Target host must be a hostname or IP without port");
    if (targetPort < 0 || targetPort > 65535)
      throw new IllegalArgumentException("Target port must be 0 (keep) or 1..65535");
    if (!pathFrom.isEmpty() && !pathFrom.startsWith("/"))
      throw new IllegalArgumentException("Path prefix must begin with /");
    if (!pathTo.isEmpty() && !pathTo.startsWith("/"))
      throw new IllegalArgumentException("Replacement prefix must begin with / or be empty");
    if (pathFrom.isEmpty() && !pathTo.isEmpty())
      throw new IllegalArgumentException("Set the path prefix to replace");
    if (pathFrom.length() > 2048 || pathTo.length() > 2048)
      throw new IllegalArgumentException("Path prefix too long");
    if (targetScheme.isEmpty() && targetHost.isEmpty() && targetPort == 0 && pathFrom.isEmpty()
        && transforms.isEmpty())
      throw new IllegalArgumentException("Set a target scheme, host, port or path rewrite");
    matcher(id, enabled, name, protocol, host, hostMode, ports, methods, path, pathMode,
        conditions, inScopeOnly); // validates the match fields
  }

  /** A new enabled route from one host to another, used by the UI and traffic menu. */
  public static Route of(String name, String host, String targetScheme, String targetHost,
      int targetPort) {
    return new Route(UUID.randomUUID(), true, name, "any", host, Rule.HostMode.EXACT, "*", "*",
        "/", Rule.PathMode.PREFIX, List.of(), false, targetScheme, targetHost, targetPort, "", "",
        HostHeader.TARGET, false, false, List.of());
  }

  public Route withEnabled(boolean value) {
    return new Route(id, value, name, protocol, host, hostMode, ports, methods, path, pathMode,
        conditions, inScopeOnly, targetScheme, targetHost, targetPort, pathFrom, pathTo,
        hostHeader, stripAuth, rewriteResponse, transforms);
  }

  /** Converts the old single prefix rewrite to the request-only rule list on load. */
  public Route migrateLegacyPath() {
    if (pathFrom.isEmpty() && !rewriteResponse) return this;
    List<RequestTransform> next = new ArrayList<>();
    if (!pathFrom.isEmpty()) next.add(RequestTransform.pathPrefix(pathFrom, pathTo));
    next.addAll(transforms);
    return new Route(id, enabled, name, protocol, host, hostMode, ports, methods, path,
        pathMode, conditions, inScopeOnly, targetScheme, targetHost, targetPort, "", "",
        hostHeader, stripAuth, false, next);
  }

  public Route withTarget(String scheme, String host, int port) {
    return new Route(id, enabled, name, protocol, this.host, hostMode, ports, methods, path,
        pathMode, conditions, inScopeOnly, scheme, host, port, pathFrom, pathTo,
        hostHeader, stripAuth, false, transforms);
  }

  Rule matcher() {
    return matcher(id, enabled, name, protocol, host, hostMode, ports, methods, path, pathMode,
        conditions, inScopeOnly);
  }

  private static Rule matcher(UUID id, boolean enabled, String name, String protocol,
      String host, Rule.HostMode hostMode, String ports, String methods, String path,
      Rule.PathMode pathMode, List<MatchCondition> conditions, boolean inScopeOnly) {
    return new Rule(id, enabled, name, protocol, host, hostMode, ports, methods, path, pathMode,
        false, conditions, inScopeOnly, Rule.OverrideType.INLINE_BODY, "", "", "", false,
        Rule.ExecutionMode.UPSTREAM_RESPONSE, 200, "");
  }

  /** "https://uat.example:8443/v2" style summary of what changes. */
  public String targetSummary() {
    String scheme = targetScheme.isEmpty() ? "*" : targetScheme;
    String target = scheme + "://" + (targetHost.isEmpty() ? "*" : targetHost)
        + (targetPort == 0 ? "" : ":" + targetPort);
    int replacements = transforms.stream().mapToInt(t -> t.actions().size()).sum();
    return target + (transforms.isEmpty() ? "" : " · " + transforms.size()
        + " rules / " + replacements + " replaces");
  }
}
