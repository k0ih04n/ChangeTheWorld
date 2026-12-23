package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.persistence.PersistedObject;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class WorkspaceTest {
  @Test
  void extensionRestoresTheOldMockRuleWithoutReadingRecordingsOnTheLoadingThread() throws Exception {
    MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
    PersistedObject root = mock(PersistedObject.class);
    PersistedObject recordings = mock(PersistedObject.class);
    PersistedObject blobs = mock(PersistedObject.class);
    when(api.persistence().extensionData()).thenReturn(root);
    when(root.getChildObject(ReplayStore.KEY)).thenReturn(recordings);
    when(recordings.getChildObject("blobs")).thenReturn(blobs);
    var strict = Replayer.Config.empty().with(Replay.Mode.STRICT, "Saved", List.of("PROXY"), false, null);
    when(root.getString("changetheworld.replay.v1.config")).thenReturn(strict.toJson());
    when(root.getString("changetheworld.config.v1")).thenReturn("""
        {"schemaVersion":3,"enabled":true,"debug":false,"rules":[{
          "id":"00000000-0000-0000-0000-000000000001","enabled":true,"name":"Saved Mock",
          "protocol":"https","host":"example.test","hostMode":"EXACT","ports":"443",
          "methods":"GET","path":"/test","pathMode":"EXACT","matchQuery":false,
          "conditions":[],"inScopeOnly":false,"type":"INLINE_BODY","content":"legacy body",
          "file":"","contentType":"","noCache":false,"executionMode":"IMMEDIATE",
          "responseStatus":202,"responseHeaders":"X-Legacy: yes"
        }]}
        """);
    CountDownLatch scanned = new CountDownLatch(1);
    AtomicBoolean scannedOnEdt = new AtomicBoolean(true);
    when(blobs.byteArrayKeys()).thenAnswer(call -> {
      scannedOnEdt.set(SwingUtilities.isEventDispatchThread());
      scanned.countDown();
      return java.util.Set.of();
    });
    SwingUtilities.invokeAndWait(() -> {
      Workspace work = Workspace.forExtension(api);
      try {
        verify(root, never()).getChildObject(ReplayStore.KEY);
        var request = CoreTest.request("GET", "example.test", 443, "/test");
        assertInstanceOf(Replayer.Blocked.class, work.replayer.decide(request, ToolType.PROXY, () -> null));
        assertNull(work.replayer.decide(request, ToolType.REPEATER, () -> null));
        work.start();
        assertTrue(scanned.await(3, TimeUnit.SECONDS));
        assertFalse(scannedOnEdt.get());
        Rule rule = work.engine.configuration().rules().getFirst();
        assertEquals("legacy body", rule.content());
        assertEquals("X-Legacy: yes", rule.responseHeaders());
        assertEquals(Rule.ExecutionMode.IMMEDIATE, rule.executionMode());
        assertEquals(202, rule.responseStatus());
        assertTrue(rule.mockFullResponse());
        assertTrue(rule.responseTransforms().isEmpty());
        assertEquals(4, work.engine.configuration().schemaVersion());
        verify(root, never()).setString(eq("changetheworld.config.v1"), anyString());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      } finally {
        work.close();
      }
    });
  }

  @Test
  void workspaceControlsDoNotCoverTabsWhenWindowNarrows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var tabs = new javax.swing.JTabbedPane();
      for (String title : List.of("Mock", "Router", "Offline", "Settings"))
        tabs.addTab(title, new javax.swing.JPanel());
      var controls = new javax.swing.JPanel();
      controls.setPreferredSize(new java.awt.Dimension(420, 28));
      var root = Workspace.tabRow(tabs, controls);
      for (int width : new int[] {1280, 580, 900}) {
        root.setSize(width, 720);
        root.doLayout();
        tabs.doLayout();
        for (int i = 0; i < tabs.getTabCount(); i++) {
          var tabBounds = SwingUtilities.convertRectangle(tabs, tabs.getBoundsAt(i), root);
          assertFalse(controls.getBounds().intersects(tabBounds),
              "Workspace must leave " + tabs.getTitleAt(i) + " clickable at width " + width);
        }
      }
    });
  }

  @Test
  void applyBuildsAndActivatesConfigurationOffEdtThenCallsBackOnEdt() throws Exception {
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    CountDownLatch done = new CountDownLatch(1);
    AtomicBoolean builtOnEdt = new AtomicBoolean(true), callbackOnEdt = new AtomicBoolean();
    Rule rule = CoreTest.rule();
    try {
      SwingUtilities.invokeAndWait(
          () ->
              work.apply(
                  () -> {
                    builtOnEdt.set(SwingUtilities.isEventDispatchThread());
                    return new Configuration(2, true, false, List.of(rule));
                  },
                  applied -> {
                    callbackOnEdt.set(SwingUtilities.isEventDispatchThread());
                    done.countDown();
                  },
                  error -> fail(error)));

      assertTimeoutPreemptively(Duration.ofSeconds(3), () -> done.await());
      assertFalse(builtOnEdt.get());
      assertTrue(callbackOnEdt.get());
      assertEquals(List.of(rule), work.engine.configuration().rules());
    } finally {
      work.close();
    }
  }

  @Test
  void applyLeavesCurrentConfigurationUntouchedWhenValidationFails() throws Exception {
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    CountDownLatch done = new CountDownLatch(1);
    AtomicReference<String> error = new AtomicReference<>();
    try {
      work.apply(
          () -> {
            throw new IllegalArgumentException("invalid rule");
          },
          ignored -> fail("invalid configuration was activated"),
          message -> {
            error.set(message);
            done.countDown();
          });

      assertTimeoutPreemptively(Duration.ofSeconds(3), () -> done.await());
      assertEquals("invalid rule", error.get());
      assertTrue(work.engine.configuration().rules().isEmpty());
    } finally {
      work.close();
    }
  }

  @Test
  void applyReportsStackOverflowInsteadOfLeavingTheUiLocked() throws Exception {
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    CountDownLatch done = new CountDownLatch(1);
    try {
      work.apply(
          () -> {
            throw new StackOverflowError();
          },
          ignored -> fail("configuration was activated"),
          message -> done.countDown());
      assertTimeoutPreemptively(Duration.ofSeconds(3), () -> done.await());
    } finally {
      work.close();
    }
  }

  @Test
  void applyDoesNotCallBackAfterWorkspaceIsClosed() throws Exception {
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    AtomicInteger callbacks = new AtomicInteger();
    work.close();

    work.apply(
        Configuration::empty,
        ignored -> callbacks.incrementAndGet(),
        ignored -> callbacks.incrementAndGet());
    SwingUtilities.invokeAndWait(() -> {});

    assertEquals(0, callbacks.get());
  }

  @Test
  void diagnosticsVersionChangesOnlyWhenAnEventIsRecorded() {
    Diagnostics diagnostics = new Diagnostics(mock(burp.api.montoya.logging.Logging.class));
    long initial = diagnostics.version();

    assertEquals(initial, diagnostics.version());
    diagnostics.message("saved", false);

    assertTrue(diagnostics.version() > initial);
    long afterMessage = diagnostics.version();
    diagnostics.record(CoreTest.rule(), CoreTest.request("GET", "x.test", 443, "/"), true, null);
    assertTrue(diagnostics.version() > afterMessage);
  }
}
