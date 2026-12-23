package changetheworld.ui;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;

/** Consistent spacing and visible task groups for the extension's module views. */
public final class UiLayout {
    private UiLayout() {}

    public static JPanel toolbar(JComponent... groups) {
        JPanel panel = new JPanel(new WrapLayout(FlowLayout.LEADING, 8, 4));
        for (JComponent group : groups) panel.add(group);
        return panel;
    }

    public static JPanel group(String label, JComponent... controls) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        if (label != null && !label.isBlank()) panel.add(new JLabel(label));
        for (JComponent control : controls) panel.add(control);
        return panel;
    }

    public static JPanel section(String title, JComponent content) {
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createTitledBorder(title),
                BorderFactory.createEmptyBorder(6, 8, 8, 8)));
        panel.add(content, BorderLayout.CENTER);
        return panel;
    }
}
