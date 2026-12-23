package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static changetheworld.RouterTest.config;

import burp.api.montoya.core.Annotations;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.core.ToolSource;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.handler.*;
import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.logging.Logging;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;

class RouterHandlerTest {
  MockedStatic<RequestToBeSentAction> actions;
  MockedStatic<ResponseReceivedAction> responses;
  MockedStatic<HttpService> services;
  Router router = new Router();
  RuleEngine engine = new RuleEngine();
  OverrideHttpHandler handler;
  HttpRequestToBeSent request = mock(HttpRequestToBeSent.class);
  HttpRequest routed = mock(HttpRequest.class, RETURNS_SELF);
  Annotations notes = mock(Annotations.class);
  ToolSource source = mock(ToolSource.class);
  HttpService target = mock(HttpService.class);
  List<Object[]> continued = new ArrayList<>();

  @BeforeEach
  void setup() {
    handler = new OverrideHttpHandler(engine, router, new Diagnostics(mock(Logging.class)));
    actions = mockStatic(RequestToBeSentAction.class);
    responses = mockStatic(ResponseReceivedAction.class);
    services = mockStatic(HttpService.class);
    actions
        .when(() -> RequestToBeSentAction.continueWith(any(HttpRequest.class), any()))
        .thenAnswer(call -> {
          continued.add(call.getArguments());
          return mock(RequestToBeSentAction.class);
        });
    responses
        .when(() -> ResponseReceivedAction.continueWith(any(HttpResponse.class), any()))
        .thenAnswer(call -> {
          continued.add(call.getArguments());
          return mock(ResponseReceivedAction.class);
        });
    services.when(() -> HttpService.httpService("uat.test", 8443, true)).thenReturn(target);
    HttpService service = mock(HttpService.class);
    when(service.secure()).thenReturn(true);
    when(service.host()).thenReturn("prod.test");
    when(service.port()).thenReturn(443);
    when(request.httpService()).thenReturn(service);
    when(request.method()).thenReturn("GET");
    when(request.path()).thenReturn("/login");
    when(request.messageId()).thenReturn(7);
    when(request.toolSource()).thenReturn(source);
    when(request.annotations()).thenReturn(notes);
    when(notes.withNotes(anyString())).thenReturn(notes);
    HttpHeader cookie = RouterTestHeaders.header("Cookie", "prod=secret");
    when(request.headers()).thenReturn(List.of(cookie));
    when(request.withService(target)).thenReturn(routed);
    when(source.toolType()).thenReturn(ToolType.REPEATER);
  }

  @AfterEach
  void cleanup() {
    handler.close();
    services.close();
    responses.close();
    actions.close();
  }

  Route uat(boolean strip) {
    return new Route(UUID.randomUUID(), true, "uat", "any", "prod.test", Rule.HostMode.EXACT,
        "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false, "https", "uat.test", 8443, "",
        "", Route.HostHeader.TARGET, strip, true);
  }

  @Test
  void repeaterIsUntouchedUntilItsToolIsEnabled() {
    router.update(config(null, uat(false)));
    handler.handleHttpRequestToBeSent(request);
    assertSame(request, continued.getFirst()[0]);
    verify(request, never()).withService(any());
  }

  @ParameterizedTest
  @EnumSource(value = ToolType.class,
      names = {"PROXY", "REPEATER", "INTRUDER", "SCANNER", "EXTENSIONS", "TARGET"})
  void eachSelectedToolUsesTheConfiguredDestination(ToolType tool) {
    when(source.toolType()).thenReturn(tool);
    when(source.isFromTool(ToolType.PROXY)).thenReturn(tool == ToolType.PROXY);
    router.update(config(List.of(tool.name()), uat(false)));

    handler.handleHttpRequestToBeSent(request);

    assertSame(routed, continued.getFirst()[0], "Selected tool " + tool);
    verify(request).withService(target);
    verify(routed).withAddedHeader("Host", "uat.test:8443");
    verify(notes).withNotes("CTW route uat → https://uat.test:8443");
  }

  @ParameterizedTest
  @EnumSource(value = ToolType.class,
      names = {"PROXY", "REPEATER", "INTRUDER", "SCANNER", "EXTENSIONS", "TARGET"})
  void toolsOutsideTheSelectedScopeStayUnchanged(ToolType tool) {
    when(source.toolType()).thenReturn(tool);
    when(source.isFromTool(ToolType.PROXY)).thenReturn(tool == ToolType.PROXY);
    router.update(config(List.of(), uat(false)));

    handler.handleHttpRequestToBeSent(request);

    assertSame(request, continued.getFirst()[0]);
    verify(request, never()).withService(any());
  }

