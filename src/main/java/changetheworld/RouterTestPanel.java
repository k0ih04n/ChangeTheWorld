package changetheworld;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import java.awt.*;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import javax.swing.*;

/** Selected-route request preview and explicit live send. No network I/O runs on the EDT. */
final class RouterTestPanel extends JPanel {
  private final Workspace work;
  private final Supplier<Route> draft;
  private final HttpRequestEditor originalEditor, modifiedEditor;
  private final HttpResponseEditor responseEditor;
  private final CardLayout requestCards = new CardLayout();
  private final JPanel requestViews = new JPanel(requestCards);
  private final JToggleButton original = new JToggleButton("Original", true),
      modified = new JToggleButton("Modified");
  private final JLabel target = new JLabel("Target: —"), status = new JLabel(" ");
  private final JButton editTarget = new JButton("✎"), run = new JButton("Run");
  private String testTarget;
  private String previewWarning;
  private HttpRequest originalRequest, prepared;

  RouterTestPanel(Workspace work, Supplier<Route> draft) {
    super(new BorderLayout(5, 5));
    this.work = Objects.requireNonNull(work);
    this.draft = Objects.requireNonNull(draft);
    originalEditor = work.api.userInterface().createHttpRequestEditor();
    modifiedEditor = work.api.userInterface().createHttpRequestEditor(EditorOptions.READ_ONLY);
    responseEditor = work.api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY);

