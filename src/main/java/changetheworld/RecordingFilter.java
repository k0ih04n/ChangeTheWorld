package changetheworld;

import com.google.gson.Gson;
import java.util.List;
import java.util.Set;

record RecordingFilter(List<ProxyImport.Rule> rules, boolean matchAny, boolean staticAssets,
    boolean includeHtml, boolean allowNewOrigins) {
  static final Set<ProxyImport.Field> FIELDS = Set.of(ProxyImport.Field.HOST, ProxyImport.Field.PATH,
      ProxyImport.Field.METHOD, ProxyImport.Field.RESPONSE_STATUS, ProxyImport.Field.CONTENT_TYPE);
  private static final Gson JSON = new Gson();

  RecordingFilter {
    rules = rules == null ? List.of() : List.copyOf(rules);
    if (rules.size() > 32 || rules.stream().anyMatch(rule -> !FIELDS.contains(rule.field())))
      throw new IllegalArgumentException("Recording filters allow up to 32 metadata rules.");
    if (allowNewOrigins && rules.isEmpty() && !staticAssets)
      throw new IllegalArgumentException("Add a filter before allowing new hosts.");
  }

  static RecordingFilter defaults() {
    return new RecordingFilter(List.of(), false, false, false, false);
  }

  ProxyImport.Filter compile() { return new ProxyImport.Filter(rules, matchAny, staticAssets, includeHtml); }
  String toJson() { return JSON.toJson(this); }
  static RecordingFilter fromJson(String json) {
    return json == null ? defaults() : java.util.Objects.requireNonNull(JSON.fromJson(json, RecordingFilter.class));
  }
}
