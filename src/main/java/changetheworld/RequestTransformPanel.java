package changetheworld;

import burp.api.montoya.ui.UserInterface;
import changetheworld.ui.StyledButton;
import changetheworld.ui.TableStyle;
import changetheworld.ui.UiTheme;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellEditor;

/** Editor for ordered request-only match and replace actions in one route. EDT only. */
final class RequestTransformPanel extends JPanel {
  private static final int ON = 1, CONDITIONS = 3, REPLACE = 4, ACTIONS = 5;
  private final List<RequestTransform> rules = new ArrayList<>();
  private final UserInterface ui;
  private JDialog openEditor;
  private final TransformTableModel model = new TransformTableModel();
  private final JTable table = UiTheme.noHtml(new JTable(model) {
    private int minimumActionHeight() {
      Font font = getFont();
      int textHeight = font == null ? 16 : getFontMetrics(font).getHeight();
      return Math.max(34, textHeight + 18 + getRowMargin());
    }

    @Override public void setRowHeight(int height) {
      super.setRowHeight(Math.max(height, minimumActionHeight()));
    }

    @Override public void setRowHeight(int row, int height) {
      super.setRowHeight(row, Math.max(height, minimumActionHeight()));
    }

    @Override public void setFont(Font font) {
      super.setFont(font);
      setRowHeight(getRowHeight());
    }

    @Override public String getToolTipText(MouseEvent event) {
      int row = rowAtPoint(event.getPoint()), column = columnAtPoint(event.getPoint());
      if (row < 0 || column < 0) return null;
      RequestTransform rule = rules.get(row);
      return switch (column) {
        case CONDITIONS -> summarizeConditions(rule);
        case REPLACE -> String.join("; ", rule.actions().stream().map(action ->
            actionSummary(action) + (action.key().isBlank() ? "" : " (" + action.key() + ")")).toList());
        default -> null;
      };
    }
  });

  private static String modeTooltip(RequestTransform.Mode mode) {
    return switch (mode) {
      case LITERAL -> "Replace every exact occurrence of Find with Replace with.";
      case REGEX -> "Find uses a Java regular expression; replace all matches. Use $1 for a capture group.";
      case PREFIX -> "Replace Find only when it is at the start of the selected value.";
      case SET -> "Set the entire selected value; adds a missing header or query parameter.";
      case REMOVE -> "Remove the named header or query parameter, or clear the body. Not valid for path or method.";
    };
  }

