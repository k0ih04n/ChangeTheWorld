package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.swing.*;
import javax.swing.text.Document;
import org.junit.jupiter.api.Test;

class MainPanelBehaviorTest {
  @Test
  void conditionsAreFirstAndResponseModeSwitchesWithoutRebuildingTheContentEditor() throws Exception {
    Fixture fixture = new Fixture();
    try {
      fixture.createPanel();
      onEdt(() -> {
        JTabbedPane details = (JTabbedPane) named(fixture.panel, "mock.detailTabs");
        assertEquals("Conditions", details.getTitleAt(0));
        assertEquals("Response", details.getTitleAt(1));
        details.setSelectedIndex(1);
        JCheckBox mode = (JCheckBox) named(fixture.panel, "mock.fullResponse");
        JTabbedPane original = (JTabbedPane) named(fixture.panel, "rule.responseTabs");
        original.setSelectedIndex(1);
        assertTrue(mode.isSelected());
        mode.doClick();
        assertFalse(original.getParent().isVisible());
        var transformTable = named(fixture.panel, "mock.responseTransformTable");
        assertTrue(SwingUtilities.getAncestorOfClass(ResponseTransformPanel.class, transformTable).isVisible());
        mode.doClick();
        assertTrue(original.getParent().isVisible());
        assertEquals("Headers & cache", original.getTitleAt(original.getSelectedIndex()));
      });
    } finally { fixture.close(); }
  }

  @Test
  void focusingEditorReturnsFromHeadersToContent() throws Exception {
    Fixture fixture = new Fixture();
    try {
      fixture.createPanel();
      onEdt(() -> {
        JTabbedPane response = (JTabbedPane) named(fixture.panel, "rule.responseTabs");
        response.setSelectedIndex(response.indexOfTab("Headers & cache"));
        ((JToggleButton) named(fixture.panel, "rules.focusEditor")).doClick();
        assertEquals("Content", response.getTitleAt(response.getSelectedIndex()));
      });
    } finally { fixture.close(); }
  }

  @Test
  void resizingRuleColumnKeepsHitsAtTheRightEdge() throws Exception {
    Fixture fixture = new Fixture();
    try {
      fixture.createPanel();
      onEdt(() -> {
        JTable table = (JTable) named(fixture.panel, "rules.table");
        var columns = table.getColumnModel();
        var headerRenderer = columns.getColumn(2).getHeaderRenderer();
        if (headerRenderer == null) headerRenderer = table.getTableHeader().getDefaultRenderer();
        JLabel heading = (JLabel) headerRenderer.getTableCellRendererComponent(
            table, "Hits", false, false, -1, 2);
        assertEquals(SwingConstants.RIGHT, heading.getHorizontalAlignment(),
            "Hits heading must align with its numeric values");
        for (int width : new int[] {330, 520, 900, 330}) {
          table.setSize(width, 250);
          table.doLayout();
          // Emulate dragging the Rule column while the capped Hits column is at its maximum.
          table.getTableHeader().setResizingColumn(columns.getColumn(1));
          columns.getColumn(1).setWidth(180);
          table.doLayout();
          assertEquals(width, columns.getTotalColumnWidth(), "Table must fill width " + width);
          var lastCell = table.getCellRect(-1, table.getColumnCount() - 1, true);
          assertEquals(width, lastCell.x + lastCell.width);
          table.getTableHeader().setResizingColumn(null);
        }
      });
    } finally { fixture.close(); }
  }

