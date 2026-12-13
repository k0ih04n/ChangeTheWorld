package changetheworld;

import burp.api.montoya.core.ToolType;
import changetheworld.ui.EmptyHint;
import changetheworld.ui.MenuGroup;
import changetheworld.ui.RowActions;
import changetheworld.ui.StyledButton;
import changetheworld.ui.Toast;
import changetheworld.ui.UiTheme;
import changetheworld.ui.WrapLayout;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

/**
 * Router tab: toolbar (switch, Profile and Tools menus, New route), ordered route list with row
 * actions, a sectioned form and a URL tester. EDT only.
 */
final class RouterPanel extends JPanel {
  static final List<ToolType> TOOLS =
      List.of(
          ToolType.PROXY, ToolType.REPEATER, ToolType.INTRUDER, ToolType.SCANNER,
          ToolType.EXTENSIONS, ToolType.TARGET);

  /** Parsed "Send to" field; empty scheme/host and port 0 keep the original. */
  record Target(String scheme, String host, int port) {}

  private final Workspace work;
  private final JCheckBox enabled = new JCheckBox("Router on");
  private final JButton profile = UiTheme.noHtml(new JButton()), tools = new JButton();
  private final RouteModel model = new RouteModel();
  private final JTable table = UiTheme.noHtml(EmptyHint.table(model, "Right-click to add a route"));
  private final JTextField name = new JTextField(), host = new JTextField(), path = new JTextField(),
      ports = new JTextField(), methods = new JTextField(), target = new JTextField(),
      pathFrom = new JTextField(), pathTo = new JTextField(), testUrl = new JTextField();
  private final JComboBox<Rule.HostMode> hostMode = new JComboBox<>(Rule.HostMode.values());
  private final JComboBox<Rule.PathMode> pathMode = new JComboBox<>(Rule.PathMode.values());
  private final JComboBox<String> protocol = new JComboBox<>(new String[] {"any", "http", "https"});
  private final JComboBox<Route.HostHeader> hostHeader =
      new JComboBox<>(Route.HostHeader.values());
  private final JCheckBox stripAuth = new JCheckBox("Strip Authorization and Cookie");
  private final JCheckBox rewrite = new JCheckBox("Rewrite Location and Set-Cookie back", true);
  private final JCheckBox inScope = new JCheckBox("Only in Target scope");
  private final JLabel error = new JLabel(" "), targetError = new JLabel(" "),
      testResult = new JLabel(" ");
  /** Route the form edits; null while composing a new one. */
  private UUID editing;
  private boolean loading;

