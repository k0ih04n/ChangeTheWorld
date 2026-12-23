package changetheworld;

import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.plaf.basic.BasicComboPopup;

/** Editor for ordered request-only match and replace actions in one route. EDT only. */
final class RequestTransformPanel extends JPanel implements Scrollable {
  private final JPanel list = new JPanel();
  private final List<Row> rows = new ArrayList<>();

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

  RequestTransformPanel() {
    super(new BorderLayout(0, 6));
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    JPanel head = new JPanel(new BorderLayout());
    head.add(new JLabel("Request Match & Replace · top to bottom"), BorderLayout.CENTER);
    setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
    JButton add = changetheworld.ui.StyledButton.neutral("+ Add rule");
    add.setName("router.transformAdd");
    add.addActionListener(e -> {
      rows.add(new Row(new RequestTransform(UUID.randomUUID(), false, "New transform",
          List.of(), new RequestTransform.Action(RequestTransform.Field.PATH, "",
              RequestTransform.Mode.SET, "", "/"))));
      refresh();
    });
    head.add(add, BorderLayout.EAST);
    add(head, BorderLayout.NORTH);
    // Keep rule cards at their natural height; BoxLayout otherwise stretches their buttons.
    JPanel listPage = new JPanel(new BorderLayout());
    listPage.add(list, BorderLayout.NORTH);
    add(listPage, BorderLayout.CENTER);
  }

  @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
  @Override public boolean getScrollableTracksViewportWidth() { return true; }
  @Override public boolean getScrollableTracksViewportHeight() { return false; }
  @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 16; }
  @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
    return Math.max(16, (orientation == SwingConstants.VERTICAL ? visible.height : visible.width) - 16);
  }

  /** Wide condition/action fields scroll independently, keeping card controls in view. */
  private static JScrollPane horizontalFields(JComponent fields) {
    JScrollPane scroll = new JScrollPane(fields, ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED) {
      @Override public Dimension getPreferredSize() {
        Dimension content = fields.getPreferredSize();
        return new Dimension(content.width, content.height + getHorizontalScrollBar().getPreferredSize().height);
      }
    };
    scroll.setMinimumSize(new Dimension(0, 0));
    scroll.setBorder(null);
    return scroll;
  }

  void setTransforms(List<RequestTransform> transforms) {
    rows.clear();
    for (RequestTransform transform : transforms) rows.add(new Row(transform));
    refresh();
  }

  List<RequestTransform> transforms() {
    List<RequestTransform> result = new ArrayList<>();
    for (Row row : rows) result.add(row.read());
    return List.copyOf(result);
  }

  private void refresh() {
    list.removeAll();
    for (int i = 0; i < rows.size(); i++) {
      Row row = rows.get(i);
      row.number.setText((i + 1) + ".");
      list.add(row.panel);
      list.add(Box.createVerticalStrut(6));
    }
    revalidate();
    repaint();
  }

  private void move(Row row, int direction) {
    int index = rows.indexOf(row), next = index + direction;
    if (next < 0 || next >= rows.size()) return;
    Collections.swap(rows, index, next);
    refresh();
  }

  private final class Row {
    final UUID id;
    final JPanel panel = new JPanel(new BorderLayout(0, 5));
    final JLabel number = new JLabel();
    final JCheckBox enabled = new JCheckBox("On");
    final JTextField name = new JTextField();
    final JPanel conditions = new JPanel();
    final List<ConditionRow> conditionRows = new ArrayList<>();
    final JPanel actionGrid = new JPanel(new GridBagLayout());
    final List<ActionRow> actionRows = new ArrayList<>();

    Row(RequestTransform transform) {
      id = transform.id();
      panel.setMinimumSize(new Dimension(0, 0));
      panel.setBorder(BorderFactory.createEtchedBorder());
      JPanel top = new JPanel(new BorderLayout(5, 0));
      JPanel first = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2));
      first.add(number);
      enabled.setSelected(transform.enabled());
      first.add(enabled);
      top.add(first, BorderLayout.WEST);
      name.setText(transform.name());
      top.add(name, BorderLayout.CENTER);
      JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 1));
      JButton up = new JButton("↑"), down = new JButton("↓"), remove = new JButton("×");
      up.setToolTipText("Move up"); down.setToolTipText("Move down");
      remove.setToolTipText("Remove rule");
      up.addActionListener(e -> move(this, -1));
      down.addActionListener(e -> move(this, 1));
      remove.addActionListener(e -> { rows.remove(this); refresh(); });
      actions.add(up); actions.add(down); actions.add(remove);
      top.add(actions, BorderLayout.EAST);
      panel.add(top, BorderLayout.NORTH);

      JPanel body = new JPanel();
      body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
      conditions.setLayout(new BoxLayout(conditions, BoxLayout.Y_AXIS));
      for (RequestTransform.Condition condition : transform.conditions())
        conditionRows.add(new ConditionRow(condition));
      JPanel conditionsHead = new JPanel(new BorderLayout());
      conditionsHead.add(new JLabel("Conditions (AND)"), BorderLayout.WEST);
      JButton addCondition = changetheworld.ui.StyledButton.neutral("+ Condition");
      addCondition.setName("router.transformConditionAdd");
      addCondition.addActionListener(e -> {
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
      JButton addReplace = changetheworld.ui.StyledButton.neutral("+ Add replace");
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
      panel.add(body, BorderLayout.CENTER);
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
        int y = i + 1;
        addCell(actionGrid, row.field, 0, y, 1);
        addCell(actionGrid, row.key, 1, y, 1);
        addCell(actionGrid, row.mode, 2, y, 1);
        addCell(actionGrid, row.find, 3, y, 2);
        addCell(actionGrid, row.replace, 4, y, 2);
        addCell(actionGrid, row.buttons, 5, y, 0);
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
      for (ConditionRow row : conditionRows) conditions.add(row.panel);
      conditions.revalidate();
      conditions.repaint();
    }

    RequestTransform read() {
      List<RequestTransform.Condition> conditions = conditionRows.stream()
          .map(ConditionRow::read).toList();
      return new RequestTransform(id, enabled.isSelected(), name.getText(), conditions,
          actionRows.stream().map(ActionRow::read).toList());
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

      ActionRow(RequestTransform.Action action) {
        field.setSelectedItem(action.field());
        key.setText(action.key());
        key.setToolTipText("Only used for HEADER or QUERY_PARAM; enter the name.");
        mode.setSelectedItem(action.mode());
        installModeTooltips(mode);
        find.setText(action.find());
        replace.setText(action.replacement());
        JButton up = new JButton("↑"), down = new JButton("↓"), remove = new JButton("×");
        up.setToolTipText("Move replace up");
        down.setToolTipText("Move replace down");
        remove.setToolTipText("Remove replace");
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
        JButton remove = new JButton("×");
        remove.setToolTipText("Remove condition");
        remove.addActionListener(e -> { conditionRows.remove(this); renderConditions(); });
        addCell(panel, remove, 5, 0, 0);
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

  private static void addCell(JPanel panel, JComponent component, int x, int y, double weight) {
    GridBagConstraints c = new GridBagConstraints();
    c.gridx = x; c.gridy = y; c.weightx = weight; c.fill = GridBagConstraints.HORIZONTAL;
    c.insets = new Insets(2, 3, 2, 3);
    panel.add(component, c);
  }
}
