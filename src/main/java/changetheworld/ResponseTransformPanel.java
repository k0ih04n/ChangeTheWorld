package changetheworld;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.UserInterface;
import burp.api.montoya.ui.editor.EditorOptions;
import changetheworld.ResponseTransform.Field;
import changetheworld.ResponseTransform.Operator;
import changetheworld.ResponseTransform.Source;
import changetheworld.RequestTransform.Mode;
import changetheworld.ui.StyledButton;
import changetheworld.ui.TableStyle;
import changetheworld.ui.UiTheme;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellEditor;

final class ResponseTransformPanel extends JPanel {
  private final UserInterface ui;
  private final Runnable changed;
  private final List<ResponseTransform> rules = new ArrayList<>();
  private final Model model = new Model();
  private final JTable table = UiTheme.noHtml(new JTable(model) {
    @Override public void setRowHeight(int height) {
      super.setRowHeight(Math.max(height, 36));
    }

    @Override public String getToolTipText(MouseEvent event) {
      int row = rowAtPoint(event.getPoint());
      if (row < 0) return null;
      return switch (columnAtPoint(event.getPoint())) {
        case 3 -> rules.get(row).conditions().isEmpty() ? "All matching upstream responses"
            : "Conditions: " + String.join(" AND ",
                rules.get(row).conditions().stream().map(ResponseTransformPanel::describe).toList());
        case 4 -> String.join("; ", rules.get(row).actions().stream()
            .map(a -> a.field() + " · " + a.mode() + (a.key().isEmpty() ? "" : " · " + a.key())).toList());
        default -> null;
      };
    }
  });

  ResponseTransformPanel(UserInterface ui, Runnable changed) {
    super(new BorderLayout(5, 6));
    this.ui = ui;
    this.changed = changed;
    setBorder(BorderFactory.createEmptyBorder(6, 4, 4, 4));
    JPanel header = new JPanel(new BorderLayout());
    JLabel heading = new JLabel("Response Match & Replace · top to bottom");
    heading.setToolTipText("Body rules support UTF-8 text with identity, gzip or deflate encoding. "
        + "Unreadable bodies never match, including NOT conditions.");
    header.add(heading, BorderLayout.WEST);
    JButton add = StyledButton.neutral("+ Add rule");
    add.addActionListener(e -> edit(-1));
    header.add(add, BorderLayout.EAST);
    add(header, BorderLayout.NORTH);
    table.setName("mock.responseTransformTable");
    TableStyle.apply(table);
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.getTableHeader().setReorderingAllowed(false);
    table.setToolTipText("");
    var order = table.getColumnModel().getColumn(0);
    order.setMinWidth(32);
    order.setMaxWidth(32);
    var toggle = table.getColumnModel().getColumn(1);
    toggle.setMinWidth(38);
    toggle.setMaxWidth(38);
    var actions = table.getColumnModel().getColumn(5);
    Buttons renderer = new Buttons();
    actions.setMinWidth(renderer.getPreferredSize().width);
    actions.setPreferredWidth(renderer.getPreferredSize().width + 4);
    actions.setMaxWidth(renderer.getPreferredSize().width + 16);
    actions.setCellRenderer((t, value, selected, focus, row, column) -> {
      renderer.setRow(row, selected);
      return renderer;
    });
    actions.setCellEditor(new ButtonsEditor());
    table.addMouseListener(new MouseAdapter() {
      @Override public void mouseClicked(MouseEvent event) {
        int row = table.rowAtPoint(event.getPoint());
        int column = table.columnAtPoint(event.getPoint());
        if (event.getClickCount() == 2 && row >= 0 && column >= 2 && column <= 4) edit(row);
      }
    });
    add(new JScrollPane(table), BorderLayout.CENTER);
  }

  void setRules(List<ResponseTransform> values) {
    if (table.isEditing()) table.getCellEditor().cancelCellEditing();
    rules.clear();
    rules.addAll(values);
    model.fireTableDataChanged();
  }

  List<ResponseTransform> rules() { return List.copyOf(rules); }

  private static String describe(ResponseTransform.Condition condition) {
    return (condition.negate() ? "NOT " : "") + condition.source() + " " + condition.field()
        + (condition.key().isEmpty() ? "" : " " + condition.key()) + " " + condition.operator()
        + (condition.operator() == Operator.EXISTS ? "" : " " + condition.value());
  }