  @Test
  void routesRewriteHostAndMapResponseOnce() {
    router.update(config(List.of("REPEATER"), uat(true)));
    handler.handleHttpRequestToBeSent(request);
    assertSame(routed, continued.getFirst()[0]);
    verify(routed).withAddedHeader("Host", "uat.test:8443");
    verify(routed).withRemovedHeader("Cookie");
    verify(notes).withNotes("CTW route uat → https://uat.test:8443");

    HttpResponseReceived response = mock(HttpResponseReceived.class, RETURNS_SELF);
    when(response.messageId()).thenReturn(7);
    when(response.toolSource()).thenReturn(source);
    List<HttpHeader> headers = List.of(
        RouterTestHeaders.header("Location", "https://uat.test:8443/login"),
        RouterTestHeaders.header("Set-Cookie", "sid=x; Domain=uat.test; Secure"));
    when(response.headers()).thenReturn(headers);
    handler.handleHttpResponseReceived(response);
    verify(response).withAddedHeader("Location", "https://prod.test/login");
    verify(response).withAddedHeader("Set-Cookie", "sid=x; Secure");
    clearInvocations(response);
    handler.handleHttpResponseReceived(response);
    verify(response, never()).withAddedHeader(anyString(), anyString());
  }

  @ParameterizedTest
  @EnumSource(value = ToolType.class,
      names = {"PROXY", "REPEATER", "INTRUDER", "SCANNER", "EXTENSIONS", "TARGET"})
  void http2RoutingUpdatesAuthorityInsteadOfAddingAConflictingHost(ToolType tool) {
    when(source.toolType()).thenReturn(tool);
    when(source.isFromTool(ToolType.PROXY)).thenReturn(tool == ToolType.PROXY);
    when(request.httpVersion()).thenReturn("HTTP/2");
    when(routed.hasHeader(":authority")).thenReturn(true);
    router.update(config(List.of(tool.name()), uat(false)));

    handler.handleHttpRequestToBeSent(request);

    assertSame(routed, continued.getFirst()[0]);
    verify(routed).withUpdatedHeader(":authority", "uat.test:8443");
    verify(routed, never()).withAddedHeader(eq("Host"), anyString());
  }

  @Test
  void http2AuthorityAndHostStayConsistentWhenBothArePresent() {
    when(routed.hasHeader(":authority")).thenReturn(true);
    when(routed.hasHeader("Host")).thenReturn(true);
    router.update(config(List.of("REPEATER"), uat(false)));

    handler.handleHttpRequestToBeSent(request);

    verify(routed).withUpdatedHeader(":authority", "uat.test:8443");
    verify(routed).withUpdatedHeader("Host", "uat.test:8443");
  }

  @Test
  void schemeChangesUpdateAnExistingHttp2Scheme() {
    when(routed.hasHeader(":authority")).thenReturn(true);
    when(routed.hasHeader(":scheme")).thenReturn(true);
    services.when(() -> HttpService.httpService("uat.test", 8080, false)).thenReturn(target);
    router.update(config(List.of("REPEATER"), uat(false).withTarget("http", "uat.test", 8080)));

    handler.handleHttpRequestToBeSent(request);

    verify(routed).withUpdatedHeader(":authority", "uat.test:8080");
    verify(routed).withUpdatedHeader(":scheme", "http");
  }

  @Test
  void keepOriginalAuthorityStillUpdatesTheTransportScheme() {
    Route base = uat(false);
    Route keep = new Route(base.id(), base.enabled(), base.name(), base.protocol(),
        base.host(), base.hostMode(), base.ports(), base.methods(), base.path(),
        base.pathMode(), base.conditions(), base.inScopeOnly(), "http", "uat.test", 8080,
        "", "", Route.HostHeader.KEEP, false, false);
    when(routed.hasHeader(":authority")).thenReturn(true);
    when(routed.hasHeader("Host")).thenReturn(true);
    when(routed.hasHeader(":scheme")).thenReturn(true);
    services.when(() -> HttpService.httpService("uat.test", 8080, false)).thenReturn(target);
    router.update(config(List.of("REPEATER"), keep));

    handler.handleHttpRequestToBeSent(request);

    verify(routed, never()).withUpdatedHeader(eq(":authority"), anyString());
    verify(routed, never()).withUpdatedHeader(eq("Host"), anyString());
    verify(routed).withUpdatedHeader(":scheme", "http");
  }

