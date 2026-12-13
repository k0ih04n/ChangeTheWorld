package changetheworld.ui;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Window;

/** A short-lived, non-focusable message near the pointer: confirmation without a modal dialog. */
public final class Toast {
    private static final int VISIBLE_MILLIS = 2500;

    private Toast() {
    }

    /** Shows {@code text} for a few seconds; safe to call from any thread. */
    public static void show(Component anchor, String text) {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            Window owner = anchor == null ? null : SwingUtilities.getWindowAncestor(anchor);
            JWindow window = new JWindow(owner);
            window.setFocusableWindowState(false);
            JLabel label = UiTheme.noHtml(new JLabel()); // toasts can carry hosts and paths from traffic
            label.setText(text.length() > 120 ? text.substring(0, 119) + "…" : text); // a toast never grows past the screen
            label.setOpaque(true);
            label.setBackground(UIManager.getColor("ToolTip.background"));
            label.setForeground(UIManager.getColor("ToolTip.foreground"));
            label.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(UiTheme.pick(java.awt.Color.GRAY, java.awt.Color.DARK_GRAY)),
                    BorderFactory.createEmptyBorder(6, 10, 6, 10)));
            window.add(label);
            window.pack();
            PointerInfo pointer = MouseInfo.getPointerInfo();
            Point at = pointer != null ? pointer.getLocation()
                    : anchor != null && anchor.isShowing() ? anchor.getLocationOnScreen() : new Point(100, 100);
            window.setLocation(at.x + 16, at.y + 16);
            window.setVisible(true);
            Timer timer = new Timer(VISIBLE_MILLIS, event -> window.dispose());
            timer.setRepeats(false);
            timer.start();
        });
    }
}
