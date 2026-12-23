package changetheworld;

import changetheworld.ui.Toast;
import java.awt.*;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

class ToastWindowTest {
  private JFrame owner;
  private JPanel anchor;

  @BeforeEach
  void openOwner() throws Exception {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
    SwingUtilities.invokeAndWait(() -> {
      owner = new JFrame();
      owner.setFocusableWindowState(false);
      anchor = new JPanel();
      owner.setContentPane(anchor);
      owner.setBounds(-20000, -20000, 800, 500);
      owner.setVisible(true);
    });
  }

  @AfterEach
  void closeOwner() throws Exception {
    if (owner != null) SwingUtilities.invokeAndWait(() -> { Toast.dismiss(); owner.dispose(); });
  }

  private List<JWindow> visibleMessages() {
    return Arrays.stream(owner.getOwnedWindows())
        .filter(window -> window instanceof JWindow && window.isShowing())
        .map(window -> (JWindow) window).toList();
  }

  @Test
  void rapidEnableDisableKeepsOnlyTheLatestMessage() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Toast.show(anchor, "Route first off");
      Toast.show(anchor, "Route second on");
    });
    SwingUtilities.invokeAndWait(() -> {
      List<JWindow> messages = visibleMessages();
      assertEquals(1, messages.size(), "Enable/disable confirmations must not stack");
      JLabel text = (JLabel) messages.getFirst().getContentPane().getComponent(0);
      assertEquals("Route second on", text.getText());
    });
  }

  @Test
  void hidingTheSourceTabDismissesItsMessage() throws Exception {
    SwingUtilities.invokeAndWait(() -> Toast.show(anchor, "Route enabled"));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, visibleMessages().size());
      anchor.setVisible(false);
    });
    SwingUtilities.invokeAndWait(() ->
        assertTrue(visibleMessages().isEmpty(), "A toast must not outlive its visible source tab"));
  }

  @Test
  void queuedBackgroundMessagesKeepOnlyTheLatestAndDoNotReopenAfterDismiss() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Thread background = new Thread(() -> {
        Toast.show(anchor, "Import complete");
        Toast.show(anchor, "Workspace changed");
      });
      background.start();
      try { background.join(); } catch (InterruptedException e) { throw new AssertionError(e); }
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, visibleMessages().size());
      JLabel text = (JLabel) visibleMessages().getFirst().getContentPane().getComponent(0);
      assertEquals("Workspace changed", text.getText());
      Thread background = new Thread(() -> Toast.show(anchor, "Stale operation"));
      background.start();
      try { background.join(); } catch (InterruptedException e) { throw new AssertionError(e); }
      Toast.dismiss();
    });
    SwingUtilities.invokeAndWait(() -> assertTrue(visibleMessages().isEmpty()));
  }

  @Test
  void hiddenSourcesAndEmptyMessagesDoNotCreateWindows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Toast.show(anchor, null);
      Toast.show(anchor, "  ");
      anchor.setVisible(false);
      Toast.show(anchor, "Import finished after tab closed");
    });
    SwingUtilities.invokeAndWait(() -> assertTrue(visibleMessages().isEmpty()));
  }

  @Test
  void replacingAndDismissingMessagesReleasesListeners() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      int hierarchy = anchor.getHierarchyListeners().length;
      int windows = owner.getWindowListeners().length;
      int components = owner.getComponentListeners().length;
      Toast.show(anchor, "Route off");
      Toast.show(anchor, "Route on");
      assertFalse(visibleMessages().getFirst().getFocusableWindowState());
      Toast.dismiss();
      assertEquals(hierarchy, anchor.getHierarchyListeners().length);
      assertEquals(windows, owner.getWindowListeners().length);
      assertEquals(components, owner.getComponentListeners().length);
      assertTrue(visibleMessages().isEmpty());
    });
  }

  @Test
  void messagesExpireWithoutUserInteraction() throws Exception {
    CountDownLatch expired = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      Toast.show(anchor, "Copied URL");
      visibleMessages().getFirst().addWindowListener(new WindowAdapter() {
        @Override public void windowClosed(WindowEvent event) { expired.countDown(); }
      });
    });
    assertTrue(expired.await(5, TimeUnit.SECONDS), "Feedback must expire on its own");
    SwingUtilities.invokeAndWait(() -> assertTrue(visibleMessages().isEmpty()));
  }

  @Test
  void unloadingTheWorkspaceDismissesItsMessage() throws Exception {
    var work = new Workspace(org.mockito.Mockito.mock(
        burp.api.montoya.MontoyaApi.class, org.mockito.Mockito.RETURNS_DEEP_STUBS));
    try {
      SwingUtilities.invokeAndWait(() -> Toast.show(anchor, "Project imported"));
      work.close();
      SwingUtilities.invokeAndWait(() -> assertTrue(visibleMessages().isEmpty()));
    } finally { work.close(); }
  }

  @Test
  void movingTheOwnerDismissesItsMessage() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Toast.show(anchor, "Route enabled");
      assertEquals(1, visibleMessages().size());
      owner.setLocation(owner.getX() + 20, owner.getY() + 20);
    });
    SwingUtilities.invokeAndWait(() -> assertTrue(visibleMessages().isEmpty()));
  }

  @Test
  void notificationTextStaysPlainAndFitsTheScreen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Toast.show(anchor, "<html><b>" + "界🙂".repeat(150) + "</b>");
      JWindow toast = visibleMessages().getFirst();
      JLabel text = (JLabel) toast.getContentPane().getComponent(0);
      assertEquals(Boolean.TRUE, text.getClientProperty("html.disable"));
      assertNull(text.getClientProperty("html"));
      assertTrue(toast.getWidth() <= 520);
      assertTrue(text.getText().endsWith("…"));
      assertTrue(text.getText().codePoints().noneMatch(code -> code >= 0xD800 && code <= 0xDFFF));
      Rectangle screen = owner.getGraphicsConfiguration().getBounds();
      assertTrue(screen.contains(toast.getBounds()));
    });
  }
}
