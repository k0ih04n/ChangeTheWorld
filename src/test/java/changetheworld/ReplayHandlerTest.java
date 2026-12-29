package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.core.*;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.handler.*;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.logging.Logging;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;

class ReplayHandlerTest {
  MockedStatic<RequestToBeSentAction> actions;
  MockedStatic<ResponseReceivedAction> responses;
  MockedStatic<HttpResponse> factory;
  MockedStatic<ByteArray> bytes;
  Replayer replayer = mock(Replayer.class);
  RuleEngine engine = new RuleEngine();
  OverrideHttpHandler handler;
  HttpRequestToBeSent request = mock(HttpRequestToBeSent.class);
  HttpResponse built = mock(HttpResponse.class, RETURNS_SELF);
  List<String> calls = new ArrayList<>();
  byte[] wire;

  @BeforeEach
  void setup() {
    handler = new OverrideHttpHandler(engine, new Router(), replayer,
        new Diagnostics(mock(Logging.class)));
    actions = mockStatic(RequestToBeSentAction.class);
    responses = mockStatic(ResponseReceivedAction.class);
    factory = mockStatic(HttpResponse.class);
    bytes = mockStatic(ByteArray.class);
    bytes.when(() -> ByteArray.byteArray(any(byte[].class))).thenAnswer(c -> {
      wire = (byte[]) c.getRawArguments()[0];
      return mock(ByteArray.class);
    });
    factory.when(() -> HttpResponse.httpResponse(any(ByteArray.class))).thenReturn(built);
    actions.when(() -> RequestToBeSentAction.spoof(any(HttpResponse.class), any()))
        .thenAnswer(c -> { calls.add("spoof"); return mock(RequestToBeSentAction.class); });
    actions.when(() -> RequestToBeSentAction.continueWith(any(HttpRequest.class), any()))
        .thenAnswer(c -> { calls.add("continue"); return mock(RequestToBeSentAction.class); });
    responses.when(() -> ResponseReceivedAction.continueWith(any(HttpResponse.class), any()))
        .thenReturn(mock(ResponseReceivedAction.class));
    HttpService service = mock(HttpService.class);
    when(service.secure()).thenReturn(true);
    when(service.host()).thenReturn("shop.test");
    when(service.port()).thenReturn(443);
    when(request.httpService()).thenReturn(service);
    when(request.method()).thenReturn("GET");
    when(request.path()).thenReturn("/a");
    when(request.messageId()).thenReturn(5);
    when(request.httpVersion()).thenReturn("HTTP/1.1");
    when(request.headers()).thenReturn(List.of());
    ToolSource source = mock(ToolSource.class);
    when(source.isFromTool(ToolType.PROXY)).thenReturn(true);
    when(source.toolType()).thenReturn(ToolType.PROXY);
    when(request.toolSource()).thenReturn(source);
    ByteArray body = mock(ByteArray.class);
    when(body.getBytes()).thenReturn(new byte[0]);
    when(request.body()).thenReturn(body);
    when(replayer.config()).thenReturn(Replayer.Config.empty());
  }

  @AfterEach
  void cleanup() {
    handler.close();
    bytes.close();
    factory.close();
    responses.close();
    actions.close();
  }

  @SuppressWarnings("unchecked")
  void decide(Replayer.Decision decision) {
    when(replayer.decide(any(), any(), any(Supplier.class))).thenReturn(decision);
  }

  @Test
  void hitIsSpoofedFromTheRecording() {
    Replay.Exchange e = new Replay.Exchange("abcdef123456", "GET", "https", "shop.test", 443,
        "/a", "", 200, "", 1, "h", 0, "test");
    decide(new Replayer.Hit(e, "HTTP/1.1 200 OK\r\n\r\nx".getBytes(StandardCharsets.ISO_8859_1)));
    handler.handleHttpRequestToBeSent(request);
    assertEquals(List.of("spoof"), calls);
    verify(built).withHttpVersion("HTTP/1.1");
  }

  @Test
  void strictMissIsALocal504() {
    decide(new Replayer.Blocked("https://shop.test:443/a"));
    handler.handleHttpRequestToBeSent(request);
    assertEquals(List.of("spoof"), calls);
    assertTrue(new String(wire, StandardCharsets.UTF_8).startsWith("HTTP/1.1 504"));
  }

