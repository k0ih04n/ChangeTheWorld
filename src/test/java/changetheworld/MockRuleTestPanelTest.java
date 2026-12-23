package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;

class MockRuleTestPanelTest {
  @Test
  void sendsOnlyWhenRequestedAndOnlyAfterTheDraftMatches() throws Exception {
    MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    Workspace work = new Workspace(api);
    try {
      HttpRequest request = request("/app.js?v=1");
      HttpResponse sample = mock(HttpResponse.class);
      HttpResponse received = mock(HttpResponse.class);
      HttpResponse output = mock(HttpResponse.class);
      when(sample.headers()).thenReturn(List.of());
      when(received.headers()).thenReturn(List.of());
      when(sample.withAddedHeader("X-Result", "ready")).thenReturn(output);
      when(received.withAddedHeader("X-Result", "ready")).thenReturn(output);
      var base = CoreTest.rule();
      var action = new ResponseTransform.Action(ResponseTransform.Field.HEADER, "X-Result",
          RequestTransform.Mode.SET, "", "ready");
      var rule = new Rule(base.id(), false, base.name(), base.protocol(), base.host(), base.hostMode(),
          base.ports(), base.methods(), base.path(), base.pathMode(), base.matchQuery(), base.conditions(),
          base.inScopeOnly(), base.type(), base.content(), base.file(), base.contentType(), false,
          Rule.ExecutionMode.UPSTREAM_RESPONSE, base.responseStatus(), base.responseHeaders(),
          Rule.ResponseMode.MATCH_REPLACE, List.of(new ResponseTransform("Set header", true, List.of(),
              List.of(action))));

      var local = MockRuleTestPanel.test(work, rule, request, sample, false);
      assertSame(output, local.modified());
      assertNull(local.received());
      assertTrue(local.message().contains("previewed while Off"));

      var mismatch = MockRuleTestPanel.test(work, rule, request("/other"), null, true);
      assertTrue(mismatch.message().startsWith("No match"));
      verify(api, never()).http();

      HttpRequestResponse exchange = mock(HttpRequestResponse.class);
      when(exchange.hasResponse()).thenReturn(true);
      when(exchange.response()).thenReturn(received);
      var http = api.http();
      when(http.sendRequest(request)).thenReturn(exchange);
      var live = MockRuleTestPanel.test(work, rule, request, null, true);
      assertSame(received, live.received());
      assertSame(output, live.modified());
      verify(http, times(1)).sendRequest(request);
    } finally {
      work.close();
    }
  }

  @Test
  void immediateRuleGeneratesResponseLocallyEvenIfSendingIsRequested() throws Exception {
    MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    Workspace work = new Workspace(api);
    try (var bytes = mockStatic(ByteArray.class);
        var responses = mockStatic(HttpResponse.class)) {
      ByteArray wire = mock(ByteArray.class);
      HttpResponse output = mock(HttpResponse.class, RETURNS_SELF);
      bytes.when(() -> ByteArray.byteArray(any(byte[].class))).thenReturn(wire);
      responses.when(() -> HttpResponse.httpResponse(wire)).thenReturn(output);
      Rule rule = CoreTest.rule().withExecution(Rule.ExecutionMode.IMMEDIATE, 200, "");
      var result = MockRuleTestPanel.test(work, rule, request("/app.js?v=1"), null, true);
      assertSame(output, result.modified());
      assertNull(result.received());
      assertTrue(result.message().contains("generated locally"));
      verify(api, never()).http();
    } finally {
      work.close();
    }
  }

  private static HttpRequest request(String path) {
    HttpRequest request = mock(HttpRequest.class);
    HttpService service = mock(HttpService.class);
    when(service.secure()).thenReturn(true);
    when(service.host()).thenReturn("example.test");
    when(service.port()).thenReturn(443);
    when(request.httpService()).thenReturn(service);
    when(request.path()).thenReturn(path);
    when(request.method()).thenReturn("GET");
    when(request.httpVersion()).thenReturn("HTTP/1.1");
    return request;
  }
}
