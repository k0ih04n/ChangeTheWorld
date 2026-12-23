package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import burp.api.montoya.proxy.ProxyHistoryFilter;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.*;

class ProxyImportProgressTest {
  private MontoyaObjectFactory previous;
  private Workspace work;
  private ProxyImportPanel panel;

  @BeforeEach
  void setup() {
    previous = ObjectFactoryLocator.FACTORY;
    MontoyaObjectFactory factory = mock(MontoyaObjectFactory.class);
    when(factory.persistedObject()).thenAnswer(i -> ReplayStoreTest.fake());
    when(factory.byteArray(any(byte[].class))).thenAnswer(i -> ProxyImportTest.bytes(i.getArgument(0)));
    ObjectFactoryLocator.FACTORY = factory;
  }

  @AfterEach
  void cleanup() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::close);
    if (work != null) work.close();
    ObjectFactoryLocator.FACTORY = previous;
  }

  private burp.api.montoya.persistence.PersistedObject workspace(MontoyaApi api) {
    var data = ReplayStoreTest.fake();
    when(api.persistence().extensionData()).thenReturn(data);
    work = new Workspace(api);
    return data;
  }

  private static void await(CountDownLatch latch) throws InterruptedException {
    assertTrue(latch.await(10, TimeUnit.SECONDS), "Background operation timed out");
  }

  private void awaitIdle() throws Exception {
    CountDownLatch idle = new CountDownLatch(1);
    work.background(idle::countDown);
    await(idle);
    SwingUtilities.invokeAndWait(() -> {});
  }

  @Test
  void applyRulesShowsLiveCountsAndCancelKeepsImportDisabled() throws Exception {
    var item = ProxyImportTest.item(1, 100, "/data", 200, "one");
    var api = ProxyImportTest.api(List.of());
    CountDownLatch scanning = new CountDownLatch(1), release = new CountDownLatch(1);
    when(api.proxy().history(any(ProxyHistoryFilter.class))).thenAnswer(call -> {
      ProxyHistoryFilter filter = call.getArgument(0);
      filter.matches(item);
      scanning.countDown();
      await(release);
      return List.of(item);
    });
    workspace(api);
    try {
      SwingUtilities.invokeAndWait(() -> {
        panel = new ProxyImportPanel(work, "Default", ProxyImport.Options.defaults(),
            ignored -> fail("Applying rules must not import"), () -> {});
        assertEquals("Apply rules", panel.applyButton.getText());
        assertEquals("Start importing", panel.importButton.getText());
        assertEquals("Cancel", panel.cancelButton.getText());
        verify(api.proxy(), never()).history(any(ProxyHistoryFilter.class));
        panel.applyButton.doClick();
      });
      await(scanning);
      SwingUtilities.invokeAndWait(() -> {
        panel.refreshProgress();
        assertTrue(panel.progress.isIndeterminate());
        assertTrue(panel.status.getText().contains("1 scanned"));
        assertFalse(panel.applyButton.isEnabled());
        assertFalse(panel.rulesTable.isEnabled());
        assertFalse(panel.importButton.isEnabled());
        panel.cancelButton.doClick();
        assertTrue(panel.status.getText().startsWith("Cancelling"));
      });
    } finally { release.countDown(); }
    awaitIdle();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(panel.progress.isIndeterminate());
      assertTrue(panel.status.getText().startsWith("Cancelled"));
      assertFalse(panel.importButton.isEnabled());
      assertTrue(panel.applyButton.isEnabled());
      assertFalse(panel.progressTimer.isRunning());
    });
    assertEquals(0, work.replayer.store().count("Default"));
  }

  @Test
  void importingStaysInTheDialogAndCancellationReportsPartialCounts() throws Exception {
    var one = ProxyImportTest.item(1, 100, "/one", 200, "one");
    var two = ProxyImportTest.item(2, 200, "/two", 200, "two");
    var api = ProxyImportTest.api(List.of(one, two));
    var settings = ProxyImport.Options.defaults();
    var preview = ProxyImport.collect(api, settings, List.of(), () -> false);
    var response = two.originalResponse();
    var raw = response.toByteArray();
    CountDownLatch second = new CountDownLatch(1), release = new CountDownLatch(1), completed = new CountDownLatch(1);
    AtomicReference<ProxyImport.ImportResult> result = new AtomicReference<>();
    when(response.toByteArray()).thenAnswer(call -> {
      second.countDown();
      await(release);
      return raw;
    });
    workspace(api);
    try {
      SwingUtilities.invokeAndWait(() -> {
        panel = new ProxyImportPanel(work, "Default", settings, value -> {
          result.set(value); completed.countDown();
        }, () -> fail("The dialog must stay open during import"));
        panel.present(preview, settings);
        panel.importButton.doClick();
      });
      await(second);
      SwingUtilities.invokeAndWait(() -> {
        panel.refreshProgress();
        assertEquals(1, panel.progress.getValue());
        assertEquals(2, panel.progress.getMaximum());
        assertTrue(panel.status.getText().startsWith("Importing"));
        assertFalse(panel.progress.isIndeterminate());
        assertFalse(panel.applyButton.isEnabled());
        panel.cancelButton.doClick();
      });
    } finally { release.countDown(); }
    await(completed);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(new ProxyImport.ImportResult(1, 0, 0, "cancelled"), result.get());
      assertTrue(panel.status.getText().startsWith("Cancelled"));
      assertEquals(1, panel.progress.getValue());
      assertEquals(2, panel.progress.getMaximum());
      assertFalse(panel.importButton.isEnabled());
      assertFalse(panel.progressTimer.isRunning());
    });
    assertEquals(1, work.replayer.store().count("Default"));
  }

  @Test
  void completedImportShowsItsFinalCountsAndCloseCancelsTheProgressTimer() throws Exception {
    var api = ProxyImportTest.api(List.of(ProxyImportTest.item(1, 100, "/data", 200, "one")));
    var settings = ProxyImport.Options.defaults();
    var preview = ProxyImport.collect(api, settings, List.of(), () -> false);
    CountDownLatch completed = new CountDownLatch(1), dismissed = new CountDownLatch(1);
    workspace(api);
    SwingUtilities.invokeAndWait(() -> {
      panel = new ProxyImportPanel(work, "Default", settings, result -> completed.countDown(), dismissed::countDown);
      panel.present(preview, settings);
      panel.importButton.doClick();
    });
    await(completed);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.status.getText().startsWith("Completed"));
      assertTrue(panel.status.getText().contains("1 added"));
      assertEquals(panel.progress.getMaximum(), panel.progress.getValue());
      assertFalse(panel.progressTimer.isRunning());
      panel.cancelButton.doClick();
    });
    await(dismissed);
  }

  @Test
  void applyingRulesDoesNotWriteUntilStartImportingIsClicked() throws Exception {
    var api = ProxyImportTest.api(List.of(ProxyImportTest.item(1, 100, "/data", 200, "one")));
    workspace(api);
    assertTrue(work.replayer.store().collections().isEmpty(), "Start from a fresh project");
    SwingUtilities.invokeAndWait(() -> {
      panel = new ProxyImportPanel(work, "Default", ProxyImport.Options.defaults(), ignored -> {}, () -> {});
      panel.applyButton.doClick();
    });
    awaitIdle();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.status.getText().startsWith("Ready to import"));
      assertTrue(panel.importButton.isEnabled());
      assertFalse(panel.progress.isIndeterminate());
    });
    assertEquals(0, work.replayer.store().count("Default"));
    SwingUtilities.invokeAndWait(() -> panel.importButton.doClick());
    awaitIdle();
    assertEquals(1, work.replayer.store().count("Default"));
  }

  @Test
  void cancelBeforeTheReadyCallbackCannotReenableImport() throws Exception {
    var api = ProxyImportTest.api(List.of(ProxyImportTest.item(1, 100, "/data", 200, "one")));
    var data = workspace(api);
    CountDownLatch saving = new CountDownLatch(1), release = new CountDownLatch(1);
    doAnswer(call -> { saving.countDown(); await(release); return null; }).when(data)
        .setString(eq("changetheworld.proxy-import.v1"), anyString());
    try {
      SwingUtilities.invokeAndWait(() -> {
        panel = new ProxyImportPanel(work, "Default", ProxyImport.Options.defaults(), ignored -> fail(), () -> {});
        panel.applyButton.doClick();
      });
      await(saving);
      SwingUtilities.invokeAndWait(() -> panel.cancelButton.doClick());
    } finally { release.countDown(); }
    awaitIdle();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel.status.getText().startsWith("Cancelled"));
      assertFalse(panel.importButton.isEnabled());
      assertFalse(panel.progressTimer.isRunning());
    });
  }

  @Test
  void aFullBackgroundQueueRestoresControlsInsteadOfLeavingProgressRunning() throws Exception {
    workspace(ProxyImportTest.api(List.of()));
    CountDownLatch occupied = new CountDownLatch(1), release = new CountDownLatch(1);
    CountDownLatch drained = new CountDownLatch(16);
    work.background(() -> {
      occupied.countDown();
      try { await(release); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    });
    try {
      await(occupied);
      for (int i = 0; i < 16; i++) work.background(drained::countDown);
      SwingUtilities.invokeAndWait(() -> {
        panel = new ProxyImportPanel(work, "Default", ProxyImport.Options.defaults(), ignored -> fail(), () -> {});
        panel.applyButton.doClick();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.status.getText().startsWith("Apply rules failed:"));
        assertFalse(panel.progressTimer.isRunning());
        assertTrue(panel.applyButton.isEnabled());
        assertTrue(panel.cancelButton.isEnabled());
        assertFalse(panel.importButton.isEnabled());
      });
    } finally { release.countDown(); }
    await(drained);
    awaitIdle();
  }

  @Test
  void closingDuringApplyStopsTheTimerAndSuppressesLateResults() throws Exception {
    var item = ProxyImportTest.item(1, 100, "/data", 200, "one");
    var api = ProxyImportTest.api(List.of());
    CountDownLatch scanning = new CountDownLatch(1), release = new CountDownLatch(1);
    when(api.proxy().history(any(ProxyHistoryFilter.class))).thenAnswer(call -> {
      scanning.countDown();
      await(release);
      ((ProxyHistoryFilter) call.getArgument(0)).matches(item);
      return List.of(item);
    });
    workspace(api);
    try {
      SwingUtilities.invokeAndWait(() -> {
        panel = new ProxyImportPanel(work, "Default", ProxyImport.Options.defaults(), ignored -> fail(), () -> {});
        panel.applyButton.doClick();
      });
      await(scanning);
      SwingUtilities.invokeAndWait(() -> {
        panel.close();
        assertFalse(panel.progressTimer.isRunning());
        assertFalse(panel.progress.isIndeterminate());
      });
    } finally { release.countDown(); }
    awaitIdle();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, panel.previewTable.getRowCount());
      assertFalse(panel.importButton.isEnabled());
    });
    assertEquals(0, work.replayer.store().count("Default"));
  }
}
