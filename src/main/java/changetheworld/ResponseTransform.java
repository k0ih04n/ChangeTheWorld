package changetheworld;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public record ResponseTransform(String name, boolean enabled, List<Condition> conditions,
    List<Action> actions) {
  public enum Source { REQUEST, RESPONSE }
  public enum Field { HOST, PATH, METHOD, PROTOCOL, PORT, QUERY_PARAM, STATUS, HEADER, BODY }
  public enum Operator { EXISTS, EQUALS, CONTAINS, PREFIX, REGEX }

  private static final Set<String> MANAGED_HEADERS = Set.of(
      "content-length", "transfer-encoding", "content-encoding", "content-range", "trailer");

  public record Condition(Source source, Field field, String key, Operator operator,
      String value, boolean negate) {
    public Condition {
      Objects.requireNonNull(source);
      Objects.requireNonNull(field);
      Objects.requireNonNull(operator);
      key = Objects.requireNonNullElse(key, "").trim();
      value = Objects.requireNonNullElse(value, "");
      if (source == Source.REQUEST ? field == Field.STATUS
          : field != Field.STATUS && field != Field.HEADER && field != Field.BODY)
        throw new IllegalArgumentException("Field does not belong to " + source);
      if ((field == Field.HEADER || field == Field.QUERY_PARAM) && key.isBlank())
        throw new IllegalArgumentException("Enter a header or query name");
      if (key.length() > 256 || value.length() > 4096)
        throw new IllegalArgumentException("Condition is too long");
      if (operator == Operator.REGEX) Pattern.compile(value);
    }

    boolean matches(HttpRequest request, HttpResponse response) {
      List<String> values = source == Source.REQUEST
          ? RequestTransform.values(RequestTransform.Field.valueOf(field.name()), key, request)
          : switch (field) {
            case STATUS -> List.of(Short.toString(response.statusCode()));
            case HEADER -> response.headers().stream().filter(h -> h.name().equalsIgnoreCase(key))
                .map(h -> h.value()).toList();
            case BODY -> "HEAD".equalsIgnoreCase(request.method()) ? List.of() : bodyValues(response);
            default -> List.of();
          };
      if (field == Field.BODY && values.isEmpty()) return false;
      Pattern pattern = operator == Operator.REGEX ? Pattern.compile(value) : null;
      boolean found = values.stream().anyMatch(candidate -> switch (operator) {
        case EXISTS -> field != Field.BODY || !candidate.isEmpty();
        case EQUALS -> field == Field.STATUS && value.matches("[1-5][xX]{2}")
            ? candidate.startsWith(value.substring(0, 1)) : candidate.equals(value);
        case CONTAINS -> candidate.contains(value);
        case PREFIX -> candidate.startsWith(value);
        case REGEX -> pattern.matcher(
            new TimedCharSequence(candidate, System.nanoTime() + 50_000_000L)).find();
      });
      return negate != found;
    }
  }

  public record Action(Field field, String key, RequestTransform.Mode mode, String find,
      String replacement) {
    public Action {
      Objects.requireNonNull(field);
      Objects.requireNonNull(mode);
      key = Objects.requireNonNullElse(key, "").trim();
      find = Objects.requireNonNullElse(find, "");
      replacement = Objects.requireNonNullElse(replacement, "");
      if (field == Field.STATUS) {
        if (mode != RequestTransform.Mode.SET || !replacement.matches("[2-5][0-9]{2}"))
          throw new IllegalArgumentException("Status requires SET and a code from 200 to 599");
        Content.validateResponseStatus(Integer.parseInt(replacement));
      } else {
        if (field != Field.HEADER && field != Field.BODY)
          throw new IllegalArgumentException("Choose HEADER, BODY or STATUS");
        if (field == Field.HEADER && MANAGED_HEADERS.contains(key.toLowerCase(Locale.ROOT)))
          throw new IllegalArgumentException("HTTP framing and encoding headers are managed automatically");
        action(field, key, mode, find, replacement);
      }
    }

    private static RequestTransform.Action action(Field field, String key, RequestTransform.Mode mode,
        String find, String replacement) {
      return new RequestTransform.Action(RequestTransform.Field.valueOf(field.name()), key, mode, find,
          replacement);
    }

    HttpResponse apply(HttpRequest request, HttpResponse response, Consumer<String> skipped) {
      switch (field) {
        case STATUS:
          short status = Short.parseShort(replacement);
          if (status == response.statusCode()) return response;
          if ((withoutBody(status) || withoutBody(response.statusCode()))
              && response.body().length() != 0) {
            skipped.accept("Status change conflicts with the response body");
            return response;
          }
          HttpResponse updated = response.withStatusCode(status).withReasonPhrase(Content.reason(status));
          return status == 204 ? updated.withRemovedHeader("Content-Length")
              .withRemovedHeader("Transfer-Encoding") : updated;
        case HEADER:
          List<String> old = response.headers().stream().filter(h -> h.name().equalsIgnoreCase(key))
              .map(h -> h.value()).toList();
          if (old.isEmpty() && mode != RequestTransform.Mode.SET) return response;
          if (mode == RequestTransform.Mode.REMOVE) return response.withRemovedHeader(key);
          var operation = action(field, key, mode, find, replacement);
          List<String> next = mode == RequestTransform.Mode.SET ? List.of(replacement)
              : old.stream().map(v -> RequestTransform.replace(v, operation)).toList();
          if (old.equals(next)) return response;
          HttpResponse result = old.isEmpty() ? response : response.withRemovedHeader(key);
          for (String value : next) {
            if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)
              throw new IllegalArgumentException("Invalid header value");
            result = result.withAddedHeader(key, value);
          }
          return result;
        case BODY:
          if (request.method().equalsIgnoreCase("HEAD") || withoutBody(response.statusCode())
              || response.statusCode() == 206) {
            skipped.accept("Response has no editable body");
            return response;
          }
          String before;
          try {
            before = readTextBody(response, RequestTransform.MAX_BODY_BYTES);
          } catch (IOException e) {
            skipped.accept(e.getMessage());
            return response;
          }
          String after = RequestTransform.replace(before, action(field, key, mode, find, replacement));
          if (before.equals(after)) return response;
          byte[] bytes = after.getBytes(StandardCharsets.UTF_8);
          if (bytes.length > RequestTransform.MAX_RESULT_BYTES)
            throw new IllegalArgumentException("Replacement body exceeds 16 MiB");
          HttpResponse changed = response.withBody(ByteArray.byteArray(bytes))
              .withRemovedHeader("Content-Encoding")
              .withRemovedHeader("ETag").withRemovedHeader("Content-MD5")
              .withRemovedHeader("Digest").withRemovedHeader("Content-Digest");
          return response.hasHeader("Content-Length")
              ? changed.withUpdatedHeader("Content-Length", Integer.toString(bytes.length)) : changed;
        default:
          throw new IllegalStateException("Unsupported response field");
      }
    }
  }

  public ResponseTransform {
    name = Objects.requireNonNullElse(name, "").trim();
    if (name.isEmpty() || name.length() > 128)
      throw new IllegalArgumentException("Enter a name of 1 to 128 characters");
    conditions = List.copyOf(conditions);
    actions = List.copyOf(actions);
    if (conditions.size() > 32 || actions.isEmpty() || actions.size() > 32)
      throw new IllegalArgumentException("Use up to 32 conditions and 1 to 32 replacements");
  }

  boolean matches(HttpRequest request, HttpResponse original) {
    return conditions.stream().allMatch(condition -> condition.matches(request, original));
  }

  HttpResponse apply(HttpRequest request, HttpResponse response, Consumer<String> skipped) {
    HttpResponse result = response;
    for (Action action : actions) result = action.apply(request, result, skipped);
    return result;
  }

  record Result(HttpResponse response, int matched) {}

  static Result applyAll(List<ResponseTransform> transforms, HttpRequest request,
      HttpResponse original, HttpResponse base, Consumer<String> skipped) {
    HttpResponse modified = base;
    int matched = 0;
    for (ResponseTransform transform : transforms) {
      if (transform.enabled() && transform.matches(request, original)) {
        matched++;
        modified = transform.apply(request, modified,
            reason -> skipped.accept(transform.name() + ": " + reason));
      }
    }
    return new Result(modified, matched);
  }

  private static boolean withoutBody(int status) {
    return status < 200 || status == 204 || status == 205 || status == 304;
  }

  private static List<String> bodyValues(HttpResponse response) {
    if (withoutBody(response.statusCode())) return List.of();
    try {
      return List.of(readTextBody(response, 64 * 1024));
    } catch (IOException e) {
      return List.of();
    }
  }

  private static String readTextBody(HttpResponse response, int decodedLimit) throws IOException {
    String[] media = Objects.requireNonNullElse(response.headerValue("Content-Type"), "").split(";", -1);
    String type = media[0].strip().toLowerCase(Locale.ROOT);
    boolean text = type.startsWith("text/") || type.endsWith("+json") || type.endsWith("+xml")
        || Set.of("application/json", "application/xml", "application/javascript",
            "application/x-www-form-urlencoded").contains(type);
    if (!text) throw new IOException("Response body is not a supported text type");
    for (int i = 1; i < media.length; i++) {
      String[] parameter = media[i].split("=", 2);
      if (parameter.length == 2 && parameter[0].strip().equalsIgnoreCase("charset")) {
        String charset = parameter[1].strip().replace("\"", "");
        if (!charset.equalsIgnoreCase("UTF-8") && !charset.equalsIgnoreCase("UTF8"))
          throw new IOException("Response declares a charset other than UTF-8");
      }
    }
    ByteArray body = response.body();
    if (body.length() > RequestTransform.MAX_BODY_BYTES)
      throw new IOException("Encoded response body exceeds 1 MiB");
    byte[] bytes = BodyDecoder.decode(body.getBytes(), response.headerValue("Content-Encoding"),
        decodedLimit);
    String value = RequestTransform.decode(bytes);
    if (value == null) throw new IOException("Response body is not UTF-8");
    return value;
  }
}
