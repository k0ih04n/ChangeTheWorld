package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import java.awt.Component;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import org.junit.jupiter.api.Test;

class RouterPanelTest {
  @Test
  void transformCardsKeepButtonsCompactInTallEditors() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = new RequestTransformPanel();
      var transform = new RequestTransform(java.util.UUID.randomUUID(), true, "API path", List.of(),
          new RequestTransform.Action(RequestTransform.Field.PATH, "",
              RequestTransform.Mode.SET, "", "/v2/"));
      panel.setTransforms(List.of(transform));
      for (int width : new int[] {440, 820}) {
        panel.setSize(width, 900);
        layout(panel);
        var button = CodeEditorTest.named(panel, "router.transformConditionAdd");
        assertTrue(button.getHeight() <= button.getPreferredSize().height + 2,
            "Adding viewport height must not stretch the condition button");
        assertEquals(List.of(transform), panel.transforms());
        for (String action : List.of("router.transformAdd", "router.transformConditionAdd")) {
          Component control = CodeEditorTest.named(panel, action);
          var bounds = SwingUtilities.convertRectangle(control.getParent(), control.getBounds(), panel);
          assertTrue(bounds.x >= 0 && bounds.x + bounds.width <= width,
              "Transform controls must remain reachable at width " + width);
        }
      }
    });
  }

  private static void layout(java.awt.Container container) {
    container.doLayout();
    for (Component child : container.getComponents())
      if (child instanceof java.awt.Container nested) layout(nested);
  }

  @Test
  void testUsesBurpEditorsWithEqualColumns() {
    MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    HttpRequestEditor input = mock(HttpRequestEditor.class);
    HttpRequestEditor preview = mock(HttpRequestEditor.class);
    HttpResponseEditor output = mock(HttpResponseEditor.class);
    when(input.uiComponent()).thenReturn(new JPanel());
    when(preview.uiComponent()).thenReturn(new JPanel());
    when(output.uiComponent()).thenReturn(new JPanel());
    when(api.userInterface().createHttpRequestEditor()).thenReturn(input);
    when(api.userInterface().createHttpRequestEditor(EditorOptions.READ_ONLY)).thenReturn(preview);
    when(api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY)).thenReturn(output);
    Workspace work = new Workspace(api);
    try {
      RouterTestPanel panel = new RouterTestPanel(work, () -> null);
      JSplitPane split = (JSplitPane) panel.getComponent(0);
      assertEquals(0.5, split.getResizeWeight());
      assertSame(input.uiComponent(), findEditor(split.getLeftComponent(), input.uiComponent()));
      assertSame(preview.uiComponent(), findEditor(split.getLeftComponent(), preview.uiComponent()));
      assertSame(output.uiComponent(), findEditor(split.getRightComponent(), output.uiComponent()));
      verify(api.userInterface()).createHttpRequestEditor(EditorOptions.READ_ONLY);
      verify(api.userInterface()).createHttpResponseEditor(EditorOptions.READ_ONLY);
    } finally { work.close(); }
  }

  private static Component findEditor(Component parent, Component wanted) {
    if (parent == wanted) return parent;
    if (parent instanceof java.awt.Container container)
      for (Component child : container.getComponents()) {
        Component found = findEditor(child, wanted);
        if (found != null) return found;
      }
    return null;
  }

  @Test
  void targetFieldKeepsOmittedParts() {
    assertEquals(new RouterPanel.Target("", "", 0), RouterPanel.parseTarget(""));
    assertEquals(new RouterPanel.Target("https", "", 0), RouterPanel.parseTarget("https://"));
    assertEquals(new RouterPanel.Target("", "uat.example", 0), RouterPanel.parseTarget("uat.example"));
    assertEquals(new RouterPanel.Target("", "", 8443), RouterPanel.parseTarget(":8443"));
    assertEquals(new RouterPanel.Target("https", "uat.example", 8443),
        RouterPanel.parseTarget(" HTTPS://uat.example:8443/ "));
    for (String bad : List.of("ftp://x", "x:port", "x:0", "x:70000", "x/path", "a b", "u@x"))
      assertThrows(IllegalArgumentException.class, () -> RouterPanel.parseTarget(bad), bad);
    for (String text : List.of("", "https://", "uat.example", ":8443", "http://h:81")) {
      RouterPanel.Target t = RouterPanel.parseTarget(text);
      assertEquals(text, RouterPanel.formatTarget(t.scheme(), t.host(), t.port()));
    }
  }

  @Test
  void addRouteSavesToActiveProfile() throws Exception {
    MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    HttpRequestEditor input = mock(HttpRequestEditor.class);
    HttpRequestEditor preview = mock(HttpRequestEditor.class);
    HttpResponseEditor output = mock(HttpResponseEditor.class);
    when(input.uiComponent()).thenReturn(new JPanel());
    when(preview.uiComponent()).thenReturn(new JPanel());
    when(output.uiComponent()).thenReturn(new JPanel());
    when(api.userInterface().createHttpRequestEditor()).thenReturn(input);
    when(api.userInterface().createHttpRequestEditor(EditorOptions.READ_ONLY)).thenReturn(preview);
    when(api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY)).thenReturn(output);
    MontoyaObjectFactory previous = ObjectFactoryLocator.FACTORY;
    MontoyaObjectFactory factory = mock(MontoyaObjectFactory.class);
    when(factory.httpService(anyString(), anyInt(), anyBoolean())).thenReturn(mock(HttpService.class));
    HttpRequest defaultRequest = mock(HttpRequest.class);
    when(defaultRequest.headerValue("Host")).thenReturn("api.test");
    when(factory.httpRequest(any(HttpService.class), anyString())).thenReturn(defaultRequest);
    ObjectFactoryLocator.FACTORY = factory;
    Workspace work = new Workspace(api);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        try {
          RouterPanel panel = new RouterPanel(work);
          panel.addRoute(Route.of("API", "api.test", "https", "uat.test", 0));
          assertEquals("API", work.router.config().routes().getLast().name());
          panel.reload();
          var details = (JTabbedPane) CodeEditorTest.named(panel, "route.details");
          details.setSelectedIndex(details.indexOfTab("Test"));
          ((JButton) CodeEditorTest.named(panel, "routes.add")).doClick();
          assertEquals("Route settings", details.getTitleAt(details.getSelectedIndex()));
        } catch (Throwable t) {
          failure.set(t);
        }
      });
    } finally {
      work.close();
      ObjectFactoryLocator.FACTORY = previous;
    }
    if (failure.get() != null) throw new AssertionError(failure.get());
  }
}