  private final class Model extends AbstractTableModel {
    private static final String[] TITLES = {"#", "On", "Name", "Conditions", "Replace", "Actions"};

    @Override public int getRowCount() { return rules.size(); }
    @Override public int getColumnCount() { return TITLES.length; }
    @Override public String getColumnName(int column) { return TITLES[column]; }
    @Override public Class<?> getColumnClass(int column) {
      return column == 1 ? Boolean.class : String.class;
    }
    @Override public boolean isCellEditable(int row, int column) {
      return column == 1 || column == 5;
    }
    @Override public Object getValueAt(int row, int column) {
      ResponseTransform rule = rules.get(row);
      var first = rule.actions().getFirst();
      return switch (column) {
        case 0 -> Integer.toString(row + 1);
        case 1 -> rule.enabled();
        case 2 -> rule.name();
        case 3 -> switch (rule.conditions().size()) {
          case 0 -> "All upstream responses";
          case 1 -> describe(rule.conditions().getFirst());
          default -> rule.conditions().size() + " conditions";
        };
        case 4 -> first.field() + " · " + first.mode()
            + (rule.actions().size() > 1 ? " +" + (rule.actions().size() - 1) : "");
        default -> "";
      };
    }
    @Override public void setValueAt(Object value, int row, int column) {
      if (column != 1) return;
      ResponseTransform rule = rules.get(row);
      rules.set(row, new ResponseTransform(rule.name(), Boolean.TRUE.equals(value),
          rule.conditions(), rule.actions()));
      fireTableCellUpdated(row, column);
      changed.run();
    }
  }

  private static JButton button(String text, String tooltip) {
    JButton button = new JButton(text);
    button.setMargin(new Insets(2, 5, 2, 5));
    button.setToolTipText(tooltip);
    button.getAccessibleContext().setAccessibleName(tooltip);
    return button;
  }

  private final class Buttons extends JPanel {
    final JButton edit = button("✎", "Edit rule");
    final JButton up = button("↑", "Move rule up");
    final JButton down = button("↓", "Move rule down");
    final JButton remove = button("×", "Remove rule");

    Buttons() {
      super(new GridBagLayout());
      GridBagConstraints cell = new GridBagConstraints();
      cell.insets = new Insets(0, 1, 0, 1);
      for (JButton button : List.of(edit, up, down, remove)) add(button, cell);
    }

    void setRow(int row, boolean selected) {
      up.setEnabled(row > 0);
      down.setEnabled(row + 1 < rules.size());
      setBackground(selected ? table.getSelectionBackground() : table.getBackground());
    }
  }

  private final class ButtonsEditor extends AbstractCellEditor implements TableCellEditor {
    private final Buttons buttons = new Buttons();
    private int row;

    ButtonsEditor() {
      buttons.edit.addActionListener(e -> { stopCellEditing(); edit(row); });
      buttons.up.addActionListener(e -> move(-1));
      buttons.down.addActionListener(e -> move(1));
      buttons.remove.addActionListener(e -> {
        stopCellEditing();
        rules.remove(row);
        update(Math.min(row, rules.size() - 1));
      });
    }

    private void move(int direction) {
      stopCellEditing();
      int next = row + direction;
      if (next >= 0 && next < rules.size()) {
        Collections.swap(rules, row, next);
        update(next);
      }
    }

    @Override public Component getTableCellEditorComponent(
        JTable table, Object value, boolean selected, int row, int column) {
      this.row = row;
      buttons.setRow(row, true);
      return buttons;
    }

    @Override public Object getCellEditorValue() { return ""; }
  }

  private void update(int row) {
    model.fireTableDataChanged();
    if (row >= 0) table.setRowSelectionInterval(row, row);
    changed.run();
  }

