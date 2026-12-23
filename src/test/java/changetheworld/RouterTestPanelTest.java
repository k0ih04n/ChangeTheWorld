package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import javax.swing.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class RouterTestPanelTest {
  private MontoyaObjectFactory previous, factory;
  private MontoyaApi api;
  private HttpRequestEditor original;
  private Workspace work;

  @BeforeEach
  void setup() {
    previous = ObjectFactoryLocator.FACTORY;
    factory = mock(MontoyaObjectFactory.class);
    when(factory.httpService(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> {
      HttpService service = mock(HttpService.class);
      when(service.host()).thenReturn(call.getArgument(0));
      when(service.port()).thenReturn(call.getArgument(1));
      when(service.secure()).thenReturn(call.getArgument(2));
      return service;
    });
    when(factory.httpRequest(any(HttpService.class), anyString())).thenAnswer(call -> {
      HttpService service = call.getArgument(0);
      // Burp rejects pattern syntax and whitespace as a concrete service hostname.
      if (!service.host().matches("[A-Za-z0-9.-]+"))
        throw new IllegalArgumentException("Invalid service");
      HttpRequest request = mock(HttpRequest.class);
      String host = service.host();
      when(request.httpService()).thenReturn(service);
      when(request.headerValue("Host")).thenReturn(host);
      return request;
    });
    ObjectFactoryLocator.FACTORY = factory;
    api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    original = mock(HttpRequestEditor.class);
    HttpRequestEditor modified = mock(HttpRequestEditor.class);
    HttpResponseEditor response = mock(HttpResponseEditor.class);
    when(original.uiComponent()).thenReturn(new JPanel());
    when(modified.uiComponent()).thenReturn(new JPanel());
    when(response.uiComponent()).thenReturn(new JPanel());
    when(api.userInterface().createHttpRequestEditor()).thenReturn(original);
    when(api.userInterface().createHttpRequestEditor(EditorOptions.READ_ONLY)).thenReturn(modified);
    when(api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY)).thenReturn(response);
    work = new Workspace(api);
  }

  @AfterEach
  void cleanup() {
    work.close();
    ObjectFactoryLocator.FACTORY = previous;
  }

  private static Route route(Rule.HostMode mode, String host) {
    return new Route(UUID.randomUUID(), true, "Saved route", "https", host, mode,
        "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false, "https", "uat.test", 443,
        "", "", Route.HostHeader.TARGET, false, false);
  }

  @Test
  void rulePreviewChecksTheCurrentDraftAgainstTheSampleWithoutSending() throws Exception {
    HttpRequest request = mock(HttpRequest.class);
    HttpRequest normalized = mock(HttpRequest.class);
    HttpRequest modified = mock(HttpRequest.class);
    when(original.getRequest()).thenReturn(request);
    when(request.headerValue("Host")).thenReturn("api.test:8443");
    when(request.withService(any())).thenAnswer(call -> {
      HttpService service = call.getArgument(0);
      assertEquals("api.test", service.host());
      assertEquals(8443, service.port());
      assertTrue(service.secure());
      return normalized;
    });
    when(normalized.pathWithoutQuery()).thenReturn("/v1/users");
    when(normalized.withPath("/v2/users")).thenReturn(modified);
    ByteArray before = mock(ByteArray.class), after = mock(ByteArray.class);
    when(before.getBytes()).thenReturn(new byte[] {1});
    when(after.getBytes()).thenReturn(new byte[] {2});
    when(normalized.toByteArray()).thenReturn(before);
    when(modified.toByteArray()).thenReturn(after);
    HttpRequestEditor output = api.userInterface().createHttpRequestEditor(EditorOptions.READ_ONLY);
    var draft = new java.util.concurrent.atomic.AtomicReference<>(previewRule("/other"));

    SwingUtilities.invokeAndWait(() -> {
      var panel = new RequestTransformTestPanel(api.userInterface(), draft::get);
      ((JComboBox<?>) CodeEditorTest.named(panel, "router.transformTestProtocol")).setSelectedIndex(1);
      var preview = (JButton) CodeEditorTest.named(panel, "router.transformTestPreview");
      var status = (JLabel) CodeEditorTest.named(panel, "router.transformTestStatus");
      preview.doClick();
      assertTrue(status.getText().startsWith("No match"));
      verify(output, never()).setRequest(any());
      draft.set(previewRule("/v1/users"));
      preview.doClick();
      verify(output).setRequest(modified);
      assertTrue(status.getText().contains("previewed while Off"));
    });
    verify(api, never()).http();
  }

  private static RequestTransform previewRule(String path) {
    return new RequestTransform(UUID.randomUUID(), false, "Draft",
        List.of(new RequestTransform.Condition(RequestTransform.Field.PATH, "",
            RequestTransform.Operator.EQUALS, path, false)),
        new RequestTransform.Action(RequestTransform.Field.PATH, "",
            RequestTransform.Mode.PREFIX, "/v1", "/v2"));
  }

  static Stream<Arguments> sampleHosts() {
    return Stream.of(
        Arguments.of(Rule.HostMode.REGEX, "^(api|cdn)\\.test$", "example.test"),
        Arguments.of(Rule.HostMode.REGEX, "api\\.test", "example.test"),
        Arguments.of(Rule.HostMode.WILDCARD, "*.test", "example.test"),
        Arguments.of(Rule.HostMode.WILDCARD, "*", "example.test"),
        Arguments.of(Rule.HostMode.WILDCARD, "api.test", "example.test"),
        Arguments.of(Rule.HostMode.EXACT, "api.test", "api.test"),
        Arguments.of(Rule.HostMode.EXACT, "127.0.0.1", "127.0.0.1"),
        Arguments.of(Rule.HostMode.EXACT, " api.test ", "api.test"),
        Arguments.of(Rule.HostMode.EXACT, "api.test@other.test", "example.test"),
        Arguments.of(Rule.HostMode.EXACT, "api.test:443", "example.test"));
  }

  @ParameterizedTest
  @MethodSource("sampleHosts")
  void sampleRequestsUseConcreteHostsInsteadOfMatchPatterns(Rule.HostMode mode, String host,
      String expected) throws Exception {
    Route route = route(mode, host);
    SwingUtilities.invokeAndWait(() -> {
      RouterTestPanel panel = new RouterTestPanel(work, () -> route);
      assertDoesNotThrow(() -> panel.setRoute(route));
      ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
      verify(original).setRequest(request.capture());
      assertEquals(expected, request.getValue().httpService().host());
      assertEquals(443, request.getValue().httpService().port());
      verify(api.http(), never()).sendRequest(any(HttpRequest.class));
    });
  }

  @Test
  void aSavedRegexRouteCannotAbortTheRouterTabConstructor() throws Exception {
    Route route = route(Rule.HostMode.REGEX, "^(api|cdn)\\.test$");
    work.router.update(Router.Config.empty().withRoutes("Default", List.of(route)));
    SwingUtilities.invokeAndWait(() -> assertDoesNotThrow(() -> new RouterPanel(work)));
    verify(api.http(), never()).sendRequest(any(HttpRequest.class));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void nativeSampleCreationFailuresCannotAbortUiInitialization(boolean serviceFailure)
      throws Exception {
    Route route = route(Rule.HostMode.EXACT, "api.test");
    if (serviceFailure) {
      doThrow(new IllegalArgumentException("Invalid service")).when(factory)
          .httpService(anyString(), anyInt(), anyBoolean());
    } else {
      doThrow(new IllegalArgumentException("Invalid service")).when(factory)
          .httpRequest(any(HttpService.class), anyString());
    }
    work.router.update(Router.Config.empty().withRoutes("Default", List.of(route)));
    SwingUtilities.invokeAndWait(() -> {
      RouterPanel panel = assertDoesNotThrow(() -> new RouterPanel(work));
      assertEquals("Sample request unavailable. Paste an HTTP request in Original.",
          status(panel).getText());
      verify(original, never()).setRequest(any(HttpRequest.class));
    });
    verify(api.http(), never()).sendRequest(any(HttpRequest.class));
  }

  @Test
  void rejectedEditorSampleCanBeRetriedWithoutLeavingStaleRequestState() throws Exception {
    doThrow(new IllegalArgumentException("Invalid service")).doNothing().when(original)
        .setRequest(any(HttpRequest.class));
    Route route = route(Rule.HostMode.EXACT, "api.test");
    SwingUtilities.invokeAndWait(() -> {
      RouterTestPanel panel = new RouterTestPanel(work, () -> route);
      assertDoesNotThrow(() -> panel.setRoute(route));
      assertTrue(status(panel).getText().startsWith("Sample request unavailable"));
      assertDoesNotThrow(() -> panel.setRoute(route));
      assertTrue(status(panel).getText().endsWith("no request sent"));
      verify(original, times(2)).setRequest(any(HttpRequest.class));
      verify(api.http(), never()).sendRequest(any(HttpRequest.class));
    });
  }

  @Test
  void changingRouteKeepsTheExistingOriginalRequest() throws Exception {
    Route first = route(Rule.HostMode.EXACT, "api.test");
    Route second = route(Rule.HostMode.REGEX, "^(api|cdn)\\.test$");
    SwingUtilities.invokeAndWait(() -> {
      RouterTestPanel panel = new RouterTestPanel(work, () -> first);
      panel.setRoute(first);
      panel.setRoute(second);
      verify(original, times(1)).setRequest(any(HttpRequest.class));
    });
  }

  private static JLabel status(Container root) {
    for (Component component : root.getComponents()) {
      if (component instanceof JLabel label && "route.testStatus".equals(label.getName()))
        return label;
      if (component instanceof Container child) {
        JLabel found = status(child);
        if (found != null) return found;
      }
    }
    return null;
  }
}
