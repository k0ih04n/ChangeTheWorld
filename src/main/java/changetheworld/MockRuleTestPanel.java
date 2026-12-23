package changetheworld;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import changetheworld.ui.StyledButton;
import changetheworld.ui.UiTheme;
import java.awt.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;
import javax.swing.*;

final class MockRuleTestPanel extends JPanel {
  private final Workspace work;
  private final Supplier<Supplier<Rule>> captureDraft;
  private final HttpRequestEditor request;
  private final HttpResponseEditor upstream, modified;
  private final JTabbedPane inputs = new JTabbedPane();
  private final JComboBox<String> protocol = new JComboBox<>(new String[] {"HTTP", "HTTPS"});
  private final JCheckBox live = new JCheckBox("Send request to upstream");
  private final JButton run = StyledButton.primary("Preview");
  private final JLabel status = UiTheme.noHtml(new JLabel());
  private final CardLayout outputLayout = new CardLayout();
  private final JPanel output = new JPanel(outputLayout);
  private boolean immediate, running;
  private long generation;

  MockRuleTestPanel(Workspace work, Supplier<Supplier<Rule>> captureDraft) {
    super(new BorderLayout(6, 6));
    this.work = work;
    this.captureDraft = captureDraft;
    setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
    var ui = work.api.userInterface();
    request = ui.createHttpRequestEditor();
    upstream = ui.createHttpResponseEditor();
    modified = ui.createHttpResponseEditor(EditorOptions.READ_ONLY);
    request.setRequest(HttpRequest.httpRequest(HttpService.httpService("example.test", 80, false),
        "GET / HTTP/1.1\r\nHost: example.test\r\n\r\n"));
    upstream.setResponse(HttpResponse.httpResponse(
        "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 6\r\n\r\nsample"));

    inputs.addTab("Request", request.uiComponent());
    inputs.addTab("Upstream response", upstream.uiComponent());
    inputs.setMinimumSize(new Dimension());

    JPanel result = new JPanel(new BorderLayout(0, 4));
    result.add(new JLabel("Mock response"), BorderLayout.NORTH);
    output.add(new JLabel("No test result", SwingConstants.CENTER), "empty");
    output.add(modified.uiComponent(), "result");
    result.add(output, BorderLayout.CENTER);
    result.setMinimumSize(new Dimension());

    JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, inputs, result);
    split.setResizeWeight(0.5);
    split.setContinuousLayout(true);
    add(split, BorderLayout.CENTER);
    SwingUtilities.invokeLater(() -> split.setDividerLocation(0.5));

    JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    JLabel protocolLabel = new JLabel("Protocol");
    protocolLabel.setLabelFor(protocol);
    controls.add(protocolLabel);
    controls.add(protocol);
    live.setName("mock.ruleTestLive");
    controls.add(live);
    run.setName("mock.ruleTestRun");
    controls.add(run);
    add(controls, BorderLayout.NORTH);
    status.setName("mock.ruleTestStatus");
    add(status, BorderLayout.SOUTH);