  private void edit(int index) {
    if (index < 0 && rules.size() >= 32) {
      JOptionPane.showMessageDialog(this, "A Mock rule allows at most 32 response rules.");
      return;
    }
    ResponseTransform current = index < 0 ? new ResponseTransform("New response rule", false,
        List.of(), List.of(new ResponseTransform.Action(Field.HEADER, "Cache-Control",
            Mode.SET, "", "no-store"))) : rules.get(index);
    Form form = new Form(current);
    JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this),
        index < 0 ? "Add response rule" : "Edit response rule", Dialog.ModalityType.APPLICATION_MODAL);
    dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
    JTabbedPane tabs = new JTabbedPane();
    JScrollPane settings = new JScrollPane(form);
    JPanel test = new JPanel(new BorderLayout());
    tabs.addTab("Rule", settings);
    tabs.addTab("Test", test);
    tabs.addChangeListener(e -> {
      if (tabs.getSelectedComponent() == test && test.getComponentCount() == 0)
        test.add(previewPanel(form), BorderLayout.CENTER);
    });
    dialog.add(tabs, BorderLayout.CENTER);
    JButton cancel = StyledButton.neutral("Cancel"), save = StyledButton.primary("Save");
    JLabel error = UiTheme.noHtml(new JLabel());
    JPanel footer = new JPanel(new BorderLayout());
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    buttons.add(cancel);
    buttons.add(save);
    footer.add(error, BorderLayout.CENTER);
    footer.add(buttons, BorderLayout.EAST);
    dialog.add(footer, BorderLayout.SOUTH);
    cancel.addActionListener(e -> dialog.dispose());
    save.addActionListener(e -> {
      try {
        ResponseTransform rule = form.read();
        if (index < 0) rules.add(rule);
        else rules.set(index, rule);
        update(index < 0 ? rules.size() - 1 : index);
        dialog.dispose();
      } catch (IllegalArgumentException errorInRule) {
        error.setText("  " + errorInRule.getMessage());
        tabs.setSelectedComponent(settings);
      }
    });
    dialog.getRootPane().setDefaultButton(save);
    dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke("ESCAPE"),
        JComponent.WHEN_IN_FOCUSED_WINDOW);
    Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
    dialog.setSize(Math.min(930, screen.width), Math.min(580, screen.height));
    dialog.setLocationRelativeTo(this);
    dialog.setVisible(true);
  }

  private final class Form extends JPanel {
    final JTextField name = new JTextField();
    final JCheckBox on = new JCheckBox("On");
    final JPanel conditionGrid = new JPanel(new GridBagLayout());
    final JPanel actionGrid = new JPanel(new GridBagLayout());
    final List<ConditionRow> conditions = new ArrayList<>();
    final List<ActionRow> actions = new ArrayList<>();

    Form(ResponseTransform rule) {
      super(new BorderLayout(0, 8));
      setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
      JPanel title = new JPanel(new BorderLayout(6, 0));
      title.add(new JLabel("Name"), BorderLayout.WEST);
      name.setText(rule.name());
      title.add(name, BorderLayout.CENTER);
      on.setSelected(rule.enabled());
      title.add(on, BorderLayout.EAST);
      add(title, BorderLayout.NORTH);
      for (var condition : rule.conditions()) conditions.add(new ConditionRow(condition));
      for (var action : rule.actions()) actions.add(new ActionRow(action));
      JPanel sections = new JPanel();
      sections.setLayout(new BoxLayout(sections, BoxLayout.Y_AXIS));
      sections.add(section("Conditions (AND)", "+ Condition", conditionGrid, () -> {
        if (conditions.size() < 32) {
          conditions.add(new ConditionRow(new ResponseTransform.Condition(Source.RESPONSE, Field.STATUS,
              "", Operator.EQUALS, "200", false)));
          render();
        }
      }));
      sections.add(section("Replace response · top to bottom", "+ Add replace", actionGrid, () -> {
        if (actions.size() < 32) {
          actions.add(new ActionRow(new ResponseTransform.Action(Field.BODY, "", Mode.LITERAL, "old", "new")));
          render();
        }
      }));
      JPanel body = new JPanel(new BorderLayout());
      body.add(sections, BorderLayout.NORTH);
      add(body, BorderLayout.CENTER);
      render();
    }

    private JPanel section(String title, String label, JPanel grid, Runnable action) {
      JPanel panel = new JPanel(new BorderLayout(0, 4));
      panel.setBorder(BorderFactory.createTitledBorder(title));
      JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
      JButton add = StyledButton.neutral(label);
      add.addActionListener(e -> action.run());
      toolbar.add(add);
      panel.add(toolbar, BorderLayout.NORTH);
      panel.add(grid, BorderLayout.CENTER);
      return panel;
    }

    private void render() {
      conditionGrid.removeAll();
      if (conditions.isEmpty())
        conditionGrid.add(new JLabel("All matching upstream responses"));
      else {
        headings(conditionGrid, "NOT", "Source", "Field", "Name", "Operator", "Value");
        for (int i = 0; i < conditions.size(); i++) {
          ConditionRow row = conditions.get(i);
          cells(conditionGrid, i + 1, row.not, row.source, row.field, row.key,
              row.operator, row.value, row.remove);
        }
      }
      actionGrid.removeAll();
      headings(actionGrid, "Field", "Name", "Mode", "Find", "Replace with");
      for (int i = 0; i < actions.size(); i++) {
        ActionRow row = actions.get(i);
        row.up.setEnabled(i > 0);
        row.down.setEnabled(i + 1 < actions.size());
        row.remove.setEnabled(actions.size() > 1);
        cells(actionGrid, i + 1, row.field, row.key, row.mode, row.find, row.value, row.buttons);
      }
      revalidate();
      repaint();
    }

    ResponseTransform read() {
      return new ResponseTransform(name.getText(), on.isSelected(),
          conditions.stream().map(ConditionRow::read).toList(),
          actions.stream().map(ActionRow::read).toList());
    }

    private final class ConditionRow {
      final JCheckBox not = new JCheckBox();
      final JComboBox<Source> source = new JComboBox<>(Source.values());
      final JComboBox<Field> field = new JComboBox<>();
      final JTextField key = new JTextField(8), value = new JTextField(12);
      final JComboBox<Operator> operator = new JComboBox<>(Operator.values());
      final JButton remove = button("×", "Remove condition");

      ConditionRow(ResponseTransform.Condition condition) {
        not.setSelected(condition.negate());
        source.setSelectedItem(condition.source());
        updateFields(condition.field());
        key.setText(condition.key());
        operator.setSelectedItem(condition.operator());
        value.setText(condition.value());
        source.addActionListener(e -> updateFields((Field) field.getSelectedItem()));
        field.addActionListener(e -> updateControls());
        operator.addActionListener(e -> updateControls());
        remove.addActionListener(e -> { conditions.remove(this); render(); });
        updateControls();
      }

      private void updateFields(Field selection) {
        Field[] fields = source.getSelectedItem() == Source.RESPONSE
            ? new Field[] {Field.STATUS, Field.HEADER, Field.BODY}
            : new Field[] {Field.HOST, Field.PATH, Field.METHOD, Field.PROTOCOL, Field.PORT,
                Field.QUERY_PARAM, Field.HEADER, Field.BODY};
        field.setModel(new DefaultComboBoxModel<>(fields));
        if (List.of(fields).contains(selection)) field.setSelectedItem(selection);
        updateControls();
      }

      private void updateControls() {
        key.setEnabled(field.getSelectedItem() == Field.HEADER || field.getSelectedItem() == Field.QUERY_PARAM);
        value.setEnabled(operator.getSelectedItem() != Operator.EXISTS);
      }

      ResponseTransform.Condition read() {
        return new ResponseTransform.Condition((Source) source.getSelectedItem(), (Field) field.getSelectedItem(),
            key.isEnabled() ? key.getText() : "", (Operator) operator.getSelectedItem(),
            value.isEnabled() ? value.getText() : "", not.isSelected());
      }
    }

    private final class ActionRow {
      final JComboBox<Field> field = new JComboBox<>(new Field[] {Field.HEADER, Field.BODY, Field.STATUS});
      final JComboBox<Mode> mode = new JComboBox<>();
      final JTextField key = new JTextField(10), find = new JTextField(10), value = new JTextField(14);
      final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
      final JButton up = button("↑", "Move replace up"), down = button("↓", "Move replace down");
      final JButton remove = button("×", "Remove replace");

      ActionRow(ResponseTransform.Action action) {
        field.setSelectedItem(action.field());
        updateModes(action.mode());
        key.setText(action.key());
        find.setText(action.find());
        value.setText(action.replacement());
        field.addActionListener(e -> updateModes((Mode) mode.getSelectedItem()));
        mode.addActionListener(e -> updateControls());
        up.addActionListener(e -> move(-1));
        down.addActionListener(e -> move(1));
        remove.addActionListener(e -> { actions.remove(this); render(); });
        buttons.add(up);
        buttons.add(down);
        buttons.add(remove);
        updateControls();
      }

      private void move(int offset) {
        int i = actions.indexOf(this);
        Collections.swap(actions, i, i + offset);
        render();
      }

      private void updateModes(Mode selection) {
        Mode[] modes = field.getSelectedItem() == Field.STATUS ? new Mode[] {Mode.SET} : Mode.values();
        mode.setModel(new DefaultComboBoxModel<>(modes));
        if (List.of(modes).contains(selection)) mode.setSelectedItem(selection);
        updateControls();
      }

      private void updateControls() {
        key.setEnabled(field.getSelectedItem() == Field.HEADER);
        find.setEnabled(mode.getSelectedItem() != Mode.SET && mode.getSelectedItem() != Mode.REMOVE);
        value.setEnabled(mode.getSelectedItem() != Mode.REMOVE);
      }

      ResponseTransform.Action read() {
        return new ResponseTransform.Action((Field) field.getSelectedItem(), key.isEnabled() ? key.getText() : "",
            (Mode) mode.getSelectedItem(), find.isEnabled() ? find.getText() : "",
            value.isEnabled() ? value.getText() : "");
      }
    }
  }

  private JPanel previewPanel(Form form) {
    var request = ui.createHttpRequestEditor();
    var original = ui.createHttpResponseEditor();
    var modified = ui.createHttpResponseEditor(EditorOptions.READ_ONLY);
    request.setRequest(HttpRequest.httpRequest(HttpService.httpService("example.test", 80, false),
        "GET / HTTP/1.1\r\nHost: example.test\r\n\r\n"));
    original.setResponse(HttpResponse.httpResponse(
        "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 3\r\n\r\nold"));

    JPanel panel = new JPanel(new BorderLayout(6, 6));
    JTabbedPane inputs = new JTabbedPane();
    inputs.addTab("Request", request.uiComponent());
    inputs.addTab("Original response", original.uiComponent());
    JPanel right = new JPanel(new BorderLayout(0, 4));
    right.add(new JLabel("Modified response"), BorderLayout.NORTH);
    CardLayout cards = new CardLayout();
    JPanel output = new JPanel(cards);
    output.add(new JLabel("No preview result", SwingConstants.CENTER), "empty");
    output.add(modified.uiComponent(), "result");
    right.add(output, BorderLayout.CENTER);
    inputs.setMinimumSize(new Dimension());
    right.setMinimumSize(new Dimension());
    JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, inputs, right);
    split.setResizeWeight(0.5);
    panel.add(split, BorderLayout.CENTER);
    SwingUtilities.invokeLater(() -> split.setDividerLocation(0.5));

    JComboBox<String> protocol = new JComboBox<>(new String[] {"HTTP", "HTTPS"});
    JButton run = StyledButton.primary("Preview");
    JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
    controls.add(new JLabel("Request protocol"));
    controls.add(protocol);
    controls.add(run);
    panel.add(controls, BorderLayout.NORTH);
    JLabel status = UiTheme.noHtml(new JLabel("No request is sent."));
    panel.add(status, BorderLayout.SOUTH);
    run.addActionListener(e -> {
      cards.show(output, "empty");
      try {
        ResponseTransform draft = form.read();
        HttpRequest input = request.getRequest();
        HttpResponse before = original.getResponse();
        if (input == null || before == null) throw new IllegalArgumentException("Enter a request and response.");
        input = RequestTransformTestPanel.withPreviewService(input, protocol.getSelectedIndex() == 1);
        if (!draft.matches(input, before)) {
          status.setText("No match · conditions were not met.");
          return;
        }
        List<String> skipped = new ArrayList<>();
        HttpResponse result = draft.apply(input, before, skipped::add);
        modified.setResponse(result);
        cards.show(output, "result");
        status.setText((result == before ? "Matched · no changes" : "Matched · response modified")
            + (draft.enabled() ? "" : " · previewed while Off")
            + (skipped.isEmpty() ? "" : " · " + String.join("; ", skipped)));
      } catch (RuntimeException error) {
        status.setText("Preview failed · " + error.getMessage());
      }
    });
    return panel;
  }

  private static void headings(JPanel panel, String... titles) {
    JLabel[] labels = new JLabel[titles.length];
    for (int i = 0; i < titles.length; i++) labels[i] = new JLabel(titles[i]);
    cells(panel, 0, labels);
  }

  private static void cells(JPanel panel, int row, JComponent... components) {
    for (int i = 0; i < components.length; i++) {
      GridBagConstraints cell = new GridBagConstraints();
      cell.gridx = i;
      cell.gridy = row;
      cell.fill = GridBagConstraints.HORIZONTAL;
      cell.insets = new Insets(2, 3, 2, 3);
      if (components[i] instanceof JTextField) cell.weightx = 1;
      panel.add(components[i], cell);
    }
  }
}
