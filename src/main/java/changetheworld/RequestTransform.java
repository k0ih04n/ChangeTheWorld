package changetheworld;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.params.HttpParameterType;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** One ordered, request-only match and replace action within a route. */
public record RequestTransform(
    UUID id, boolean enabled, String name, List<Condition> conditions, List<Action> actions) {
  public static final int MAX_BODY_BYTES = 1024 * 1024;
  public static final int MAX_RESULT_BYTES = 16 * 1024 * 1024;
  private static final long REGEX_BUDGET_NS = 50_000_000L;

  public enum Field { PATH, METHOD, HOST, PROTOCOL, PORT, HEADER, QUERY_PARAM, BODY }
  public enum Operator { EXISTS, EQUALS, CONTAINS, REGEX }
  public enum Mode { LITERAL, REGEX, PREFIX, SET, REMOVE }

  public record Condition(Field field, String key, Operator operator, String value, boolean negate) {
    public Condition {
      field = Objects.requireNonNull(field, "Condition field");
      operator = Objects.requireNonNull(operator, "Condition operator");
      key = Objects.requireNonNullElse(key, "").trim();
      value = Objects.requireNonNullElse(value, "");
      if ((field == Field.HEADER || field == Field.QUERY_PARAM) && key.isEmpty())
        throw new IllegalArgumentException("Condition name is required");
      if (key.length() > 256 || value.length() > 4096)
        throw new IllegalArgumentException("Condition is too long");
      if (operator == Operator.REGEX) Pattern.compile(value);
    }
  }

  public record Action(Field field, String key, Mode mode, String find, String replacement) {
    public Action {
      field = Objects.requireNonNull(field, "Replace field");
      mode = Objects.requireNonNull(mode, "Replace mode");
      key = Objects.requireNonNullElse(key, "").trim();
      find = Objects.requireNonNullElse(find, "");
      replacement = Objects.requireNonNullElse(replacement, "");
      if (field != Field.PATH && field != Field.METHOD && field != Field.HEADER
          && field != Field.QUERY_PARAM && field != Field.BODY)
        throw new IllegalArgumentException("Only request path, method, header, query and body can be changed");
      if ((field == Field.HEADER || field == Field.QUERY_PARAM) && key.isEmpty())
        throw new IllegalArgumentException("Replace name is required");
      if (field == Field.HEADER && !key.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"))
        throw new IllegalArgumentException("Invalid header name");
      if (key.length() > 256 || find.length() > 4096 || replacement.length() > 65536)
        throw new IllegalArgumentException("Replace field is too long");
      if (mode == Mode.REGEX) Pattern.compile(find);
      if ((mode == Mode.LITERAL || mode == Mode.REGEX || mode == Mode.PREFIX) && find.isEmpty())
        throw new IllegalArgumentException("Find must not be empty");
      if (mode == Mode.REMOVE && (field == Field.PATH || field == Field.METHOD))
        throw new IllegalArgumentException("Path and method cannot be removed");
      if (field != Field.BODY && (replacement.indexOf('\r') >= 0 || replacement.indexOf('\n') >= 0))
        throw new IllegalArgumentException("Replacement must be one line");
    }
  }

  public RequestTransform {
    id = Objects.requireNonNullElseGet(id, UUID::randomUUID);
    name = Objects.requireNonNullElse(name, "").trim();
    if (name.isEmpty() || name.length() > 128) throw new IllegalArgumentException("Transform name is required");
    conditions = conditions == null ? List.of() : List.copyOf(conditions);
    if (conditions.size() > 32) throw new IllegalArgumentException("At most 32 conditions per transform");
    actions = actions == null ? List.of() : List.copyOf(actions);
    if (actions.isEmpty() || actions.size() > 32)
      throw new IllegalArgumentException("A transform needs 1..32 replace actions");
  }

  public RequestTransform(UUID id, boolean enabled, String name, List<Condition> conditions,
      Action action) {
    this(id, enabled, name, conditions, List.of(Objects.requireNonNull(action, "Replace action")));
  }

  public static RequestTransform pathPrefix(String from, String to) {
    return new RequestTransform(UUID.randomUUID(), true, "Migrated path rewrite",
        List.of(new Condition(Field.PATH, "", Operator.REGEX, "^" + Pattern.quote(from), false)),
        new Action(Field.PATH, "", Mode.PREFIX, from, to));
  }

  /** Conditions read the current request; a failed or unsupported condition simply does not match. */
  public boolean matches(HttpRequest request) {
    if (!enabled) return false;
    for (Condition condition : conditions) {
      List<String> values = values(condition.field(), condition.key(), request);
      if (condition.field() == Field.BODY && values.isEmpty()) return false;
      boolean match = evaluate(condition, values);
      if (condition.negate() ? match : !match) return false;
    }
    return true;
  }

  private static boolean evaluate(Condition condition, List<String> values) {
    if (condition.operator() == Operator.EXISTS)
      return condition.field() == Field.BODY
          ? !values.isEmpty() && !values.getFirst().isEmpty() : !values.isEmpty();
    for (String value : values) {
      boolean hit = switch (condition.operator()) {
        case EQUALS -> value.equals(condition.value());
        case CONTAINS -> value.contains(condition.value());
        case REGEX -> regex(Pattern.compile(condition.value()), value).find();
        case EXISTS -> true;
      };
      if (hit) return true;
    }
    return false;
  }

  static List<String> values(Field field, String key, HttpRequest request) {
    return switch (field) {
      case PATH -> List.of(request.pathWithoutQuery());
      case METHOD -> List.of(request.method());
      case HOST -> List.of(request.httpService().host());
      case PROTOCOL -> List.of(request.httpService().secure() ? "https" : "http");
      case PORT -> List.of(Integer.toString(request.httpService().port()));
      case HEADER -> request.headers().stream().filter(h -> h.name().equalsIgnoreCase(key))
          .map(h -> h.value()).toList();
      case QUERY_PARAM -> request.parameters(HttpParameterType.URL).stream()
          .filter(p -> p.name().equals(key)).map(p -> p.value()).toList();
      case BODY -> {
        if (request.body().length() > 64 * 1024 || hasContentEncoding(request)) yield List.of();
        String body = decode(request.body().getBytes());
        yield body == null ? List.of() : List.of(body);
      }
    };
  }

  /** Throws on mutation failure, allowing the caller to drop rather than send a partial request. */
  public HttpRequest apply(HttpRequest request) {
    return apply(request, ignored -> {});
  }

  HttpRequest apply(HttpRequest request, java.util.function.Consumer<String> skipped) {
    HttpRequest result = request;
    for (int i = 0; i < actions.size(); i++) {
      Action action = actions.get(i);
      String reason = skipReason(result, action);
      if (reason == null) result = apply(result, action);
      else skipped.accept("replace #" + (i + 1) + ": " + reason);
    }
    return result;
  }

  HttpRequest apply(HttpRequest request, Action a) {
    return switch (a.field()) {
      case PATH -> {
        String path = replace(request.pathWithoutQuery(), a);
        if (a.mode() == Mode.PREFIX && !path.startsWith("/")) path = "/" + path;
        if (!path.startsWith("/") || path.indexOf('\r') >= 0 || path.indexOf('\n') >= 0)
          throw new IllegalArgumentException("Invalid replacement path");
        String query = request.query();
        yield request.withPath(path + (query == null || query.isEmpty() ? "" : "?" + query));
      }
      case METHOD -> {
        String method = replace(request.method(), a);
        if (!method.matches("[A-Za-z!#$%&'*+.^_`|~0-9-]+"))
          throw new IllegalArgumentException("Invalid replacement method");
        yield request.withMethod(method);
      }
      case HEADER -> {
        List<String> old = request.headers().stream()
            .filter(h -> h.name().equalsIgnoreCase(a.key())).map(h -> h.value()).toList();
        if (a.mode() == Mode.REMOVE) yield old.isEmpty() ? request : request.withRemovedHeader(a.key());
        if (old.isEmpty() && a.mode() != Mode.SET) yield request;
        List<String> next = a.mode() == Mode.SET ? List.of(a.replacement())
            : old.stream().map(value -> replace(value, a)).toList();
        HttpRequest result = old.isEmpty() ? request : request.withRemovedHeader(a.key());
        for (String value : next) {
          if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)
            throw new IllegalArgumentException("Invalid replacement header");
          result = result.withAddedHeader(a.key(), value);
        }
        yield result;
      }
      case QUERY_PARAM -> {
        String query = Objects.requireNonNullElse(request.query(), "");
        List<String> pairs = new ArrayList<>();
        boolean found = false;
        for (String pair : query.isEmpty() ? List.<String>of() : List.of(query.split("&", -1))) {
          int equals = pair.indexOf('=');
          String rawName = equals < 0 ? pair : pair.substring(0, equals);
          if (!URLDecoder.decode(rawName, StandardCharsets.UTF_8).equals(a.key())) {
            pairs.add(pair);
            continue;
          }
          found = true;
          if (a.mode() == Mode.REMOVE) continue;
          String old = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
          pairs.add(rawName + "=" + URLEncoder.encode(replace(old, a), StandardCharsets.UTF_8));
        }
        if (!found && a.mode() == Mode.SET)
          pairs.add(URLEncoder.encode(a.key(), StandardCharsets.UTF_8) + "="
              + URLEncoder.encode(a.replacement(), StandardCharsets.UTF_8));
        if (!found && a.mode() != Mode.SET) yield request;
        String next = request.pathWithoutQuery() + (pairs.isEmpty() ? "" : "?" + String.join("&", pairs));
        if (next.length() > 16 * 1024) throw new IllegalArgumentException("Query exceeds 16 KiB");
        yield request.withPath(next);
      }
      case BODY -> {
        if (skipReason(request, a) != null)
          yield request; // binary/compressed/large bodies are skipped
        String body = decode(request.body().getBytes());
        String value = replace(body, a);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_RESULT_BYTES)
          throw new IllegalArgumentException("Replacement body exceeds 16 MiB");
        HttpRequest changed = request.withBody(ByteArray.byteArray(bytes));
        yield request.hasHeader("Content-Length")
            ? changed.withUpdatedHeader("Content-Length", Integer.toString(bytes.length)) : changed;
      }
      default -> throw new IllegalArgumentException("Unsupported replace field");
    };
  }

  String skipReason(HttpRequest request, Action action) {
    if (action.field() != Field.BODY) return null;
    if (request.body().length() > MAX_BODY_BYTES) return "body exceeds 1 MiB";
    if (hasContentEncoding(request)) return "compressed body";
    if (decode(request.body().getBytes()) == null) return "body is not UTF-8";
    return null;
  }

  private static boolean hasContentEncoding(HttpRequest request) {
    String encoding = request.headerValue("Content-Encoding");
    return encoding != null && !encoding.isBlank() && !encoding.equalsIgnoreCase("identity");
  }

  static String decode(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException e) { return null; }
  }

  static String replace(String value, Action action) {
    String result = switch (action.mode()) {
      case SET -> action.replacement();
      case REMOVE -> "";
      case LITERAL -> replaceLiteral(value, action.find(), action.replacement());
      case REGEX -> replaceRegex(value, action.find(), action.replacement());
      case PREFIX -> value.startsWith(action.find())
          ? action.replacement() + value.substring(action.find().length()) : value;
    };
    if (result.length() > MAX_RESULT_BYTES)
      throw new IllegalArgumentException("Replacement exceeds 16 MiB");
    return result;
  }

  static String replaceLiteral(String value, String find, String replacement) {
    StringBuilder result = new StringBuilder();
    int start = 0, hit;
    while ((hit = value.indexOf(find, start)) >= 0) {
      result.append(value, start, hit).append(replacement);
      if (result.length() > MAX_RESULT_BYTES)
        throw new IllegalArgumentException("Replacement exceeds 16 MiB");
      start = hit + find.length();
    }
    result.append(value, start, value.length());
    return result.toString();
  }

  static String replaceRegex(String value, String find, String replacement) {
    var matcher = regex(Pattern.compile(find), value);
    StringBuffer result = new StringBuffer();
    while (matcher.find()) {
      matcher.appendReplacement(result, replacement);
      if (result.length() > MAX_RESULT_BYTES)
        throw new IllegalArgumentException("Replacement exceeds 16 MiB");
    }
    matcher.appendTail(result);
    return result.toString();
  }

  private static java.util.regex.Matcher regex(Pattern pattern, String value) {
    return pattern.matcher(new TimedCharSequence(value, System.nanoTime() + REGEX_BUDGET_NS));
  }
}
