package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.core.ToolSource;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.handler.*;
import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.logging.Logging;
import burp.api.montoya.persistence.PersistedObject;
import java.util.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class UpstreamHandlerTest {
  @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp;
  RuleEngine engine;
  Diagnostics diagnostics;
  OverrideHttpHandler handler;
  HttpResponseReceived response;
  HttpRequestToBeSent request;

  @BeforeEach
  void setup() {
    engine = new RuleEngine();
    diagnostics = new Diagnostics(mock(Logging.class));
    handler = new OverrideHttpHandler(engine, diagnostics);
    request = mock(HttpRequestToBeSent.class);
    HttpService service = mock(HttpService.class);
    when(service.secure()).thenReturn(true);
    when(service.host()).thenReturn("example.test");
    when(service.port()).thenReturn(443);
    when(request.httpService()).thenReturn(service);
    when(request.method()).thenReturn("GET");
    when(request.path()).thenReturn("/app.js?v=1");
    when(request.headers()).thenReturn(List.of());
    response = mock(HttpResponseReceived.class);
    ToolSource source = mock(ToolSource.class);
    when(source.isFromTool(ToolType.PROXY)).thenReturn(true);
    when(request.toolSource()).thenReturn(source);
    when(response.toolSource()).thenReturn(source);
    when(response.statusCode()).thenReturn((short) 200);
    when(response.reasonPhrase()).thenReturn("OK");
    var headers =
        List.of(
            header("Content-Encoding", "gzip"),
            header("Content-Length", "999"),
            header("Set-Cookie", "session=retained"));
    when(response.headers()).thenReturn(headers);
  }

  static HttpHeader header(String name, String value) {
    HttpHeader h = mock(HttpHeader.class);
    when(h.name()).thenReturn(name);
    when(h.value()).thenReturn(value);
    return h;
  }

  void use(Rule r) {
    engine.update(new Configuration(1, true, false, List.of(r)));
  }

  @Test
  void unmatchedIsSameInstance() {
    assertSame(response, apply());
    verify(response, never()).withBody(any(ByteArray.class));
    verify(response, never()).body();
  }

  @Test
  void localFailureIsSameInstance() {
    use(CoreTest.local(temp.resolve("missing-ctw-file")));
    assertSame(response, apply());
    assertTrue(diagnostics.events().getFirst().contains("result=failure"));
  }

  HttpResponse apply() {
    try (var requests = mockStatic(RequestToBeSentAction.class);
        var responses = mockStatic(ResponseReceivedAction.class)) {
      handler.handleHttpRequestToBeSent(request);
      var result = mock(ResponseReceivedAction.class);
      responses
          .when(() -> ResponseReceivedAction.continueWith(any(HttpResponse.class), any()))
          .thenAnswer(
              call -> {
                when(result.response()).thenReturn(call.getArgument(0));
                return result;
              });
      return handler.handleHttpResponseReceived(response).response();
    }
  }

  @Test
  void nativeReplacementAndSingleLifecycle() {
    Rule rule = CoreTest.rule();
    use(rule);
    HttpResponse modified = mock(HttpResponse.class, RETURNS_SELF);
    when(response.withBody(any(ByteArray.class))).thenReturn(modified);
    ByteArray bytes = mock(ByteArray.class);
    try (var factory = mockStatic(ByteArray.class)) {
      factory.when(() -> ByteArray.byteArray(any(byte[].class))).thenReturn(bytes);
      assertSame(modified, apply());
      assertEquals(1, diagnostics.hits(rule.id()));
      verify(response).withBody(bytes);
      verify(modified).withAddedHeader("Content-Length", "6");
      verify(modified).withAddedHeader("Set-Cookie", "session=retained");
      verify(modified, never()).withAddedHeader(eq("Content-Encoding"), anyString());
      verify(response, never()).body();
    }
  }

  @Test
  void unexpectedApiErrorFailsOpen() {
    use(CoreTest.rule());
    when(response.headers()).thenThrow(new IllegalStateException("API unavailable"));
    assertSame(response, apply());
  }

  @Test
  void responseTransformsMatchTheOriginalAndApplyInOrder() {
    Rule fallback = CoreTest.rule();
    var condition = new ResponseTransform.Condition(ResponseTransform.Source.RESPONSE,
        ResponseTransform.Field.STATUS, "", ResponseTransform.Operator.EQUALS, "2xx", false);
    var path = new ResponseTransform.Condition(ResponseTransform.Source.REQUEST,
        ResponseTransform.Field.PATH, "", ResponseTransform.Operator.PREFIX, "/app.js", false);
    var status = new ResponseTransform("Status", true, List.of(path, condition),
        List.of(new ResponseTransform.Action(ResponseTransform.Field.STATUS, "",
            RequestTransform.Mode.SET, "", "202")));
    var header = new ResponseTransform("Header", true, List.of(new ResponseTransform.Condition(
        ResponseTransform.Source.RESPONSE, ResponseTransform.Field.STATUS, "",
        ResponseTransform.Operator.EQUALS, "200", false)),
        List.of(new ResponseTransform.Action(ResponseTransform.Field.HEADER, "X-Scenario",
            RequestTransform.Mode.SET, "", "preview")));
    var rule = new Rule(fallback.id(), fallback.enabled(), fallback.name(), fallback.protocol(),
        fallback.host(), fallback.hostMode(), fallback.ports(), fallback.methods(), fallback.path(),
        fallback.pathMode(), fallback.matchQuery(), fallback.conditions(), fallback.inScopeOnly(),
        fallback.type(), fallback.content(), fallback.file(), fallback.contentType(), true,
        Rule.ExecutionMode.IMMEDIATE, fallback.responseStatus(), fallback.responseHeaders(),
        Rule.ResponseMode.MATCH_REPLACE, List.of(status, header));
    Configuration config = new Configuration(Configuration.SCHEMA_VERSION, true, false, List.of(rule));
    Configuration reloaded = Configuration.fromJson(config.toJson());
    assertEquals(rule, reloaded.rules().getFirst());
    engine.update(reloaded);

    when(request.body()).thenReturn(mock(ByteArray.class));
    when(request.pathWithoutQuery()).thenReturn("/app.js");
    var requestHeaders = List.of(
        header("If-None-Match", "old"), header("Range", "bytes=0-10"), header("Cookie", "sample"));
    when(request.headers()).thenReturn(requestHeaders);
    when(request.withRemovedHeader(anyString())).thenReturn(request);
    when(request.withAddedHeader(anyString(), anyString())).thenReturn(request);
    HttpResponse afterStatus = mock(HttpResponse.class, RETURNS_SELF);
    HttpResponse afterHeader = mock(HttpResponse.class);
    when(response.statusCode()).thenReturn((short) 200);
    when(response.withStatusCode((short) 202)).thenReturn(afterStatus);
    when(afterStatus.statusCode()).thenReturn((short) 202);
    when(afterStatus.headers()).thenReturn(List.of());
    when(afterStatus.withAddedHeader("X-Scenario", "preview")).thenReturn(afterHeader);
    assertSame(afterHeader, apply());
    verify(response).withStatusCode((short) 202);
    verify(afterStatus).withAddedHeader("X-Scenario", "preview");
    verify(request).withRemovedHeader("If-None-Match");
    verify(request).withRemovedHeader("Range");
    verify(request, never()).withRemovedHeader("Cookie");
    verify(request).withAddedHeader("Cache-Control", "no-cache");
  }

  @Test
  void noCacheRestrictedToExplicitMatch() {
    var headers =
        List.of(
            header("If-None-Match", "old"),
            header("Authorization", "sensitive"),
            header("Range", "bytes=0-10"));
    when(request.headers()).thenReturn(headers);
    use(CoreTest.rule());
    assertSame(request, prepare());
    Rule r = CoreTest.rule();
    use(
        new Rule(
            r.id(),
            true,
            r.name(),
            r.protocol(),
            r.host(),
            r.port(),
            r.method(),
            r.path(),
            true,
            r.mode(),
            r.type(),
            r.content(),
            "",
            "",
            true));
    HttpRequest modified = mock(HttpRequest.class, RETURNS_SELF);
    when(request.withRemovedHeader(anyString())).thenReturn(modified);
    assertSame(modified, prepare());
    verify(request).withRemovedHeader("If-None-Match");
    verify(modified).withRemovedHeader("Range");
    verify(modified, never()).withRemovedHeader("Authorization");
    verify(modified).withAddedHeader("Cache-Control", "no-cache");
    when(request.path()).thenReturn("/unmatched");
    assertSame(request, prepare());
  }

  HttpRequest prepare() {
    try (var actions = mockStatic(RequestToBeSentAction.class)) {
      var result = mock(RequestToBeSentAction.class);
      actions
          .when(() -> RequestToBeSentAction.continueWith(any(HttpRequest.class), any()))
          .thenAnswer(
              call -> {
                when(result.request()).thenReturn(call.getArgument(0));
                return result;
              });
      // Use a fresh transaction ID on every request.
      int nextId = request.messageId() + 1;
      when(request.messageId()).thenReturn(nextId);
      return handler.handleHttpRequestToBeSent(request).request();
    }
  }

  @Test
  void projectStorageIsolation() {
    PersistedObject first = mock(PersistedObject.class), second = mock(PersistedObject.class);
    var c = new Configuration(1, true, false, List.of(CoreTest.rule()));
    new ProjectStore(first).save(c);
    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(first).setString(eq("changetheworld.config.v1"), json.capture());
    when(first.getString(anyString())).thenReturn(json.getValue());
    assertEquals(c, new ProjectStore(first).load());
    assertEquals(Configuration.empty(), new ProjectStore(second).load());
    verify(second).getString("changetheworld.config.v1");
    verifyNoMoreInteractions(second);
  }

  @Test
  void loggingRedactsQueriesAndBoundsEvents() {
    Rule r = CoreTest.rule();
    for (int i = 0; i < 400; i++)
      diagnostics.record(
          r,
          new Rule.Request("https", "example.test", 443, "GET", "/app.js?token=secret"),
          true,
          null);
    assertEquals(300, diagnostics.events().size());
    assertEquals(400, diagnostics.hits(r.id()));
    assertFalse(String.join("\n", diagnostics.events()).contains("token=secret"));
  }
}
