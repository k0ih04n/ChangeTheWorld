package changetheworld;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.ui.UserInterface;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import changetheworld.ui.StyledButton;
import changetheworld.ui.UiTheme;
import java.awt.*;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.*;

/** Local preview of a single request transform draft. */
final class RequestTransformTestPanel extends JPanel {
  private final HttpRequestEditor input;
  private final HttpRequestEditor output;
  private final JComboBox<String> protocol = new JComboBox<>(new String[] {"HTTP", "HTTPS"});
  private final JLabel status = UiTheme.noHtml(new JLabel("No request is sent."));
  private final CardLayout resultLayout = new CardLayout();
  private final JPanel result = new JPanel(resultLayout);

  RequestTransformTestPanel(UserInterface ui, Supplier<RequestTransform> draft) {
    super(new BorderLayout(6, 6));
    setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
    input = ui.createHttpRequestEditor();
    output = ui.createHttpRequestEditor(EditorOptions.READ_ONLY);
    input.setRequest(HttpRequest.httpRequest(
        HttpService.httpService("example.test", 80, false),
        "GET / HTTP/1.1\r\nHost: example.test\r\n\r\n"));

    JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    JLabel protocolLabel = new JLabel("Protocol");
    protocolLabel.setLabelFor(protocol);
    protocol.setName("router.transformTestProtocol");
    JButton preview = StyledButton.primary("Preview");
    preview.setName("router.transformTestPreview");
    controls.add(protocolLabel);
    controls.add(protocol);
    controls.add(preview);
    add(controls, BorderLayout.NORTH);

    result.add(new JLabel("Run Preview to see the modified request.", SwingConstants.CENTER), "empty");
    result.add(output.uiComponent(), "modified");
    JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
        editorPanel("Original request", input.uiComponent()), editorPanel("Modified request", result));
    split.setContinuousLayout(true);
    split.setResizeWeight(0.5);
    add(split, BorderLayout.CENTER);
    SwingUtilities.invokeLater(() -> split.setDividerLocation(0.5));
    status.setName("router.transformTestStatus");
    add(status, BorderLayout.SOUTH);
    preview.addActionListener(e -> preview(draft));
  }

  private static JPanel editorPanel(String title, Component editor) {
    JPanel panel = new JPanel(new BorderLayout(0, 4));
    panel.add(new JLabel(title), BorderLayout.NORTH);
    panel.add(editor, BorderLayout.CENTER);
    panel.setMinimumSize(new Dimension(0, 0));
    return panel;
  }

  private void preview(Supplier<RequestTransform> draft) {
    resultLayout.show(result, "empty");
    status.setToolTipText(null);
    try {
      RequestTransform rule = draft.get();
      if (rule == null) {
        status.setText("Fix the validation errors on the Rule tab.");
        return;
      }
      HttpRequest request = input.getRequest();
      if (request == null) throw new IllegalArgumentException("Enter an HTTP request first.");
      HttpRequest normalized = withPreviewService(request, protocol.getSelectedIndex() == 1);
      // A rule can be checked before enabling it for live traffic.
      RequestTransform enabled = rule.enabled() ? rule : new RequestTransform(
          rule.id(), true, rule.name(), rule.conditions(), rule.actions());
      if (!enabled.matches(normalized)) {
        status.setText("No match · the rule's conditions were not met.");
        return;
      }
      List<String> skipped = new ArrayList<>();
      HttpRequest modified = enabled.apply(normalized, skipped::add);
      output.setRequest(modified);
      boolean changed = !Arrays.equals(normalized.toByteArray().getBytes(),
          modified.toByteArray().getBytes());
      resultLayout.show(result, "modified");
      String message = changed ? "Matched · request modified" : "Matched · no changes";
      if (!rule.enabled()) message += " · previewed while Off";
      if (!skipped.isEmpty()) message += " · skipped " + String.join(", ", skipped);
      status.setText(message);
      status.setToolTipText(message);
    } catch (RuntimeException e) {
      status.setText("Preview failed · " + e.getMessage());
    }
  }

  static HttpRequest withPreviewService(HttpRequest request, boolean https) {
    String authority = request.headerValue("Host");
    if (authority == null || authority.isBlank()) authority = request.headerValue(":authority");
    if (authority == null || authority.isBlank())
      throw new IllegalArgumentException("Enter a Host header or :authority.");
    String scheme = https ? "https" : "http";
    try {
      URI uri = new URI(scheme + "://" + authority.trim());
      if (uri.getHost() == null || uri.getRawUserInfo() != null || !uri.getRawPath().isEmpty()
          || uri.getRawQuery() != null || uri.getRawFragment() != null
          || uri.getPort() == 0 || uri.getPort() > 65535 || authority.trim().endsWith(":"))
        throw new IllegalArgumentException("Invalid request host or port.");
      int port = uri.getPort() == -1 ? (https ? 443 : 80) : uri.getPort();
      return request.withService(HttpService.httpService(uri.getHost(), port, https));
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("Invalid request host or port.");
    }
  }
}
