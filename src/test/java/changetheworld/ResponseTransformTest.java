package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ResponseTransformTest {
  @ParameterizedTest
  @ValueSource(strings = {"identity", "gzip", "deflate"})
  void bodyReplacementWritesTheExactUtf8BytesAndLength(String encoding) throws IOException {
    HttpRequest request = mock(HttpRequest.class);
    when(request.method()).thenReturn("GET");
    HttpResponse response = response(encode(utf8("Tiếng é old"), encoding), encoding);
    HttpResponse changed = mock(HttpResponse.class, RETURNS_SELF);
    when(response.hasHeader("Content-Length")).thenReturn(true);
    when(response.withBody(any(ByteArray.class))).thenReturn(changed);
    ByteArray output = mock(ByteArray.class);
    byte[] expected = utf8("Tiếng é new");
    var action = new ResponseTransform.Action(ResponseTransform.Field.BODY, "",
        RequestTransform.Mode.LITERAL, "old", "new");
    var match = new ResponseTransform.Condition(ResponseTransform.Source.RESPONSE,
        ResponseTransform.Field.BODY, "", ResponseTransform.Operator.CONTAINS, "Tiếng é", false);

    try (var factory = mockStatic(ByteArray.class)) {
      factory.when(() -> ByteArray.byteArray(any(byte[].class))).thenAnswer(call -> {
        assertArrayEquals(expected, (byte[]) call.getRawArguments()[0]);
        return output;
      });
      assertTrue(match.matches(request, response));
      assertSame(changed, action.apply(request, response, reason -> fail(reason)));
      factory.verify(() -> ByteArray.byteArray(any(byte[].class)), times(1));
    }

    verify(response).withBody(output);
    verify(response, never()).withBody(anyString());
    verify(changed).withRemovedHeader("Content-Encoding");
    verify(changed).withUpdatedHeader("Content-Length", Integer.toString(expected.length));
  }

  @Test
  void unreadableOrOversizedBodiesDoNotMatchEvenWithNot() throws IOException {
    HttpRequest request = mock(HttpRequest.class);
    when(request.method()).thenReturn("GET");
    var not = new ResponseTransform.Condition(ResponseTransform.Source.RESPONSE,
        ResponseTransform.Field.BODY, "", ResponseTransform.Operator.CONTAINS, "missing", true);
    HttpResponse unreadable = response(utf8("otherwise matches"), "br");
    assertFalse(not.matches(request, unreadable));
    HttpResponse malformedGzip = response(utf8("invalid gzip"), "gzip");
    assertFalse(not.matches(request, malformedGzip));
    assertFalse(not.matches(request, response(new byte[] {(byte) 0xff}, "identity")));
    assertFalse(not.matches(request, response(encode(new byte[65537], "gzip"), "gzip")));
    HttpResponse readable = response(utf8("otherwise matches"), "identity");
    assertTrue(not.matches(request, readable));
    when(request.method()).thenReturn("HEAD");
    assertFalse(not.matches(request, readable));
    when(request.method()).thenReturn("GET");
    when(readable.headerValue("Content-Type")).thenReturn("text/plain; charset=iso-8859-1");
    assertFalse(not.matches(request, readable));

    var action = new ResponseTransform.Action(ResponseTransform.Field.BODY, "",
        RequestTransform.Mode.SET, "", "different");
    assertSame(unreadable, action.apply(request, unreadable, reason -> assertFalse(reason.isBlank())));
    verify(unreadable, never()).withBody(any(ByteArray.class));
  }

  @Test
  void routerWritesUtf8BytesAndKeepsRequestLengthInSync() {
    HttpRequest request = mock(HttpRequest.class);
    HttpRequest changed = mock(HttpRequest.class, RETURNS_SELF);
    ByteArray body = mock(ByteArray.class);
    when(body.getBytes()).thenReturn(utf8("Tiếng é old"));
    when(request.body()).thenReturn(body);
    when(request.hasHeader("Content-Length")).thenReturn(true);
    when(request.withBody(any(ByteArray.class))).thenReturn(changed);
    ByteArray output = mock(ByteArray.class);
    byte[] expected = utf8("Tiếng é new");
    var rule = new RequestTransform(null, true, "Router body", List.of(),
        new RequestTransform.Action(RequestTransform.Field.BODY, "", RequestTransform.Mode.LITERAL,
            "old", "new"));

    try (var factory = mockStatic(ByteArray.class)) {
      factory.when(() -> ByteArray.byteArray(any(byte[].class))).thenAnswer(call -> {
        assertArrayEquals(expected, (byte[]) call.getRawArguments()[0]);
        return output;
      });
      assertSame(changed, rule.apply(request));
      factory.verify(() -> ByteArray.byteArray(any(byte[].class)), times(1));
    }

    verify(request).withBody(output);
    verify(request, never()).withBody(anyString());
    verify(changed).withUpdatedHeader("Content-Length", Integer.toString(expected.length));
  }

  private static HttpResponse response(byte[] bytes, String encoding) {
    HttpResponse response = mock(HttpResponse.class);
    ByteArray body = mock(ByteArray.class);
    when(body.length()).thenReturn(bytes.length);
    when(body.getBytes()).thenReturn(bytes);
    when(response.body()).thenReturn(body);
    when(response.statusCode()).thenReturn((short) 200);
    when(response.headerValue("Content-Type")).thenReturn("text/plain; charset=UTF-8");
    when(response.headerValue("Content-Encoding")).thenReturn(encoding);
    return response;
  }

  private static byte[] encode(byte[] bytes, String encoding) throws IOException {
    if (encoding.equals("identity")) return bytes;
    var buffer = new ByteArrayOutputStream();
    try (var output = encoding.equals("gzip") ? new GZIPOutputStream(buffer)
        : new DeflaterOutputStream(buffer)) {
      output.write(bytes);
    }
    return buffer.toByteArray();
  }

  private static byte[] utf8(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }
}
