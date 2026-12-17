package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.requests.HttpRequest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class RequestTransformTest {
  private static RequestTransform transform(RequestTransform.Condition condition,
      RequestTransform.Action action) {
    return new RequestTransform(UUID.randomUUID(), true, "test", List.of(condition), action);
  }

  @Test
  void pathConditionAndLiteralReplacementUseCurrentRequest() {
    HttpRequest request = mock(HttpRequest.class, RETURNS_SELF);
    when(request.pathWithoutQuery()).thenReturn("/api/v1/users");
    when(request.query()).thenReturn("id=7");
    RequestTransform edit = transform(
        new RequestTransform.Condition(RequestTransform.Field.PATH, "",
            RequestTransform.Operator.CONTAINS, "/api/v1/", false),
        new RequestTransform.Action(RequestTransform.Field.PATH, "",
            RequestTransform.Mode.LITERAL, "/api/v1/", "/v2/"));
    assertTrue(edit.matches(request));
    edit.apply(request);
    verify(request).withPath("/v2/users?id=7");
  }

  @Test
  void invalidMutationFailsWithoutReturningPartialRequest() {
    HttpRequest request = mock(HttpRequest.class, RETURNS_SELF);
    when(request.pathWithoutQuery()).thenReturn("/api/users");
    RequestTransform edit = transform(
        new RequestTransform.Condition(RequestTransform.Field.PATH, "",
            RequestTransform.Operator.EXISTS, "", false),
        new RequestTransform.Action(RequestTransform.Field.PATH, "",
            RequestTransform.Mode.SET, "", "invalid-path"));
    assertThrows(IllegalArgumentException.class, () -> edit.apply(request));
    verify(request, never()).withPath(anyString());
  }

  @Test
  void expandingBodyBeyondLimitFailsBeforeMutation() {
    HttpRequest request = mock(HttpRequest.class, RETURNS_SELF);
    ByteArray body = mock(ByteArray.class);
    byte[] bytes = "a".repeat(1024).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    when(request.body()).thenReturn(body);
    when(body.length()).thenReturn(bytes.length);
    when(body.getBytes()).thenReturn(bytes);
    RequestTransform edit = new RequestTransform(UUID.randomUUID(), true, "expand body", List.of(),
        new RequestTransform.Action(RequestTransform.Field.BODY, "",
            RequestTransform.Mode.LITERAL, "a", "x".repeat(65536)));
    assertThrows(IllegalArgumentException.class, () -> edit.apply(request));
    verify(request, never()).withBody(anyString());
  }

  @Test
  void oldPathRewriteMigratesWithoutLosingResponseMapping() {
    Route old = new Route(UUID.randomUUID(), true, "old", "any", "api.test",
        Rule.HostMode.EXACT, "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false,
        "https", "uat.test", 0, "/api/v1/", "/v2/", Route.HostHeader.TARGET,
        false, true);
    Router.Config config = new Router.Config(1, true, "test", Map.of("test", List.of(old)),
        List.of("PROXY"));
    Route migrated = config.routes().getFirst();
    assertEquals(3, config.schemaVersion());
    assertEquals("", migrated.pathFrom());
    assertTrue(migrated.rewriteResponse());
    assertEquals(RequestTransform.Mode.PREFIX,
        migrated.transforms().getFirst().actions().getFirst().mode());
    String raw = "{\"schemaVersion\":1,\"enabled\":true,\"active\":\"test\","
        + "\"profiles\":{\"test\":[" + new com.google.gson.Gson().toJson(old) + "]},"
        + "\"tools\":[\"PROXY\"]}";
    assertEquals(RequestTransform.Mode.PREFIX,
        Router.Config.fromJson(raw).routes().getFirst().transforms().getFirst()
            .actions().getFirst().mode());
  }

  @Test
  void schemaTwoSingleActionMigratesAndMultipleActionsRoundTrip() {
    RequestTransform.Action path = new RequestTransform.Action(RequestTransform.Field.PATH, "",
        RequestTransform.Mode.SET, "", "/v2");
    RequestTransform.Action method = new RequestTransform.Action(RequestTransform.Field.METHOD, "",
        RequestTransform.Mode.SET, "", "POST");
    RequestTransform edit = new RequestTransform(UUID.randomUUID(), true, "two actions", List.of(),
        List.of(path, method));
    Route route = new Route(UUID.randomUUID(), true, "route", "any", "api.test",
        Rule.HostMode.EXACT, "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false,
        "https", "uat.test", 0, "", "", Route.HostHeader.TARGET, false, false,
        List.of(edit));
    Router.Config config = Router.Config.empty().withRoutes("Default", List.of(route));
    Router.Config restored = Router.Config.fromJson(config.toJson());
    assertEquals(List.of(path, method), restored.routes().getFirst().transforms().getFirst().actions());

    com.google.gson.JsonObject root = com.google.gson.JsonParser.parseString(config.toJson()).getAsJsonObject();
    root.addProperty("schemaVersion", 2);
    com.google.gson.JsonObject legacy = root.getAsJsonObject("profiles").getAsJsonArray("Default")
        .get(0).getAsJsonObject().getAsJsonArray("transforms").get(0).getAsJsonObject();
    legacy.remove("actions");
    legacy.add("action", new com.google.gson.Gson().toJsonTree(path));
    Router.Config migrated = Router.Config.fromJson(root.toString());
    assertEquals(3, migrated.schemaVersion());
    assertEquals(List.of(path), migrated.routes().getFirst().transforms().getFirst().actions());
    assertFalse(migrated.toJson().contains("\"action\""));
  }

  @Test
  void conditionsAreCheckedOnceBeforeOrderedActions() {
    RequestTransform edit = new RequestTransform(UUID.randomUUID(), true, "group",
        List.of(new RequestTransform.Condition(RequestTransform.Field.PATH, "",
            RequestTransform.Operator.EQUALS, "/a", false)),
        List.of(
            new RequestTransform.Action(RequestTransform.Field.PATH, "",
                RequestTransform.Mode.SET, "", "/b"),
            new RequestTransform.Action(RequestTransform.Field.METHOD, "",
                RequestTransform.Mode.SET, "", "POST")));
    Route route = new Route(UUID.randomUUID(), true, "route", "any", "api.test",
        Rule.HostMode.EXACT, "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false,
        "http", "uat.test", 80, "", "", Route.HostHeader.TARGET, false, false,
        List.of(edit));
    HttpRequest original = mock(HttpRequest.class, RETURNS_SELF);
    HttpRequest afterPath = mock(HttpRequest.class, RETURNS_SELF);
    HttpRequest afterMethod = mock(HttpRequest.class, RETURNS_SELF);
    HttpService target = mock(HttpService.class);
    when(original.path()).thenReturn("/a");
    when(original.pathWithoutQuery()).thenReturn("/a");
    when(original.withPath("/b")).thenReturn(afterPath);
    when(afterPath.pathWithoutQuery()).thenReturn("/b");
    when(afterPath.withMethod("POST")).thenReturn(afterMethod);
    try (MockedStatic<HttpService> services = mockStatic(HttpService.class)) {
      services.when(() -> HttpService.httpService("uat.test", 80, false)).thenReturn(target);
      Router.apply(original, Router.applied(route, Router.parse("http://api.test/a")));
    }
    verify(afterPath).withMethod("POST");
    verify(afterMethod).withService(target);
  }

  @Test
  void laterActionFailureIdentifiesItsPositionAndPreventsSending() {
    RequestTransform edit = new RequestTransform(UUID.randomUUID(), true, "group", List.of(),
        List.of(
            new RequestTransform.Action(RequestTransform.Field.PATH, "",
                RequestTransform.Mode.SET, "", "/b"),
            new RequestTransform.Action(RequestTransform.Field.METHOD, "",
                RequestTransform.Mode.SET, "", "BAD METHOD")));
    Route route = new Route(UUID.randomUUID(), true, "route", "any", "api.test",
        Rule.HostMode.EXACT, "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false,
        "http", "uat.test", 80, "", "", Route.HostHeader.TARGET, false, false,
        List.of(edit));
    HttpRequest original = mock(HttpRequest.class, RETURNS_SELF);
    HttpRequest afterPath = mock(HttpRequest.class, RETURNS_SELF);
    when(original.path()).thenReturn("/a");
    when(original.pathWithoutQuery()).thenReturn("/a");
    when(original.withPath("/b")).thenReturn(afterPath);
    Router.TransformFailure failure = assertThrows(Router.TransformFailure.class,
        () -> Router.apply(original, Router.applied(route, Router.parse("http://api.test/a"))));
    assertTrue(failure.getMessage().contains("replace #2"));
    verify(afterPath, never()).withService(any());
  }

  @Test
  void hostConditionReadsTheOriginalService() {
    HttpRequest request = mock(HttpRequest.class);
    HttpService service = mock(HttpService.class);
    when(request.httpService()).thenReturn(service);
    when(service.host()).thenReturn("api.test");
    RequestTransform edit = transform(
        new RequestTransform.Condition(RequestTransform.Field.HOST, "",
            RequestTransform.Operator.EQUALS, "api.test", false),
        new RequestTransform.Action(RequestTransform.Field.METHOD, "",
            RequestTransform.Mode.SET, "", "POST"));
    assertTrue(edit.matches(request));
    when(service.host()).thenReturn("other.test");
    assertFalse(edit.matches(request));
  }

  @Test
  void laterRuleMatchesTheRequestProducedByEarlierRule() {
    RequestTransform first = transform(
        new RequestTransform.Condition(RequestTransform.Field.PATH, "",
            RequestTransform.Operator.EQUALS, "/a", false),
        new RequestTransform.Action(RequestTransform.Field.PATH, "",
            RequestTransform.Mode.SET, "", "/v2"));
    RequestTransform second = transform(
        new RequestTransform.Condition(RequestTransform.Field.PATH, "",
            RequestTransform.Operator.EQUALS, "/v2", false),
        new RequestTransform.Action(RequestTransform.Field.METHOD, "",
            RequestTransform.Mode.SET, "", "POST"));
    Route route = new Route(UUID.randomUUID(), true, "two edits", "any", "api.test",
        Rule.HostMode.EXACT, "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false,
        "http", "uat.test", 80, "", "", Route.HostHeader.TARGET, false, false,
        List.of(first, second));
    HttpRequest original = mock(HttpRequest.class, RETURNS_SELF);
    HttpRequest afterPath = mock(HttpRequest.class, RETURNS_SELF);
    HttpRequest afterMethod = mock(HttpRequest.class, RETURNS_SELF);
    HttpService target = mock(HttpService.class);
    when(original.path()).thenReturn("/a");
    when(original.pathWithoutQuery()).thenReturn("/a");
    when(original.path()).thenReturn("/a");
    when(original.withPath("/v2")).thenReturn(afterPath);
    when(afterPath.pathWithoutQuery()).thenReturn("/v2");
    when(afterPath.method()).thenReturn("GET");
    when(afterPath.withMethod("POST")).thenReturn(afterMethod);
    try (MockedStatic<HttpService> services = mockStatic(HttpService.class)) {
      services.when(() -> HttpService.httpService("uat.test", 80, false)).thenReturn(target);
      Router.apply(original, Router.applied(route, Router.parse("http://api.test/a")));
    }
    verify(afterPath).withMethod("POST");
    verify(afterMethod).withService(target);
  }
}
