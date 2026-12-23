package changetheworld;

import java.awt.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.*;

final class RuleTestResults {
  private RuleTestResults() {}

  static JDialog show(Component parent, List<RuleEngine.Explanation> explanations) {
    JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent)); // owned by the Burp frame
    dialog.setTitle("ChangeTheWorld rule test");
    dialog.setModalityType(Dialog.ModalityType.MODELESS);
    dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
    dialog.setContentPane(content(explanations));
    dialog.setSize(760, 420);
    dialog.setLocationRelativeTo(parent);
    dialog.setVisible(true);
    return dialog;
  }

  static JPanel content(List<RuleEngine.Explanation> explanations) {
    JPanel content = new JPanel(new BorderLayout(0, 8));
    content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
    JLabel note =
        new JLabel("Results use the saved configuration; unsaved form changes are not included.");
    note.putClientProperty("html.disable", Boolean.TRUE);
    content.add(note, BorderLayout.NORTH);
    JTable table = new JTable(new ResultsModel(explanations));
    changetheworld.ui.TableStyle.apply(table);
    table.setName("rule.testResults");
    table.setFillsViewportHeight(true);
    table.setAutoCreateRowSorter(false);
    WinnerRenderer renderer = new WinnerRenderer(explanations);
    table.setDefaultRenderer(Object.class, renderer);
    table.getColumnModel().getColumn(0).setPreferredWidth(220);
    table.getColumnModel().getColumn(1).setPreferredWidth(90);
    table.getColumnModel().getColumn(2).setPreferredWidth(420);
    content.add(new JScrollPane(table), BorderLayout.CENTER);
    return content;
  }

  private static final class ResultsModel extends AbstractTableModel {
    private final List<RuleEngine.Explanation> rows;
    private final String[] columns = {"Rule", "Result", "Reason"};

    ResultsModel(List<RuleEngine.Explanation> rows) {
      this.rows = List.copyOf(rows);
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

    public Object getValueAt(int row, int column) {
      RuleEngine.Explanation value = rows.get(row);
      return switch (column) {
        case 0 -> value.ruleName();
        case 1 -> value.matched() ? "Matched" : "Missed";
        case 2 -> value.reason();
        default -> throw new IndexOutOfBoundsException();
      };
    }
  }

  private static final class WinnerRenderer extends DefaultTableCellRenderer {
    private final List<RuleEngine.Explanation> rows;

    WinnerRenderer(List<RuleEngine.Explanation> rows) {
      this.rows = rows;
      putClientProperty("html.disable", Boolean.TRUE);
    }

    @Override
    public Component getTableCellRendererComponent(
        JTable table, Object value, boolean selected, boolean focus, int row, int column) {
      super.getTableCellRendererComponent(table, value, selected, focus, row, column);
      putClientProperty("html.disable", Boolean.TRUE);
      boolean winner = rows.get(table.convertRowIndexToModel(row)).winner();
      setFont(table.getFont().deriveFont(winner ? Font.BOLD : Font.PLAIN));
      if (!selected) {
        Color base = table.getBackground();
        setBackground(
            winner
                ? new Color(
                    Math.max(0, base.getRed() - 12),
                    Math.min(255, base.getGreen() + 18),
                    Math.max(0, base.getBlue() - 12))
                : base);
      }
      return this;
    }
  }
}