  private static void installModeTooltips(JComboBox<RequestTransform.Mode> combo) {
    combo.setToolTipText(modeTooltip((RequestTransform.Mode) combo.getSelectedItem()));
    combo.addActionListener(e ->
        combo.setToolTipText(modeTooltip((RequestTransform.Mode) combo.getSelectedItem())));
    combo.addPopupMenuListener(new PopupMenuListener() {
      @Override public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
        if (!(combo.getUI().getAccessibleChild(combo, 0) instanceof BasicComboPopup popup)) return;
        JList<?> list = popup.getList();
        if (Boolean.TRUE.equals(list.getClientProperty("ctw.modeTooltips"))) return;
        list.putClientProperty("ctw.modeTooltips", true);
        list.setToolTipText(" ");
        list.addMouseMotionListener(new MouseMotionAdapter() {
          @Override public void mouseMoved(MouseEvent event) {
            int index = list.locationToIndex(event.getPoint());
            Object item = index >= 0 && list.getCellBounds(index, index).contains(event.getPoint())
                ? list.getModel().getElementAt(index) : null;
            list.setToolTipText(item instanceof RequestTransform.Mode mode
                ? modeTooltip(mode) : null);
          }
        });
      }
      @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {}
      @Override public void popupMenuCanceled(PopupMenuEvent e) {}
    });
  }

  RequestTransformPanel(UserInterface ui) {
    super(new BorderLayout(0, 6));
    this.ui = ui;
    setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
    JPanel head = new JPanel(new BorderLayout(6, 0));
    head.add(new JLabel("Request Match & Replace · top to bottom"), BorderLayout.CENTER);
    JButton add = StyledButton.neutral("+ Add rule");
    add.setName("router.transformAdd");
    add.addActionListener(e -> editRule(-1));
    head.add(add, BorderLayout.EAST);
    add(head, BorderLayout.NORTH);

    table.setName("router.transformTable");
    TableStyle.apply(table);
    table.getTableHeader().setReorderingAllowed(false);
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
    table.setToolTipText("");
    RuleButtons renderer = new RuleButtons();
    int[] widths = {32, 38, 150, 185, 130, Math.max(132, renderer.getPreferredSize().width)};
    for (int i = 0; i < widths.length; i++)
      table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
    for (int col : new int[] {0, ON, ACTIONS}) {
      var column = table.getColumnModel().getColumn(col);
      column.setMinWidth(widths[col]);
      column.setMaxWidth(widths[col]);
    }
    table.setRowHeight(Math.max(table.getRowHeight(), renderer.getPreferredSize().height + 4));
    table.getColumnModel().getColumn(ACTIONS).setCellRenderer((t, value, selected, focus, row, col) -> {
      renderer.showRow(row, selected);
      return renderer;
    });
    table.getColumnModel().getColumn(ACTIONS).setCellEditor(new RuleButtonEditor());
    table.addMouseListener(new MouseAdapter() {
      @Override public void mouseClicked(MouseEvent event) {
        int column = table.columnAtPoint(event.getPoint());
        int row = table.rowAtPoint(event.getPoint());
        if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2
            && row >= 0 && column != ON && column != ACTIONS) editRule(row);
      }
    });
    table.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "editTransform");
    table.getActionMap().put("editTransform", new AbstractAction() {
      @Override public void actionPerformed(ActionEvent event) {
        int row = table.getSelectedRow();
        if (row >= 0) editRule(row);
      }
    });
    add(new JScrollPane(table), BorderLayout.CENTER);
  }

  /** Wide condition/action fields scroll independently, keeping card controls in view. */
  private static JScrollPane horizontalFields(JComponent fields) {
    JScrollPane scroll = new JScrollPane(fields, ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED) {
      @Override public Dimension getPreferredSize() {
        Dimension content = fields.getPreferredSize();
        return new Dimension(Math.min(content.width, 690),
            content.height + getHorizontalScrollBar().getPreferredSize().height);
      }
    };
    scroll.setMinimumSize(new Dimension(0, 0));
    scroll.setBorder(null);
    return scroll;
  }

  void setTransforms(List<RequestTransform> transforms) {
    if (openEditor != null) openEditor.dispose();
    if (table.isEditing()) table.getCellEditor().cancelCellEditing();
    rules.clear();
    rules.addAll(transforms);
    model.fireTableDataChanged();
    table.clearSelection();
  }

  List<RequestTransform> transforms() {
    return List.copyOf(rules);
  }

  private static String summarizeConditions(RequestTransform rule) {
    if (rule.conditions().isEmpty()) return "All route requests";
    return String.join(" AND ", rule.conditions().stream().map(condition ->
        (condition.negate() ? "NOT " : "") + condition.field()
            + (condition.key().isEmpty() ? "" : " " + condition.key())
            + " " + condition.operator()
            + (condition.operator() == RequestTransform.Operator.EXISTS ? "" : " " + condition.value()))
        .toList());
  }

  private static String actionSummary(RequestTransform.Action action) {
    return action.field() + " · " + action.mode();
  }

  private final class TransformTableModel extends AbstractTableModel {
    private final String[] columns = {"#", "On", "Name", "Conditions", "Replace", "Actions"};

    @Override public int getRowCount() { return rules.size(); }
    @Override public int getColumnCount() { return columns.length; }
    @Override public String getColumnName(int column) { return columns[column]; }
    @Override public Class<?> getColumnClass(int column) {
      return column == ON ? Boolean.class : String.class;
    }
    @Override public boolean isCellEditable(int row, int column) {
      return column == ON || column == ACTIONS;
    }
    @Override public Object getValueAt(int row, int column) {
      RequestTransform rule = rules.get(row);
      return switch (column) {
        case 0 -> Integer.toString(row + 1);
        case ON -> rule.enabled();
        case 2 -> rule.name();
        case CONDITIONS -> rule.conditions().size() > 1
            ? rule.conditions().size() + " conditions" : summarizeConditions(rule);
        case REPLACE -> actionSummary(rule.actions().getFirst())
            + (rule.actions().size() > 1 ? " +" + (rule.actions().size() - 1) : "");
        default -> "";
      };
    }
    @Override public void setValueAt(Object value, int row, int column) {
      if (column != ON) return;
      RequestTransform rule = rules.get(row);
      rules.set(row, new RequestTransform(rule.id(), Boolean.TRUE.equals(value), rule.name(),
          rule.conditions(), rule.actions()));
      fireTableCellUpdated(row, column);
    }
  }

  private final class RuleButtons extends JPanel {
    private final JButton edit = button("✎", "Edit rule");
    private final JButton up = button("↑", "Move rule up");
    private final JButton down = button("↓", "Move rule down");
    private final JButton remove = button("×", "Remove rule");

    RuleButtons() {
      super(new GridBagLayout());
      GridBagConstraints cell = new GridBagConstraints();
      cell.insets = new Insets(0, 1, 0, 1);
      for (JButton button : List.of(edit, up, down, remove)) add(button, cell);
    }

    void showRow(int row, boolean selected) {
      setBackground(selected ? table.getSelectionBackground() : table.getBackground());
      up.setEnabled(row > 0);
      down.setEnabled(row < rules.size() - 1);
    }
  }

  private final class RuleButtonEditor extends AbstractCellEditor implements TableCellEditor {
    private final RuleButtons buttons = new RuleButtons();
    private int row;

    RuleButtonEditor() {
      buttons.edit.addActionListener(e -> {
        stopCellEditing();
        editRule(row);
      });
      buttons.up.addActionListener(e -> move(-1));
      buttons.down.addActionListener(e -> move(1));
      buttons.remove.addActionListener(e -> {
        stopCellEditing();
        rules.remove(row);
        model.fireTableRowsDeleted(row, row);
        if (row < rules.size()) model.fireTableRowsUpdated(row, rules.size() - 1);
        if (!rules.isEmpty()) selectRow(Math.min(row, rules.size() - 1));
      });
    }

    private void move(int offset) {
      stopCellEditing();
      int next = row + offset;
      if (next < 0 || next >= rules.size()) return;
      Collections.swap(rules, row, next);
      model.fireTableRowsUpdated(Math.min(row, next), Math.max(row, next));
      selectRow(next);
    }

    @Override public Component getTableCellEditorComponent(
        JTable table, Object value, boolean selected, int row, int column) {
      this.row = row;
      buttons.showRow(row, true);
      return buttons;
    }

    @Override public Object getCellEditorValue() { return ""; }
  }

  private static JButton button(String text, String label) {
    JButton button = new JButton(text);
    button.setMargin(new Insets(2, 5, 2, 5));
    button.setToolTipText(label);
    button.getAccessibleContext().setAccessibleName(label);
    return button;
  }

  private void selectRow(int row) {
    table.setRowSelectionInterval(row, row);
    table.scrollRectToVisible(table.getCellRect(row, 0, true));
  }

  private void editRule(int index) {
    if (table.isEditing()) table.getCellEditor().stopCellEditing();
    boolean adding = index < 0;
    RequestTransform rule = adding ? new RequestTransform(UUID.randomUUID(), false, "New transform",
        List.of(), new RequestTransform.Action(RequestTransform.Field.PATH, "",
            RequestTransform.Mode.SET, "", "/")) : rules.get(index);
    RuleForm form = new RuleForm(rule);
    JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this),
        adding ? "Add rule" : "Edit rule", Dialog.ModalityType.APPLICATION_MODAL);
    dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
    JScrollPane scroll = new JScrollPane(form.panel);
    scroll.setBorder(null);
    JTabbedPane tabs = new JTabbedPane();
    tabs.setName("router.transformTabs");
    tabs.addTab("Rule", scroll);
    JPanel testPage = new JPanel(new BorderLayout());
    tabs.addTab("Test", testPage);
    tabs.addChangeListener(e -> {
      if (tabs.getSelectedComponent() == testPage && testPage.getComponentCount() == 0) {
        testPage.add(new RequestTransformTestPanel(ui, () -> {
          RequestTransform draft = form.read();
          if (draft == null) tabs.setSelectedComponent(scroll);
          return draft;
        }), BorderLayout.CENTER);
      }
    });
    dialog.add(tabs, BorderLayout.CENTER);
    JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    JButton cancel = StyledButton.neutral("Cancel"), save = StyledButton.neutral("Save");
    cancel.setName("router.transformCancel");
    save.setName("router.transformSave");
    cancel.addActionListener(e -> dialog.dispose());
    save.addActionListener(e -> {
      RequestTransform edited = form.read();
      if (edited == null) {
        tabs.setSelectedComponent(scroll);
        return;
      }
      if (adding) {
        rules.add(edited);
        int row = rules.size() - 1;
        model.fireTableRowsInserted(row, row);
        selectRow(row);
      } else {
        rules.set(index, edited);
        model.fireTableRowsUpdated(index, index);
        selectRow(index);
      }
      dialog.dispose();
    });
    footer.add(cancel);
    footer.add(save);
    dialog.add(footer, BorderLayout.SOUTH);
    dialog.getRootPane().setDefaultButton(save);
    dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(),
        KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    dialog.pack();
    GraphicsConfiguration screen = getGraphicsConfiguration();
    Rectangle bounds = screen == null ? GraphicsEnvironment.getLocalGraphicsEnvironment()
        .getMaximumWindowBounds() : screen.getBounds();
    dialog.setSize(Math.min(Math.max(dialog.getWidth(), 740), bounds.width - 40),
        Math.min(Math.max(dialog.getHeight(), 420), bounds.height - 60));
    dialog.setLocationRelativeTo(this);
    openEditor = dialog;
    try {
      dialog.setVisible(true);
    } finally {
      openEditor = null;
    }
  }

  private static final class RuleForm {
    final UUID id;
    final JPanel panel = new JPanel(new BorderLayout(0, 8));
    final JCheckBox enabled = new JCheckBox("On");
    final JTextField name = new JTextField(32);
    final JLabel nameError = errorLabel();
    final JPanel conditions = new JPanel();
    final List<ConditionRow> conditionRows = new ArrayList<>();
    final JPanel actionGrid = new JPanel(new GridBagLayout());
    final List<ActionRow> actionRows = new ArrayList<>();

    RuleForm(RequestTransform transform) {
      id = transform.id();
      panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
      JPanel top = new JPanel(new BorderLayout(6, 0));
      JLabel nameLabel = new JLabel("Name");
      nameLabel.setLabelFor(name);
      top.add(nameLabel, BorderLayout.WEST);
      name.setName("router.transformName");
      name.setText(transform.name());
      top.add(name, BorderLayout.CENTER);
      enabled.setSelected(transform.enabled());
      top.add(enabled, BorderLayout.EAST);
      top.add(nameError, BorderLayout.SOUTH);
      panel.add(top, BorderLayout.NORTH);

      JPanel body = new JPanel();
      body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
      conditions.setLayout(new BoxLayout(conditions, BoxLayout.Y_AXIS));
      for (RequestTransform.Condition condition : transform.conditions())
        conditionRows.add(new ConditionRow(condition));
      JPanel conditionsHead = new JPanel(new BorderLayout());
      conditionsHead.add(new JLabel("Conditions (AND)"), BorderLayout.WEST);
      JButton addCondition = StyledButton.neutral("+ Condition");
      addCondition.setName("router.transformConditionAdd");
      addCondition.addActionListener(e -> {
        if (conditionRows.size() >= 32) {
          JOptionPane.showMessageDialog(panel, "A rule allows at most 32 conditions.");
          return;
        }
        conditionRows.add(new ConditionRow(new RequestTransform.Condition(
            RequestTransform.Field.PATH, "", RequestTransform.Operator.EXISTS, "", false)));
        renderConditions();
      });
      conditionsHead.add(addCondition, BorderLayout.EAST);
      body.add(conditionsHead);
      body.add(horizontalFields(conditions));
      renderConditions();

      JPanel actionSection = new JPanel(new BorderLayout(0, 3));
      actionSection.setBorder(BorderFactory.createTitledBorder("Replace request · top to bottom"));
      JButton addReplace = StyledButton.neutral("+ Add replace");
      addReplace.addActionListener(e -> {
        if (actionRows.size() >= 32) {
          JOptionPane.showMessageDialog(panel, "A rule allows at most 32 Replace actions.");
          return;
        }
        actionRows.add(new ActionRow(new RequestTransform.Action(
            RequestTransform.Field.PATH, "", RequestTransform.Mode.SET, "", "/")));
        renderActions();
      });
      JPanel actionHead = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
      actionHead.add(addReplace);
      actionSection.add(actionHead, BorderLayout.NORTH);
      actionSection.add(horizontalFields(actionGrid), BorderLayout.CENTER);
      for (RequestTransform.Action action : transform.actions())
        actionRows.add(new ActionRow(action));
      renderActions();
      body.add(actionSection);
      JPanel fields = new JPanel(new BorderLayout());
      fields.add(body, BorderLayout.NORTH);
      panel.add(fields, BorderLayout.CENTER);
    }

    void renderActions() {
      actionGrid.removeAll();
      addCell(actionGrid, new JLabel("Field"), 0, 0, 0);
      JLabel keyLabel = new JLabel("Name (header/query)");
      keyLabel.setToolTipText("Only used for HEADER or QUERY_PARAM.");
      addCell(actionGrid, keyLabel, 1, 0, 0);
      addCell(actionGrid, new JLabel("Mode"), 2, 0, 0);
      addCell(actionGrid, new JLabel("Find"), 3, 0, 0);
      addCell(actionGrid, new JLabel("Replace with"), 4, 0, 0);
      for (int i = 0; i < actionRows.size(); i++) {
        ActionRow row = actionRows.get(i);
        int y = 2 * i + 1;
        addCell(actionGrid, row.field, 0, y, 1);
        addCell(actionGrid, row.key, 1, y, 1);
        addCell(actionGrid, row.mode, 2, y, 1);
        addCell(actionGrid, row.find, 3, y, 2);
        addCell(actionGrid, row.replace, 4, y, 2);
        addCell(actionGrid, row.buttons, 5, y, 0);
        addRowError(actionGrid, row.error, y + 1);
      }
      actionGrid.revalidate();
      actionGrid.repaint();
    }

    void moveAction(ActionRow row, int direction) {
      int index = actionRows.indexOf(row), next = index + direction;
      if (next < 0 || next >= actionRows.size()) return;
      Collections.swap(actionRows, index, next);
      renderActions();
    }

    void renderConditions() {
      conditions.removeAll();
      if (conditionRows.isEmpty()) {
        JLabel all = new JLabel("All requests that match this route");
        all.setAlignmentX(Component.LEFT_ALIGNMENT);
        conditions.add(all);
      }
      for (ConditionRow row : conditionRows) conditions.add(row.panel);
      conditions.revalidate();
      conditions.repaint();
    }

    RequestTransform read() {
      nameError.setText(null);
      nameError.setVisible(false);
      String ruleName = name.getText().trim();
      boolean valid = !ruleName.isEmpty() && ruleName.length() <= 128;
      if (!valid) showError(nameError, "Enter a rule name of 1 to 128 characters.");

      List<RequestTransform.Condition> matches = new ArrayList<>();
      for (ConditionRow row : conditionRows) {
        row.error.setVisible(false);
        try {
          matches.add(row.read());
        } catch (IllegalArgumentException e) {
          showError(row.error, validationMessage(e));
          valid = false;
        }
      }
      List<RequestTransform.Action> replacements = new ArrayList<>();
      for (ActionRow row : actionRows) {
        row.error.setVisible(false);
        try {
          replacements.add(row.read());
        } catch (IllegalArgumentException e) {
          showError(row.error, validationMessage(e));
          valid = false;
        }
      }
      return valid ? new RequestTransform(id, enabled.isSelected(), ruleName, matches, replacements) : null;
    }

    final class ActionRow {
      final JComboBox<RequestTransform.Field> field = new JComboBox<>(new RequestTransform.Field[] {
          RequestTransform.Field.PATH, RequestTransform.Field.METHOD,
          RequestTransform.Field.HEADER, RequestTransform.Field.QUERY_PARAM,
          RequestTransform.Field.BODY });
      final JTextField key = new JTextField();
      final JComboBox<RequestTransform.Mode> mode =
          new JComboBox<>(RequestTransform.Mode.values());
      final JTextField find = new JTextField(), replace = new JTextField();
      final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
      final JLabel error = errorLabel();

      ActionRow(RequestTransform.Action action) {
        field.setSelectedItem(action.field());
        key.setText(action.key());
        key.setToolTipText("Only used for HEADER or QUERY_PARAM; enter the name.");
        mode.setSelectedItem(action.mode());
        installModeTooltips(mode);
        find.setText(action.find());
        replace.setText(action.replacement());
        JButton up = button("↑", "Move replace up");
        JButton down = button("↓", "Move replace down");
        JButton remove = button("×", "Remove replace");
        up.addActionListener(e -> moveAction(this, -1));
        down.addActionListener(e -> moveAction(this, 1));
        remove.addActionListener(e -> {
          if (actionRows.size() <= 1) {
            JOptionPane.showMessageDialog(panel, "A rule needs at least one Replace.");
            return;
          }
          actionRows.remove(this);
          renderActions();
        });
        buttons.add(up); buttons.add(down); buttons.add(remove);
        field.addActionListener(e -> updateControls());
        mode.addActionListener(e -> updateControls());
        updateControls();
      }

      void updateControls() {
        RequestTransform.Field selectedField = (RequestTransform.Field) field.getSelectedItem();
        RequestTransform.Mode selectedMode = (RequestTransform.Mode) mode.getSelectedItem();
        key.setEnabled(selectedField == RequestTransform.Field.HEADER
            || selectedField == RequestTransform.Field.QUERY_PARAM);
        find.setEnabled(selectedMode != RequestTransform.Mode.SET
            && selectedMode != RequestTransform.Mode.REMOVE);
        replace.setEnabled(selectedMode != RequestTransform.Mode.REMOVE);
      }

      RequestTransform.Action read() {
        return new RequestTransform.Action((RequestTransform.Field) field.getSelectedItem(),
            key.isEnabled() ? key.getText() : "",
            (RequestTransform.Mode) mode.getSelectedItem(), find.getText(), replace.getText());
      }
    }

    final class ConditionRow {
      final JPanel panel = new JPanel(new GridBagLayout());
      final JLabel error = errorLabel();
      final JCheckBox not = new JCheckBox("NOT");
      final JComboBox<RequestTransform.Field> field =
          new JComboBox<>(RequestTransform.Field.values());
      final JTextField key = new JTextField(), value = new JTextField();
      final JComboBox<RequestTransform.Operator> operator =
          new JComboBox<>(RequestTransform.Operator.values());

      ConditionRow(RequestTransform.Condition condition) {
        not.setSelected(condition.negate());
        field.setSelectedItem(condition.field());
        key.setText(condition.key());
        operator.setSelectedItem(condition.operator());
        value.setText(condition.value());
        addCell(panel, not, 0, 0, 0);
        addCell(panel, field, 1, 0, 1);
        addCell(panel, key, 2, 0, 1);
        addCell(panel, operator, 3, 0, 1);
        addCell(panel, value, 4, 0, 3);
        JButton remove = button("×", "Remove condition");
        remove.addActionListener(e -> { conditionRows.remove(this); renderConditions(); });
        addCell(panel, remove, 5, 0, 0);
        addRowError(panel, error, 1);
        field.addActionListener(e -> key.setEnabled(field.getSelectedItem()
            == RequestTransform.Field.HEADER
            || field.getSelectedItem() == RequestTransform.Field.QUERY_PARAM));
        key.setEnabled(condition.field() == RequestTransform.Field.HEADER
            || condition.field() == RequestTransform.Field.QUERY_PARAM);
      }

      RequestTransform.Condition read() {
        return new RequestTransform.Condition((RequestTransform.Field) field.getSelectedItem(),
            key.getText(), (RequestTransform.Operator) operator.getSelectedItem(),
            value.getText(), not.isSelected());
      }
    }
  }

  private static JLabel errorLabel() {
    JLabel label = UiTheme.noHtml(new JLabel());
    label.setForeground(UiTheme.pick(new Color(0xB42318), new Color(0xF87171)));
    label.setVisible(false);
    return label;
  }

  private static String validationMessage(IllegalArgumentException error) {
    return error instanceof java.util.regex.PatternSyntaxException regex
        ? "Invalid regex: " + regex.getDescription() : error.getMessage();
  }

  private static void showError(JLabel label, String message) {
    label.setText(message);
    label.setVisible(true);
  }

  private static void addRowError(JPanel panel, JLabel error, int row) {
    GridBagConstraints c = new GridBagConstraints();
    c.gridx = 0;
    c.gridy = row;
    c.gridwidth = GridBagConstraints.REMAINDER;
    c.fill = GridBagConstraints.HORIZONTAL;
    c.insets = new Insets(0, 3, 2, 3);
    panel.add(error, c);
  }

  private static void addCell(JPanel panel, JComponent component, int x, int y, double weight) {
    GridBagConstraints c = new GridBagConstraints();
    c.gridx = x; c.gridy = y; c.weightx = weight; c.fill = GridBagConstraints.HORIZONTAL;
    c.insets = new Insets(2, 3, 2, 3);
    panel.add(component, c);
  }
}
