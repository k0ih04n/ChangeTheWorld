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
  void transformTableKeepsControlsReachableAndReordersTheDraft() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = new RequestTransformPanel(mock(burp.api.montoya.ui.UserInterface.class));
      var path = new RequestTransform(java.util.UUID.randomUUID(), true, "API path", List.of(),
          new RequestTransform.Action(RequestTransform.Field.PATH, "",
              RequestTransform.Mode.SET, "", "/v2/"));
      var header = new RequestTransform(java.util.UUID.randomUUID(), false, "Header", List.of(),
          new RequestTransform.Action(RequestTransform.Field.HEADER, "X-Environment",
              RequestTransform.Mode.SET, "", "test"));
      panel.setTransforms(List.of(path, header));
      var table = (JTable) CodeEditorTest.named(panel, "router.transformTable");
      for (int width : new int[] {440, 820}) {
        panel.setSize(width, 900);
        layout(panel);
        var add = CodeEditorTest.named(panel, "router.transformAdd");
        var bounds = SwingUtilities.convertRectangle(add.getParent(), add.getBounds(), panel);
        assertTrue(bounds.x >= 0 && bounds.x + bounds.width <= width);
        var actions = table.getCellRect(0, 5, false);
        assertTrue(table.getVisibleRect().contains(actions), "Row buttons should remain visible");
      }
      assertEquals("All route requests", table.getValueAt(0, 3));
      table.setRowHeight(16);
      table.setRowHeight(0, 16);
      assertTrue(table.editCellAt(0, 5));
      assertTrue(table.getRowHeight(0) >= table.getEditorComponent().getPreferredSize().height,
          "Burp's table row height must leave room for action buttons");
      var buttons = (JPanel) table.getEditorComponent();
      ((JButton) buttons.getComponent(2)).doClick();
      assertEquals(List.of(header, path), panel.transforms());
      table.setValueAt(true, 0, 1);
      assertEquals(header.id(), panel.transforms().getFirst().id());
      assertTrue(panel.transforms().getFirst().enabled());
    });
  }

  @Test
  void transformDialogKeepsInvalidEditsOpenAndOnlyAppliesOnSave() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
    SwingUtilities.invokeAndWait(() -> {
      var panel = new RequestTransformPanel(mock(burp.api.montoya.ui.UserInterface.class));
      var add = (JButton) CodeEditorTest.named(panel, "router.transformAdd");
      AtomicReference<Throwable> failure = new AtomicReference<>();
      Timer interact = new Timer(100, event -> {
        JDialog dialog = java.util.Arrays.stream(java.awt.Window.getWindows())
            .filter(w -> w instanceof JDialog d && d.isShowing() && d.getTitle().equals("Add rule"))
            .map(JDialog.class::cast).findFirst().orElseThrow();
        try {
          var name = (JTextField) CodeEditorTest.named(dialog, "router.transformName");
          var save = (JButton) CodeEditorTest.named(dialog, "router.transformSave");
          name.setText("");
          save.doClick();
          assertTrue(dialog.isShowing());
          assertTrue(panel.transforms().isEmpty());
          name.setText("Rewrite path");
          save.doClick();
          assertFalse(dialog.isShowing());
        } catch (Throwable t) {
          failure.set(t);
          dialog.dispose();
        }
      });
      interact.setRepeats(false);
      interact.start();
      add.doClick();
      if (failure.get() != null) throw new AssertionError(failure.get());
      var rule = panel.transforms().getFirst();
      assertEquals("Rewrite path", rule.name());
      assertFalse(rule.enabled());

      var table = (JTable) CodeEditorTest.named(panel, "router.transformTable");
      assertTrue(table.editCellAt(0, 5));
      var buttons = (JPanel) table.getEditorComponent();
      Timer cancel = new Timer(100, event -> {
        JDialog dialog = java.util.Arrays.stream(java.awt.Window.getWindows())
            .filter(w -> w instanceof JDialog d && d.isShowing() && d.getTitle().equals("Edit rule"))
            .map(JDialog.class::cast).findFirst().orElseThrow();
        try {
          ((JTextField) CodeEditorTest.named(dialog, "router.transformName")).setText("Unsaved");
          ((JButton) CodeEditorTest.named(dialog, "router.transformCancel")).doClick();
        } catch (Throwable t) {
          failure.set(t);
          dialog.dispose();
        }
      });
      cancel.setRepeats(false);
      cancel.start();
      ((JButton) buttons.getComponent(0)).doClick();
      if (failure.get() != null) throw new AssertionError(failure.get());
      assertEquals(List.of(rule), panel.transforms());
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
