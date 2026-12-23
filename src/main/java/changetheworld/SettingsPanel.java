package changetheworld;

import changetheworld.ui.StyledButton;
import changetheworld.ui.Toast;
import java.awt.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import javax.swing.*;

/** In-extension project transfer and diagnostics tab. */
final class SettingsPanel extends JPanel {
  private final Workspace work;
  private final MainPanel mock;
  private final Runnable libraryChanged;
  private final JLabel storage = new JLabel(" "), dns = new JLabel(" ");
  private final JCheckBox debug = new JCheckBox("Debug diagnostics (log every activation and match)");

  SettingsPanel(Workspace work, MainPanel mock, Runnable libraryChanged) {
    super(new BorderLayout());
    this.work = work;
    this.mock = mock;
    this.libraryChanged = libraryChanged;
    JPanel stack = new JPanel();
    stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
    stack.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
    JButton export = StyledButton.primary("Export project…");
    export.addActionListener(e -> exportProject());
    stack.add(card("Project transfer", "Save selected Mock rules, Router profiles and routes, workspaces, Offline recordings and snapshots, and local files in one .ctw-project.zip package.",
        export, button("Import project…", this::importProject)));
    stack.add(card("Current project", "ChangeTheWorld data is stored in this Burp project. Export a package to move it to another project.", storage));
    debug.addActionListener(e -> mock.setDebug(debug.isSelected()));
    stack.add(card("Diagnostics", "Hit counts and recent decisions are in the Mock tab's Activity view and the extension output.", debug));
    stack.add(card("Offline DNS", "Go offline pins recorded hosts to 127.0.0.1 in Burp's hostname overrides; Back online removes only entries added by ChangeTheWorld.", dns));
    stack.add(Box.createVerticalGlue());
    JScrollPane scroll = new JScrollPane(stack);
    scroll.setBorder(null);
    scroll.getVerticalScrollBar().setUnitIncrement(16);
    add(scroll, BorderLayout.CENTER);
    refresh();
  }