  @Test
  void routeFailureSendsTheOriginalRequest() {
    router.update(config(List.of("REPEATER"), uat(false)));
    when(request.withService(target)).thenThrow(new IllegalStateException("boom"));
    handler.handleHttpRequestToBeSent(request);
    assertSame(request, continued.getFirst()[0]);
  }

  @Test
  void mockScopeAndResponseConditionsUseTheRoutedRequest() {
    when(source.toolType()).thenReturn(ToolType.PROXY);
    when(source.isFromTool(ToolType.PROXY)).thenReturn(true);
    when(target.host()).thenReturn("uat.test");
    when(target.port()).thenReturn(8443);
    when(target.secure()).thenReturn(true);
    when(request.pathWithoutQuery()).thenReturn("/login");
    when(routed.httpService()).thenReturn(target);
    when(routed.method()).thenReturn("GET");
    when(routed.path()).thenReturn("/v2/login");
    var routedHeader = RouterTestHeaders.header("X-Environment", "uat");
    ByteArray routedBody = mock(ByteArray.class);
    when(routed.headers()).thenReturn(List.of(routedHeader));
    when(routed.body()).thenReturn(routedBody);

    Route base = uat(false);
    Route route = new Route(base.id(), base.enabled(), base.name(), base.protocol(),
        base.host(), base.hostMode(), base.ports(), base.methods(), base.path(), base.pathMode(),
        base.conditions(), base.inScopeOnly(), base.targetScheme(), base.targetHost(), base.targetPort(),
        "/login", "/v2/login", base.hostHeader(), false, false);
    when(request.withPath("/v2/login")).thenReturn(routed);
    router.update(config(List.of("PROXY"), route));

    var header = new ResponseTransform.Condition(ResponseTransform.Source.REQUEST,
        ResponseTransform.Field.HEADER, "X-Environment", ResponseTransform.Operator.EQUALS, "uat", false);
    var replace = new ResponseTransform.Action(ResponseTransform.Field.HEADER, "X-Mock-Edited",
        RequestTransform.Mode.SET, "", "yes");
    Rule mock = new Rule(UUID.randomUUID(), true, "Mock for UAT", "https", "uat.test", Rule.HostMode.EXACT,
        "8443", "GET", "/v2/login", Rule.PathMode.EXACT, false, List.of(), false,
        Rule.OverrideType.INLINE_BODY, "", "", "", false, Rule.ExecutionMode.UPSTREAM_RESPONSE, 200, "",
        Rule.ResponseMode.MATCH_REPLACE, List.of(new ResponseTransform("Set header", true,
            List.of(header), List.of(replace))));
    engine.update(new Configuration(Configuration.SCHEMA_VERSION, true, false, List.of(mock)));

    handler.handleHttpRequestToBeSent(request);
    assertSame(routed, continued.getFirst()[0]);
    verify(request).withPath("/v2/login");

    HttpResponseReceived response = mock(HttpResponseReceived.class);
    HttpResponse changed = mock(HttpResponse.class);
    when(response.messageId()).thenReturn(7);
    when(response.headers()).thenReturn(List.of());
    when(response.withAddedHeader("X-Mock-Edited", "yes")).thenReturn(changed);
    handler.handleHttpResponseReceived(response);
    assertSame(changed, continued.getLast()[0]);
  }

  @Test
  void invalidRequestTransformDropsTheRequestBeforeSending() {
    RequestTransform edit = new RequestTransform(UUID.randomUUID(), true, "bad path",
        List.of(), new RequestTransform.Action(RequestTransform.Field.PATH, "",
            RequestTransform.Mode.SET, "", "invalid-path"));
    Route base = uat(false);
    Route route = new Route(base.id(), base.enabled(), base.name(), base.protocol(),
        base.host(), base.hostMode(), base.ports(), base.methods(), base.path(),
        base.pathMode(), base.conditions(), base.inScopeOnly(), base.targetScheme(),
        base.targetHost(), base.targetPort(), "", "", base.hostHeader(), false, false,
        List.of(edit));
    router.update(config(List.of("REPEATER"), route));
    handler.handleHttpRequestToBeSent(request);
    actions.verify(() -> RequestToBeSentAction.drop(any()));
    verify(request, never()).withService(any());
    assertTrue(continued.isEmpty());
  }
}
