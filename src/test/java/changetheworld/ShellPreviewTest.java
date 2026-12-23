package changetheworld;

import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.EditorOptions;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.swing.*;
import org.junit.jupiter.api.*;

/** Renders the whole ChangeTheWorld tab per sub-tab to target/shell-*.png (-Dctw.uiPreview=true). */
class ShellPreviewTest {
  @Test
  void render() throws Exception {
    Assumptions.assumeTrue(Boolean.getBoolean("ctw.uiPreview"));
    System.setProperty("flatlaf.animation", "false");
    MontoyaObjectFactory previous = ObjectFactoryLocator.FACTORY;
    MontoyaObjectFactory factory = mock(MontoyaObjectFactory.class);
    when(factory.persistedObject()).thenAnswer(i -> ReplayStoreTest.fake());
    when(factory.httpService(anyString(), anyInt(), anyBoolean())).thenReturn(mock(HttpService.class));
    HttpRequest defaultRequest = mock(HttpRequest.class);
    when(defaultRequest.headerValue("Host")).thenReturn("api.shop.test");
    when(factory.httpRequest(any(HttpService.class), anyString())).thenReturn(defaultRequest);
    when(factory.byteArray(any(byte[].class))).thenAnswer(i -> {
      byte[] b = ((byte[]) i.getArgument(0)).clone();
      ByteArray a = mock(ByteArray.class);
      when(a.getBytes()).thenAnswer(x -> b.clone());
      when(a.length()).thenReturn(b.length);
      return a;
    });
    ObjectFactoryLocator.FACTORY = factory;
    try {
      MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
      HttpResponseEditor raw = mock(HttpResponseEditor.class);
      when(raw.uiComponent()).thenReturn(new JPanel());
      when(api.userInterface().createHttpResponseEditor()).thenReturn(raw);
      HttpRequestEditor requestEditor = mock(HttpRequestEditor.class);
      HttpRequestEditor previewEditor = mock(HttpRequestEditor.class);
      HttpResponseEditor testResponseEditor = mock(HttpResponseEditor.class);
      when(requestEditor.uiComponent()).thenReturn(new JPanel());
      when(previewEditor.uiComponent()).thenReturn(new JPanel());
      when(testResponseEditor.uiComponent()).thenReturn(new JPanel());
      when(api.userInterface().createHttpRequestEditor()).thenReturn(requestEditor);
      when(api.userInterface().createHttpRequestEditor(EditorOptions.READ_ONLY)).thenReturn(previewEditor);
      when(api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY)).thenReturn(testResponseEditor);
      when(api.userInterface().currentEditorFont()).thenReturn(new Font(Font.MONOSPACED, Font.PLAIN, 12));
      when(api.persistence().extensionData()).thenReturn(ReplayStoreTest.fake());
      Workspace work = new Workspace(api, url -> false);
      work.engine.update(new Configuration(3, true, false, List.of(CoreTest.rule())));
      Route api1 = new Route(java.util.UUID.randomUUID(), true, "API → UAT", "any", "api.shop.test",
          Rule.HostMode.EXACT, "*", "*", "/", Rule.PathMode.PREFIX, List.of(), false, "https",
          "api.uat.shop.test", 0, "", "", Route.HostHeader.TARGET, false, false,
          List.of(new RequestTransform(java.util.UUID.randomUUID(), true, "Rewrite API path",
              List.of(new RequestTransform.Condition(RequestTransform.Field.PATH, "",
                  RequestTransform.Operator.CONTAINS, "/api/v1/", false)),
              List.of(
                  new RequestTransform.Action(RequestTransform.Field.PATH, "",
                      RequestTransform.Mode.LITERAL, "/api/v1/", "/v2/"),
                  new RequestTransform.Action(RequestTransform.Field.HEADER, "X-Environment",
                      RequestTransform.Mode.SET, "", "uat")))));
      work.router.update(Router.Config.empty().withRoutes("Default", List.of(api1,
          Route.of("Web → UAT", "www.shop.test", "https", "uat.shop.test", 0))));
      ReplayStore store = work.replayer.store();
      store.create("shop");
      for (String path : List.of("/static/app.js?v=12", "/v1/me", "/img/logo.svg"))
        store.add("shop", new Replay.Draft("GET", "https", "shop.test", 443, path, null,
            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{}".getBytes(StandardCharsets.ISO_8859_1), "history"));
      work.replayer.update(Replayer.Config.empty().with(Replay.Mode.HYBRID, "shop", null, true, null));
      work.saveProfiles(Profiles.Library.empty().with(Profiles.Profile.capture("UAT",
          work.engine.configuration(), work.router.config(), work.replayer.config())));
      SwingUtilities.invokeAndWait(() -> {
        try {
          UIManager.setLookAndFeel(System.getProperty("ctw.laf", "javax.swing.plaf.nimbus.NimbusLookAndFeel"));
        } catch (Exception ignored) {
        }
        try (var responses = mockStatic(HttpResponse.class); var bytes = mockStatic(ByteArray.class)) {
          bytes.when(() -> ByteArray.byteArray(any(byte[].class))).thenReturn(mock(ByteArray.class));
          responses.when(() -> HttpResponse.httpResponse(any(ByteArray.class))).thenReturn(mock(HttpResponse.class));
          MainPanel mock = new MainPanel(work);
          JTabbedPane tabs = new JTabbedPane();
          tabs.addTab("Mock", mock);
          RouterPanel routerUi = new RouterPanel(work);
          tabs.addTab("Router", routerUi);
          CollectionsPanel offline = new CollectionsPanel(work);
          tabs.addTab("Offline", offline);
          WorkspaceBar bar = new WorkspaceBar(work);
          tabs.addTab("Settings", new SettingsPanel(work, mock, bar::reload));
          JComponent root = Workspace.tabRow(tabs, bar);
          JPanel frame = new JPanel(new BorderLayout());
          frame.add(root);
          int width = Integer.getInteger("ctw.previewWidth", 1280);
          frame.setSize(width, 720);
          JWindow window = new JWindow();
          window.setContentPane(frame);
          window.setSize(width, 720);
          window.setLocation(-20000, -20000);
          window.setVisible(true);
          for (int i = 0; i < tabs.getTabCount(); i++) {
            tabs.setSelectedIndex(i);
            frame.validate();
            frame.doLayout();
            root.doLayout();
            render(frame, "shell-" + tabs.getTitleAt(i).toLowerCase());
            if (i == 0) {
              JTabbedPane mockTabs = nestedTabs(mock);
              mockTabs.setSelectedIndex(1);
              frame.validate();
              render(frame, "shell-mock-match");
              mockTabs.setSelectedIndex(0);
              JTabbedPane responseTabs = nestedTabs((Container) mockTabs.getComponentAt(0));
              responseTabs.setSelectedIndex(1);
              ((JComboBox<?>) CodeEditorTest.named(mock, "rule.execution"))
                  .setSelectedItem(Rule.ExecutionMode.IMMEDIATE);
              frame.validate();
              render(frame, "shell-mock-headers");
              responseTabs.setSelectedIndex(0);
            }
            if (i == 1) {
              if (Boolean.getBoolean("ctw.toastPreview")) {
                window.setLocation(20, 20);
                JTable routes = (JTable) CodeEditorTest.named(routerUi, "routes.table");
                routes.getModel().setValueAt(false, 0, 0);
                routes.getModel().setValueAt(true, 1, 0);
                long visible = java.util.Arrays.stream(window.getOwnedWindows())
                    .filter(popup -> "changetheworld.toast".equals(popup.getName()) && popup.isShowing()).count();
                org.junit.jupiter.api.Assertions.assertEquals(1, visible);
                frame.validate();
                render(frame, "shell-router-notification");
                routes.getModel().setValueAt(true, 0, 0);
                changetheworld.ui.Toast.dismiss();
                window.setLocation(-20000, -20000);
              }
              JTabbedPane routerTabs = nestedTabs(routerUi);
              routerTabs.setSelectedIndex(routerTabs.indexOfTab("Test"));
              frame.validate();
              frame.doLayout();
              render(frame, "shell-router-test");
              routerTabs.setSelectedIndex(routerTabs.indexOfTab("Match & replace"));
              frame.validate();
              render(frame, "shell-router-actions");
              routerTabs.setSelectedIndex(0);
            }
          }
          window.dispose();
          offline.close();
          bar.close();
          mock.close();
        } catch (Exception e) {
          throw new RuntimeException(e);
        }
      });
      work.close();
    } finally {
      ObjectFactoryLocator.FACTORY = previous;
    }
  }

  private static void render(JPanel frame, String name) throws java.io.IOException {
    var image = new java.awt.image.BufferedImage(frame.getWidth(), frame.getHeight(),
        java.awt.image.BufferedImage.TYPE_INT_RGB);
    Graphics2D graphics = image.createGraphics();
    frame.printAll(graphics);
    Window owner = SwingUtilities.getWindowAncestor(frame);
    if (owner != null) for (Window popup : owner.getOwnedWindows()) {
      if (!"changetheworld.toast".equals(popup.getName()) || !popup.isShowing()) continue;
      Point location = popup.getLocationOnScreen();
      Point origin = frame.getLocationOnScreen();
      Graphics2D overlay = (Graphics2D) graphics.create();
      overlay.translate(location.x - origin.x, location.y - origin.y);
      popup.printAll(overlay);
      overlay.dispose();
    }
    graphics.dispose();
    javax.imageio.ImageIO.write(image, "png", new java.io.File("target/" + name
        + System.getProperty("ctw.previewSuffix", "") + ".png"));
  }

  private static JTabbedPane nestedTabs(Container parent) {
    for (Component child : parent.getComponents()) {
      if (child instanceof JTabbedPane tabs) return tabs;
      if (child instanceof Container container) {
        JTabbedPane found = nestedTabsOrNull(container);
        if (found != null) return found;
      }
    }
    throw new IllegalStateException("Router details tabs not found");
  }

  private static JTabbedPane nestedTabsOrNull(Container parent) {
    for (Component child : parent.getComponents()) {
      if (child instanceof JTabbedPane tabs) return tabs;
      if (child instanceof Container container) {
        JTabbedPane found = nestedTabsOrNull(container);
        if (found != null) return found;
      }
    }
    return null;
  }
}