  private void exportProject() {
    Configuration config = work.engine.configuration();
    Router.Config router = work.router.config();
    JPanel panel = vertical();
    Map<UUID, JCheckBox> mocks = new LinkedHashMap<>();
    Map<String, Map<UUID, JCheckBox>> routes = new LinkedHashMap<>();
    Map<String, JCheckBox> workspaces = new LinkedHashMap<>(), collections = new LinkedHashMap<>();
    JCheckBox mockGroup = group(panel, "Mock rules (" + config.rules().size() + ")", true);
    for (Rule r : config.rules()) { JCheckBox box = child(panel, r.name(), mockGroup); mocks.put(r.id(), box); }
    JCheckBox routeGroup = group(panel, "Router profiles", true);
    router.profiles().forEach((name, list) -> {
      JCheckBox profile = child(panel, name + " (" + list.size() + " routes)", routeGroup);
      Map<UUID, JCheckBox> children = new LinkedHashMap<>();
      for (Route r : list) children.put(r.id(), child(panel, "    " + r.name(), profile));
      routes.put(name, children);
    });
    JCheckBox workspaceGroup = group(panel, "Workspaces", true);
    for (Profiles.Profile p : work.profiles().profiles())
      workspaces.put(p.name(), child(panel, p.name(), workspaceGroup));
    JCheckBox offlineGroup = group(panel, "Offline collections and snapshots", true);
    ReplayStore store = work.replayer.store();
    if (store != null) for (String name : store.collections())
      collections.put(name, child(panel, name + " (" + store.count(name) + " recordings, " + store.snapshots(name).size() + " snapshots)", offlineGroup));
    JCheckBox files = group(panel, "Include local files referenced by selected Mock rules", true);
    JScrollPane scroll = new JScrollPane(panel);
    scroll.setPreferredSize(new Dimension(680, 470));
    int result = JOptionPane.showConfirmDialog(this, scroll, "Export project",
        JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
    if (result != JOptionPane.OK_OPTION) return;
    Set<UUID> selectedMocks = new LinkedHashSet<>();
    mocks.forEach((id, box) -> { if (box.isSelected()) selectedMocks.add(id); });
    Map<String, Set<UUID>> selectedRoutes = new LinkedHashMap<>();
    routes.forEach((name, children) -> {
      Set<UUID> ids = new LinkedHashSet<>();
      children.forEach((id, box) -> { if (box.isSelected()) ids.add(id); });
      if (routeGroup.isSelected() && (router.profiles().get(name).isEmpty() || !ids.isEmpty())) selectedRoutes.put(name, ids);
    });
    Set<String> selectedWorkspaces = checked(workspaces), selectedCollections = checked(collections);
    for (Profiles.Profile p : work.profiles().profiles()) if (selectedWorkspaces.contains(p.name())
        && p.router() && !selectedRoutes.containsKey(p.routerProfile())) {
      JOptionPane.showMessageDialog(this, "Workspace “" + p.name() + "” references Router profile “" + p.routerProfile() + "”. Select that profile or deselect the workspace.", "Missing dependency", JOptionPane.WARNING_MESSAGE);
      return;
    }
    for (Profiles.Profile p : work.profiles().profiles()) if (selectedWorkspaces.contains(p.name())
        && p.replayMode() != Replay.Mode.OFF && !selectedCollections.contains(p.replayCollection())) {
      JOptionPane.showMessageDialog(this, "Workspace “" + p.name() + "” references Offline collection “" + p.replayCollection() + "”. Select that collection or deselect the workspace.", "Missing dependency", JOptionPane.WARNING_MESSAGE);
      return;
    }
    JFileChooser chooser = new JFileChooser();
    chooser.setSelectedFile(new java.io.File("changetheworld-project.ctw-project.zip"));
    if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
    Path file = chooser.getSelectedFile().toPath();
    ProjectBundle.Selection selection = new ProjectBundle.Selection(selectedMocks, selectedRoutes,
        selectedWorkspaces, selectedCollections, files.isSelected());
    work.background(() -> {
      try { ProjectBundle.write(work, selection, file);
        work.onEdt(() -> Toast.show(this, "Project exported to " + file.getFileName())); }
      catch (Exception e) { work.onEdt(() -> error("Export failed: " + e.getMessage())); }
    });
  }

  private void importProject() {
    JFileChooser chooser = new JFileChooser();
    if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
    Path file = chooser.getSelectedFile().toPath();
    work.background(() -> {
      try {
        ProjectBundle.Data data = ProjectBundle.read(file);
        work.onEdt(() -> showImport(data, file));
      } catch (Exception e) { work.onEdt(() -> error("Import failed: " + e.getMessage())); }
    });
  }

  private void showImport(ProjectBundle.Data data, Path file) {
    JPanel panel = vertical();
    panel.add(new JLabel("Select components. Add is the default; Override replaces items with matching IDs or names."));
    JCheckBox mockPick = group(panel, "Mock: " + data.mock().rules().size() + " rules", !data.mock().rules().isEmpty());
    JCheckBox mockOverride = child(panel, "Override matching Mock rules", null); mockOverride.setSelected(false);
    JCheckBox routePick = group(panel, "Router: " + (data.router() == null ? 0 : data.router().profiles().size()) + " profiles", data.router() != null);
    JCheckBox routeOverride = child(panel, "Override same-name Router profiles", null); routeOverride.setSelected(false);
    JCheckBox workspacePick = group(panel, "Workspaces: " + data.workspaces().profiles().size(), !data.workspaces().profiles().isEmpty());
    JCheckBox workspaceOverride = child(panel, "Override same-name workspaces", null); workspaceOverride.setSelected(false);
    JCheckBox offlinePick = group(panel, "Offline: " + data.collections().size() + " collections (with snapshots)", !data.collections().isEmpty());
    JCheckBox offlineOverride = child(panel, "Override same-name Offline collections", null); offlineOverride.setSelected(false);
    panel.add(new JLabel("Imported Mock rules start disabled. Active settings stay unchanged by default."));
    JCheckBox applySettings = group(panel, "Restore active workspace and module settings from this package", false);
    if (!data.files().isEmpty()) panel.add(new JLabel(data.files().size() + " local files will be extracted to a folder you choose."));
    if (JOptionPane.showConfirmDialog(this, panel, "Import project preview", JOptionPane.OK_CANCEL_OPTION,
        JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
    Path localDirectory = null;
    if (mockPick.isSelected() && !data.files().isEmpty()) {
      JFileChooser folder = new JFileChooser();
      folder.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
      folder.setDialogTitle("Choose a folder for imported local files");
      if (folder.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
      localDirectory = folder.getSelectedFile().toPath();
    }
    Configuration emptyMock = new Configuration(Configuration.SCHEMA_VERSION, false, false, List.of());
    ProjectBundle.Data selected = new ProjectBundle.Data(mockPick.isSelected() ? data.mock() : emptyMock,
        routePick.isSelected() ? data.router() : null,
        workspacePick.isSelected() ? data.workspaces() : Profiles.Library.empty(),
        data.replay(), offlinePick.isSelected() ? data.collections() : Map.of(),
        offlinePick.isSelected() ? data.responses() : Map.of(), mockPick.isSelected() ? data.files() : Map.of());
    ProjectBundle.Overrides overrides = new ProjectBundle.Overrides(mockOverride.isSelected(),
        routeOverride.isSelected(), workspaceOverride.isSelected(), offlineOverride.isSelected());
    Path destination = localDirectory;
    work.background(() -> {
      try {
        ProjectBundle.apply(work, selected, overrides, destination, applySettings.isSelected(), () -> {
          libraryChanged.run(); refresh(); Toast.show(this, "Project imported from " + file.getFileName());
        });
      } catch (Exception e) { work.onEdt(() -> error("Import failed: " + e.getMessage())); }
    });
  }

  private static JPanel vertical() {
    JPanel p = new JPanel(); p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
    p.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10)); return p;
  }
  private static JCheckBox group(JPanel panel, String text, boolean selected) {
    JCheckBox box = new JCheckBox(text, selected);
    box.putClientProperty("children", new ArrayList<JComponent>());
    JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    JButton expand = new JButton("▾");
    expand.setMargin(new Insets(0, 5, 0, 5));
    expand.addActionListener(e -> {
      boolean visible = "▸".equals(expand.getText());
      expand.setText(visible ? "▾" : "▸");
      setChildrenVisible(box, visible);
      panel.revalidate(); panel.repaint();
    });
    row.add(expand); row.add(box); panel.add(row); return box;
  }
  private static JCheckBox child(JPanel panel, String text, JCheckBox parent) {
    JCheckBox box = new JCheckBox("    " + text, parent == null || parent.isSelected());
    box.putClientProperty("children", new ArrayList<JComponent>());
    if (parent != null) {
      parent.addItemListener(e -> box.setSelected(parent.isSelected()));
      @SuppressWarnings("unchecked") List<JComponent> children =
          (List<JComponent>) parent.getClientProperty("children");
      if (children != null) children.add(box);
    }
    panel.add(box); return box;
  }
  private static void setChildrenVisible(JCheckBox box, boolean visible) {
    @SuppressWarnings("unchecked") List<JComponent> children =
        (List<JComponent>) box.getClientProperty("children");
    if (children == null) return;
    for (JComponent child : children) {
      child.setVisible(visible);
      if (child instanceof JCheckBox cb) setChildrenVisible(cb, visible);
    }
  }
  private static Set<String> checked(Map<String, JCheckBox> boxes) {
    Set<String> result = new LinkedHashSet<>(); boxes.forEach((name, box) -> {
      if (box.isSelected()) result.add(name);
    }); return result;
  }
  private void error(String message) { JOptionPane.showMessageDialog(this, message, "ChangeTheWorld", JOptionPane.ERROR_MESSAGE); }
  private static JButton button(String text, Runnable action) {
    JButton b = StyledButton.neutral(text); b.addActionListener(e -> action.run()); return b;
  }
  private static JPanel card(String title, String text, JComponent... controls) {
    JPanel card = new JPanel(new BorderLayout(0, 6)) {
      @Override public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
      }
    };
    card.setAlignmentX(LEFT_ALIGNMENT);
    card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createTitledBorder(title),
        BorderFactory.createEmptyBorder(4, 8, 8, 8)));
    JTextArea hint = new JTextArea(text); hint.setEditable(false); hint.setFocusable(false);
    hint.setOpaque(false); hint.setLineWrap(true); hint.setWrapStyleWord(true);
    hint.setFont(UIManager.getFont("Label.font")); hint.setForeground(UIManager.getColor("Label.disabledForeground"));
    card.add(hint, BorderLayout.NORTH);
    JPanel row = new JPanel(new changetheworld.ui.WrapLayout(FlowLayout.LEFT, 6, 2));
    for (JComponent c : controls) row.add(c); card.add(row, BorderLayout.CENTER); return card;
  }
  void refresh() {
    debug.setSelected(mock.debugEnabled());
    work.background(() -> {
      ReplayStore store = work.replayer.store();
      ProjectStore project = work.store();
      String usage = store == null ? "Project storage unavailable"
          : String.format("Offline: %.1f of %d MiB used · %d collection(s)",
              store.usedBytes() / 1048576.0, store.quota() / 1048576, store.collections().size());
      int pinned = project == null ? 0 : project.pinnedHosts().size();
      work.onEdt(() -> {
        storage.setText(usage);
        dns.setText(pinned == 0 ? "No hosts pinned." : pinned + " host(s) currently pinned.");
      });
    });
  }
}