  RouterPanel(Workspace work) {
    super(new BorderLayout(6, 6));
    this.work = work;
    setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
    Color red = UiTheme.pick(new Color(0xB42318), new Color(0xF87171));
    error.setForeground(red);
    targetError.setForeground(red);
    targetError.setVisible(false);

    JPanel left = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 2));
    left.add(enabled);
    left.add(new JLabel("Profile"));
    left.add(profile);
    left.add(new JLabel("Tools"));
    left.add(tools);
    enabled.addActionListener(e -> saveEnabled());
    profile.addActionListener(e -> profileMenu().show(profile, 0, profile.getHeight()));
    tools.addActionListener(e -> toolsMenu().show(tools, 0, tools.getHeight()));
    StyledButton newRoute = StyledButton.primary("+ New route");
    newRoute.addActionListener(e -> newRoute());
    JPanel top = new JPanel(new BorderLayout());
    top.add(left, BorderLayout.CENTER);
    JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 2));
    right.add(newRoute);
    top.add(right, BorderLayout.EAST);
    add(top, BorderLayout.NORTH);

    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.getColumnModel().getColumn(0).setMaxWidth(36);
    table.getColumnModel().getColumn(1).setPreferredWidth(120);
    table.getColumnModel().getColumn(2).setPreferredWidth(260);
    table.getSelectionModel().addListSelectionListener(e -> {
      if (e.getValueIsAdjusting() || loading) return;
      Route r = selected();
      if (r == null) return; // keep a new-route draft when the selection is cleared
      editing = r.id();
      show(r);
    });
    RowActions.on(table)
        .add("New route", this::newRoute)
        .item("Duplicate", this::duplicate)
        .edit(() -> name.requestFocusInWindow())
        .item("Enable / Disable", KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), this::toggle)
        .item("Move up", KeyStroke.getKeyStroke(KeyEvent.VK_UP, InputEvent.ALT_DOWN_MASK),
            () -> move(-1))
        .item("Move down", KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, InputEvent.ALT_DOWN_MASK),
            () -> move(1))
        .copy("Copy target URL", row -> formatTarget(model.routes.get(row)))
        .remove("Delete", this::deleteRoute)
        .install();
    JPanel list = new JPanel(new BorderLayout(0, 2));
    list.add(new JScrollPane(table), BorderLayout.CENTER);
    JLabel order = new JLabel("Top to bottom; the first matching route wins");
    order.setEnabled(false);
    list.add(order, BorderLayout.SOUTH);

    JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, list, form());
    split.setResizeWeight(0.4);
    split.setDividerLocation(440);
    add(split, BorderLayout.CENTER);

    JPanel test = new JPanel(new BorderLayout(6, 0));
    test.add(new JLabel("Test URL"), BorderLayout.WEST);
    test.add(testUrl, BorderLayout.CENTER);
    testUrl.setColumns(30);
    testUrl.setToolTipText("Press Enter to see which route applies");
    testUrl.addActionListener(e -> test());
    JPanel bottom = new JPanel(new BorderLayout(8, 0));
    bottom.add(test, BorderLayout.WEST);
    bottom.add(testResult, BorderLayout.CENTER);
    add(bottom, BorderLayout.SOUTH);

    load(work.router.config());
    show(null);
  }

  private JComponent form() {
    JPanel match = section("Match");
    int[] row = {0};
    addRow(match, row, "Name", name);
    addRow(match, row, "Host", pair(host, hostMode));
    addRow(match, row, "Path", pair(path, pathMode));

    JPanel send = section("Send to");
    row[0] = 0;
    addRow(send, row, "Target", target);
    addRow(send, row, "", targetError);
    JPanel prefix = new JPanel(new GridLayout(1, 0, 4, 0));
    prefix.add(pathFrom);
    prefix.add(pathTo);
    addRow(send, row, "Rewrite path", prefix);
    target.setToolTipText("scheme://host:port; any part left out keeps the original"
        + " (e.g. https://, uat.example, :8443)");
    pathFrom.setToolTipText("Prefix to replace, e.g. /api/v1/");
    pathTo.setToolTipText("Replacement, e.g. /v2/; empty removes the prefix");
    target.getDocument().addDocumentListener(new DocumentListener() {
      @Override public void insertUpdate(DocumentEvent e) { checkTarget(); }
      @Override public void removeUpdate(DocumentEvent e) { checkTarget(); }
      @Override public void changedUpdate(DocumentEvent e) { checkTarget(); }
    });

    JPanel advanced = section(null);
    row[0] = 0;
    addRow(advanced, row, "Protocol", protocol);
    addRow(advanced, row, "Ports", ports);
    addRow(advanced, row, "Methods", methods);
    addRow(advanced, row, "", inScope);
    addRow(advanced, row, "Host header", hostHeader);
    addRow(advanced, row, "", stripAuth);
    addRow(advanced, row, "", rewrite);
    stripAuth.setToolTipText("Avoid sending one environment's credentials to another");
    advanced.setVisible(false);
    JButton toggle = new JButton("Advanced ▸");
    toggle.setBorderPainted(false);
    toggle.setContentAreaFilled(false);
    toggle.setHorizontalAlignment(SwingConstants.LEFT);
    toggle.addActionListener(e -> {
      advanced.setVisible(!advanced.isVisible());
      toggle.setText(advanced.isVisible() ? "Advanced ▾" : "Advanced ▸");
      advanced.revalidate();
    });

    JPanel fields = new JPanel();
    fields.setLayout(new BoxLayout(fields, BoxLayout.Y_AXIS));
    for (JComponent c : List.of(match, send, toggle, advanced)) {
      c.setAlignmentX(LEFT_ALIGNMENT);
      fields.add(c);
    }
    JPanel north = new JPanel(new BorderLayout());
    north.add(fields, BorderLayout.NORTH);

    JButton discard = new JButton("Discard");
    discard.addActionListener(e -> discard());
    StyledButton save = StyledButton.primary("Save");
    save.setToolTipText("Save route (Ctrl+S)");
    save.addActionListener(e -> saveRoute());
    JPanel foot = new JPanel(new BorderLayout(6, 0));
    foot.add(error, BorderLayout.CENTER);
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
    buttons.add(discard);
    buttons.add(save);
    foot.add(buttons, BorderLayout.EAST);

    JPanel form = new JPanel(new BorderLayout(0, 4));
    form.add(new JScrollPane(north), BorderLayout.CENTER);
    form.add(foot, BorderLayout.SOUTH);
    form.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(RowActions.menuShortcut(KeyEvent.VK_S, 0), "ctw.routeSave");
    form.getActionMap().put("ctw.routeSave", new AbstractAction() {
      @Override public void actionPerformed(java.awt.event.ActionEvent e) { saveRoute(); }
    });
    return form;
  }

  private static JPanel section(String title) {
    JPanel p = new JPanel(new GridBagLayout());
    p.setBorder(title == null ? BorderFactory.createEmptyBorder(0, 8, 4, 4)
        : BorderFactory.createTitledBorder(title));
    return p;
  }

  private static JPanel pair(JComponent field, JComponent mode) {
    JPanel p = new JPanel(new BorderLayout(4, 0));
    p.add(field, BorderLayout.CENTER);
    p.add(mode, BorderLayout.EAST);
    return p;
  }

  private static void addRow(JPanel form, int[] row, String label, JComponent field) {
    GridBagConstraints c = new GridBagConstraints();
    c.insets = new Insets(2, 4, 2, 4);
    c.fill = GridBagConstraints.HORIZONTAL;
    c.anchor = GridBagConstraints.WEST;
    c.gridy = row[0]++;
    c.gridx = 0;
    JLabel l = new JLabel(label);
    // One label column width for every section so the fields line up.
    l.setPreferredSize(new Dimension(new JLabel("Host header").getPreferredSize().width + 8,
        l.getPreferredSize().height));
    form.add(l, c);
    c.gridx = 1;
    c.weightx = 1;
    form.add(field, c);
  }

  // ---- "Send to" field ---------------------------------------------------------------------

  /**
   * Parses {@code scheme://host:port} where every part is optional: "" keeps all, "https://"
   * changes only the scheme, "uat.example" only the host, ":8443" only the port.
   */
  static Target parseTarget(String text) {
    String s = text == null ? "" : text.trim();
    if (s.endsWith("/") && !s.endsWith("://")) s = s.substring(0, s.length() - 1);
    String scheme = "";
    int sep = s.indexOf("://");
    if (sep >= 0) {
      scheme = s.substring(0, sep).toLowerCase(Locale.ROOT);
      s = s.substring(sep + 3);
      if (!scheme.equals("http") && !scheme.equals("https"))
        throw new IllegalArgumentException("Target scheme must be http or https");
    }
    if (s.contains("/") || s.contains("?") || s.contains("#"))
      throw new IllegalArgumentException("Target takes no path; use Path prefix for paths");
    int port = 0;
    int colon = s.lastIndexOf(':');
    if (colon >= 0) {
      String p = s.substring(colon + 1);
      s = s.substring(0, colon);
      try {
        port = Integer.parseInt(p);
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("Target port must be a number");
      }
      if (port < 1 || port > 65535)
        throw new IllegalArgumentException("Target port must be 1..65535");
    }
    if (s.chars().anyMatch(c -> c <= ' ' || "@:\\[]".indexOf(c) >= 0))
      throw new IllegalArgumentException("Target host must be a hostname or IPv4 address");
    return new Target(scheme, s, port);
  }

  /** The inverse of {@link #parseTarget}: "" when the route keeps scheme, host and port. */
  static String formatTarget(String scheme, String host, int port) {
    return (scheme.isEmpty() ? "" : scheme + "://") + host + (port > 0 ? ":" + port : "");
  }

  private static String formatTarget(Route r) {
    return formatTarget(r.targetScheme(), r.targetHost(), r.targetPort());
  }

  private void checkTarget() {
    try {
      parseTarget(target.getText());
      targetError.setText(" ");
      targetError.setVisible(false);
    } catch (IllegalArgumentException e) {
      targetError.setText(e.getMessage());
      targetError.setVisible(true);
    }
  }

  // ---- toolbar -----------------------------------------------------------------------------

  private JPopupMenu profileMenu() {
    Router.Config c = work.router.config();
    JPopupMenu menu = new JPopupMenu();
    ButtonGroup group = new ButtonGroup();
    for (String p : c.profiles().keySet()) {
      JRadioButtonMenuItem item = UiTheme.noHtml(new JRadioButtonMenuItem()); // names can be imported
      item.setText(p);
      item.setSelected(p.equals(c.active()));
      group.add(item);
      item.addActionListener(e -> switchProfile(p));
      menu.add(item);
    }
    menu.addSeparator();
    String active = c.active();
    JPopupMenu ops = MenuGroup.popup(List.of(
        entry(MenuGroup.CREATE, "New profile…", this::newProfile),
        entry(MenuGroup.CREATE, "Duplicate “" + active + "”", this::duplicateProfile),
        entry(MenuGroup.EDIT, "Rename…", this::renameProfile),
        entry(MenuGroup.DELETE, "Delete “" + active + "”…", this::deleteProfile)));
    for (Component item : ops.getComponents()) menu.add(item);
    return menu;
  }

  private static MenuGroup.Entry entry(MenuGroup group, String label, Runnable action) {
    JMenuItem item = new JMenuItem(label);
    item.addActionListener(e -> action.run());
    return new MenuGroup.Entry(group, item);
  }

  private JPopupMenu toolsMenu() {
    Router.Config c = work.router.config();
    JPopupMenu menu = new JPopupMenu();
    for (ToolType tool : TOOLS) {
      JCheckBoxMenuItem item =
          new JCheckBoxMenuItem(tool.toolName(), c.tools().contains(tool.name()));
      item.putClientProperty("CheckBoxMenuItem.doNotCloseOnMouseClick", true);
      item.addActionListener(e -> setTool(tool, item.isSelected()));
      menu.add(item);
    }
    return menu;
  }

  private void saveEnabled() {
    if (loading) return;
    Router.Config c = work.router.config();
    activate(c.with(enabled.isSelected(), c.active(), c.profiles(), c.tools()),
        enabled.isSelected() ? "Router on: profile " + c.active() : "Router off");
  }

  private void switchProfile(String p) {
    Router.Config c = work.router.config();
    if (!p.equals(c.active()))
      activate(c.with(c.enabled(), p, c.profiles(), c.tools()), "Profile " + p + " active");
  }

  private void setTool(ToolType tool, boolean on) {
    Router.Config c = work.router.config();
    List<String> scope = new ArrayList<>();
    // Keep tools this tab does not list (set by import) instead of silently dropping them.
    for (String t : c.tools())
      if (TOOLS.stream().noneMatch(x -> x.name().equals(t))) scope.add(t);
    for (ToolType t : TOOLS)
      if (t == tool ? on : c.tools().contains(t.name())) scope.add(t.name());
    activate(c.with(c.enabled(), c.active(), c.profiles(), scope),
        tool.toolName() + (on ? " routed" : " not routed"));
  }

  private String ask(String title, String initial) {
    String value = JOptionPane.showInputDialog(this, title, initial);
    return value == null || value.isBlank() ? null : value.trim();
  }

  private void newProfile() {
    createProfile(ask("New profile name", ""), List.of());
  }

  private void duplicateProfile() {
    Router.Config c = work.router.config();
    createProfile(ask("Name for the copy of " + c.active(), c.active() + " copy"),
        c.routes().stream().map(r -> copyOf(r, r.name())).toList());
  }

  private void createProfile(String n, List<Route> routes) {
    if (n == null) return;
    Router.Config c = work.router.config();
    if (c.profiles().containsKey(n)) {
      fail("Profile " + n + " already exists");
      return;
    }
    Router.Config next = c.withRoutes(n, routes);
    activate(next.with(next.enabled(), n, next.profiles(), next.tools()),
        "Profile " + n + " created");
  }

  private void renameProfile() {
    Router.Config c = work.router.config();
    String n = ask("Rename profile " + c.active(), c.active());
    if (n == null || n.equals(c.active())) return;
    if (c.profiles().containsKey(n)) {
      fail("Profile " + n + " already exists");
      return;
    }
    Map<String, List<Route>> next = new LinkedHashMap<>();
    c.profiles().forEach((k, v) -> next.put(k.equals(c.active()) ? n : k, v));
    activate(c.with(c.enabled(), n, next, c.tools()), "Profile renamed to " + n);
  }

  private void deleteProfile() {
    Router.Config c = work.router.config();
    if (c.profiles().size() == 1) {
      fail("The last profile cannot be deleted; delete its routes instead");
      return;
    }
    if (JOptionPane.showConfirmDialog(this, "Delete profile " + c.active() + " and its "
        + c.routes().size() + " routes?", "Delete profile", JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) return;
    Map<String, List<Route>> next = new LinkedHashMap<>(c.profiles());
    next.remove(c.active());
    activate(c.with(c.enabled(), null, next, c.tools()), "Profile deleted");
  }

  // ---- state -------------------------------------------------------------------------------

  /** Shows the router's active configuration after an outside change. EDT. */
  void reload() {
    load(work.router.config());
  }

  private void load(Router.Config config) {
    loading = true;
    try {
      enabled.setSelected(config.enabled());
      profile.setText(config.active() + " ▾");
      List<String> names = new ArrayList<>();
      for (ToolType t : TOOLS) if (config.tools().contains(t.name())) names.add(t.toolName());
      tools.setText((names.isEmpty() ? "None" : String.join(", ", names)) + " ▾");
      model.routes = new ArrayList<>(config.routes());
      model.fireTableDataChanged();
      int index = indexOf(editing);
      if (index >= 0) table.setRowSelectionInterval(index, index);
    } finally {
      loading = false;
    }
    if (editing != null && indexOf(editing) < 0) {
      editing = null; // the edited route is gone (profile switch, import)
      show(null);
    }
  }

  private int indexOf(UUID id) {
    for (int i = 0; id != null && i < model.routes.size(); i++)
      if (model.routes.get(i).id().equals(id)) return i;
    return -1;
  }

  private boolean activate(Router.Config config, String message) {
    try {
      work.updateRouter(config);
      load(config);
      error.setText(" ");
      Toast.show(this, message);
      return true;
    } catch (RuntimeException | StackOverflowError e) {
      fail("Not saved: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
      return false;
    }
  }

  private void fail(String message) {
    error.setText(message);
    Toast.show(this, message);
  }

  private Route selected() {
    int row = table.getSelectedRow();
    return row < 0 ? null : model.routes.get(row);
  }

  private void show(Route r) {
    boolean has = r != null;
    name.setText(has ? r.name() : "");
    host.setText(has ? r.host() : "");
    hostMode.setSelectedItem(has ? r.hostMode() : Rule.HostMode.EXACT);
    path.setText(has ? r.path() : "/");
    pathMode.setSelectedItem(has ? r.pathMode() : Rule.PathMode.PREFIX);
    protocol.setSelectedItem(has ? r.protocol() : "any");
    ports.setText(has ? r.ports() : "*");
    methods.setText(has ? r.methods() : "*");
    inScope.setSelected(has && r.inScopeOnly());
    target.setText(has ? formatTarget(r) : "");
    pathFrom.setText(has ? r.pathFrom() : "");
    pathTo.setText(has ? r.pathTo() : "");
    hostHeader.setSelectedItem(has ? r.hostHeader() : Route.HostHeader.TARGET);
    stripAuth.setSelected(has && r.stripAuth());
    rewrite.setSelected(!has || r.rewriteResponse());
    error.setText(" ");
  }

  private Route fromForm(Route base) {
    Target t = parseTarget(target.getText());
    return new Route(
        base == null ? UUID.randomUUID() : base.id(),
        base == null || base.enabled(),
        name.getText(), (String) protocol.getSelectedItem(), host.getText(),
        (Rule.HostMode) hostMode.getSelectedItem(), ports.getText(), methods.getText(),
        path.getText(), (Rule.PathMode) pathMode.getSelectedItem(),
        base == null ? List.of() : base.conditions(), inScope.isSelected(),
        t.scheme(), t.host(), t.port(), pathFrom.getText(), pathTo.getText(),
        (Route.HostHeader) hostHeader.getSelectedItem(), stripAuth.isSelected(),
        rewrite.isSelected());
  }

  // ---- route actions -----------------------------------------------------------------------

  private void newRoute() {
    editing = null;
    table.clearSelection();
    show(null);
    name.setText("Route " + (model.routes.size() + 1));
    host.requestFocusInWindow();
  }

  private void discard() {
    int index = indexOf(editing);
    show(index < 0 ? null : model.routes.get(index));
    if (index < 0) name.setText("Route " + (model.routes.size() + 1));
  }

  private void saveRoute() {
    int index = indexOf(editing);
    Route base = index < 0 ? null : model.routes.get(index);
    Route route;
    try {
      route = fromForm(base);
    } catch (RuntimeException | StackOverflowError e) {
      fail("Not saved: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
      return;
    }
    List<Route> next = new ArrayList<>(model.routes);
    if (base == null) next.add(route);
    else next.set(index, route);
    Router.Config c = work.router.config();
    editing = route.id();
    if (activate(c.withRoutes(c.active(), next), "Route " + route.name() + " saved")) show(route);
    else editing = base == null ? null : base.id();
  }

  private void duplicate() {
    Route r = selected();
    if (r == null) return;
    Route copy = copyOf(r, r.name() + " copy");
    List<Route> next = new ArrayList<>(model.routes);
    next.add(next.indexOf(r) + 1, copy);
    replaceRoutes(next, copy, "Route " + copy.name() + " added");
  }

  private void toggle() {
    int row = table.getSelectedRow();
    if (row >= 0) model.setValueAt(!model.routes.get(row).enabled(), row, 0);
  }

  private void deleteRoute() {
    Route r = selected();
    if (r == null) return;
    List<Route> next = new ArrayList<>(model.routes);
    next.remove(r);
    Router.Config c = work.router.config();
    activate(c.withRoutes(c.active(), next), "Route " + r.name() + " deleted");
  }

  private void move(int delta) {
    int row = table.getSelectedRow(), to = row + delta;
    if (row < 0 || to < 0 || to >= model.routes.size()) return;
    List<Route> next = new ArrayList<>(model.routes);
    Collections.swap(next, row, to);
    Router.Config c = work.router.config();
    activate(c.withRoutes(c.active(), next), "Order saved; first match wins");
  }

  /** Saves {@code next} as the active profile's routes and shows {@code route} in the form. */
  private void replaceRoutes(List<Route> next, Route route, String message) {
    Router.Config c = work.router.config();
    UUID before = editing;
    editing = route.id();
    if (activate(c.withRoutes(c.active(), next), message)) show(route);
    else editing = before;
  }

  private void test() {
    try {
      testResult.setText(work.router.explain(testUrl.getText()));
    } catch (RuntimeException e) {
      testResult.setText(e.getMessage());
    }
  }

  private static Route copyOf(Route r, String newName) {
    return new Route(UUID.randomUUID(), r.enabled(), newName, r.protocol(), r.host(), r.hostMode(),
        r.ports(), r.methods(), r.path(), r.pathMode(), r.conditions(), r.inScopeOnly(),
        r.targetScheme(), r.targetHost(), r.targetPort(), r.pathFrom(), r.pathTo(),
        r.hostHeader(), r.stripAuth(), r.rewriteResponse());
  }

  /** Adds a route from the traffic menu to the active profile and selects it. */
  void addRoute(Route route) {
    List<Route> next = new ArrayList<>(work.router.config().routes());
    next.add(route);
    replaceRoutes(next, route, "Route " + route.name() + " added");
  }

  private final class RouteModel extends AbstractTableModel {
    List<Route> routes = new ArrayList<>();
    private final String[] columns = {"On", "Name", "Route"};

    @Override public int getRowCount() { return routes.size(); }
    @Override public int getColumnCount() { return columns.length; }
    @Override public String getColumnName(int column) { return columns[column]; }
    @Override public Class<?> getColumnClass(int column) {
      return column == 0 ? Boolean.class : String.class;
    }
    @Override public boolean isCellEditable(int row, int column) { return column == 0; }

    @Override
    public Object getValueAt(int row, int column) {
      Route r = routes.get(row);
      return switch (column) {
        case 0 -> r.enabled();
        case 1 -> r.name();
        default -> r.host()
            + (r.path().equals("/") && r.pathMode() == Rule.PathMode.PREFIX ? "" : " " + r.path())
            + " → " + r.targetSummary();
      };
    }

    @Override
    public void setValueAt(Object value, int row, int column) {
      List<Route> next = new ArrayList<>(routes);
      next.set(row, routes.get(row).withEnabled(Boolean.TRUE.equals(value)));
      Router.Config c = work.router.config();
      activate(c.withRoutes(c.active(), next), "Route " + next.get(row).name()
          + (Boolean.TRUE.equals(value) ? " on" : " off"));
    }
  }
}
