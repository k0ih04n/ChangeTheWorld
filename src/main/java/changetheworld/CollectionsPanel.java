package changetheworld;

import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.message.HttpRequestResponse;
import changetheworld.ui.EmptyHint;
import changetheworld.ui.UiTheme;
import changetheworld.ui.MenuGroup;
import changetheworld.ui.RowActions;
import changetheworld.ui.StyledButton;
import changetheworld.ui.Toast;
import changetheworld.ui.TableStyle;
import changetheworld.ui.UiLayout;
import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;

/**
 * Offline tab: grouped collection/import and replay/DNS controls, the
 * recorded exchanges with row actions in the context menu, a collapsible Missing strip and a usage
 * footer.
 */
final class CollectionsPanel extends JPanel {
  static final String PIN_IP = "127.0.0.1";
  static final String EMPTY_HINT =
      "Import from Proxy history or right-click a request in Burp → Add to offline collection";
  private final Workspace work;
  private final Replayer replayer;
  final Map<Replay.Mode, JToggleButton> modes = new EnumMap<>(Replay.Mode.class);
  private String collectionName = "Default";
  final JButton collection = UiTheme.noHtml(new JButton()); // shows the configured collection name
  final JButton goOffline = StyledButton.success("Go offline");
  final JButton backOnline = StyledButton.neutral("Back online");
  private final JCheckBox proxy = new JCheckBox("Proxy"), repeater = new JCheckBox("Repeater");
  final JCheckBox record = new JCheckBox("Record misses");
  private final JTextField ignored = new JTextField(24), filter = new JTextField(28);
  private final ExchangeModel model = new ExchangeModel();
  private final OfflineResponsePanel responseView;
  private String shownCollection;
  private boolean restoringSelection;
  final JTable table = new JTable(model) {
    @Override
    public String getToolTipText(java.awt.event.MouseEvent event) {
      int row = rowAtPoint(event.getPoint());
      if (row < 0) return null;
      Replay.Exchange e = model.rows.get(convertRowIndexToModel(row));
      return e.url() + (e.source().isEmpty() ? "" : "  ·  source: " + e.source());
    }
  };
  private final DefaultListModel<String> missing = new DefaultListModel<>();
  final JToggleButton missingHeader = new JToggleButton();
  private final JScrollPane missingView;
  final JLabel summary = UiTheme.noHtml(new JLabel(" "));
  private final JLabel usageText = UiTheme.noHtml(new JLabel(" "));
  private final JProgressBar usageBar = new JProgressBar(0, 1000);
  final javax.swing.Timer refresh;
  private long seen = -1;
  private final ReplayEdits edits =
      new ReplayEdits(java.nio.file.Path.of(System.getProperty("user.home"), "ChangeTheWorld", "edits"));
  private final java.util.concurrent.atomic.AtomicBoolean applying =
      new java.util.concurrent.atomic.AtomicBoolean();
  private boolean loading;