    live.addActionListener(e -> invalidateResult());
    protocol.addActionListener(e -> invalidateResult());
    run.addActionListener(e -> run());
    refreshControls();
    invalidateResult();
  }

  void setImmediate(boolean immediate) {
    if (this.immediate == immediate) return;
    this.immediate = immediate;
    if (immediate) live.setSelected(false);
    invalidateResult();
  }

  void invalidateResult() {
    generation++;
    outputLayout.show(output, "empty");
    status.setToolTipText(null);
    refreshControls();
    status.setText(immediate ? "Respond immediately · uses the request only"
        : live.isSelected() ? "Send one request to the host and port in Request"
        : "Use the sample in Upstream response");
  }

  private void refreshControls() {
    live.setEnabled(!immediate && !running);
    inputs.setEnabledAt(1, !immediate);
    if (immediate && inputs.getSelectedIndex() == 1) inputs.setSelectedIndex(0);
    run.setEnabled(!running);
    run.setText(!immediate && live.isSelected() ? "Send & test" : "Preview");
  }

  private void run() {
    invalidateResult();
    final Supplier<Rule> draft;
    final HttpRequest input;
    final HttpResponse sample;
    boolean send = !immediate && live.isSelected();
    try {
      draft = captureDraft.get();
      HttpRequest manual = request.getRequest();
      if (manual == null) throw new IllegalArgumentException("Enter an HTTP request first.");
      input = RequestTransformTestPanel.withPreviewService(manual, protocol.getSelectedIndex() == 1);
      sample = !immediate && !send ? upstream.getResponse() : null;
    } catch (RuntimeException e) {
      status.setText("Test failed · " + e.getMessage());
      return;
    }

    long current = generation;
    running = true;
    refreshControls();
    status.setText(send ? "Checking rule before sending…" : "Checking rule…");
    new SwingWorker<Outcome, Void>() {
      @Override protected Outcome doInBackground() throws IOException {
        return test(work, draft.get(), input, sample, send);
      }

      @Override protected void done() {
        running = false;
        refreshControls();
        if (generation != current) return;
        try {
          Outcome outcome = get();
          if (outcome.received() != null) upstream.setResponse(outcome.received());
          if (outcome.modified() != null) {
            modified.setResponse(outcome.modified());
            outputLayout.show(output, "result");
          }
          status.setText(outcome.message());
          status.setToolTipText(outcome.message());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          status.setText("Test interrupted");
        } catch (ExecutionException e) {
          status.setText("Test failed · " + e.getCause().getMessage());
        }
      }
    }.execute();
  }

  record Outcome(HttpResponse received, HttpResponse modified, String message) {}

  static Outcome test(Workspace work, Rule rule, HttpRequest request, HttpResponse sample,
      boolean send) throws IOException {
    Rule.Request metadata = ResponseOverrides.request(request);
    Rule active = rule.enabled() ? rule : rule.withEnabled(true);
    Rule.MatchResult match = active.compile(work.api.scope()::isInScope, ignored -> {})
        .evaluate(new MatchInput(metadata, request));
    if (!match.matched()) return new Outcome(null, null, "No match · " + match.reason());

    String note = rule.enabled() ? "" : " · previewed while Off";
    if (rule.mockFullResponse() && rule.executionMode() == Rule.ExecutionMode.IMMEDIATE) {
      HttpResponse response = ResponseOverrides.nativeResponse(Content.immediate(rule, metadata),
          request.httpVersion());
      return new Outcome(null, response, "Matched · generated locally" + note);
    }

    HttpResponse original = sample;
    HttpResponse received = null;
    if (send) {
      ensureLiveAllowed(work);
      HttpRequest outgoing = rule.mockFullResponse() ? ResponseOverrides.prepare(request, rule) : request;
      var exchange = work.api.http().sendRequest(outgoing);
      if (!exchange.hasResponse()) return new Outcome(null, null, "Matched · no upstream response");
      original = received = exchange.response();
    }
    if (original == null) throw new IllegalArgumentException("Enter an upstream response or enable Send request to upstream.");

    String source = send ? " · upstream response received" : " · sample response";
    if (rule.mockFullResponse())
      return new Outcome(received, ResponseOverrides.replace(original, rule, metadata), "Matched" + source + note);

    List<String> skipped = new ArrayList<>();
    ResponseTransform.Result result = ResponseTransform.applyAll(rule.responseTransforms(), request,
        original, original, skipped::add);
    return new Outcome(received, result.response(), "Matched · " + result.matched() + " response rule(s)"
        + source + note + (skipped.isEmpty() ? "" : " · skipped " + String.join("; ", skipped)));
  }

  private static void ensureLiveAllowed(Workspace work) {
    var router = work.router.config();
    if (router.enabled() && router.tools().contains("EXTENSIONS"))
      throw new IllegalStateException("Turn off Extensions in Router tools to send this test directly.");
    var replay = work.replayer.config();
    if (replay.mode() != Replay.Mode.OFF && replay.tools().contains("EXTENSIONS"))
      throw new IllegalStateException("Turn off Offline for Extensions to send this test directly.");
  }
}
