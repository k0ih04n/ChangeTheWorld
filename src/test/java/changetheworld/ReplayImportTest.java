package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReplayImportTest {
  private static String entry(String method, String url, int status, String headers, String content, String post) {
    return """
        {"request":{"method":"%s","url":"%s","headers":[]%s},
         "response":{"status":%d,"statusText":"OK","headers":[%s],"content":%s}}"""
        .formatted(method, url, post == null ? "" : ",\"postData\":{\"mimeType\":\"text/plain\",\"text\":\"" + post + "\"}",
            status, headers, content);
  }

  private static List<Replay.Draft> har(String... entries) throws Exception {
    return ReplayImport.fromHar(new StringReader(
        "{\"log\":{\"version\":\"1.2\",\"creator\":{\"name\":\"t\"},\"entries\":[" + String.join(",", entries) + "]}}"));
  }

  private static String raw(Replay.Draft d) {
    return new String(d.rawResponse(), StandardCharsets.ISO_8859_1);
  }

  @Test
  void textBodyWithQueryAndPostData() throws Exception {
    Replay.Draft d = har(entry("POST", "https://Api.Example.com:8443/v1/items?b=2&a=%20x#frag", 200,
        "{\"name\":\"Content-Type\",\"value\":\"application/json\"}", "{\"mimeType\":\"application/json\",\"text\":\"{\\\"ok\\\":1}\"}",
        "name=v")).get(0);
    assertEquals("POST", d.method());
    assertEquals("https", d.scheme());
    assertEquals("api.example.com", d.host());
    assertEquals(8443, d.port());
    assertEquals("/v1/items?b=2&a=%20x", d.path());
    assertEquals("name=v", new String(d.requestBody(), StandardCharsets.UTF_8));
    assertEquals("har", d.source());
    assertEquals("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 8\r\n\r\n{\"ok\":1}", raw(d));
  }

  @Test
  void base64BodyAndEncodingHeadersDropped() throws Exception {
    byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0, 1, 2};
    String headers = """
        {"name":"Content-Encoding","value":"gzip"},{"name":"Transfer-Encoding","value":"chunked"},
        {"name":"content-length","value":"999"},{"name":":status","value":"200"},{"name":"X-A","value":"1"}""";
    Replay.Draft d = har(entry("GET", "http://img.test/a.png", 200, headers,
        "{\"mimeType\":\"image/png\",\"encoding\":\"base64\",\"text\":\"" + Base64.getEncoder().encodeToString(png) + "\"}",
        null)).get(0);
    assertEquals(80, d.port());
    String head = "HTTP/1.1 200 OK\r\nX-A: 1\r\nContent-Length: 7\r\n\r\n";
    assertTrue(raw(d).startsWith(head), raw(d));
    byte[] body = java.util.Arrays.copyOfRange(d.rawResponse(), head.length(), d.rawResponse().length);
    assertArrayEquals(png, body);
    assertEquals(0, d.requestBody().length);
  }

  @Test
  void skipsInvalidEntriesAndDefaultsPaths() throws Exception {
    String ok = "{\"text\":\"x\"}";
    List<Replay.Draft> drafts = har(
        entry("GET", "https://a.test", 200, "", ok, null),
        entry("GET", "http://b.test?q=1", 404, "", "{}", null),
        entry("GET", "https://zero.test/", 0, "", ok, null),
        entry("GET", "ws://ws.test/", 101, "", ok, null),
        entry("GET", "ftp://f.test/", 200, "", ok, null),
        "{\"request\":{\"method\":\"GET\",\"url\":\"https://nores.test/\"}}",
        entry("GET", "http://[::1]:8080/v6", 200, "", ok, null));
    assertEquals(3, drafts.size());
    assertEquals("/", drafts.get(0).path());
    assertEquals(443, drafts.get(0).port());
    assertEquals("/?q=1", drafts.get(1).path());
    assertTrue(raw(drafts.get(1)).endsWith("Content-Length: 0\r\n\r\n"));
    assertEquals("::1", drafts.get(2).host());
    assertEquals(8080, drafts.get(2).port());
  }

  @Test
  void rejectsNonHar() {
    assertThrows(IllegalArgumentException.class, () -> ReplayImport.fromHar(new StringReader("{\"foo\":1}")));
  }

  @Test
  void fromTraffic() {
    HttpRequestResponse item = mock(HttpRequestResponse.class);
    HttpRequest request = mock(HttpRequest.class);
    HttpResponse response = mock(HttpResponse.class);
    HttpService service = mock(HttpService.class);
    ByteArray reqBody = mock(ByteArray.class);
    ByteArray rawResp = mock(ByteArray.class);
    when(item.request()).thenReturn(request);
    when(item.httpService()).thenReturn(service);
    when(service.secure()).thenReturn(true);
    when(service.host()).thenReturn("shop.test");
    when(service.port()).thenReturn(443);
    when(request.method()).thenReturn("PUT");
    when(request.path()).thenReturn("/cart?id=1");
    when(request.body()).thenReturn(reqBody);
    when(reqBody.getBytes()).thenReturn("a=b".getBytes(StandardCharsets.UTF_8));
    when(item.hasResponse()).thenReturn(false);
    assertNull(ReplayImport.fromTraffic(item, "history"));

    when(item.hasResponse()).thenReturn(true);
    when(item.response()).thenReturn(response);
    when(response.toByteArray()).thenReturn(rawResp);
    when(response.body()).thenReturn(rawResp);
    when(rawResp.length()).thenReturn(ReplayStore.MAX_RESPONSE + 1);
    assertNull(ReplayImport.fromTraffic(item, "history")); // oversized: skipped before any copy
    verify(rawResp, never()).getBytes();
    when(rawResp.length()).thenReturn(0);
    byte[] bytes = "HTTP/1.1 204 No Content\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
    when(rawResp.getBytes()).thenReturn(bytes);
    Replay.Draft d = ReplayImport.fromTraffic(item, "history");
    assertEquals(new Replay.Draft("PUT", "https", "shop.test", 443, "/cart?id=1", d.requestBody(), bytes, "history"), d);
    assertEquals("a=b", new String(d.requestBody(), StandardCharsets.UTF_8));
  }
}
