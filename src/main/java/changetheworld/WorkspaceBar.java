package changetheworld;

import burp.api.montoya.core.Registration;
import changetheworld.ui.MenuGroup;
import changetheworld.ui.Toast;
import changetheworld.ui.UiTheme;
import java.awt.*;
import javax.swing.*;

/**
 * Workspace chip for the tab row: live module status pills plus a "Workspace ▾" menu (switch,
 * save, update, delete), mirrored in Burp's menu bar. EDT only.
 */
final class WorkspaceBar extends JPanel {
  private final Workspace work;
  private final JLabel mock = pill(), route = pill(), offline = pill();
  private final JButton chip = new JButton();
  private final javax.swing.Timer refresh;
  private Registration menu;

  WorkspaceBar(Workspace work) {
    super(new FlowLayout(FlowLayout.RIGHT, 6, 0));
    this.work = work;
    setOpaque(false);
    add(mock);
    add(route);
    add(offline);
    chip.setFocusable(false);
    chip.setToolTipText("Switch mock, router and offline settings in one step");
    chip.addActionListener(e -> popup().show(chip, 0, chip.getHeight()));
    add(chip);
    refresh = new javax.swing.Timer(1000, e -> showState());
    refresh.start();
    reload();
  }

  void close() {
    refresh.stop();
    if (menu != null) menu.deregister();
  }

  private static JLabel pill() {
    JLabel label = new JLabel();
    label.setOpaque(true);
    label.setBorder(BorderFactory.createEmptyBorder(1, 7, 1, 7));
    label.setFont(label.getFont().deriveFont(label.getFont().getSize2D() - 1f));
    return label;
  }

  private static void paint(JLabel label, String text, boolean on, boolean warn) {
    label.setText(text);
    Color bg = !on ? UiTheme.pick(new Color(0xF3F4F6), new Color(0x374151))
        : warn ? UiTheme.pick(new Color(0xFEF3C7), new Color(0x78350F))
        : UiTheme.pick(new Color(0xDCFCE7), new Color(0x14532D));
    Color fg = !on ? UiTheme.pick(new Color(0x6B7280), new Color(0x9CA3AF))
        : warn ? UiTheme.pick(new Color(0x92400E), new Color(0xFDE68A))
        : UiTheme.pick(new Color(0x166534), new Color(0xBBF7D0));
    label.setBackground(bg);
    label.setForeground(fg);
  }

  private void showState() {
    Router.Config r = work.router.config();
    Replayer.Config o = work.replayer.config();
    boolean mockOn = work.engine.configuration().enabled();
    paint(mock, mockOn ? "Mock on" : "Mock off", mockOn, false);
    paint(route, r.enabled() ? "Route " + r.active() : "Route off", r.enabled(), false);
    route.setToolTipText(Profiles.status(mockOn, r.enabled(), r.active(), r.tools(), o.mode(), o.collection()));
    boolean off = o.mode() != Replay.Mode.OFF;
    paint(offline, off ? "Offline " + label(o.mode()) + " · " + o.collection() : "Offline off", off, true);
    String active = work.profiles().active();
    chip.setText("Workspace: " + (active.isEmpty() ? "none" : active) + " ▾");
  }

  private static String label(Replay.Mode mode) {
    return mode.name().charAt(0) + mode.name().substring(1).toLowerCase(java.util.Locale.ROOT);
  }

  /** The chip's menu: radio list to switch, then save/update/delete. */
  private JPopupMenu popup() {
    Profiles.Library library = work.profiles();
    JPopupMenu popup = new JPopupMenu();
    ButtonGroup group = new ButtonGroup();
    for (Profiles.Profile p : library.profiles()) {
      // profile names can come from an imported project package
      JRadioButtonMenuItem item = UiTheme.noHtml(new JRadioButtonMenuItem());
      item.setText(p.name());
      item.setSelected(p.name().equals(library.active()));
      item.setToolTipText(p.summary());
      item.addActionListener(e -> switchTo(p.name()));
      group.add(item);
      popup.add(item);
    }
    if (!library.profiles().isEmpty()) popup.addSeparator();
    popup.add(MenuGroup.CREATE.style(item("Save current as…", this::saveAs)));
    popup.add(item("Settings (project transfer, storage, diagnostics)…", work::openSettings));
    String active = library.active();
    if (!active.isEmpty()) {
      popup.add(item("Update “" + active + "” from current settings", this::update));
      popup.addSeparator();
      popup.add(MenuGroup.DELETE.style(item("Delete “" + active + "”", this::delete)));
    }
    return popup;
  }

  private static JMenuItem item(String text, Runnable action) {
    JMenuItem item = new JMenuItem(text);
    item.addActionListener(e -> action.run());
    return item;
  }

  /** Rebuilds Burp's ChangeTheWorld menu from the saved workspaces. */
  void reload() {
    Profiles.Library library = work.profiles();
    if (menu != null) menu.deregister();
    menu = null;
    JMenu burpMenu = new JMenu("ChangeTheWorld");
    ButtonGroup group = new ButtonGroup();
    for (Profiles.Profile p : library.profiles()) {
      // profile names can come from an imported project package
      JRadioButtonMenuItem item = UiTheme.noHtml(new JRadioButtonMenuItem());
      item.setText(p.name());
      item.setSelected(p.name().equals(library.active()));
      item.setToolTipText(p.summary());
      item.addActionListener(e -> switchTo(p.name()));
      group.add(item);
      burpMenu.add(item);
    }
    if (library.profiles().isEmpty()) {
      JMenuItem hint = new JMenuItem("Save a workspace from the ChangeTheWorld tab");
      hint.setEnabled(false);
      burpMenu.add(hint);
    }
    burpMenu.addSeparator();
    burpMenu.add(item("Settings…", work::openSettings));
    try {
      menu = work.api.userInterface().menuBar().registerMenu(burpMenu);
    } catch (RuntimeException e) {
      // The tab works without the menu (e.g. headless tests).
    }
    showState();
  }

  private void switchTo(String name) {
    work.profiles().find(name).ifPresent(p -> work.activate(p, () -> {
      reload();
      Toast.show(chip, "Workspace " + name + ": " + p.summary());
    }));
  }

  private Profiles.Profile current(String name) {
    return Profiles.Profile.capture(name, work.engine.configuration(), work.router.config(),
        work.replayer.config());
  }

  private void saveAs() {
    String name = JOptionPane.showInputDialog(this,
        "Workspace name (saves the current mock, router and offline settings)", "");
    if (name == null || name.isBlank()) return;
    try {
      Profiles.Profile p = current(name.trim());
      if (work.profiles().find(p.name()).isPresent()
          && JOptionPane.showConfirmDialog(this, "Replace workspace " + p.name() + "?",
              "Workspace", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
      work.saveProfiles(work.profiles().with(p));
      reload();
      Toast.show(chip, "Saved workspace " + p.name());
    } catch (IllegalArgumentException e) {
      Toast.show(chip, e.getMessage());
    }
  }

  private void update() {
    String name = work.profiles().active();
    if (name.isEmpty()) return;
    work.saveProfiles(work.profiles().with(current(name)));
    reload();
    Toast.show(chip, "Workspace " + name + " updated from current settings");
  }

  private void delete() {
    String name = work.profiles().active();
    if (name.isEmpty()) return;
    // Only the combination is removed; rules, routes and recordings stay.
    work.saveProfiles(work.profiles().without(name));
    reload();
    Toast.show(chip, "Workspace " + name + " deleted (settings unchanged)");
  }
}
