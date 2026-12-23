package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import java.util.List;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class ProxyImportPanelTest {
  @Test
  void manualChoicesReplaceOnlyTheOtherVersionOfTheSameRequestAndEditsInvalidatePreview()
      throws Exception {
    var first = ProxyImportTest.item(1, 100, "/data", 200, "one");
    var second = ProxyImportTest.item(2, 200, "/data", 200, "two");
    var other = ProxyImportTest.item(3, 300, "/other", 200, "other");
    var options = ProxyImport.Options.defaults();
    var result = ProxyImport.collect(ProxyImportTest.api(List.of(first, second, other)), options,
        List.of(), () -> false);
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    try {
      SwingUtilities.invokeAndWait(() -> {
        ProxyImportPanel panel = new ProxyImportPanel(work, "Default", options,
            resultIgnored -> fail("Selection does not start an import"), () -> {});
        assertFalse(panel.importButton.isEnabled());
        panel.present(result, options);
        assertTrue(panel.importButton.isEnabled());
        // Newest first: other, second, first. Choosing first replaces only second.
        panel.previewTable.getModel().setValueAt(true, 2, 0);
        assertEquals(List.of(3, 1), panel.selectedCandidates().stream().map(ProxyImport.Candidate::id).toList());
        panel.policy.setSelectedItem(ProxyImport.Policy.MANUAL);
        assertFalse(panel.importButton.isEnabled());
        assertEquals(0, panel.previewTable.getRowCount());
        panel.close();
      });
    } finally { work.close(); }
  }

  @Test
  void existingRowsCannotBeSelectedWhileProtectionIsEnabledAndCloseDisablesImport() throws Exception {
    var item = ProxyImportTest.item(1, 100, "/data", 200, "one");
    var existing = new Replay.Exchange("saved", "GET", "https", "api.test", 443, "/data", "",
        200, "application/json", 2, "hash", 50, "history");
    var options = ProxyImport.Options.defaults();
    var result = ProxyImport.collect(ProxyImportTest.api(List.of(item)), options,
        List.of(existing), () -> false);
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    try {
      SwingUtilities.invokeAndWait(() -> {
        ProxyImportPanel panel = new ProxyImportPanel(work, "Default", options, ignored -> fail(), () -> {});
        panel.present(result, options);
        assertFalse(panel.previewTable.getModel().isCellEditable(0, 0));
        panel.previewTable.getModel().setValueAt(true, 0, 0);
        assertTrue(panel.selectedCandidates().isEmpty());
        panel.close();
        assertFalse(panel.importButton.isEnabled());
      });
    } finally { work.close(); }
  }

  @Test
  void importingCommitsAnOpenRuleEditorAndRejectsItsStalePreview() throws Exception {
    var rule = ProxyImportTest.rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false);
    var settings = ProxyImportTest.options(List.of(rule), false, ProxyImport.Policy.NEWEST, false, false);
    var result = ProxyImport.collect(ProxyImportTest.api(List.of(ProxyImportTest.item(1, 100,
        "/data", 200, "ok"))), settings, List.of(), () -> false);
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    try {
      SwingUtilities.invokeAndWait(() -> {
        ProxyImportPanel panel = new ProxyImportPanel(work, "Default", settings,
            ignored -> fail("An edited rule requires a new preview"), () -> {});
        panel.present(result, settings);
        assertTrue(panel.rulesTable.editCellAt(0, 4));
        ((javax.swing.JTextField) panel.rulesTable.getEditorComponent()).setText("201");
        panel.importButton.doClick();
        assertFalse(panel.importButton.isEnabled());
        panel.close();
      });
    } finally { work.close(); }
  }

  @Test
  void importRulesAreProjectLocalAndOlderProjectsReceiveSafeDefaults() {
    ProjectStore one = new ProjectStore(ReplayStoreTest.fake());
    ProjectStore two = new ProjectStore(ReplayStoreTest.fake());
    assertEquals(ProxyImport.Options.defaults(), one.loadProxyImport());
    var settings = ProxyImportTest.options(List.of(ProxyImportTest.rule(ProxyImport.Field.CONTENT_TYPE,
        "", MatchCondition.Operator.CONTAINS, "json", false)), false,
        ProxyImport.Policy.NEWEST, false, true);
    one.saveProxyImport(settings);
    assertEquals(settings, one.loadProxyImport());
    assertEquals(ProxyImport.Options.defaults(), two.loadProxyImport());
  }

  @Test
  void renderImportPreview() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("ctw.uiPreview"));
    var options = ProxyImportTest.options(List.of(
        ProxyImportTest.rule(ProxyImport.Field.HOST, "", MatchCondition.Operator.CONTAINS, "api.test", false),
        ProxyImportTest.rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.EQUALS, "200", false)),
        false, ProxyImport.Policy.PREFER_SUCCESS, true, false);
    var items = List.of(ProxyImportTest.item(1, 100, "/api/cart?user=sample", 200, "one"),
        ProxyImportTest.item(2, 200, "/api/cart?user=sample", 200, "two"),
        ProxyImportTest.item(3, 300, "/api/orders", 200, "other"));
    var result = ProxyImport.collect(ProxyImportTest.api(items), options, List.of(), () -> false);
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    try {
      SwingUtilities.invokeAndWait(() -> {
        try {
          String laf = System.getProperty("ctw.laf");
          if (laf != null) javax.swing.UIManager.setLookAndFeel(laf);
          ProxyImportPanel panel = new ProxyImportPanel(work, "Shop API", options, ignored -> {}, () -> {});
          panel.present(result, options);
          for (int width : new int[] {1120, 760}) {
            panel.setSize(width, 710);
            layout(panel);
            var image = new java.awt.image.BufferedImage(width, 710, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try { panel.printAll(graphics); } finally { graphics.dispose(); }
            javax.imageio.ImageIO.write(image, "png", new java.io.File("target/offline-import-" + width + ".png"));
          }
          panel.close();
        } catch (Exception e) { throw new RuntimeException(e); }
      });
    } finally { work.close(); }
  }

  private static void layout(java.awt.Container container) {
    container.doLayout();
    for (var component : container.getComponents())
      if (component instanceof java.awt.Container child) layout(child);
  }
}