    ButtonGroup modes = new ButtonGroup();
    modes.add(original); modes.add(modified);
    original.setMargin(new Insets(2, 4, 2, 4));
    modified.setMargin(new Insets(2, 4, 2, 4));
    JPanel modeBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
    JLabel requestTitle = new JLabel("Request");
    requestTitle.setPreferredSize(new Dimension(requestTitle.getPreferredSize().width + 6,
        requestTitle.getPreferredSize().height));
    modeBar.add(requestTitle); modeBar.add(original); modeBar.add(modified);
    JPanel targetBar = new JPanel(new BorderLayout(4, 0));
    target.setHorizontalAlignment(SwingConstants.LEFT);
    targetBar.add(target, BorderLayout.CENTER);
    editTarget.setToolTipText("Configure target details");
    targetBar.add(editTarget, BorderLayout.EAST);
    JPanel left = new JPanel(new BorderLayout(0, 5));
    JPanel leftHead = new JPanel(new BorderLayout(5, 0));
    leftHead.add(modeBar, BorderLayout.WEST);
    leftHead.add(targetBar, BorderLayout.CENTER);
    left.add(leftHead, BorderLayout.NORTH);
    requestViews.add(originalEditor.uiComponent(), "original");
    requestViews.add(modifiedEditor.uiComponent(), "modified");
    left.add(requestViews, BorderLayout.CENTER);
    JPanel right = new JPanel(new BorderLayout(0, 5));
    JLabel responseTitle = new JLabel("Response");
    responseTitle.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 0));
    JPanel rightHead = new JPanel(new BorderLayout());
    rightHead.setPreferredSize(new Dimension(0, leftHead.getPreferredSize().height));
    rightHead.add(responseTitle, BorderLayout.CENTER);
    right.add(rightHead, BorderLayout.NORTH);
    right.add(responseEditor.uiComponent(), BorderLayout.CENTER);
    JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right) {
      @Override public void doLayout() {
        if (getWidth() > 0) setDividerLocation((getWidth() - getDividerSize()) / 2);
        super.doLayout();
      }
    };
    split.setResizeWeight(0.5);
    split.setContinuousLayout(true);
    add(split, BorderLayout.CENTER);
    JPanel foot = new JPanel(new BorderLayout());
    status.setName("route.testStatus");
    foot.add(status, BorderLayout.CENTER);
    foot.add(run, BorderLayout.EAST);
    add(foot, BorderLayout.SOUTH);
    original.addActionListener(e -> showOriginal());
    modified.addActionListener(e -> showModified());
    editTarget.addActionListener(e -> editTarget());
    run.addActionListener(e -> run());
  }

  void setRoute(Route route) {
    testTarget = null;
    prepared = null;
    if (originalRequest == null && route != null) {
      try {
        String host = sampleHost(route);
        boolean https = route.protocol().equals("https");
        HttpRequest sample = HttpRequest.httpRequest(
            HttpService.httpService(host, https ? 443 : 80, https),
            "GET / HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
        originalEditor.setRequest(sample);
        originalRequest = sample;
        status.setText("Sample request · edit Original to match the route · no request sent");
      } catch (RuntimeException e) {
        // A rejected sample must not prevent saved routes or the workspace from loading.
        status.setText("Sample request unavailable. Paste an HTTP request in Original.");
      }
    }
    showOriginal();
  }

  private static String sampleHost(Route route) {
    String host = route.host().trim();
    // Match patterns are not service addresses. URI parsing validates literals without DNS.
    if (route.hostMode() == Rule.HostMode.EXACT && host.length() <= 253) {
      try {
        URI uri = new URI("http://" + host + "/");
        if (!host.isEmpty() && host.equalsIgnoreCase(uri.getHost())
            && uri.getRawUserInfo() == null && uri.getPort() == -1) return host;
      } catch (URISyntaxException ignored) {
        // Use a reserved sample host for values unsuitable for a native HTTP service.
      }
    }
    return "example.test";
  }

  private void showOriginal() {
    original.setSelected(true);
    requestCards.show(requestViews, "original");
    prepared = null;
    if (originalRequest != null) {
      String host = originalRequest.headerValue("Host");
      setTarget("Target: " + (host == null || host.isBlank() ? "—" : host));
    } else setTarget("Target: —");
  }

  private void showModified() {
    try {
      originalRequest = originalEditor.getRequest();
      if (originalRequest == null) throw new IllegalArgumentException("Enter a request first");
      prepared = prepare(originalRequest);
      modifiedEditor.setRequest(prepared);
      requestCards.show(requestViews, "modified");
      setTarget("Target: " + Router.origin(prepared.httpService().secure() ? "https" : "http",
          prepared.httpService().host(), prepared.httpService().port()));
      status.setText(previewWarning == null ? "Preview ready · no request sent"
          : "Preview ready · skipped " + previewWarning);
    } catch (RuntimeException e) {
      prepared = null;
      status.setText("Preview failed: " + e.getMessage());
      showOriginal();
    }
  }

  private void setTarget(String value) {
    target.setText(value);
    target.setToolTipText(value);
  }

  private HttpRequest prepare(HttpRequest original) {
    Route route = draft.get();
    if (route == null) throw new IllegalArgumentException("Select a route first");
    String host = original.headerValue("Host");
    if (host == null || host.isBlank()) throw new IllegalArgumentException("Request needs a Host header");
    boolean https = route.protocol().equals("https")
        || (route.protocol().equals("any") && original.httpService().secure());
    int colon = host.lastIndexOf(':');
    int port = colon > 0 && host.indexOf(']') < colon
        ? Integer.parseInt(host.substring(colon + 1)) : https ? 443 : 80;
    String hostname = colon > 0 && host.indexOf(']') < colon ? host.substring(0, colon) : host;
    HttpRequest input = original.withService(HttpService.httpService(hostname, port, https));
    if (!route.matcher().compile(work.api.scope()::isInScope, reason -> {})
        .matches(new MatchInput(ResponseOverrides.request(input), input)))
      throw new IllegalArgumentException("Selected route does not match this request");
    if (testTarget != null) {
      RouterPanel.Target override = RouterPanel.parseTarget(testTarget);
      route = route.withTarget(override.scheme(), override.host(), override.port());
    }
    List<String> warnings = new ArrayList<>();
    HttpRequest result = Router.apply(input,
        Router.applied(route, ResponseOverrides.request(input)), warnings::add);
    previewWarning = warnings.isEmpty() ? null : String.join(", ", warnings);
    return result;
  }

  private void editTarget() {
    Route route;
    try { route = draft.get(); }
    catch (RuntimeException e) { status.setText(e.getMessage()); return; }
    String initial = testTarget == null ? RouterPanel.formatTarget(route) : testTarget;
    String edited = TargetEditor.edit(this, initial);
    if (edited == null) return;
    testTarget = edited;
    modified.setSelected(true);
    showModified();
  }

  private void run() {
    if (work.router.config().tools().contains("EXTENSIONS")
        || (work.replayer.config().tools().contains("EXTENSIONS")
            && work.replayer.config().mode() != Replay.Mode.OFF)) {
      status.setText("Disable Router/Offline for Extensions before Run to prevent reprocessing");
      return;
    }
    modified.setSelected(true);
    showModified();
    HttpRequest outgoing = prepared;
    if (outgoing == null) return;
    run.setEnabled(false);
    status.setText("Sending to " + target.getText().replaceFirst("^Target: ", "") + "…");
    new SwingWorker<HttpResponse, Void>() {
      @Override protected HttpResponse doInBackground() {
        var exchange = work.api.http().sendRequest(outgoing);
        return exchange.hasResponse() ? exchange.response() : null;
      }
      @Override protected void done() {
        run.setEnabled(true);
        try {
          HttpResponse result = get();
          if (result == null) status.setText("No response received");
          else {
            responseEditor.setResponse(result);
            status.setText("Request completed");
          }
        } catch (Exception e) {
          status.setText("Request failed: " + e.getClass().getSimpleName());
        }
      }
    }.execute();
  }
}