  CollectionsPanel(Workspace work) {
    super(new BorderLayout(0, 0));
    this.work = work;
    this.replayer = work.replayer;
    setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));

    // Collection management and replay controls occupy separate wrapping rows.
    JPanel segment = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    ButtonGroup group = new ButtonGroup();
    Replay.Mode[] values = Replay.Mode.values();
    for (int i = 0; i < values.length; i++) {
      Replay.Mode m = values[i];
      String name = m.name().charAt(0) + m.name().substring(1).toLowerCase(Locale.ROOT);
      JToggleButton b = new JToggleButton(name);
      b.setToolTipText(m.toString() + (m == Replay.Mode.OFF ? "" : "; only hosts in the collection are affected"));
      b.putClientProperty("JButton.buttonType", "segmented"); // FlatLaf; ignored elsewhere
      b.putClientProperty("JButton.segmentPosition",
          i == 0 ? "first" : i == values.length - 1 ? "last" : "middle");
      b.addActionListener(e -> {
        syncState();
        save();
      });
      group.add(b);
      segment.add(b);
      if (m == Replay.Mode.HYBRID) segment.add(record);
      modes.put(m, b);
    }
    record.setToolTipText("Save qualifying Hybrid misses for the active collection.");
    record.addActionListener(e -> save());
    collection.setToolTipText("Switch, create, snapshot, compare, export or delete collections");
    collection.addActionListener(e -> collectionMenu().show(collection, 0, collection.getHeight()));
    JButton imports = StyledButton.primary("Import ▾");
    imports.addActionListener(e -> importMenu().show(imports, 0, imports.getHeight()));
    JButton options = StyledButton.neutral("Replay options…");
    options.setToolTipText("Tools, Hybrid recording filters and ignored query params");
    options.addActionListener(e -> showOptions());
    goOffline.setToolTipText("Strict mode and pin the collection's hosts to " + PIN_IP
        + " in Burp hostname overrides");
    goOffline.addActionListener(e -> goOffline());
    backOnline.setToolTipText("Hybrid mode and remove only the hostname overrides CTW added");
    backOnline.addActionListener(e -> backOnline());
    JPanel collectionRow = UiLayout.toolbar(UiLayout.group("Collection", collection, imports));
    JPanel replayRow = UiLayout.toolbar(UiLayout.group("Mode", segment),
        UiLayout.group(null, options), UiLayout.group("DNS", goOffline, backOnline));
    JPanel toolbar = new JPanel(new BorderLayout(0, 4));
    toolbar.add(collectionRow, BorderLayout.NORTH);
    toolbar.add(replayRow, BorderLayout.SOUTH);
    JPanel filterRow = new JPanel(new BorderLayout(8, 0));
    filterRow.setBorder(BorderFactory.createEmptyBorder(6, 6, 8, 6));
    filter.setToolTipText("Filter by host or path");
    filter.putClientProperty("JTextField.placeholderText", "Filter by host/path…");
    JLabel filterLabel = new JLabel("Filter");
    filterLabel.setLabelFor(filter);
    filterRow.add(filterLabel, BorderLayout.WEST);
    filterRow.add(filter, BorderLayout.CENTER);
    JPanel north = new JPanel(new BorderLayout());
    north.add(toolbar, BorderLayout.NORTH);
    north.add(filterRow, BorderLayout.SOUTH);
    north.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, UIManager.getColor("Separator.foreground")));
    add(north, BorderLayout.NORTH);

    // Exchanges table.
    UiTheme.noHtml(table);
    TableStyle.apply(table);
    TableStyle.rightAlign(table, 3, 5, 6, 7);
    int[] widths = {72, 180, 320, 64, 180, 88, 72, 170};
    for (int i = 0; i < widths.length; i++) {
      table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
      table.getColumnModel().getColumn(i).setMinWidth(i == 2 ? 100 : 50);
    }
    TableRowSorter<ExchangeModel> sorter = new TableRowSorter<>(model);
    table.setRowSorter(sorter);
    table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
    table.getColumnModel().getColumn(5).setCellRenderer(new DefaultTableCellRenderer() {
      @Override
      protected void setValue(Object value) {
        setHorizontalAlignment(RIGHT);
        setText(value instanceof Long n ? bytes(n) : "");
      }
    });
    filter.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
      void apply() {
        String text = filter.getText().trim();
        sorter.setRowFilter(text.isEmpty() ? null
            : RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(text), 1, 2));
      }
      public void insertUpdate(javax.swing.event.DocumentEvent e) { apply(); }
      public void removeUpdate(javax.swing.event.DocumentEvent e) { apply(); }
      public void changedUpdate(javax.swing.event.DocumentEvent e) { apply(); }
    });
    RowActions.on(table)
        .add("Import from Proxy history…", this::importHistory)
        .edit("Edit in IDE", this::editSelected).group(MenuGroup.RUN)
        .item("Compare with snapshot…", this::compareSelectedWithSnapshot).group(MenuGroup.RUN)
        .item("Open in Comparer", this::openInComparer)
        .copy("Copy URL", row -> model.rows.get(row).url())
        .item("Export selected…", this::exportBundle).group(MenuGroup.CLIPBOARD)
        .remove("Delete", this::deleteSelected)
        .install();
    responseView = new OfflineResponsePanel(work, this::responseEditStateChanged);
    table.getSelectionModel().addListSelectionListener(event -> {
      if (!event.getValueIsAdjusting() && !restoringSelection) showSelectedResponse();
    });
    table.addMouseListener(new java.awt.event.MouseAdapter() {
      @Override public void mouseClicked(java.awt.event.MouseEvent event) {
        if (SwingUtilities.isLeftMouseButton(event) && table.rowAtPoint(event.getPoint()) >= 0)
          showSelectedResponse();
      }
    });
    var exchanges = EmptyHint.wrap(table, EMPTY_HINT);
    exchanges.setMinimumSize(new Dimension(0, 80));
    JSplitPane center = new JSplitPane(JSplitPane.VERTICAL_SPLIT, exchanges, responseView);
    center.setResizeWeight(0.55);
    center.setContinuousLayout(true);
    add(center, BorderLayout.CENTER);

    // Collapsible Missing strip + footer.
    JList<String> missingList = UiTheme.noHtml(new JList<>(missing));
    missingList.setFont(new Font(Font.MONOSPACED, Font.PLAIN, missingList.getFont().getSize()));
    missingList.setVisibleRowCount(5);
    RowActions missingActions = RowActions.on(missingList)
        .add("Copy URLs", this::copyMissing).group(MenuGroup.CLIPBOARD)
        .add("Clear", replayer::clearMissing).group(MenuGroup.DELETE);
    missingActions.install();
    missingView = new JScrollPane(missingList);
    missingView.setVisible(false);
    missingHeader.setHorizontalAlignment(SwingConstants.LEFT);
    missingHeader.setBorderPainted(false);
    missingHeader.setContentAreaFilled(false);
    missingHeader.setFocusPainted(false);
    missingHeader.setToolTipText("Requests without a recording (Strict mode, this session); right-click to copy or clear");
    missingHeader.addActionListener(e -> {
      missingView.setVisible(missingHeader.isSelected());
      updateMissingHeader();
      revalidate();
    });
    missingHeader.addMouseListener(new java.awt.event.MouseAdapter() {
      @Override public void mousePressed(java.awt.event.MouseEvent e) { popup(e); }
      @Override public void mouseReleased(java.awt.event.MouseEvent e) { popup(e); }
      private void popup(java.awt.event.MouseEvent e) {
        if (e.isPopupTrigger()) missingActions.menu().show(missingHeader, e.getX(), e.getY());
      }
    });
    JPanel missingStrip = new JPanel(new BorderLayout());
    missingStrip.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, UIManager.getColor("Separator.foreground")));
    missingStrip.add(missingHeader, BorderLayout.NORTH);
    missingStrip.add(missingView, BorderLayout.CENTER);

    usageBar.setPreferredSize(new Dimension(120, 8));
    usageBar.setToolTipText("Offline storage used in this project; snapshots share recordings");
    JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 3));
    footer.add(summary);
    footer.add(usageBar);
    footer.add(usageText);
    JPanel south = new JPanel(new BorderLayout());
    south.add(missingStrip, BorderLayout.NORTH);
    south.add(footer, BorderLayout.SOUTH);
    add(south, BorderLayout.SOUTH);

    refresh = new javax.swing.Timer(1000, e -> {
      poll();
      if (!edits.isEmpty() && applying.compareAndSet(false, true))
        work.background(this::applyEdits);
    });
    refresh.start();
    loadSettings();
    poll();
  }

  void close() {
    refresh.stop();
    for (Window w : List.copyOf(dialogs)) w.dispose(); // modeless dialogs must not outlive an unload
  }

  private final List<Window> dialogs = new ArrayList<>();

  private JDialog tracked(JDialog dialog) {
    dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE); // else windowClosed never fires
    dialogs.add(dialog);
    dialog.addWindowListener(new java.awt.event.WindowAdapter() {
      @Override public void windowClosed(java.awt.event.WindowEvent e) { dialogs.remove(dialog); }
    });
    return dialog;
  }

  private static JMenuItem menuItem(String text, Runnable action) {
    JMenuItem item = new JMenuItem(text);
    item.addActionListener(e -> action.run());
    return item;
  }

  private static JButton button(String text, Runnable action) {
    JButton b = new JButton(text);
    b.addActionListener(e -> action.run());
    return b;
  }

  static String bytes(long n) {
    if (n < 1024) return n + " B";
    if (n < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", n / 1024.0);
    return String.format(Locale.ROOT, "%.1f MB", n / 1048576.0);
  }

  private void toast(String message) {
    Toast.show(this, message);
  }

  /** Errors are toasted and also kept in Diagnostics, since a toast disappears. */
  private void fail(String message) {
    work.diagnostics.message(message, true);
    toast(message);
  }

  private ReplayStore store() {
    ReplayStore store = replayer.store();
    if (store == null) fail("Project storage unavailable; offline collections disabled");
    return store;
  }

  /** Collection ▾: switch (radio list), then collection-level actions. */
  JPopupMenu collectionMenu() {
    ReplayStore store = replayer.store();
    List<String> names = new ArrayList<>(store == null ? List.of() : store.collections());
    if (!names.contains(collectionName)) names.add(collectionName);
    List<MenuGroup.Entry> entries = new ArrayList<>();
    entries.add(new MenuGroup.Entry(MenuGroup.CREATE, menuItem("New collection…", this::newCollection)));
    entries.add(new MenuGroup.Entry(MenuGroup.EDIT, menuItem("Rename…", this::renameCollection)));
    entries.add(new MenuGroup.Entry(MenuGroup.EDIT, menuItem("Snapshots…", this::showSnapshots)));
    entries.add(new MenuGroup.Entry(MenuGroup.RUN, menuItem("Compare with…", this::compareCollections)));
    entries.add(new MenuGroup.Entry(MenuGroup.CLIPBOARD, menuItem("Export bundle…", this::exportCollection)));
    entries.add(new MenuGroup.Entry(MenuGroup.DELETE,
        menuItem("Delete \"" + collectionName + "\"…", this::deleteCollection)));
    JPopupMenu menu = MenuGroup.popup(entries);
    int at = 0;
    for (String name : names) {
      JRadioButtonMenuItem item = UiTheme.noHtml(new JRadioButtonMenuItem());
      item.setText(name);
      item.setSelected(name.equals(collectionName));
      item.addActionListener(e -> selectCollection(name));
      menu.insert(item, at++);
    }
    menu.insert(new JPopupMenu.Separator(), at);
    return menu;
  }

  JPopupMenu importMenu() {
    return MenuGroup.popup(List.of(
        new MenuGroup.Entry(MenuGroup.CREATE, menuItem("From Proxy history…", this::importHistory)),
        new MenuGroup.Entry(MenuGroup.CREATE, menuItem("From HAR file…", this::importHar)),
        new MenuGroup.Entry(MenuGroup.CREATE, menuItem("From bundle (.ctw.zip)…", this::importBundle))));
  }

  private void showOptions() {
    JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    tools.add(proxy);
    tools.add(repeater);
    JPanel form = new JPanel(new GridBagLayout());
    GridBagConstraints c = new GridBagConstraints();
    c.anchor = GridBagConstraints.WEST;
    c.insets = new Insets(3, 3, 3, 3);
    c.gridy = 0;
    form.add(new JLabel("Tools"), c);
    form.add(tools, c);
    c.gridy = 1;
    c.gridx = GridBagConstraints.RELATIVE;
    form.add(new JLabel("Ignored query params"), c);
    form.add(ignored, c);
    c.gridy = 2;
    c.gridx = 1;
    JLabel ignoredHint = new JLabel("Comma-separated; ignored when matching recordings.");
    ignoredHint.setEnabled(false);
    form.add(ignoredHint, c);
    c.gridy = 3;
    JButton filters = StyledButton.neutral("Recording filters…");
    filters.addActionListener(e -> showRecordingFilters());
    form.add(filters, c);
    if (JOptionPane.showConfirmDialog(this, form, "Offline options", JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) save();
    else loadSettings(); // discard unsaved edits
  }

  private void showRecordingFilters() {
    ReplayStore store = replayer.store();
    if (store == null) {
      fail("Recording filters require project storage.");
      return;
    }
    String collection = collectionName;
    work.background(() -> {
      try {
        RecordingFilter saved = store.recordingFilter(collection);
        work.onEdt(() -> editRecordingFilters(store, collection, saved));
      } catch (RuntimeException e) {
        work.onEdt(() -> fail("Recording filters could not be read: " + e.getMessage()));
      }
    });
  }

  private void editRecordingFilters(ReplayStore store, String collection, RecordingFilter saved) {
    JLabel status = UiTheme.noHtml(new JLabel(" "));
    OfflineFilterEditor editor = new OfflineFilterEditor(saved.rules(), saved.matchAny(),
        saved.staticAssets(), saved.includeHtml(), true, () -> status.setText(" "), status::setText);
    JCheckBox newHosts = new JCheckBox("Record new hosts that match the filter", saved.allowNewOrigins());
    newHosts.setToolTipText("Requires Record misses and at least one rule or Static assets only.");
    JPanel content = new JPanel(new BorderLayout(0, 6));
    content.add(UiTheme.noHtml(new JLabel("Hybrid · " + collection + " · applies when Record misses is on")),
        BorderLayout.NORTH);
    content.add(editor, BorderLayout.CENTER);
    JPanel footer = new JPanel(new BorderLayout());
    footer.add(newHosts, BorderLayout.NORTH);
    footer.add(status, BorderLayout.SOUTH);
    content.add(footer, BorderLayout.SOUTH);
    while (JOptionPane.showConfirmDialog(this, content, "Recording filters",
        JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
      final RecordingFilter updated;
      try {
        updated = new RecordingFilter(editor.rules(), editor.matchAny(), editor.staticAssets(),
            editor.includeHtml(), newHosts.isSelected());
        updated.compile();
      } catch (IllegalArgumentException e) {
        status.setText(e.getMessage());
        continue;
      }
      work.background(() -> {
        try {
          store.setRecordingFilter(collection, updated);
          replayer.reindex();
          work.onEdt(() -> toast("Recording filters saved for " + collection));
        } catch (RuntimeException e) {
          work.onEdt(() -> fail("Recording filters not saved: " + e.getMessage()));
        }
      });
      return;
    }
  }

  private Replay.Mode selectedMode() {
    for (var entry : modes.entrySet()) if (entry.getValue().isSelected()) return entry.getKey();
    return Replay.Mode.OFF;
  }

  /** Selects a mode as if the user clicked it (saves). */
  private void selectMode(Replay.Mode m) {
    if (selectedMode() == m) return;
    modes.get(m).setSelected(true);
    syncState();
    save();
  }

  private void selectCollection(String name) {
    if (name.equals(collectionName)) return;
    collectionName = name;
    syncState();
    save();
  }

  /** One state button: "Back online" (danger) in Strict mode, otherwise "Go offline" (success). */
  private void syncState() {
    boolean strict = selectedMode() == Replay.Mode.STRICT;
    record.setEnabled(selectedMode() == Replay.Mode.HYBRID);
    goOffline.setVisible(!strict);
    backOnline.setVisible(strict);
    collection.setText(collectionName + " ▾");
  }

  void loadSettings() {
    loading = true;
    try {
      Replayer.Config c = replayer.config();
      modes.get(c.mode()).setSelected(true);
      collectionName = c.collection();
      proxy.setSelected(c.tools().contains(ToolType.PROXY.name()));
      repeater.setSelected(c.tools().contains(ToolType.REPEATER.name()));
      record.setSelected(c.recordMisses());
      ignored.setText(String.join(",", c.ignoredParams()));
      syncState();
    } finally {
      loading = false;
    }
  }

  private void save() {
    if (loading) return;
    Replayer.Config c = replayer.config();
    List<String> scope = new ArrayList<>();
    for (String tool : c.tools())
      if (!tool.equals("PROXY") && !tool.equals("REPEATER")) scope.add(tool);
    if (proxy.isSelected()) scope.add("PROXY");
    if (repeater.isSelected()) scope.add("REPEATER");
    Replayer.Config next = c.with(selectedMode(), collectionName, scope, record.isSelected(),
        Arrays.asList(ignored.getText().split(",")));
    work.updateReplay(next, () -> {
      toast("Offline " + next.mode().name().toLowerCase(Locale.ROOT) + " · collection "
          + next.collection());
      seen = -1;
      poll();
    });
  }

  private void poll() {
    long version = replayer.version();
    if (version == seen) return;
    seen = version;
    ReplayStore store = replayer.store();
    // the replayer's index, not the store: an import or snapshot can hold the store lock for long
    Replayer.CollectionView view = replayer.collectionView();
    Set<String> selected = new HashSet<>();
    if (view.name().equals(shownCollection))
      selectedExchanges().forEach(exchange -> selected.add(exchange.id()));
    shownCollection = view.name();
    restoringSelection = true;
    try {
      model.rows = new ArrayList<>(view.exchanges());
      model.fireTableDataChanged();
      for (int row = 0; !selected.isEmpty() && row < model.rows.size(); row++) {
        if (!selected.contains(model.rows.get(row).id())) continue;
        int visible = table.convertRowIndexToView(row);
        if (visible >= 0) table.addRowSelectionInterval(visible, visible);
      }
    } finally {
      restoringSelection = false;
    }
    showSelectedResponse();
    missing.clear();
    for (Replayer.Missing m : replayer.missing())
      missing.addElement(m.method() + " " + m.url() + (m.count() > 1 ? "  ×" + m.count() : ""));
    updateMissingHeader();
    summary.setText(model.rows.size() + " recordings · "
        + model.rows.stream().filter(e -> replayer.served(e.id()) > 0).count() + " served this session");
    if (store != null) {
      long used = store.usedBytes(), quota = Math.max(1, store.quota());
      usageBar.setValue((int) Math.min(1000, used * 1000 / quota));
      usageText.setText(String.format(Locale.ROOT, "%.1f / %d MiB", used / 1048576.0, quota / 1048576));
    }
  }

  private void showSelectedResponse() {
    int row = table.getSelectedRow();
    responseView.showRecording(shownCollection, table.getSelectedRowCount() == 1 && row >= 0
        ? model.rows.get(table.convertRowIndexToModel(row)) : null);
  }

  private void responseEditStateChanged() {
    boolean editing = responseView.editing();
    table.setEnabled(!editing);
    filter.setEnabled(!editing);
    collection.setEnabled(!editing);
    if (!editing) {
      poll();
      showSelectedResponse();
    }
  }

  private void updateMissingHeader() {
    missingHeader.setText((missingHeader.isSelected() ? "▾ " : "▸ ") + "Missing (" + missing.size() + ")");
  }

  private void changed(String message) {
    work.background(() -> {
      replayer.reindex();
      work.onEdt(() -> {
        loadSettings();
        toast(message);
        seen = -1;
        poll();
      });
    });
  }

  private String ask(String title, String initial) {
    String value = JOptionPane.showInputDialog(this, title, initial);
    return value == null || value.isBlank() ? null : value.trim();
  }

  private void newCollection() {
    ReplayStore store = store();
    String name = store == null ? null : ask("New collection name", "");
    if (name == null) return;
    work.background(() -> {
      try {
        store.create(name);
        work.onEdt(() -> {
          loadSettings();
          selectCollection(name);
        });
      } catch (RuntimeException e) {
        work.onEdt(() -> fail("Not created: " + e.getMessage()));
      }
    });
  }

  private void renameCollection() {
    ReplayStore store = store();
    String from = collectionName;
    String to = store == null ? null : ask("Rename collection " + from, from);
    if (to == null || to.equals(from)) return;
    work.background(() -> {
      try {
        store.rename(from, to);
        work.onEdt(() -> {
          loadSettings();
          selectCollection(to);
        });
      } catch (RuntimeException e) {
        work.onEdt(() -> fail("Not renamed: " + e.getMessage()));
      }
    });
  }

  private void deleteCollection() {
    ReplayStore store = store();
    String name = collectionName;
    if (store == null) return;
    if (JOptionPane.showConfirmDialog(this, "Delete collection " + name + " and its "
            + store.count(name) + " recordings and snapshots? This cannot be undone.", "Delete collection",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
    work.background(() -> {
      try {
        store.delete(name);
      } catch (RuntimeException e) {
        work.onEdt(() -> fail("Not deleted: " + e.getMessage()));
        return;
      }
      changed("Collection " + name + " deleted");
    });
  }

  private void deleteSelected() {
    ReplayStore store = store();
    List<Replay.Exchange> chosen = selectedExchanges();
    if (store == null || chosen.isEmpty()) return;
    List<String> ids = chosen.stream().map(Replay.Exchange::id).toList();
    String name = replayer.config().collection();
    work.background(() -> {
      autoSnapshot(store, name, "Before delete");
      store.remove(name, ids);
      changed(ids.size() + " recordings deleted (undo: Collection ▾ → Snapshots…)");
    });
  }

  /** Adds traffic to the active collection off the EDT (traffic menu and history import). */
  void add(List<? extends HttpRequestResponse> items, String source) {
    ReplayStore store = store();
    if (store == null) return;
    String name = replayer.config().collection();
    work.background(() -> {
      int added = 0, skipped = 0;
      String error = null;
      store.createIfAbsent(name);
      autoSnapshot(store, name, "Before import");
      for (HttpRequestResponse item : items) {
        if (work.isClosed()) return; // unloaded mid-import: stop writing to project data
        try {
          Replay.Draft draft = ReplayImport.fromTraffic(item, source);
          if (draft == null) skipped++;
          else {
            store.add(name, draft);
            added++;
          }
        } catch (Replay.QuotaExceeded e) {
          error = "storage full (" + e.getMessage() + ")";
          break;
        } catch (RuntimeException e) {
          skipped++;
        }
      }
      String message = "Added " + added + " to " + name + (skipped > 0 ? ", skipped " + skipped
          + " without a usable response" : "") + (error == null ? "" : "; stopped: " + error);
      if (error != null) work.diagnostics.message(message, true);
      changed(message);
    });
  }

  private void importHistory() {
    if (store() == null) return;
    String name = replayer.config().collection();
    work.background(() -> {
      ProxyImport.Options saved = ProxyImport.Options.defaults();
      try {
        if (work.store() != null) saved = work.store().loadProxyImport();
      } catch (RuntimeException invalid) {
        work.diagnostics.message("Saved Proxy import rules are invalid; using defaults", true);
      }
      ProxyImport.Options options = saved;
      work.onEdt(() -> showProxyImport(name, options));
    });
  }

  private void showProxyImport(String name, ProxyImport.Options options) {
    JDialog dialog = tracked(new JDialog(SwingUtilities.getWindowAncestor(this), "Import from Proxy history"));
    ProxyImportPanel panel = new ProxyImportPanel(work, name, options, result -> {
      String message = "Imported " + result.added() + " into " + name + " · kept " + result.kept()
          + " existing · skipped " + result.skipped()
          + (result.stopped() == null ? "" : " · stopped: " + result.stopped());
      work.diagnostics.message(message, result.stopped() != null);
      seen = -1;
      poll();
      toast(message);
    }, dialog::dispose);
    dialog.addWindowListener(new java.awt.event.WindowAdapter() {
      @Override public void windowClosed(java.awt.event.WindowEvent e) { panel.close(); }
    });
    dialog.setContentPane(panel);
    Rectangle screen = dialog.getGraphicsConfiguration().getBounds();
    dialog.setSize(Math.min(1120, screen.width - 60), Math.min(760, screen.height - 80));
    dialog.setLocationRelativeTo(this);
    dialog.setVisible(true);
  }

  private void importHar() {
    ReplayStore store = store();
    if (store == null) return;
    JFileChooser chooser = new JFileChooser();
    chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("HAR files", "har", "json"));
    if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
    java.nio.file.Path file = chooser.getSelectedFile().toPath();
    String name = replayer.config().collection();
    work.background(() -> {
      List<Replay.Draft> drafts;
      try (var reader = java.nio.file.Files.newBufferedReader(file, java.nio.charset.StandardCharsets.UTF_8)) {
        drafts = ReplayImport.fromHar(reader);
      } catch (Exception e) {
        work.onEdt(() -> fail("HAR not imported: " + e.getMessage()));
        return;
      }
      store.createIfAbsent(name);
      autoSnapshot(store, name, "Before HAR import");
      int added = 0;
      String error = null;
      for (Replay.Draft draft : drafts)
        try {
          if (work.isClosed()) return; // unloaded mid-import: stop writing to project data
          store.add(name, draft);
          added++;
        } catch (Replay.QuotaExceeded e) {
          error = "storage full";
          break;
        } catch (RuntimeException e) {
          // Skip a single unusable entry.
        }
      String message = "Imported " + added + " of " + drafts.size() + " HAR entries"
          + (error == null ? "" : "; stopped: " + error);
      if (error != null) work.diagnostics.message(message, true);
      changed(message);
    });
  }

  /**
   * Strict mode plus hostname overrides to {@value PIN_IP}: Burp resolves DNS before extensions
   * run, so without them recorded hosts fail when there is no network (spike P0, A6).
   */
  private void goOffline() {
    ProjectStore project = work.store();
    if (store() == null || project == null) return;
    selectMode(Replay.Mode.STRICT);
    work.background(() -> {
      Set<String> hosts = replayer.hosts();
      if (hosts.isEmpty()) {
        work.onEdt(() -> toast("Strict mode on; collection is empty, nothing to pin"));
        return;
      }
      var suite = work.api.burpSuite();
      String before = suite.exportProjectOptionsAsJson();
      String update = OfflineDns.add(before, hosts, PIN_IP);
      Set<String> pinned = new TreeSet<>(project.pinnedHosts());
      pinned.addAll(OfflineDns.added(before, update));
      suite.importProjectOptionsFromJson(update);
      project.setPinnedHosts(pinned);
      work.onEdt(() -> toast("Offline: Strict mode, " + hosts.size()
          + " hosts pinned to " + PIN_IP + " in Burp hostname overrides"));
    });
  }

  private void backOnline() {
    ProjectStore project = work.store();
    if (project == null) return;
    if (selectedMode() == Replay.Mode.STRICT) selectMode(Replay.Mode.HYBRID);
    work.background(() -> {
      List<String> pinned = project.pinnedHosts();
      if (!pinned.isEmpty()) {
        var suite = work.api.burpSuite();
        suite.importProjectOptionsFromJson(
            OfflineDns.remove(suite.exportProjectOptionsAsJson(), pinned, PIN_IP));
        project.setPinnedHosts(List.of());
      }
      work.onEdt(() -> toast("Back online: Hybrid mode"
          + (pinned.isEmpty() ? "" : ", " + pinned.size() + " hostname overrides removed")));
    });
  }

  /** Undo point before an operation that replaces or deletes recordings (newest 10 kept). */
  private void autoSnapshot(ReplayStore store, String name, String label) {
    try {
      if (store.collections().contains(name) && store.count(name) > 0)
        store.snapshot(name, label, true);
    } catch (RuntimeException e) {
      work.diagnostics.message("Automatic snapshot failed (" + e.getClass().getSimpleName() + ")", true);
    }
  }

  private List<Replay.Exchange> selectedExchanges() {
    List<Replay.Exchange> list = new ArrayList<>();
    for (int row : table.getSelectedRows()) list.add(model.rows.get(table.convertRowIndexToModel(row)));
    return list;
  }

  /** Exports the decoded body; every save in the editor updates the recording. */
  private void editSelected() {
    ReplayStore store = store();
    List<Replay.Exchange> chosen = selectedExchanges();
    if (store == null) return;
    if (chosen.size() != 1) {
      toast("Select one recording to edit");
      return;
    }
    Replay.Exchange e = chosen.getFirst();
    String name = replayer.config().collection();
    work.background(() -> {
      try {
        byte[] raw = store.response(e.responseHash());
        if (raw == null) throw new java.io.IOException("recording data missing");
        java.nio.file.Path file = edits.open(name, e, raw);
        boolean opened = false;
        if (Desktop.isDesktopSupported())
          try {
            // EDIT asks for an editor; OPEN is only a fallback (the extension is inert either way)
            Desktop desktop = Desktop.getDesktop();
            boolean edited = false;
            if (desktop.isSupported(Desktop.Action.EDIT))
              try {
                desktop.edit(file.toFile());
                edited = true;
              } catch (java.io.IOException noEditVerb) {
                // Windows: .json/.css often register only "open"
              }
            if (!edited) {
              if (!desktop.isSupported(Desktop.Action.OPEN)) throw new java.io.IOException("no desktop action");
              desktop.open(file.toFile());
            }
            opened = true;
          } catch (java.io.IOException | RuntimeException ignored) {
            // No associated application: the path is shown instead.
          }
        String where = file.toString();
        boolean shown = opened;
        work.onEdt(() -> {
          if (shown) toast("Opened " + where + " — every save updates the recording");
          // The path must stay readable when no editor opened, so a dialog instead of a toast.
          else JOptionPane.showMessageDialog(this, new JTextField(where),
              "Edit this file; every save updates the recording", JOptionPane.INFORMATION_MESSAGE);
        });
      } catch (java.io.IOException | RuntimeException ex) {
        work.onEdt(() -> fail("Cannot edit: " + ex.getMessage()));
      }
    });
  }

  private void applyEdits() {
    try {
      ReplayStore store = replayer.store();
      List<ReplayEdits.Change> changes = edits.poll();
      if (store == null || changes.isEmpty()) return;
      int applied = 0;
      for (ReplayEdits.Change c : changes)
        try {
          edits.moved(c.file(), store.replaceResponse(c.collection(), c.exchangeId(), c.raw()).id());
          applied++;
        } catch (RuntimeException e) {
          work.diagnostics.message("Edit of " + c.file().getFileName() + " not applied: "
              + e.getMessage(), true);
        }
      if (applied > 0) changed("Applied " + applied + " edited file(s) to the recording");
    } finally {
      applying.set(false);
    }
  }

  /** Sends the responses of exactly two selected recordings to Burp Comparer. */
  private void openInComparer() {
    ReplayStore store = store();
    List<Replay.Exchange> chosen = selectedExchanges();
    if (store == null) return;
    if (chosen.size() != 2) {
      toast("Select two recordings to compare");
      return;
    }
    sendToComparer(store, chosen.get(0), chosen.get(1));
  }

  private void sendToComparer(ReplayStore store, Replay.Exchange left, Replay.Exchange right) {
    work.background(() -> {
      byte[] a = store.response(left.responseHash()), b = store.response(right.responseHash());
      if (a == null || b == null) {
        work.onEdt(() -> fail("Recording data missing; not sent to Comparer"));
        return;
      }
      work.api.comparer().sendToComparer(
          burp.api.montoya.core.ByteArray.byteArray(Replayer.normalize(a)),
          burp.api.montoya.core.ByteArray.byteArray(Replayer.normalize(b)));
      work.onEdt(() -> toast("Sent both responses to Comparer"));
    });
  }

  /** Diffs the selected recordings against the same requests in a chosen snapshot. */
  private void compareSelectedWithSnapshot() {
    ReplayStore store = store();
    List<Replay.Exchange> chosen = selectedExchanges();
    if (store == null || chosen.isEmpty()) return;
    String name = replayer.config().collection();
    work.background(() -> {
      List<Replay.Snapshot> snaps = store.snapshots(name);
      work.onEdt(() -> {
        if (snaps.isEmpty()) {
          toast("No snapshots of " + name + " yet (Collection ▾ → Snapshots…)");
          return;
        }
        Object pick = JOptionPane.showInputDialog(this, "Compare " + chosen.size()
                + " selected recording(s) with snapshot", "Compare with snapshot",
            JOptionPane.PLAIN_MESSAGE, null, snaps.stream().map(CollectionsPanel::describe).toArray(),
            null);
        if (pick == null) return;
        Replay.Snapshot snap = snaps.stream().filter(s -> describe(s).equals(pick)).findFirst().orElseThrow();
        Set<String> keys = new HashSet<>();
        chosen.forEach(e -> keys.add(Replay.key(e)));
        work.background(() -> {
          List<Replay.Exchange> left = store.snapshotExchanges(snap.id()).stream()
              .filter(e -> keys.contains(Replay.key(e))).toList();
          work.onEdt(() -> showDiff(snap.name(), name + " (selected)", Replay.diff(left, chosen)));
        });
      });
    });
  }

  private static String describe(Replay.Snapshot snap) {
    return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(snap.createdAt())) + "   "
        + snap.name() + (snap.auto() ? "  (auto)" : "") + "   " + snap.count() + " recordings";
  }

  private void showSnapshots() {
    ReplayStore store = store();
    String name = replayer.config().collection();
    if (store == null) return;
    if (!store.collections().contains(name)) {
      toast("Empty collection: " + name);
      return;
    }
    DefaultListModel<Replay.Snapshot> list = new DefaultListModel<>();
    JList<Replay.Snapshot> view = EmptyHint.list(list, "No snapshots yet");
    view.setCellRenderer((l, snap, i, selected, focus) -> {
      JLabel label = UiTheme.noHtml(new JLabel()); // snapshot names can come from an imported bundle
      label.setText(describe(snap));
      label.setOpaque(true);
      label.setBackground(selected ? l.getSelectionBackground() : l.getBackground());
      label.setForeground(selected ? l.getSelectionForeground() : l.getForeground());
      return label;
    });
    Runnable reload = () -> work.background(() -> {
      List<Replay.Snapshot> snaps = store.snapshots(name);
      work.onEdt(() -> {
        list.clear();
        snaps.forEach(list::addElement);
      });
    });
    JDialog dialog = tracked(new JDialog(SwingUtilities.getWindowAncestor(this), "Snapshots of " + name));
    Runnable take = () -> {
      String label = ask("Snapshot name", "v" + (list.size() + 1));
      if (label != null) work.background(() -> {
        try {
          store.snapshot(name, label, false);
        } catch (RuntimeException e) {
          work.onEdt(() -> fail("Snapshot failed: " + e.getMessage()));
        }
        reload.run();
      });
    };
    Runnable restore = () -> {
      Replay.Snapshot snap = view.getSelectedValue();
      if (snap == null) return;
      if (JOptionPane.showConfirmDialog(dialog, "Restore " + name + " to \"" + snap.name()
              + "\"? The current state is kept as an automatic snapshot.", "Restore",
              JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
      work.background(() -> {
        try {
          store.restore(name, snap.id());
          changed("Restored " + name + " to " + snap.name());
        } catch (RuntimeException e) {
          work.onEdt(() -> fail("Restore failed: " + e.getMessage()));
        }
        reload.run();
      });
    };
    Runnable compare = () -> {
      Replay.Snapshot snap = view.getSelectedValue();
      if (snap == null) return;
      work.background(() -> {
        var left = store.snapshotExchanges(snap.id());
        var right = store.exchanges(name);
        work.onEdt(() -> showDiff(snap.name(), name + " (current)", Replay.diff(left, right)));
      });
    };
    Runnable delete = () -> {
      Replay.Snapshot snap = view.getSelectedValue();
      if (snap != null) work.background(() -> {
        store.deleteSnapshot(snap.id());
        reload.run();
      });
    };
    RowActions.on(view)
        .add("Take snapshot…", take)
        .edit("Restore…", restore)
        .item("Compare with current", compare).group(MenuGroup.RUN)
        .remove("Delete", delete)
        .install();
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    buttons.add(button("Take snapshot…", take));
    buttons.add(new JLabel("Right-click a snapshot to restore, compare or delete it"));
    dialog.add(new JScrollPane(view), BorderLayout.CENTER);
    dialog.add(buttons, BorderLayout.SOUTH);
    dialog.setSize(620, 360);
    dialog.setLocationRelativeTo(this);
    reload.run();
    dialog.setVisible(true);
  }

  private void compareCollections() {
    ReplayStore store = store();
    if (store == null) return;
    String current = replayer.config().collection();
    Object[] others = store.collections().stream().filter(n -> !n.equals(current)).toArray();
    if (others.length == 0) {
      toast("Create or import a second collection to compare");
      return;
    }
    Object other = JOptionPane.showInputDialog(this, "Compare " + current + " with", "Compare",
        JOptionPane.PLAIN_MESSAGE, null, others, others[0]);
    if (other == null) return;
    work.background(() -> {
      var left = store.exchanges((String) other);
      var right = store.exchanges(current);
      work.onEdt(() -> showDiff((String) other, current, Replay.diff(left, right)));
    });
  }

  /** Differences table; double-click a changed row to open both responses in Burp Comparer. */
  private void showDiff(String leftName, String rightName, List<Replay.Change> changes) {
    String[] columns = {"Change", "Method", "URL", leftName, rightName};
    Object[][] rows = new Object[changes.size()][];
    for (int i = 0; i < rows.length; i++) {
      Replay.Change c = changes.get(i);
      Replay.Exchange any = c.left() != null ? c.left() : c.right();
      rows[i] = new Object[] {c.kind(), any.method(), any.url(),
          c.left() == null ? "" : c.left().status() + " · " + c.left().size() + " B",
          c.right() == null ? "" : c.right().status() + " · " + c.right().size() + " B"};
    }
    JTable diff = new JTable(rows, columns) {
      @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    UiTheme.noHtml(diff);
    TableStyle.apply(diff);
    diff.setAutoCreateRowSorter(true);
    RowActions.on(diff).edit("Open in Comparer", () -> {
      Replay.Change c = changes.get(diff.convertRowIndexToModel(diff.getSelectedRow()));
      ReplayStore store = replayer.store();
      if (c.left() == null || c.right() == null || store == null) {
        toast("Only changed rows have two responses to compare");
        return;
      }
      sendToComparer(store, c.left(), c.right());
    }).install();
    JDialog dialog = tracked(new JDialog(SwingUtilities.getWindowAncestor(this),
        "Compare " + leftName + " → " + rightName + ": " + changes.size() + " differences"));
    dialog.add(new JLabel(" Double-click a changed row to open both responses in Burp Comparer"),
        BorderLayout.NORTH);
    dialog.add(EmptyHint.wrap(diff, "No differences"), BorderLayout.CENTER);
    dialog.setSize(900, 480);
    dialog.setLocationRelativeTo(this);
    dialog.setVisible(true);
  }

  /** Collection ▾ → Export bundle: the whole collection. */
  private void exportCollection() {
    exportBundle(List.of());
  }

  /** Row action: only the selected recordings. */
  private void exportBundle() {
    exportBundle(selectedExchanges());
  }

  private void exportBundle(List<Replay.Exchange> chosen) {
    ReplayStore store = store();
    if (store == null) return;
    String name = replayer.config().collection();
    JCheckBox redact = new JCheckBox("Remove Set-Cookie headers (recommended for sharing)", true);
    JFileChooser chooser = new JFileChooser();
    chooser.setSelectedFile(new java.io.File(name.replaceAll("[^A-Za-z0-9._-]", "_") + ".ctw.zip"));
    chooser.setAccessory(redact);
    if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
    java.nio.file.Path file = chooser.getSelectedFile().toPath();
    boolean strip = redact.isSelected();
    work.background(() -> {
      try {
        List<Replay.Exchange> list = chosen.isEmpty() ? store.exchanges(name) : chosen;
        int n = ReplayBundle.export(store, list, file, strip);
        work.onEdt(() -> toast("Exported " + n + " recordings to " + file));
      } catch (Exception e) {
        work.onEdt(() -> fail("Export failed: " + e.getMessage()));
      }
    });
  }

  private void importBundle() {
    ReplayStore store = store();
    if (store == null) return;
    JFileChooser chooser = new JFileChooser();
    chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("CTW bundles", "zip"));
    if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
    java.nio.file.Path file = chooser.getSelectedFile().toPath();
    String name = replayer.config().collection();
    work.background(() -> {
      try {
        autoSnapshot(store, name, "Before bundle import");
        int n = ReplayBundle.importInto(store, name, file, work::isClosed);
        changed("Imported " + n + " recordings into " + name);
      } catch (Exception e) {
        work.onEdt(() -> fail("Import failed: " + e.getMessage()));
      }
    });
  }

  private void copyMissing() {
    List<Replayer.Missing> list = replayer.missing();
    if (list.isEmpty()) {
      toast("Nothing to copy");
      return;
    }
    StringBuilder text = new StringBuilder();
    for (Replayer.Missing m : list) text.append(m.url()).append('\n');
    try {
      Toolkit.getDefaultToolkit().getSystemClipboard()
          .setContents(new java.awt.datatransfer.StringSelection(text.toString()), null);
      toast("Copied " + list.size() + " URLs");
    } catch (IllegalStateException busy) {
      toast("Clipboard is busy, try again");
    }
  }

  private final class ExchangeModel extends AbstractTableModel {
    List<Replay.Exchange> rows = List.of();
    private final String[] columns =
        {"Method", "Host", "Path", "Status", "Type", "Size", "Served", "Recorded"};
    private final SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    @Override public int getRowCount() { return rows.size(); }
    @Override public int getColumnCount() { return columns.length; }
    @Override public String getColumnName(int c) { return columns[c]; }
    @Override public Class<?> getColumnClass(int c) {
      return c == 3 ? Integer.class : c == 5 || c == 6 ? Long.class : String.class;
    }

    @Override
    public Object getValueAt(int row, int column) {
      Replay.Exchange e = rows.get(row);
      return switch (column) {
        case 0 -> e.method();
        case 1 -> e.host() + (e.port() == Router.defaultPort(e.scheme()) ? "" : ":" + e.port());
        case 2 -> e.path();
        case 3 -> e.status();
        case 4 -> e.contentType();
        case 5 -> e.size();
        case 6 -> replayer.served(e.id());
        default -> time.format(new Date(e.recordedAt()));
      };
    }
  }
}
