package changetheworld;

import java.awt.*;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import javax.swing.table.*;

/** Small schema-3 condition editor; validation remains owned by MatchCondition/Rule. */
final class ConditionTable extends JTable {
  static final int NOT_COLUMN = 0;
  static final int FIELD_COLUMN = 1;
  static final int NAME_COLUMN = 2;
  static final int OPERATOR_COLUMN = 3;
  static final int VALUE_COLUMN = 4;
  private static final String REGEX_HELP =
      "Regex searches anywhere (find); use ^...$ to match the whole value";

  private final ConditionsModel conditionsModel;

  ConditionTable(Runnable changed) {
    super(new ConditionsModel(changed));
    conditionsModel = (ConditionsModel) getModel();
    setName("rule.conditions");
    setFillsViewportHeight(true);
    setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    setRowHeight(Math.max(22, getRowHeight()));
    changetheworld.ui.TableStyle.apply(this);
    putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);

    JComboBox<MatchCondition.Field> fields = new JComboBox<>(MatchCondition.Field.values());
    fields.setRenderer(new EnumRenderer());
    getColumnModel().getColumn(FIELD_COLUMN).setCellEditor(new DefaultCellEditor(fields));
    JComboBox<MatchCondition.Operator> operators =
        new JComboBox<>(MatchCondition.Operator.values());
    operators.setRenderer(new EnumRenderer());
    operators.setToolTipText(REGEX_HELP);
    getColumnModel().getColumn(OPERATOR_COLUMN).setCellEditor(new DefaultCellEditor(operators));
    getColumnModel().getColumn(FIELD_COLUMN).setCellRenderer(new EnumRenderer());
    getColumnModel().getColumn(OPERATOR_COLUMN).setCellRenderer(new EnumRenderer());
    DefaultTableCellRenderer editableRenderer = new EnabledRenderer();
    getColumnModel().getColumn(NAME_COLUMN).setCellRenderer(editableRenderer);
    getColumnModel().getColumn(VALUE_COLUMN).setCellRenderer(editableRenderer);
    getColumnModel().getColumn(NOT_COLUMN).setMaxWidth(48);
  }

  void setConditions(List<MatchCondition> conditions) {
    // An open cell editor would otherwise commit its text into the newly loaded rule.
    if (isEditing()) getCellEditor().cancelCellEditing();
    conditionsModel.setConditions(conditions);
  }

  List<MatchCondition> conditions() {
    if (isEditing() && !getCellEditor().stopCellEditing())
      throw new IllegalArgumentException("Finish editing the condition first");
    return conditionsModel.conditions();
  }

  void addCondition() {
    conditionsModel.addCondition();
    int row = conditionsModel.getRowCount() - 1;
    setRowSelectionInterval(row, row);
  }

  void removeSelectedCondition() {
    int view = getSelectedRow();
    if (view >= 0) conditionsModel.removeCondition(convertRowIndexToModel(view));
  }

  @Override
  public String getToolTipText(MouseEvent event) {
    return columnAtPoint(event.getPoint()) == OPERATOR_COLUMN ? REGEX_HELP : super.getToolTipText(event);
  }

  private static String label(Object value) {
    if (value instanceof MatchCondition.Field field)
      return switch (field) {
        case QUERY_PARAM -> "Query param";
        case HEADER -> "Header";
        case COOKIE -> "Cookie";
        case BODY -> "Body";
      };
    if (value instanceof MatchCondition.Operator operator)
      return switch (operator) {
        case EXISTS -> "Exists";
        case EQUALS -> "Equals";
        case CONTAINS -> "Contains";
        case REGEX -> "Regex";
      };
    return value == null ? "" : value.toString();
  }

  private static final class EnumRenderer extends DefaultListCellRenderer
      implements TableCellRenderer {
    @Override
    public Component getListCellRendererComponent(
        JList<?> list, Object value, int index, boolean selected, boolean focus) {
      return super.getListCellRendererComponent(list, label(value), index, selected, focus);
    }

    @Override
    public Component getTableCellRendererComponent(
        JTable table, Object value, boolean selected, boolean focus, int row, int column) {
      return new DefaultTableCellRenderer()
          .getTableCellRendererComponent(table, label(value), selected, focus, row, column);
    }
  }

  private final class EnabledRenderer extends DefaultTableCellRenderer {
    @Override
    public Component getTableCellRendererComponent(
        JTable table, Object value, boolean selected, boolean focus, int row, int column) {
      Component component =
          super.getTableCellRendererComponent(table, value, selected, focus, row, column);
      component.setEnabled(conditionsModel.isCellEditable(row, column));
      return component;
    }
  }

  private static final class ConditionsModel extends AbstractTableModel {
    private final String[] columns = {"NOT", "Field", "Name", "Operator", "Value"};
    private final List<Row> rows = new ArrayList<>();
    private final Runnable changed;

    ConditionsModel(Runnable changed) {
      this.changed = changed;
    }

    void setConditions(List<MatchCondition> conditions) {
      rows.clear();
      conditions.forEach(condition -> rows.add(Row.from(condition)));
      fireTableDataChanged();
    }

    List<MatchCondition> conditions() {
      return rows.stream().map(Row::condition).toList();
    }

    void addCondition() {
      rows.add(new Row(false, MatchCondition.Field.HEADER, "", MatchCondition.Operator.EXISTS, ""));
      int row = rows.size() - 1;
      fireTableRowsInserted(row, row);
      changed.run();
    }

    void removeCondition(int row) {
      rows.remove(row);
      fireTableRowsDeleted(row, row);
      changed.run();
    }

    public int getRowCount() {
      return rows.size();
    }

    public int getColumnCount() {
      return columns.length;
    }

    public String getColumnName(int column) {
      return columns[column];
    }

    public Class<?> getColumnClass(int column) {
      return switch (column) {
        case NOT_COLUMN -> Boolean.class;
        case FIELD_COLUMN -> MatchCondition.Field.class;
        case OPERATOR_COLUMN -> MatchCondition.Operator.class;
        default -> String.class;
      };
    }

    public boolean isCellEditable(int row, int column) {
      Row value = rows.get(row);
      return column != NAME_COLUMN || value.field != MatchCondition.Field.BODY
          ? column != VALUE_COLUMN || value.operator != MatchCondition.Operator.EXISTS
          : false;
    }

    public Object getValueAt(int row, int column) {
      Row value = rows.get(row);
      return switch (column) {
        case NOT_COLUMN -> value.negate;
        case FIELD_COLUMN -> value.field;
        case NAME_COLUMN -> value.name;
        case OPERATOR_COLUMN -> value.operator;
        case VALUE_COLUMN -> value.value;
        default -> throw new IndexOutOfBoundsException();
      };
    }

    public void setValueAt(Object value, int row, int column) {
      Row current = rows.get(row);
      Row updated =
          switch (column) {
            case NOT_COLUMN -> current.withNegate((Boolean) value);
            case FIELD_COLUMN -> current.withField((MatchCondition.Field) value);
            case NAME_COLUMN -> current.withName((String) value);
            case OPERATOR_COLUMN -> current.withOperator((MatchCondition.Operator) value);
            case VALUE_COLUMN -> current.withValue((String) value);
            default -> throw new IndexOutOfBoundsException();
          };
      if (updated.equals(current)) return;
      rows.set(row, updated);
      fireTableRowsUpdated(row, row);
      changed.run();
    }
  }

  private record Row(
      boolean negate,
      MatchCondition.Field field,
      String name,
      MatchCondition.Operator operator,
      String value) {
    static Row from(MatchCondition condition) {
      return new Row(
          condition.negate(), condition.field(), condition.name(), condition.operator(), condition.value());
    }

    MatchCondition condition() {
      return new MatchCondition(
          field,
          field == MatchCondition.Field.BODY ? "" : name,
          operator,
          operator == MatchCondition.Operator.EXISTS ? "" : value,
          negate);
    }

    Row withNegate(boolean changed) {
      return new Row(changed, field, name, operator, value);
    }

    Row withField(MatchCondition.Field changed) {
      return new Row(negate, changed, changed == MatchCondition.Field.BODY ? "" : name, operator, value);
    }

    Row withName(String changed) {
      return new Row(negate, field, changed, operator, value);
    }

    Row withOperator(MatchCondition.Operator changed) {
      return new Row(negate, field, name, changed, changed == MatchCondition.Operator.EXISTS ? "" : value);
    }

    Row withValue(String changed) {
      return new Row(negate, field, name, operator, changed);
    }
  }
}