  @Test
  void hybridRequestRulesCanRejectBeforeCopyingTheBody() {
    var host = new ProxyImport.Rule(ProxyImport.Field.HOST, "", MatchCondition.Operator.EQUALS,
        "different.test", false);
    var capture = new Replayer.Capture("c.sample",
        new ProxyImport.Filter(List.of(host), false, false, false), true);
    decide(new Replayer.Fetch(true, capture));
    clearInvocations(request);
    handler.handleHttpRequestToBeSent(request);
    assertEquals(List.of("continue"), calls);
    verify(request, never()).body();
  }

  @Test
  void responseTransformsDoNotOverlayAnOfflineRecording() {
    var tweak = new ResponseTransform("Header", true, List.of(),
        List.of(new ResponseTransform.Action(ResponseTransform.Field.HEADER, "X-Scenario",
            RequestTransform.Mode.SET, "", "upstream")));
    var rule = new Rule(UUID.randomUUID(), true, "Test", "https", "shop.test", Rule.HostMode.EXACT,
        "443", "GET", "/a", Rule.PathMode.EXACT, false, List.of(), false,
        Rule.OverrideType.INLINE_BODY, "saved full override", "", "", false,
        Rule.ExecutionMode.UPSTREAM_RESPONSE, 200, "", Rule.ResponseMode.MATCH_REPLACE, List.of(tweak));
    engine.update(new Configuration(Configuration.SCHEMA_VERSION, true, false, List.of(rule)));
    var exchange = new Replay.Exchange("abcdef123456", "GET", "https", "shop.test", 443,
        "/a", "", 200, "", 1, "h", 0, "test");
    byte[] recording = "HTTP/1.1 200 OK\r\n\r\nx".getBytes(StandardCharsets.ISO_8859_1);
    decide(new Replayer.Hit(exchange, recording));

    handler.handleHttpRequestToBeSent(request);

    assertEquals(List.of("spoof"), calls);
    verify(built).withHttpVersion("HTTP/1.1");
    verifyNoMoreInteractions(built);
  }

  @Test
  void hybridMissGoesUpstreamAndRecordsTheRawResponseOnce() {
    decide(new Replayer.Fetch(true));
    handler.handleHttpRequestToBeSent(request);
    assertEquals(List.of("continue"), calls);
    HttpResponseReceived response = mock(HttpResponseReceived.class);
    when(response.messageId()).thenReturn(5);
    when(response.statusCode()).thenReturn((short) 200);
    ByteArray raw = mock(ByteArray.class);
    when(raw.getBytes()).thenReturn("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
    when(response.toByteArray()).thenReturn(raw);
    when(response.body()).thenReturn(raw);
    handler.handleHttpResponseReceived(response);
    handler.handleHttpResponseReceived(response);
    verify(replayer, times(1)).record(any(), any(), any(), any());
  }

  @Test
  void hybridStaticFilterRecordsCssButLeavesJsonAndHtmlOut() {
    var capture = new Replayer.Capture("c.sample", new ProxyImport.Filter(List.of(), false, true, false), true);
    decide(new Replayer.Fetch(true, capture));
    HttpResponseReceived response = mock(HttpResponseReceived.class);
    when(response.messageId()).thenReturn(5);
    when(response.statusCode()).thenReturn((short) 200);
    ByteArray body = mock(ByteArray.class);
    when(body.getBytes()).thenReturn("HTTP/1.1 200 OK\r\n\r\nstyle".getBytes(StandardCharsets.UTF_8));
    when(response.body()).thenReturn(body);
    when(response.toByteArray()).thenReturn(body);
    when(response.headerValue("Content-Type")).thenReturn("application/json", "text/html",
        "Text/Css; charset=UTF-8");

    for (int i = 0; i < 3; i++) {
      handler.handleHttpRequestToBeSent(request);
      handler.handleHttpResponseReceived(response);
    }

    assertEquals(List.of("continue", "continue", "continue"), calls);
    verify(response, times(1)).toByteArray();
    verify(replayer, times(1)).record(any(), any(), any(), any(), eq(capture));
  }
}
