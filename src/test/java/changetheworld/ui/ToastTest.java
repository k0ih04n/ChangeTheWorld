package changetheworld.ui;

import java.awt.*;
import javax.swing.JLabel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ToastTest {
    @Test
    void messagesStayInsideTheVisibleMonitorIncludingNegativeCoordinates() {
        for (Rectangle screen : new Rectangle[] {
                new Rectangle(0, 0, 1920, 1040),
                new Rectangle(-1920, 0, 1920, 1080),
                new Rectangle(0, -1200, 1600, 1200)}) {
            Rectangle owner = new Rectangle(screen.x + 100, screen.y + 100, 1000, 700);
            Rectangle toast = Toast.bounds(owner, screen, new Dimension(350, 40));
            assertTrue(screen.contains(toast));
            assertTrue(owner.contains(toast));
            assertTrue(toast.x > owner.x + owner.width / 2);
            assertTrue(toast.y > owner.y + owner.height / 2);
            Rectangle actionRow = new Rectangle(owner.x, owner.y + owner.height - 40, owner.width, 40);
            assertFalse(toast.intersects(actionRow), "Feedback must leave bottom Save/Discard actions accessible");

            Rectangle oversized = Toast.bounds(new Rectangle(5000, 5000, 800, 600), screen,
                    new Dimension(5000, 2000));
            assertTrue(screen.contains(oversized), "Disconnected monitors and long messages must not overflow");
        }
    }

    @Test
    void feedbackRemainsSingleLineAndRespectsPixelWidth() {
        JLabel label = new JLabel();
        assertEquals("Route on", Toast.fitMessage(label, "Route\non", 500));
        String text = Toast.fitMessage(label, "Host " + "界🙂".repeat(500), 220);
        assertTrue(text.endsWith("…"));
        assertTrue(label.getFontMetrics(label.getFont()).stringWidth(text) <= 220);
        assertTrue(text.codePoints().noneMatch(code -> code >= 0xD800 && code <= 0xDFFF));
        assertEquals("", Toast.fitMessage(label, "anything", 0));
    }
}