  @Test
  void saveRunsBehindWorkspaceQueueLocksMutationsAndDoesNotReloadUnchangedEditor()
      throws Exception {
    Fixture fixture = new Fixture();
    CountDownLatch workerStarted = new CountDownLatch(1), releaseWorker = new CountDownLatch(1);
    fixture.work.background(
        () -> {
          workerStarted.countDown();
          try {
            releaseWorker.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    workerStarted.await();
    try {
      fixture.createPanel();
      AtomicReference<Document> document = new AtomicReference<>();
      onEdt(
          () -> {
            fixture.withNative(() -> fixture.panel.newDraft(CoreTest.rule()));
            CodeEditor editor = descendant(fixture.panel, CodeEditor.class);
            document.set(editor.textArea().getDocument());
            ((JButton) named(fixture.panel, "rule.save")).doClick();
            assertFalse(named(fixture.panel, "rule.save").isEnabled());
            assertFalse(named(fixture.panel, "rules.add").isEnabled());
            assertEquals("Saving…", ((JLabel) named(fixture.panel, "rule.status")).getText());
            assertTrue(editor.textArea().isEditable(), "typing while save waits must remain possible");
          });

      releaseWorker.countDown();
      await(() -> onEdtValue(() -> named(fixture.panel, "rule.save").isEnabled()));
      assertEquals(1, fixture.work.engine.configuration().rules().size());
      onEdt(
          () -> {
            CodeEditor editor = descendant(fixture.panel, CodeEditor.class);
            assertSame(document.get(), editor.textArea().getDocument());
            assertTrue(named(fixture.panel, "rule.save").isEnabled());
            assertTrue(named(fixture.panel, "rules.add").isEnabled());
          });
    } finally {
      releaseWorker.countDown();
      fixture.close();
    }
  }

  @Test
  void invalidSaveShowsInlineErrorAndDoesNotActivateRule() throws Exception {
    Fixture fixture = new Fixture();
    try {
      fixture.createPanel();
      onEdt(
          () -> {
            fixture.withNative(() -> fixture.panel.newDraft(CoreTest.rule()));
            ((JTextField) named(fixture.panel, "rule.name")).setText(" ");
            ((JButton) named(fixture.panel, "rule.save")).doClick();
          });

      await(() -> onEdtValue(() -> named(fixture.panel, "rule.error").isVisible()));
      onEdt(
          () -> {
            JLabel error = (JLabel) named(fixture.panel, "rule.error");
            assertTrue(error.getText().contains("Name is required"));
            assertTrue(named(fixture.panel, "rule.save").isEnabled());
          });
      assertTrue(fixture.work.engine.configuration().rules().isEmpty());
    } finally {
      fixture.close();
    }
  }

  @Test
  void typingWhileSaveWaitsKeepsTheNewTextDirty() throws Exception {
    Fixture fixture = new Fixture();
    CountDownLatch workerStarted = new CountDownLatch(1), releaseWorker = new CountDownLatch(1);
    fixture.work.background(
        () -> {
          workerStarted.countDown();
          try {
            releaseWorker.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    workerStarted.await();
    try {
      fixture.createPanel();
      onEdt(
          () -> {
            fixture.withNative(() -> fixture.panel.newDraft(CoreTest.rule()));
            ((JButton) named(fixture.panel, "rule.save")).doClick();
            descendant(fixture.panel, CodeEditor.class).textArea().append(" edited");
            assertEquals("Saving…", ((JLabel) named(fixture.panel, "rule.status")).getText());
          });

      releaseWorker.countDown();
      await(() -> onEdtValue(() -> named(fixture.panel, "rule.save").isEnabled()));
      onEdt(
          () -> {
            assertTrue(
                ((JLabel) named(fixture.panel, "rule.status")).getText().startsWith("Unsaved"));
            assertTrue(
                descendant(fixture.panel, CodeEditor.class).textArea().getText().endsWith(" edited"));
          });
      assertFalse(
          fixture.work.engine.configuration().rules().getFirst().content().endsWith(" edited"));
    } finally {
      releaseWorker.countDown();
      fixture.close();
    }
  }

  @Test
  void filteredSelectionAndOnColumnUseModelRule() throws Exception {
    Fixture fixture = new Fixture();
    Rule first = namedRule(CoreTest.rule(), "Alpha", "alpha.test");
    Rule second = namedRule(CoreTest.rule().withId(UUID.randomUUID(), "Beta"), "Beta", "beta.test");
    fixture.work.update(new Configuration(2, true, false, List.of(first, second)));
    try {
      fixture.createPanel();
      onEdt(
          () ->
              fixture.withNative(
                  () -> {
                    ((JTextField) named(fixture.panel, "rules.filter")).setText("BETA.TEST");
                    JTable table = (JTable) named(fixture.panel, "rules.table");
                    assertEquals(1, table.getRowCount());
                    table.setRowSelectionInterval(0, 0);
                    assertEquals(
                        "Beta", ((JTextField) named(fixture.panel, "rule.name")).getText());
                    table.setValueAt(false, 0, 0);
                  }));

      await(
          () ->
              onEdtValue(
                  () ->
                      !((JCheckBox) named(fixture.panel, "rule.enabled")).isSelected()
                          && named(fixture.panel, "rule.save").isEnabled()));
      assertFalse(fixture.work.engine.configuration().rules().get(1).enabled());
      assertTrue(fixture.work.engine.configuration().rules().get(0).enabled());
      onEdt(
          () ->
              assertFalse(
                  ((JCheckBox) named(fixture.panel, "rule.enabled")).isSelected(),
                  "the open form must follow a successful row toggle"));
    } finally {
      fixture.close();
    }
  }

  @Test
  void diagnosticsRefreshDoesNotFireTableEventsWhenVersionIsUnchanged() throws Exception {
    Fixture fixture = new Fixture();
    fixture.work.update(new Configuration(2, true, false, List.of(CoreTest.rule())));
    try {
      fixture.createPanel();
      AtomicInteger updates = new AtomicInteger();
      onEdt(
          () -> {
            fixture.panel.refreshDiagnostics();
            JTable table = (JTable) named(fixture.panel, "rules.table");
            table.getModel().addTableModelListener(e -> updates.incrementAndGet());
            fixture.panel.refreshDiagnostics();
            assertEquals(0, updates.get());
            fixture.work.diagnostics.message("new event", false);
            fixture.panel.refreshDiagnostics();
            assertEquals(1, updates.get());
          });
    } finally {
      fixture.close();
    }
  }

  @Test
  void duplicateShortcutBelongsToRuleTableNotSourceEditor() throws Exception {
    Fixture fixture = new Fixture();
    try {
      fixture.createPanel();
      onEdt(
          () -> {
            KeyStroke duplicate = KeyStroke.getKeyStroke(KeyEvent.VK_D, KeyEvent.CTRL_DOWN_MASK);
            JTable table = (JTable) named(fixture.panel, "rules.table");
            assertNotNull(
                fixture.panel
                    .getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .get(KeyStroke.getKeyStroke(KeyEvent.VK_N, KeyEvent.CTRL_DOWN_MASK)));
            assertNotNull(
                fixture.panel
                    .getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .get(KeyStroke.getKeyStroke(KeyEvent.VK_N, KeyEvent.META_DOWN_MASK)));
            assertNotNull(
                table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(duplicate));
            assertNotNull(
                table
                    .getInputMap(JComponent.WHEN_FOCUSED)
                    .get(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0)));
            assertNull(
                fixture.panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(duplicate));
          });
    } finally {
      fixture.close();
    }
  }

  private static Rule namedRule(Rule rule, String name, String host) {
    return new Rule(
        rule.id(), rule.enabled(), name, rule.protocol(), host, rule.port(), rule.method(),
        rule.path(), rule.matchQuery(), rule.mode(), rule.type(), rule.content(), rule.file(),
        rule.contentType(), rule.noCache(), rule.executionMode(), rule.responseStatus(),
        rule.responseHeaders());
  }

  private static final class Fixture implements AutoCloseable {
    final MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    final Workspace work;
    MainPanel panel;

    Fixture() {
      HttpResponseEditor raw = mock(HttpResponseEditor.class);
      when(raw.uiComponent()).thenReturn(new JPanel());
      when(api.userInterface().createHttpResponseEditor()).thenReturn(raw);
      when(api.userInterface().currentEditorFont())
          .thenReturn(new Font(Font.MONOSPACED, Font.PLAIN, 12));
      work = new Workspace(api);
    }

    void createPanel() throws Exception {
      onEdt(() -> withNative(() -> panel = new MainPanel(work)));
    }

    void withNative(Runnable action) {
      try (var responses = mockStatic(HttpResponse.class);
          var bytesFactory = mockStatic(ByteArray.class)) {
        ByteArray bytes = mock(ByteArray.class);
        bytesFactory.when(() -> ByteArray.byteArray(any(byte[].class))).thenReturn(bytes);
        responses
            .when(() -> HttpResponse.httpResponse(any(ByteArray.class)))
            .thenReturn(mock(HttpResponse.class));
        action.run();
      }
    }

    @Override
    public void close() throws Exception {
      if (panel != null) onEdt(panel::close);
      work.close();
    }
  }

  private static Component named(Container parent, String name) {
    return CodeEditorTest.named(parent, name);
  }

  private static <T> T descendant(Container root, Class<T> type) {
    for (Component child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container container) {
        T found = descendant(container, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static boolean onEdtValue(BooleanSupplier condition) {
    AtomicBoolean result = new AtomicBoolean();
    try {
      onEdt(() -> result.set(condition.getAsBoolean()));
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
    return result.get();
  }

  private static void await(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + 5_000_000_000L;
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
    assertTrue(condition.getAsBoolean(), "condition did not become true");
  }
}
