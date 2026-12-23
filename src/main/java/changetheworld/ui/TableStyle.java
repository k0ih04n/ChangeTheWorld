package changetheworld.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.util.Arrays;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;

/** Shared table spacing and alignment, without replacing Burp's look and feel. */
public final class TableStyle {
    private TableStyle() {}

    public static void apply(JTable table) {
        // Distribute resizing across the available columns even when the final column is capped.
        table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        table.setFillsViewportHeight(true);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setRowHeight(Math.max(table.getRowHeight(), table.getFontMetrics(table.getFont()).getHeight() + 12));
    }

    /** Right-align cells and their headings. Column arguments are model indices. */
    public static void rightAlign(JTable table, int... columns) {
        for (int column : columns) {
            DefaultTableCellRenderer renderer = UiTheme.noHtml(new DefaultTableCellRenderer());
            renderer.setHorizontalAlignment(SwingConstants.RIGHT);
            table.getColumnModel().getColumn(table.convertColumnIndexToView(column)).setCellRenderer(renderer);
        }
        TableCellRenderer headings = (t, value, selected, focus, row, column) -> {
            TableCellRenderer heading = t.getTableHeader().getDefaultRenderer();
            Component component = heading.getTableCellRendererComponent(t, value, selected, focus, row, column);
            if (component instanceof JLabel label) {
                int modelColumn = t.convertColumnIndexToModel(column);
                label.setHorizontalAlignment(Arrays.stream(columns).anyMatch(c -> c == modelColumn)
                        ? SwingConstants.RIGHT : SwingConstants.LEADING);
            }
            return component;
        };
        // Resolve the default header renderer at paint time, including after a theme switch.
        for (int i = 0; i < table.getColumnCount(); i++)
            table.getColumnModel().getColumn(i).setHeaderRenderer(headings);
    }
}
