package changetheworld;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public record Configuration(int schemaVersion, boolean enabled, boolean debug, List<Rule> rules) {
  public static final int MAX_JSON = 32 * 1024 * 1024;
  public static final int SCHEMA_VERSION = 4;
  private static final Gson JSON =
      new GsonBuilder()
          .registerTypeAdapter(
              Rule.ExecutionMode.class,
              (JsonDeserializer<Rule.ExecutionMode>)
                  (value, type, context) -> Rule.ExecutionMode.valueOf(value.getAsString()))
          .setStrictness(Strictness.STRICT)
          .setPrettyPrinting()
          .disableHtmlEscaping()
          .create();

  public Configuration {
    if (schemaVersion < 1 || schemaVersion > SCHEMA_VERSION)
      throw new IllegalArgumentException("Unsupported configuration schema");
    schemaVersion = SCHEMA_VERSION;
    if (rules == null || rules.size() > 500)
      throw new IllegalArgumentException("Configuration allows at most 500 rules");
    rules = List.copyOf(rules);
    Set<UUID> ids = new HashSet<>();
    long estimatedSize = 256;
    for (Rule rule : rules) {
      Objects.requireNonNull(rule, "Rule");
      for (String value :
          List.of(
              rule.name(),
              rule.protocol(),
              rule.host(),
              rule.ports(),
              rule.methods(),
              rule.path(),
              rule.content(),
              rule.file(),
              rule.contentType(),
              rule.responseHeaders())) estimatedSize += escapedSize(value);
      for (MatchCondition condition : rule.conditions()) {
        estimatedSize += escapedSize(condition.field().name());
        estimatedSize += escapedSize(condition.name());
        estimatedSize += escapedSize(condition.operator().name());
        estimatedSize += escapedSize(condition.value());
        estimatedSize += 128;
      }
      estimatedSize += 1024;
      if (estimatedSize > MAX_JSON)
        throw new IllegalArgumentException("Configuration exceeds 32 MiB");
      if (!ids.add(rule.id())) throw new IllegalArgumentException("Duplicate rule ID");
      rule.compile();
    }
  }

  private static long escapedSize(String value) {
    long count = value.getBytes(StandardCharsets.UTF_8).length;
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c < 32) count += 5;
      else if (c == '"' || c == '\\') count++;
    }
    return count;
  }

  public static Configuration empty() {
    return new Configuration(SCHEMA_VERSION, true, false, List.of());
  }

  public String toJson() {
    String result = JSON.toJson(this);
    if (result.getBytes(StandardCharsets.UTF_8).length > MAX_JSON)
      throw new IllegalArgumentException("Configuration exceeds 32 MiB");
    return result;
  }

  public static Configuration fromJson(String json) {
    if (json == null || json.length() > MAX_JSON)
      throw new IllegalArgumentException("Invalid configuration size");
    try (var reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(json))) {
      reader.setNestingLimit(16);
      JsonElement tree = JSON.fromJson(reader, JsonElement.class);
      if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT)
        throw new IllegalArgumentException("Trailing JSON content");
      if (tree == null || !tree.isJsonObject())
        throw new IllegalArgumentException("Empty configuration");
      JsonObject migrated = migrate(tree.getAsJsonObject());
      Configuration result = JSON.fromJson(migrated, Configuration.class);
      if (result == null) throw new IllegalArgumentException("Empty configuration");
      return result;
    } catch (RuntimeException | java.io.IOException e) {
      throw new IllegalArgumentException("Invalid configuration JSON", e);
    }
  }

  private static JsonObject migrate(JsonObject root) {
    JsonElement version = root.get("schemaVersion");
    if (version == null
        || !version.isJsonPrimitive()
        || !version.getAsJsonPrimitive().isNumber())
      throw new IllegalArgumentException("Missing configuration schema");
    int schema = version.getAsInt();
    if (schema < 1 || schema > SCHEMA_VERSION)
      throw new IllegalArgumentException("Unsupported configuration schema");
    if (schema < 3) {
      JsonElement rules = root.get("rules");
      if (rules == null || !rules.isJsonArray())
        throw new IllegalArgumentException("Configuration rules must be an array");
      for (JsonElement element : rules.getAsJsonArray()) {
        if (!element.isJsonObject()) throw new IllegalArgumentException("Invalid rule");
        JsonObject rule = element.getAsJsonObject();
        moveAsString(rule, "port", "ports");
        move(rule, "method", "methods");
        JsonElement oldMode = rule.remove("mode");
        if (oldMode != null) {
          rule.add("hostMode", oldMode.deepCopy());
          rule.add("pathMode", oldMode.deepCopy());
        }
        if (!rule.has("conditions")) rule.add("conditions", new JsonArray());
        if (!rule.has("inScopeOnly")) rule.addProperty("inScopeOnly", false);
      }
    }
    if (schema < SCHEMA_VERSION) root.addProperty("schemaVersion", SCHEMA_VERSION);
    return root;
  }

  private static void move(JsonObject object, String oldName, String newName) {
    JsonElement value = object.remove(oldName);
    if (value != null) object.add(newName, value);
  }

  private static void moveAsString(JsonObject object, String oldName, String newName) {
    JsonElement value = object.remove(oldName);
    if (value != null && value.isJsonPrimitive())
      object.addProperty(newName, value.getAsString());
  }
}
