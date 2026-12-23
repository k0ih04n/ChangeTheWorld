package changetheworld.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.concurrent.atomic.AtomicLong;

/** One short-lived, non-focusable confirmation at the bottom right of the owning window. */
public final class Toast {
    private static final int VISIBLE_MILLIS = 2500;
    private static final int MARGIN = 16;
    private static final AtomicLong revision = new AtomicLong();
    private static Message active; // EDT only; shared by every module in this extension

    private Toast() {
    }

    /** Shows {@code text} for a few seconds; safe to call from any thread. */
    public static void show(Component anchor, String text) {
        if (GraphicsEnvironment.isHeadless() || anchor == null || text == null || text.isBlank()) return;
        long requested = revision.incrementAndGet();
        onEdt(() -> {
            if (revision.get() != requested || !anchor.isShowing()) return;
            Window owner = anchor instanceof Window window ? window : SwingUtilities.getWindowAncestor(anchor);
            if (owner == null || !owner.isShowing()) return;
            closeActive();
            GraphicsConfiguration configuration = owner.getGraphicsConfiguration();
            Rectangle screen = new Rectangle(configuration.getBounds());
            Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration);
            screen.x += insets.left;
            screen.y += insets.top;
            screen.width -= insets.left + insets.right;
            screen.height -= insets.top + insets.bottom;
            Component content = owner instanceof RootPaneContainer root ? root.getContentPane() : owner;
            Rectangle contentBounds = new Rectangle(content.getLocationOnScreen(), content.getSize());
            JLabel label = UiTheme.noHtml(new JLabel());
            label.setOpaque(true);
            Color background = UIManager.getColor("ToolTip.background");
            Color foreground = UIManager.getColor("ToolTip.foreground");
            label.setBackground(background == null ? UiTheme.pick(Color.WHITE, Color.DARK_GRAY) : background);
            label.setForeground(foreground == null ? UiTheme.pick(Color.BLACK, Color.WHITE) : foreground);
            label.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(UiTheme.pick(Color.GRAY, Color.DARK_GRAY)),
                    BorderFactory.createEmptyBorder(6, 10, 6, 10)));
            int width = Math.min(520, Math.max(1, Math.min(contentBounds.width, screen.width) - 2 * MARGIN));
            Insets padding = label.getInsets();
            label.setText(fitMessage(label, text, Math.max(0, width - padding.left - padding.right)));
            Message message = new Message(owner, anchor, label);
            active = message;
            message.window.setBounds(bounds(contentBounds, screen, label.getPreferredSize()));
            message.window.setVisible(true);
            message.timer.start();
        });
    }

    /** Cancels visible and queued confirmations, including when the extension is unloaded. */
    public static void dismiss() {
        long requested = revision.incrementAndGet();
        onEdt(() -> { if (revision.get() == requested) closeActive(); });
    }

    private static void onEdt(Runnable task) {
        if (SwingUtilities.isEventDispatchThread()) task.run();
        else SwingUtilities.invokeLater(task);
    }

    private static void closeActive() {
        if (active != null) active.close();
    }

    static String fitMessage(JLabel label, String text, int maxWidth) {
        String value = text.replaceAll("\\p{Cntrl}", " ").strip();
        int end = Math.min(240, value.length());
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        boolean shortened = end < value.length();
        FontMetrics metrics = label.getFontMetrics(label.getFont());
        while (end > 0 && metrics.stringWidth(value.substring(0, end) + (shortened ? "…" : "")) > maxWidth) {
            end = value.offsetByCodePoints(end, -1);
            shortened = true;
        }
        String result = value.substring(0, end) + (shortened ? "…" : "");
        return metrics.stringWidth(result) <= maxWidth ? result : "";
    }

    static Rectangle bounds(Rectangle owner, Rectangle screen, Dimension preferred) {
        int margin = Math.min(MARGIN, Math.max(0, Math.min(screen.width, screen.height) / 4));
        int width = Math.min(preferred.width, Math.max(1, screen.width - 2 * margin));
        int height = Math.min(preferred.height, Math.max(1, screen.height - 2 * margin));
        Rectangle visible = owner.intersection(screen);
        if (visible.isEmpty()) visible = screen;
        // Leave the bottom action/status row accessible (e.g. Discard and Save).
        int bottomInset = Math.max(margin, Math.min(visible.height / 4, Math.max(48, height + margin)));
        int x = Math.max(screen.x + margin,
                Math.min(visible.x + visible.width - width - margin, screen.x + screen.width - width - margin));
        int y = Math.max(screen.y + margin,
                Math.min(visible.y + visible.height - height - bottomInset, screen.y + screen.height - height - margin));
        return new Rectangle(x, y, width, height);
    }

    private static final class Message {
        private final Window owner;
        private final Component anchor;
        private final Rectangle ownerBounds;
        private final JWindow window;
        private final Timer timer;
        private boolean closed;
        private final HierarchyListener visibility;
        private final WindowAdapter lifecycle = new WindowAdapter() {
            @Override public void windowDeactivated(WindowEvent event) { close(); }
            @Override public void windowIconified(WindowEvent event) { close(); }
            @Override public void windowClosing(WindowEvent event) { close(); }
            @Override public void windowClosed(WindowEvent event) { close(); }
        };
        private final ComponentAdapter movement = new ComponentAdapter() {
            @Override public void componentHidden(ComponentEvent event) { close(); }
            @Override public void componentMoved(ComponentEvent event) { checkBounds(); }
            @Override public void componentResized(ComponentEvent event) { checkBounds(); }
            private void checkBounds() { if (!ownerBounds.equals(owner.getBounds())) close(); }
        };

        private Message(Window owner, Component anchor, JLabel label) {
            this.owner = owner;
            this.anchor = anchor;
            ownerBounds = owner.getBounds();
            visibility = event -> {
                if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !anchor.isShowing()) close();
            };
            window = new JWindow(owner);
            window.setName("changetheworld.toast");
            window.setFocusableWindowState(false);
            window.setAutoRequestFocus(false);
            window.add(label);
            timer = new Timer(VISIBLE_MILLIS, event -> close());
            timer.setRepeats(false);
            anchor.addHierarchyListener(visibility);
            owner.addWindowListener(lifecycle);
            owner.addComponentListener(movement);
            window.addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent event) { close(); }
            });
        }

        private void close() {
            if (closed) return;
            closed = true;
            timer.stop();
            anchor.removeHierarchyListener(visibility);
            owner.removeWindowListener(lifecycle);
            owner.removeComponentListener(movement);
            window.dispose();
            if (active == this) active = null;
        }
    }
}
