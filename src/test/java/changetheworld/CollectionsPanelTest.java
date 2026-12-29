package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class CollectionsPanelTest {
  private static List<String> labels(JPopupMenu menu) {
    List<String> list = new ArrayList<>();
    for (var c : menu.getComponents()) if (c instanceof JMenuItem item) list.add(item.getText());
    return list;
  }

  @Test
  void toolbarMenusAndStateButtonFollowTheMockup() throws Exception {
    Workspace work = new Workspace(mock(MontoyaApi.class, RETURNS_DEEP_STUBS));
    try {
      SwingUtilities.invokeAndWait(() -> {
        CollectionsPanel panel = new CollectionsPanel(work);
        try {
          assertEquals(List.of("Method", "Host", "Path", "Status", "Type", "Size", "Served", "Recorded"),
              java.util.stream.IntStream.range(0, panel.table.getColumnCount())
                  .mapToObj(panel.table::getColumnName).toList());
          assertTrue(panel.modes.get(Replay.Mode.OFF).isSelected());
          assertFalse(panel.record.isEnabled());
          panel.modes.get(Replay.Mode.HYBRID).doClick();
          assertTrue(panel.record.isEnabled());
          var hybrid = panel.modes.get(Replay.Mode.HYBRID);
          assertSame(hybrid.getParent(), panel.record.getParent());
          assertEquals(hybrid.getParent().getComponentZOrder(hybrid) + 1,
              panel.record.getParent().getComponentZOrder(panel.record));
          assertTrue(panel.goOffline.isVisible());
          assertFalse(panel.backOnline.isVisible());
          assertEquals("Default ▾", panel.collection.getText());
          assertTrue(panel.missingHeader.getText().contains("Missing (0)"));
          for (int column : new int[] {3, 5, 6, 7}) {
            var renderer = panel.table.getColumnModel().getColumn(column).getHeaderRenderer();
            var heading = (javax.swing.JLabel) renderer.getTableCellRendererComponent(
                panel.table, panel.table.getColumnName(column), false, false, -1, column);
            assertEquals(javax.swing.SwingConstants.RIGHT, heading.getHorizontalAlignment());
          }

          panel.modes.get(Replay.Mode.STRICT).doClick();
          assertFalse(panel.record.isEnabled());
          assertFalse(panel.goOffline.isVisible());
          assertTrue(panel.backOnline.isVisible());

          JPopupMenu collections = panel.collectionMenu();
          assertInstanceOf(JRadioButtonMenuItem.class, collections.getComponent(0));
          assertTrue(((JRadioButtonMenuItem) collections.getComponent(0)).isSelected());
          assertTrue(labels(collections).containsAll(List.of("New collection…", "Rename…", "Snapshots…",
              "Compare with…", "Export bundle…", "Delete \"Default\"…")));
          assertEquals(List.of("From Proxy history…", "From HAR file…", "From bundle (.ctw.zip)…"),
              labels(panel.importMenu()));
        } finally {
          panel.close();
        }
        assertFalse(panel.refresh.isRunning());
      });
    } finally {
      work.close();
    }
  }

  @Test
  void sizesAreHumanReadable() {
    assertEquals("640 B", CollectionsPanel.bytes(640));
    assertEquals("1.2 KB", CollectionsPanel.bytes(1229));
    assertEquals("2.0 MB", CollectionsPanel.bytes(2 * 1048576));
  }
}
