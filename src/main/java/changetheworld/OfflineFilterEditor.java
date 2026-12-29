package changetheworld;

import changetheworld.ui.TableStyle;
import changetheworld.ui.UiLayout;
import changetheworld.ui.UiTheme;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

final class OfflineFilterEditor extends JPanel {
  private final Runnable changed;
  private final RulesModel rules = new RulesModel();
  private final JTable rulesTable = new JTable(rules);
  private final JComboBox<String> combination = new JComboBox<>(new String[] {"All rules (AND)", "Any rule (OR)"});
  private final JCheckBox assets = new JCheckBox("Static assets only");
  private final JCheckBox html = new JCheckBox("Include HTML pages");
  private final List<JComponent> controls;

  OfflineFilterEditor(List<ProxyImport.Rule> initial, boolean matchAny, boolean staticAssets,
      boolean includeHtml, boolean recording, Runnable changed, Consumer<String> status) {
    super(new BorderLayout(0, 5));
    this.changed = changed;
    rulesTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
    rulesTable.getColumnModel().getColumn(0).setMaxWidth(45);
    rulesTable.getColumnModel().getColumn(1).setPreferredWidth(170);
    rulesTable.getColumnModel().getColumn(4).setPreferredWidth(300);
    var fields = java.util.Arrays.stream(ProxyImport.Field.values())
        .filter(field -> !recording || RecordingFilter.FIELDS.contains(field))
        .toArray(ProxyImport.Field[]::new);
    rulesTable.getColumnModel().getColumn(1).setCellEditor(
        new DefaultCellEditor(new JComboBox<>(fields)));
    rulesTable.getColumnModel().getColumn(3).setCellEditor(
        new DefaultCellEditor(new JComboBox<>(MatchCondition.Operator.values())));
    TableStyle.apply(rulesTable);
    rulesTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
      { UiTheme.noHtml(this); }
      @Override public Component getTableCellRendererComponent(JTable table, Object value,
          boolean selected, boolean focus, int row, int column) {
        Object label = value instanceof MatchCondition.Operator op
            ? switch (op) { case EXISTS -> "Exists"; case EQUALS -> "Equals";
              case CONTAINS -> "Contains"; case REGEX -> "Regex"; } : value;
        Component cell = super.getTableCellRendererComponent(table, label, selected, focus, row, column);
        cell.setEnabled(table.isCellEditable(row, column));
        return cell;
      }
    });
    JButton add = new JButton("Add rule"), remove = new JButton("Remove rule");
    add.addActionListener(e -> {
      finishRuleEditing();
      if (rules.rows.size() >= 32) { status.accept("At most 32 filter rules."); return; }
      rules.rows.add(new RuleRow(new ProxyImport.Rule(ProxyImport.Field.RESPONSE_STATUS, "",
          MatchCondition.Operator.EQUALS, "200", false)));
      rules.fireTableDataChanged();
      rulesTable.setRowSelectionInterval(rules.rows.size() - 1, rules.rows.size() - 1);
      changed.run();
    });
    remove.addActionListener(e -> {
      int selected = rulesTable.getSelectedRow();
      if (selected < 0) return;
      int row = rulesTable.convertRowIndexToModel(selected);
      if (rulesTable.isEditing()) rulesTable.getCellEditor().cancelCellEditing();
      rules.rows.remove(row);
      rules.fireTableDataChanged();
      changed.run();
    });
    JComboBox<String> presets = new JComboBox<>(new String[] {
        "Add preset…", "Static assets", "Successful responses (2xx)", "JSON responses", "Non-empty response body"});
    if (recording) presets.removeItem("Non-empty response body");
    presets.addActionListener(e -> {
      int selected = presets.getSelectedIndex();
      if (selected == 0) return;
      finishRuleEditing();
      if (selected == 1) {
        if (!assets.isSelected()) assets.doClick();
      } else if (rules.rows.size() < 32) {
        ProxyImport.Rule rule = switch (selected) {
          case 2 -> new ProxyImport.Rule(ProxyImport.Field.RESPONSE_STATUS, "", MatchCondition.Operator.REGEX, "^2\\d\\d$", false);
          case 3 -> new ProxyImport.Rule(ProxyImport.Field.CONTENT_TYPE, "", MatchCondition.Operator.REGEX, "(?i)application/(?:[a-z0-9.+-]+\\+)?json", false);
          default -> new ProxyImport.Rule(ProxyImport.Field.RESPONSE_BODY, "", MatchCondition.Operator.EXISTS, "", false);
        };
        rules.rows.add(new RuleRow(rule));
        rules.fireTableDataChanged();
        changed.run();
      }
      presets.setSelectedIndex(0);
    });
    add(UiLayout.toolbar(UiLayout.group("Match", combination),
        UiLayout.group("", add, remove, presets)), BorderLayout.NORTH);
    JScrollPane ruleScroll = new JScrollPane(rulesTable);
    ruleScroll.setColumnHeaderView(rulesTable.getTableHeader());
    ruleScroll.setPreferredSize(new Dimension(800, 140));
    add(ruleScroll, BorderLayout.CENTER);
    JLabel help = new JLabel(recording ? "Rules filter future recordings. Static assets narrows the result further."
        : "Name: headers/parameters only. Values are case-sensitive; regex searches (use (?i) for ignore-case). Bodies: first 64 KiB UTF-8.");
    help.setToolTipText("Response body rules decode gzip/deflate. Unsupported encodings or unavailable data do not match, including NOT rules.");
    JPanel filters = new JPanel(new BorderLayout());
    filters.add(UiLayout.toolbar(UiLayout.group("", assets, html)), BorderLayout.NORTH);
    filters.add(help, BorderLayout.CENTER);
    add(filters, BorderLayout.SOUTH);
    assets.setSelected(staticAssets);
    html.setSelected(includeHtml);
    html.setEnabled(staticAssets);
    for (var button : List.of(assets, html)) button.addActionListener(e -> {
      html.setEnabled(assets.isSelected());
      changed.run();
    });
    controls = List.of(rulesTable, combination, add, remove, presets, assets, html);
    initial.forEach(rule -> rules.rows.add(new RuleRow(rule)));
    combination.setSelectedIndex(matchAny ? 1 : 0);

    combination.addActionListener(e -> changed.run());
  }

  JTable table() { return rulesTable; }
  boolean matchAny() { return combination.getSelectedIndex() == 1; }
  boolean staticAssets() { return assets.isSelected(); }
  boolean includeHtml() { return html.isSelected(); }

  List<ProxyImport.Rule> rules() {
    finishRuleEditing();
    return rules.rows.stream().map(RuleRow::rule).toList();
  }

  @Override public void setEnabled(boolean enabled) {
    super.setEnabled(enabled);
    if (controls != null) for (JComponent control : controls) control.setEnabled(enabled);
    if (html != null && assets != null) html.setEnabled(enabled && assets.isSelected());
  }

  void finishRuleEditing() {
    if (rulesTable.isEditing() && !rulesTable.getCellEditor().stopCellEditing())
      throw new IllegalArgumentException("Finish editing the rule first");
  }

  private static final class RuleRow {
    boolean not;
    ProxyImport.Field field;
    String name, value;
    MatchCondition.Operator operator;
    RuleRow(ProxyImport.Rule rule) {
      not = rule.negate(); field = rule.field(); name = rule.name(); operator = rule.operator(); value = rule.value();
    }
    ProxyImport.Rule rule() { return new ProxyImport.Rule(field, name, operator, value, not); }
  }

  private final class RulesModel extends AbstractTableModel {
    final List<RuleRow> rows = new ArrayList<>();
    final String[] columns = {"NOT", "Field", "Name", "Operator", "Value"};
    @Override public int getRowCount() { return rows.size(); }
    @Override public int getColumnCount() { return columns.length; }
    @Override public String getColumnName(int column) { return columns[column]; }
    @Override public Class<?> getColumnClass(int column) { return column == 0 ? Boolean.class : Object.class; }
    @Override public boolean isCellEditable(int row, int column) {
      return column == 2 ? rows.get(row).field.named()
          : column != 4 || rows.get(row).operator != MatchCondition.Operator.EXISTS;
    }
    @Override public Object getValueAt(int row, int column) {
      RuleRow value = rows.get(row);
      return switch (column) {
        case 0 -> value.not; case 1 -> value.field; case 2 -> value.field.named() ? value.name : "";
        case 3 -> value.operator; default -> value.operator == MatchCondition.Operator.EXISTS ? "" : value.value;
      };
    }
    @Override public void setValueAt(Object value, int row, int column) {
      RuleRow item = rows.get(row);
      switch (column) {
        case 0 -> item.not = Boolean.TRUE.equals(value);
        case 1 -> item.field = (ProxyImport.Field) value;
        case 2 -> item.name = Objects.toString(value, "");
        case 3 -> item.operator = (MatchCondition.Operator) value;
        case 4 -> item.value = Objects.toString(value, "");
        default -> throw new IllegalArgumentException();
      }
      fireTableRowsUpdated(row, row);
      changed.run();
    }
  }

}
