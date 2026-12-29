package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.proxy.ProxyHistoryFilter;
import burp.api.montoya.proxy.ProxyHttpRequestResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProxyImportTest {
  static ByteArray bytes(byte[] data) {
    ByteArray body = mock(ByteArray.class);
    when(body.length()).thenReturn(data.length);
    when(body.getBytes()).thenReturn(data);
    when(body.subArray(anyInt(), anyInt())).thenAnswer(i ->
        bytes(Arrays.copyOfRange(data, i.getArgument(0), i.getArgument(1))));
    return body;
  }

  static ProxyHttpRequestResponse item(int id, long time, String path, int status, String text) {
    ProxyHttpRequestResponse item = mock(ProxyHttpRequestResponse.class);
    HttpRequest request = mock(HttpRequest.class);
    HttpResponse response = mock(HttpResponse.class);
    HttpService service = mock(HttpService.class);
    when(service.host()).thenReturn("api.test");
    when(service.port()).thenReturn(443);
    when(service.secure()).thenReturn(true);
    when(request.httpService()).thenReturn(service);
    when(request.method()).thenReturn("GET");
    when(request.path()).thenReturn(path);
    when(request.url()).thenReturn("https://api.test" + path);
    doReturn(bytes(new byte[0])).when(request).body();
    when(request.headers()).thenReturn(List.of());
    when(response.statusCode()).thenReturn((short) status);
    doReturn(bytes(text.getBytes(StandardCharsets.UTF_8))).when(response).body();
    when(response.headerValue("Content-Type")).thenReturn("application/json");
    when(response.headers()).thenReturn(List.of());
    ByteArray raw = bytes(("HTTP/1.1 " + status + " Result\r\nContent-Type: application/json\r\n\r\n" + text)
        .getBytes(StandardCharsets.UTF_8));
    when(response.toByteArray()).thenReturn(raw);
    when(item.id()).thenReturn(id);
    when(item.time()).thenReturn(Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC));
    when(item.finalRequest()).thenReturn(request);
    when(item.originalResponse()).thenReturn(response);
    when(item.response()).thenReturn(response);
    return item;
  }

  static MontoyaApi api(List<ProxyHttpRequestResponse> history) {
    MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    when(api.proxy().history(any(ProxyHistoryFilter.class))).thenAnswer(i -> {
      ProxyHistoryFilter filter = i.getArgument(0);
      return history.stream().filter(filter::matches).toList();
    });
    when(api.scope().isInScope(anyString())).thenReturn(true);
    return api;
  }

  static ProxyImport.Rule rule(ProxyImport.Field field, String name,
      MatchCondition.Operator operator, String value, boolean not) {
    return new ProxyImport.Rule(field, name, operator, value, not);
  }

  static ProxyImport.Options options(List<ProxyImport.Rule> rules, boolean any,
      ProxyImport.Policy policy, boolean keep, boolean scope) {
    return new ProxyImport.Options(rules, any, policy, keep, scope);
  }

  @Test
  void filtersBeforeChoosingNewestAndIgnoresHistoryIterationOrder() {
    var old = item(1, 100, "/data", 200, "wanted");
    var newer = item(2, 200, "/data", 200, "wanted-new");
    var error = item(3, 300, "/data", 401, "expired");
    var filter = rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false);
    var preview = ProxyImport.collect(api(List.of(error, newer, old)),
        options(List.of(filter), false, ProxyImport.Policy.NEWEST, false, false),
        List.of(), () -> false);
    assertEquals(Set.of(2), preview.selectedIds());
    assertEquals(2, preview.matches().size());
    assertEquals(1, preview.filtered());
  }

  @Test
  void staticAssetsUseMimeTypeAndHtmlRequiresOptInEvenWithOrRules() {
    var css = item(1, 100, "/style?v=1", 200, "body{}");
    var html = item(2, 200, "/", 200, "<html></html>");
    var json = item(3, 300, "/api.css", 200, "{}");
    when(css.originalResponse().headerValue("Content-Type")).thenReturn("Text/Css; charset=UTF-8");
    when(html.originalResponse().headerValue("Content-Type")).thenReturn("text/html");
    var status = rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false);
    var api = api(List.of(css, html, json));
    var assets = new ProxyImport.Options(List.of(status), true, ProxyImport.Policy.NEWEST,
        false, false, true, false);
    var withHtml = new ProxyImport.Options(List.of(status), true, ProxyImport.Policy.NEWEST,
        false, false, true, true);
    assertEquals(Set.of(1), ProxyImport.collect(api, assets, List.of(), () -> false).selectedIds());
    assertEquals(Set.of(1, 2), ProxyImport.collect(api, withHtml, List.of(), () -> false).selectedIds());
    assertEquals(withHtml, ProxyImport.Options.fromJson(withHtml.toJson()));
  }

  @Test
  void recordingPreflightEvaluatesOnlyRequestRulesAndPreservesOrAlternatives() {
    var host = rule(ProxyImport.Field.HOST, "", MatchCondition.Operator.EQUALS, "assets.test", false);
    var method = rule(ProxyImport.Field.METHOD, "", MatchCondition.Operator.EQUALS, "POST", false);
    var status = rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false);
    var request = CoreTest.request("GET", "api.test", 443, "/data");
    assertFalse(new ProxyImport.Filter(List.of(host, status), false, false, false).couldRecord(request).matched());
    assertFalse(new ProxyImport.Filter(List.of(host, method), true, false, false).couldRecord(request).matched());
    assertTrue(new ProxyImport.Filter(List.of(host, status), true, false, false).couldRecord(request).matched());
    assertTrue(new ProxyImport.Filter(List.of(), false, true, false).couldRecord(request).matched());
    assertTrue(ProxyImport.staticAsset("application/font-woff2", false));
    assertTrue(ProxyImport.staticAsset("application/x-font-ttf", false));
    assertTrue(ProxyImport.staticAsset("application/wasm", false));
  }

  @Test
  void supportsEarliestPreferredSuccessfulAndManualSelection() {
    var good = item(1, 100, "/data", 200, "ok");
    var empty = item(2, 200, "/data", 204, "");
    var error = item(3, 300, "/data", 500, "error");
    var api = api(List.of(empty, error, good));
    assertEquals(Set.of(1), ProxyImport.collect(api, ProxyImport.Options.defaults(), List.of(), () -> false)
        .selectedIds());
    assertEquals(Set.of(1), ProxyImport.collect(api,
        options(List.of(), false, ProxyImport.Policy.OLDEST, false, false), List.of(), () -> false)
        .selectedIds());
    assertEquals(Set.of(), ProxyImport.collect(api,
        options(List.of(), false, ProxyImport.Policy.MANUAL, false, false), List.of(), () -> false)
        .selectedIds());
  }

  @Test
  void combinesRequestAndResponseConditionsWithNotAndAny() {
    var wanted = item(1, 100, "/data", 200, "{\"ok\":true}");
    HttpHeader header = mock(HttpHeader.class);
    when(header.name()).thenReturn("X-Environment");
    when(header.value()).thenReturn("uat");
    when(wanted.finalRequest().headers()).thenReturn(List.of(header));
    var rules = List.of(
        rule(ProxyImport.Field.REQUEST_HEADER, "x-environment", MatchCondition.Operator.EQUALS, "uat", false),
        rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.CONTAINS, "expired", true));
    var api = api(List.of(wanted));
    assertEquals(Set.of(1), ProxyImport.collect(api,
        options(rules, false, ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false).selectedIds());
    var missing = rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "201", false);
    assertTrue(ProxyImport.collect(api, options(List.of(rules.getFirst(), missing), false,
        ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false).matches().isEmpty());
    assertEquals(1, ProxyImport.collect(api, options(List.of(rules.getFirst(), missing), true,
        ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false).matches().size());
  }

  @Test
  void canKeepExistingRecordingsAndSeparatesDifferentPostBodies() {
    var one = item(1, 100, "/data", 200, "one");
    var two = item(2, 200, "/data", 200, "two");
    HttpRequest secondRequest = two.finalRequest();
    doReturn(bytes("different".getBytes(StandardCharsets.UTF_8))).when(secondRequest).body();
    Replay.Exchange existing = new Replay.Exchange("saved", "GET", "https", "API.TEST", 443,
        "/data", "", 200, "application/json", 2, "hash", 50, "history");
    var result = ProxyImport.collect(api(List.of(one, two)), ProxyImport.Options.defaults(),
        List.of(existing), () -> false);
    assertEquals(Set.of(2), result.selectedIds());
    assertEquals(2, result.matches().size());
  }

  @Test
  void importsOriginalResponsesHonorsTargetScopeAndSkipsMissingResponses() {
    var one = item(1, 100, "/data", 401, "original");
    var edited = item(2, 100, "/data", 200, "edited").response();
    when(one.response()).thenReturn(edited);
    clearInvocations(one);
    var missing = item(3, 200, "/missing", 200, "");
    when(missing.originalResponse()).thenReturn(null);
    var status = rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false);
    var api = api(List.of(one, missing));
    var original = ProxyImport.collect(api, options(List.of(status), false,
        ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false);
    assertTrue(original.matches().isEmpty());
    assertEquals(1, original.unusable());
    verify(one, never()).response();
    when(api.scope().isInScope(anyString())).thenReturn(false);
    assertTrue(ProxyImport.collect(api, options(List.of(), false,
        ProxyImport.Policy.NEWEST, false, true), List.of(), () -> false).matches().isEmpty());
  }

  @Test
  void invalidRegexIsRejectedBeforeReadingHistoryAndSettingsRoundTrip() {
    var invalid = rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.REGEX, "[", false);
    var api = api(List.of());
    assertThrows(IllegalArgumentException.class, () -> ProxyImport.collect(api,
        options(List.of(invalid), false, ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false));
    verify(api.proxy(), never()).history(any(ProxyHistoryFilter.class));
    var valid = options(List.of(rule(ProxyImport.Field.RESPONSE_STATUS, "",
        MatchCondition.Operator.REGEX, "^2\\d\\d$", false)), true, ProxyImport.Policy.OLDEST, true, true);
    assertEquals(valid, ProxyImport.Options.fromJson(valid.toJson()));
  }

  @Test
  void headerExistsIncludesEmptyValuesAndUnavailableBodyCannotPassNot() {
    var one = item(1, 100, "/data", 200, "compressed");
    HttpHeader header = mock(HttpHeader.class);
    when(header.name()).thenReturn("X-Empty");
    when(header.value()).thenReturn("");
    when(one.response().headers()).thenReturn(List.of(header));
    var exists = rule(ProxyImport.Field.RESPONSE_HEADER, "x-empty", MatchCondition.Operator.EXISTS, "", false);
    assertEquals(1, ProxyImport.collect(api(List.of(one)), options(List.of(exists), false,
        ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false).matches().size());
    when(one.response().headerValue("Content-Encoding")).thenReturn("br");
    var not = rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.CONTAINS, "error", true);
    assertTrue(ProxyImport.collect(api(List.of(one)), options(List.of(not), false,
        ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false).matches().isEmpty());
  }

  @Test
  void responseBodyRulesDecodeGzipAndReadOnlyTheFirst64KiB() throws Exception {
    var one = item(1, 100, "/data", 200, "wire");
    var compressed = new java.io.ByteArrayOutputStream();
    try (var gzip = new java.util.zip.GZIPOutputStream(compressed)) {
      gzip.write("{\"chosen\":true}".getBytes(StandardCharsets.UTF_8));
    }
    HttpResponse response = one.response();
    doReturn(bytes(compressed.toByteArray())).when(response).body();
    when(response.headerValue("Content-Encoding")).thenReturn("gzip");
    var body = rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.CONTAINS, "chosen", false);
    var settings = options(List.of(body), false, ProxyImport.Policy.NEWEST, false, false);
    assertEquals(1, ProxyImport.collect(api(List.of(one)), settings, List.of(), () -> false).matches().size());
    doReturn(bytes(("a".repeat(MatchInput.MAX_BODY_BYTES) + "chosen").getBytes(StandardCharsets.UTF_8)))
        .when(response).body();
    when(response.headerValue("Content-Encoding")).thenReturn(null);
    assertTrue(ProxyImport.collect(api(List.of(one)), settings, List.of(), () -> false).matches().isEmpty());
  }

  @Test
  void oversizedResponsesAreNotCopiedAndCancellationStopsSelection() {
    var one = item(1, 100, "/data", 200, "ok");
    ByteArray oversized = mock(ByteArray.class);
    when(oversized.length()).thenReturn(ReplayStore.MAX_RESPONSE + 1);
    when(one.response().body()).thenReturn(oversized);
    var result = ProxyImport.collect(api(List.of(one)), ProxyImport.Options.defaults(), List.of(), () -> false);
    assertEquals(1, result.unusable());
    verify(oversized, never()).getBytes();
    assertThrows(java.util.concurrent.CancellationException.class, () -> ProxyImport.collect(
        api(List.of(one)), ProxyImport.Options.defaults(), List.of(), () -> true));
  }

  @Test
  void timestampsThenHistoryIdsProvideStableTieBreaking() {
    var a = item(1, 100, "/data", 200, "first");
    var b = item(2, 100, "/data", 200, "second");
    var settings = options(List.of(), false, ProxyImport.Policy.NEWEST, false, false);
    assertEquals(Set.of(2), ProxyImport.collect(api(List.of(b, a)), settings, List.of(), () -> false).selectedIds());
    assertEquals(Set.of(2), ProxyImport.collect(api(List.of(a, b)), settings, List.of(), () -> false).selectedIds());
  }

  @Test
  void reportsScanProgressAndCancellationDoesNotPublishACompletedPreview() {
    var a = item(1, 100, "/a", 200, "ok");
    var b = item(2, 200, "/b", 401, "expired");
    var rule = rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false);
    var settings = options(List.of(rule), false, ProxyImport.Policy.NEWEST, false, false);
    var progress = new ArrayList<ProxyImport.ScanProgress>();
    ProxyImport.collect(api(List.of(a, b)), settings, List.of(), () -> false, progress::add);
    assertEquals(new ProxyImport.ScanProgress(2, 1, 1, 0, 0), progress.getLast());
    var cancel = new java.util.concurrent.atomic.AtomicBoolean();
    assertThrows(java.util.concurrent.CancellationException.class, () -> ProxyImport.collect(
        api(List.of(a, b)), settings, List.of(), cancel::get, value -> {
          if (value.scanned() == 1) cancel.set(true);
        }));
  }

  @Test
  void slowBodyReadsDoNotConsumeTheRegexEvaluationBudget() {
    var item = item(1, 100, "/data", 200, "chosen");
    var body = item.originalResponse().body();
    var bytes = body.getBytes();
    when(body.getBytes()).thenAnswer(call -> {
      Thread.sleep(100); // Reproduce a slow native body read before regex evaluation starts.
      return bytes;
    });
    var regex = rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.REGEX, "chosen", false);
    var result = ProxyImport.collect(api(List.of(item)), options(List.of(regex), false,
        ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false);
    assertEquals(1, result.matches().size());
    assertEquals(0, result.filtered());
    assertEquals(0, result.regexTimeouts());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void regexTimeoutsAreReportedSeparatelyAndNeverPassViaNot(boolean negate) {
    var item = item(1, 100, "/data", 200, "a".repeat(16_384) + "!");
    var regex = rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.REGEX, "(a+)+$", negate);
    var progress = new ArrayList<ProxyImport.ScanProgress>();
    var result = org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(2), () ->
        ProxyImport.collect(api(List.of(item)), options(List.of(regex), false,
            ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false, progress::add));
    assertTrue(result.matches().isEmpty());
    assertEquals(1, result.regexTimeouts());
    assertEquals(0, result.filtered());
    assertEquals(1, progress.getLast().regexTimeouts());
  }

  @Test
  void anotherOrConditionCanStillMatchWhileARegexTimeoutIsReported() {
    var item = item(1, 100, "/data", 200, "a".repeat(16_384) + "!");
    var regex = rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.REGEX, "(a+)+$", true);
    var status = rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false);
    var result = ProxyImport.collect(api(List.of(item)), options(List.of(regex, status), true,
        ProxyImport.Policy.NEWEST, false, false), List.of(), () -> false);
    assertEquals(1, result.matches().size());
    assertEquals(1, result.regexTimeouts());
    assertEquals(0, result.filtered());
  }
}
