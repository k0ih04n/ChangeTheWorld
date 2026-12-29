package changetheworld;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import changetheworld.ui.StyledButton;
import changetheworld.ui.UiTheme;
import java.awt.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import javax.swing.*;

/** View and edit a copy of the selected recording. All store access runs on the workspace worker. */
final class OfflineResponsePanel extends JPanel {
  static final int MAX_INLINE_BYTES = 1 << 20;
  private static final Set<String> FRAMING = Set.of("content-length", "content-encoding",
      "transfer-encoding", "trailer");
  private static final Set<String> VALIDATORS = Set.of("etag", "content-md5", "digest",
      "content-digest", "repr-digest");

  private final Workspace work;
  private final Runnable editStateChanged;
  private final CardLayout views = new CardLayout();
  private final JPanel editorPane = new JPanel(views);
  private HttpResponseEditor viewer, editor;
  private final JLabel title = UiTheme.noHtml(new JLabel("Response"));
  private final JLabel status = UiTheme.noHtml(new JLabel("Select one recording."));
  private final JTextField query = new JTextField(22);
  private final JPanel search = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2));
  private final JButton find = StyledButton.neutral("Find");
  private final JButton edit = StyledButton.neutral("Edit");
  private final JButton save = StyledButton.primary("Save");
  private final JButton cancel = StyledButton.neutral("Cancel");
  private volatile Selection selection;
  private Display display;
  private HttpResponse response;
  private boolean editing, saving;
  private boolean previewQueued;

  private record Selection(String collection, Replay.Exchange exchange) {}
  record Display(String text, boolean editable, String note) {}

  OfflineResponsePanel(Workspace work, Runnable editStateChanged) {
    super(new BorderLayout(5, 4));
    this.work = work;
    this.editStateChanged = editStateChanged;
    JPanel header = new JPanel(new BorderLayout(5, 0));
    header.add(title, BorderLayout.CENTER);
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
    for (JButton button : new JButton[] {find, edit, save, cancel}) buttons.add(button);
    header.add(buttons, BorderLayout.EAST);
    JPanel top = new JPanel(new BorderLayout());
    top.add(header, BorderLayout.NORTH);
    JLabel searchLabel = new JLabel("Find");
    searchLabel.setLabelFor(query);
    search.add(searchLabel);
    search.add(query);
    JButton highlight = new JButton("Highlight");
    highlight.addActionListener(e -> activeEditor().setSearchExpression(query.getText()));
    search.add(highlight);
    search.setVisible(false);
    top.add(search, BorderLayout.SOUTH);
    add(top, BorderLayout.NORTH);
    editorPane.add(new JLabel("No response selected", SwingConstants.CENTER), "empty");
    add(editorPane, BorderLayout.CENTER);
    add(status, BorderLayout.SOUTH);
    setMinimumSize(new Dimension(0, 120));

    find.addActionListener(e -> openFind());
    query.addActionListener(e -> activeEditor().setSearchExpression(query.getText()));
    getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke("ctrl F"), "findResponse");
    getActionMap().put("findResponse", new AbstractAction() {
      @Override public void actionPerformed(java.awt.event.ActionEvent event) { openFind(); }
    });
    edit.addActionListener(e -> beginEdit());
    cancel.addActionListener(e -> finishEditing());
    save.addActionListener(e -> save());
    controls();
  }

  boolean editing() { return editing; }

  void showRecording(String collection, Replay.Exchange exchange) {
    if (editing) return;
    Selection next = exchange == null ? null : new Selection(collection, exchange);
    if (next == null ? selection == null : selection != null
        && next.collection().equals(selection.collection())
        && next.exchange().id().equals(selection.exchange().id())
        && next.exchange().responseHash().equals(selection.exchange().responseHash())) return;
    load(next);
  }

  private void load(Selection next) {
    selection = next;
    display = null;
    response = null;
    query.setText("");
    search.setVisible(false);
    title.setText(next == null ? "Response"
        : next.collection() + " · " + next.exchange().method() + " " + next.exchange().url());
    title.setToolTipText(next == null ? null : next.exchange().url());
    status.setText(next == null ? "Select one recording." : "Loading response…");
    controls();
    queuePreview();
  }

  private void queuePreview() {
    Selection queued = selection;
    if (queued == null || previewQueued) return;
    previewQueued = true;
    work.background(() -> {
      Selection next = selection;
      try {
        ReplayStore store = work.replayer.store();
        byte[] raw = next == null || store == null ? null : store.response(next.exchange().responseHash());
        if (raw == null) {
          work.onEdt(() -> finishPreview(next, null, null, "Response data is unavailable."));
        } else {
          Display loaded = display(raw, next.exchange().method());
          // Present searchable plain text for encodings we can decode. Keep the stored bytes unchanged.
          HttpResponse stored = nativeResponse(raw);
          String encoding = stored.headerValue("Content-Encoding");
          HttpResponse nativeResponse = loaded.editable()
              && !"HEAD".equalsIgnoreCase(next.exchange().method())
              && encoding != null && !encoding.isBlank() && !encoding.strip().equalsIgnoreCase("identity")
              ? nativeResponse(serialize(loaded.text(), next.exchange().method(), false)) : stored;
          work.onEdt(() -> finishPreview(next, nativeResponse, loaded, null));
        }
      } catch (RuntimeException e) {
        work.onEdt(() -> finishPreview(next, null, null, "Response editor could not open the recording."));
      }
    }, message -> finishPreview(queued, null, null, message));
  }

  private void finishPreview(Selection loaded, HttpResponse message, Display preview, String error) {
    previewQueued = false;
    if (loaded != selection) {
      queuePreview();
      return;
    }
    if (loaded == null) return;
    if (message != null) {
      try {
        setDisplay(message, preview);
        return;
      } catch (RuntimeException e) {
        error = "Response editor could not open the recording.";
      }
    }
    selection = null; // Clicking the same row can retry.
    status.setText(error);
  }

  private void setDisplay(HttpResponse nativeResponse, Display loaded) {
    if (viewer == null) {
      var view = work.api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY);
      editorPane.add(view.uiComponent(), "view");
      viewer = view;
    }
    viewer.setResponse(nativeResponse);
    viewer.setSearchExpression(query.getText());
    response = nativeResponse;
    display = loaded;
    status.setText(loaded.editable() ? "Stored response" : loaded.note());
    controls();
  }

  private static HttpResponse nativeResponse(byte[] raw) {
    return HttpResponse.httpResponse(ByteArray.byteArray(raw));
  }

  private void beginEdit() {
    try {
      if (editor == null) {
        var view = work.api.userInterface().createHttpResponseEditor();
        editorPane.add(view.uiComponent(), "edit");
        editor = view;
      }
      editor.setResponse(nativeResponse(serialize(display.text(), selection.exchange().method())));
      editor.setSearchExpression(query.getText());
      editing = true;
      status.setText("HEAD".equalsIgnoreCase(selection.exchange().method())
          ? "Editing HEAD headers" : "Editing · gzip/deflate content is saved as plain UTF-8");
      controls();
      editStateChanged.run();
    } catch (RuntimeException e) {
      status.setText("Cannot edit · " + e.getMessage());
    }
  }

  private void finishEditing() {
    editing = false;
    if (viewer != null) viewer.setSearchExpression(query.getText());
    status.setText("Stored response");
    controls();
    editStateChanged.run();
  }

  private HttpResponseEditor activeEditor() {
    return editing && !saving ? editor : viewer;
  }

  private void controls() {
    views.show(editorPane, response == null ? "empty" : editing && !saving ? "edit" : "view");
    find.setEnabled(response != null && !saving);
    query.setEnabled(response != null && !saving);
    edit.setVisible(!editing);
    edit.setEnabled(display != null && display.editable());
    save.setVisible(editing);
    cancel.setVisible(editing);
    save.setEnabled(!saving);
    cancel.setEnabled(!saving);
  }

  private void save() {
    if (!editing || saving) return;
    byte[] edited;
    try {
      if (!editor.isModified()) {
        finishEditing();
        return;
      }
      HttpResponse message = editor.getResponse();
      if (message == null) throw new IllegalArgumentException("Response is empty.");
      ByteArray bytes = message.toByteArray();
      if (bytes.length() > MAX_INLINE_BYTES + (64 << 10) + 4)
        throw new IllegalArgumentException("Response exceeds the inline editing limit.");
      edited = bytes.getBytes();
    } catch (RuntimeException e) {
      saveFailed(e.getMessage());
      return;
    }
    Selection target = selection;
    saving = true;
    controls();
    status.setText("Saving response…");
    work.background(() -> {
      try {
        byte[] raw = serializeEdited(edited, target.exchange().method());
        Display updated = display(raw, target.exchange().method());
        HttpResponse updatedView = nativeResponse(raw);
        Replay.Exchange saved = work.replayer.store().saveEditedResponse(target.collection(), target.exchange(), raw);
        boolean refreshed = refreshReplay();
        work.onEdt(() -> {
          saving = false;
          editing = false;
          selection = new Selection(target.collection(), saved);
          try {
            setDisplay(updatedView, updated);
            status.setText(refreshed ? "Response saved. Snapshot available under Snapshots."
                : "Response saved, but the replay index could not refresh.");
          } catch (RuntimeException e) {
            status.setText("Response saved, but the editor could not display it.");
            controls();
          }
          editStateChanged.run();
        });
      } catch (IllegalArgumentException | IllegalStateException | Replay.QuotaExceeded e) {
        work.onEdt(() -> saveFailed(e.getMessage()));
      }
    }, this::saveFailed);
  }

  static byte[] serializeEdited(byte[] bytes, String method) {
    String head = new String(bytes, 0, Math.min(bytes.length, (64 << 10) + 4),
        StandardCharsets.ISO_8859_1);
    int boundary = head.indexOf("\r\n\r\n"), width = 4;
    if (boundary < 0) {
      boundary = head.indexOf("\n\n");
      width = 2;
    }
    if (boundary < 0) throw new IllegalArgumentException("Response needs a blank line after its headers.");
    int bodyStart = boundary + width;
    if (bytes.length - bodyStart > MAX_INLINE_BYTES)
      throw new IllegalArgumentException("Response body exceeds 1 MiB.");
    String body = RequestTransform.decode(Arrays.copyOfRange(bytes, bodyStart, bytes.length));
    if (body == null) throw new IllegalArgumentException("Edited response body is not valid UTF-8.");
    return serialize(head.substring(0, bodyStart) + body, method);
  }

  private boolean refreshReplay() {
    try {
      work.replayer.reindex();
      return true;
    } catch (RuntimeException e) {
      work.diagnostics.message("Response saved; replay index refresh failed.", true);
      return false;
    }
  }

  private void saveFailed(String message) {
    saving = false;
    controls();
    status.setText("Save failed · " + message);
  }

  private void openFind() {
    if (!find.isEnabled()) return;
    search.setVisible(true);
    query.requestFocusInWindow();
    query.selectAll();
  }

  static Display display(byte[] raw, String method) {
    boolean headRequest = method.equalsIgnoreCase("HEAD");
    byte[] plain = Replayer.normalize(raw);
    String wire = new String(plain, 0, Math.min(plain.length, (64 << 10) + 4),
        StandardCharsets.ISO_8859_1);
    int boundary = wire.indexOf("\r\n\r\n"), width = 4;
    if (boundary < 0) {
      boundary = wire.indexOf("\n\n");
      width = 2;
    }
    if (boundary < 0) return new Display(wire, false, "Response headers are incomplete or too large.");
    String head = wire.substring(0, boundary).replace("\r\n", "\n");
    StringBuilder editableHead = new StringBuilder();
    String encoding = null;
    String media = "";
    String length = "";
    for (String line : head.split("\n")) {
      int colon = line.indexOf(':');
      String name = colon < 0 ? "" : line.substring(0, colon).toLowerCase(Locale.ROOT);
      if (name.equals("content-encoding")) encoding = line.substring(colon + 1);
      if (name.equals("content-type")) media = line.substring(colon + 1);
      if (name.equals("content-length")) length = line.substring(colon + 1).trim();
      if (name.equals("transfer-encoding"))
        return new Display(head, false, "Unsupported transfer encoding. Body editing is disabled.");
      if (!FRAMING.contains(name) || headRequest && name.equals("content-encoding"))
        editableHead.append(line).append('\n');
    }
    int bodyStart = boundary + width;
    if (plain.length - bodyStart > MAX_INLINE_BYTES)
      return new Display(head, false, "Response body exceeds 1 MiB. Body editing is disabled.");
    try {
      byte[] bytes = bodyStart == plain.length ? new byte[0]
          : BodyDecoder.decode(Arrays.copyOfRange(plain, bodyStart, plain.length), encoding, MAX_INLINE_BYTES);
      String body = RequestTransform.decode(bytes);
      if (body == null || (bytes.length > 0 && !isUtf8Text(media))
          || body.chars().anyMatch(c -> c < 32 && c != '\r' && c != '\n' && c != '\t'))
        return new Display(head, false, "Response body is binary or is not supported UTF-8 text. Body editing is disabled.");
      String statusLine = head.lines().findFirst().orElse("");
      if (!statusLine.matches("HTTP/[^ ]+ 204(?: .*|$)")) {
        if (headRequest) {
          if (length.matches("[0-9]+")) editableHead.append("Content-Length: ").append(length).append('\n');
        } else {
          editableHead.append("Content-Length: ").append(bytes.length).append('\n');
        }
      }
      String text = editableHead.append('\n').append(body).toString();
      try {
        Content.parseRaw(text, headRequest);
        return new Display(text, true, "Stored response · editable UTF-8 view");
      } catch (IllegalArgumentException excluded) {
        return new Display(text, false, excluded.getMessage());
      }
    } catch (IOException e) {
      return new Display(head, false, "Response body cannot be decoded for inline editing. Body editing is disabled.");
    }
  }

  private static boolean isUtf8Text(String contentType) {
    String type = contentType.trim().toLowerCase(Locale.ROOT);
    String[] fields = type.split(";", -1);
    for (int i = 1; i < fields.length; i++) {
      String[] part = fields[i].split("=", 2);
      if (part.length == 2 && part[0].trim().equals("charset")) {
        String charset = part[1].trim().replace("\"", "");
        if (!charset.equals("utf-8") && !charset.equals("utf8")) return false;
      }
    }
    String mime = fields[0].trim();
    return mime.isEmpty() || mime.startsWith("text/") || mime.endsWith("+json")
        || mime.endsWith("+xml") || Set.of("application/json", "application/xml",
            "application/javascript", "application/x-javascript", "application/ecmascript",
            "image/svg+xml", "application/x-www-form-urlencoded").contains(mime);
  }

  static byte[] serialize(String text, String method) {
    return serialize(text, method, true);
  }

  private static byte[] serialize(String text, String method, boolean dropValidators) {
    boolean headRequest = method.equalsIgnoreCase("HEAD");
    Content.Response parsed = Content.parseRaw(text, headRequest);
    byte[] body = parsed.body();
    if (body.length > MAX_INLINE_BYTES) throw new IllegalArgumentException("Response body exceeds 1 MiB.");
    StringBuilder head = new StringBuilder(text.substring(0, text.indexOf('\n')).stripTrailing()).append("\r\n");
    String representationLength = null;
    for (Content.Header h : parsed.headers()) {
      String lower = h.name().toLowerCase(Locale.ROOT);
      if (body.length > 0 && lower.equals("content-type") && !isUtf8Text(h.value()))
        throw new IllegalArgumentException("Inline editing requires a UTF-8 text Content-Type.");
      if ((!FRAMING.contains(lower) || headRequest && lower.equals("content-encoding"))
          && (!dropValidators || headRequest || !VALIDATORS.contains(lower)))
        head.append(h.name()).append(": ").append(h.value()).append("\r\n");
      if (headRequest && lower.equals("content-length")) {
        if (representationLength != null || !h.value().matches("[0-9]+"))
          throw new IllegalArgumentException("Invalid Content-Length for HEAD.");
        representationLength = h.value();
      }
    }
    if (parsed.status() != 204) {
      if (!headRequest) head.append("Content-Length: ").append(body.length).append("\r\n");
      else if (representationLength != null)
        head.append("Content-Length: ").append(representationLength).append("\r\n");
    }
    head.append("\r\n");
    if (!StandardCharsets.ISO_8859_1.newEncoder().canEncode(head))
      throw new IllegalArgumentException("HTTP headers contain characters outside ISO-8859-1.");
    byte[] prefix = head.toString().getBytes(StandardCharsets.ISO_8859_1);
    byte[] raw = Arrays.copyOf(prefix, prefix.length + body.length);
    System.arraycopy(body, 0, raw, prefix.length, body.length);
    return raw;
  }
}
