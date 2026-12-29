package changetheworld;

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
  private final JTextArea editor = new JTextArea();
  private final JLabel title = UiTheme.noHtml(new JLabel("Response"));
  private final JLabel status = UiTheme.noHtml(new JLabel("Select one recording."));
  private final JTextField query = new JTextField(22);
  private final JPanel search = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2));
  private final JButton find = StyledButton.neutral("Find");
  private final JButton edit = StyledButton.neutral("Edit");
  private final JButton save = StyledButton.primary("Save");
  private final JButton cancel = StyledButton.neutral("Cancel");
  private Selection selection;
  private Display display;
  private boolean editing, saving;
  private long generation;

  private record Selection(String collection, Replay.Exchange exchange) {}
  record Display(String text, boolean editable, String note) {}

  OfflineResponsePanel(Workspace work, Runnable editStateChanged) {
    super(new BorderLayout(5, 4));
    this.work = work;
    this.editStateChanged = editStateChanged;
    editor.setName("offline.responseText");
    editor.setFont(new Font(Font.MONOSPACED, Font.PLAIN, editor.getFont().getSize()));
    editor.setMargin(new Insets(5, 6, 5, 6));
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
    JButton previous = new JButton("Previous"), next = new JButton("Next");
    previous.addActionListener(e -> findMatch(false));
    next.addActionListener(e -> findMatch(true));
    search.add(previous);
    search.add(next);
    search.setVisible(false);
    top.add(search, BorderLayout.SOUTH);
    add(top, BorderLayout.NORTH);
    add(new JScrollPane(editor), BorderLayout.CENTER);
    add(status, BorderLayout.SOUTH);
    setMinimumSize(new Dimension(0, 120));

    find.addActionListener(e -> openFind());
    query.addActionListener(e -> findMatch(true));
    getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke("ctrl F"), "findResponse");
    getActionMap().put("findResponse", new AbstractAction() {
      @Override public void actionPerformed(java.awt.event.ActionEvent event) { openFind(); }
    });
    edit.addActionListener(e -> {
      editing = true;
      controls();
      editor.requestFocusInWindow();
      editStateChanged.run();
    });
    cancel.addActionListener(e -> {
      editing = false;
      setDisplay(display);
      editStateChanged.run();
    });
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
    long current = ++generation;
    display = null;
    search.setVisible(false);
    editor.setText("");
    title.setText(next == null ? "Response"
        : next.collection() + " · " + next.exchange().method() + " " + next.exchange().url());
    title.setToolTipText(next == null ? null : next.exchange().url());
    status.setText(next == null ? "Select one recording." : "Loading response…");
    controls();
    if (next == null) return;
    ReplayStore store = work.replayer.store();
    work.background(() -> {
      byte[] raw = store == null ? null : store.response(next.exchange().responseHash());
      Display loaded = raw == null ? new Display("", false, "Response data is unavailable.")
          : display(raw, next.exchange().method());
      work.onEdt(() -> {
        if (current == generation) setDisplay(loaded);
      });
    }, message -> {
      if (current == generation) status.setText(message);
    });
  }

  private void setDisplay(Display loaded) {
    display = loaded;
    editor.setText(loaded.text());
    editor.setCaretPosition(0);
    status.setText(loaded.note());
    controls();
  }

  private void controls() {
    editor.setEditable(editing && !saving);
    find.setEnabled(display != null && !display.text().isEmpty());
    edit.setVisible(!editing);
    edit.setEnabled(display != null && display.editable());
    save.setVisible(editing);
    cancel.setVisible(editing);
    save.setEnabled(!saving);
    cancel.setEnabled(!saving);
  }

  private void save() {
    if (!editing || saving) return;
    String text = editor.getText();
    if (text.equals(display.text())) {
      cancel.doClick();
      return;
    }
    Selection target = selection;
    saving = true;
    controls();
    status.setText("Saving response…");
    work.background(() -> {
      try {
        byte[] raw = serialize(text, target.exchange().method());
        Replay.Exchange saved = work.replayer.store().saveEditedResponse(target.collection(), target.exchange(), raw);
        boolean refreshed = refreshReplay();
        Display updated = display(raw, saved.method());
        work.onEdt(() -> {
          saving = false;
          editing = false;
          selection = new Selection(target.collection(), saved);
          setDisplay(updated);
          status.setText(refreshed ? "Response saved. Snapshot available under Snapshots."
              : "Response saved, but the replay index could not refresh.");
          editStateChanged.run();
        });
      } catch (IllegalArgumentException | IllegalStateException | Replay.QuotaExceeded e) {
        work.onEdt(() -> saveFailed(e.getMessage()));
      }
    }, this::saveFailed);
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

  private void findMatch(boolean forward) {
    String needle = query.getText();
    if (needle.isEmpty()) return;
    String text = editor.getText();
    int last = text.length() - needle.length();
    int start = forward ? Math.min(editor.getSelectionEnd(), last + 1)
        : Math.min(editor.getSelectionStart() - 1, last);
    for (int i = 0; i <= last; i++) {
      int offset = Math.floorMod(start + (forward ? i : -i), last + 1);
      if (!text.regionMatches(true, offset, needle, 0, needle.length())) continue;
      editor.requestFocusInWindow();
      editor.select(offset, offset + needle.length());
      status.setText("Match at character " + (offset + 1));
      return;
    }
    status.setText("No matches.");
  }

  static Display display(byte[] raw, String method) {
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
        return new Display(head, false, "Unsupported transfer encoding. Showing headers only.");
      if (!FRAMING.contains(name)) editableHead.append(line).append('\n');
    }
    int bodyStart = boundary + width;
    if (plain.length - bodyStart > MAX_INLINE_BYTES)
      return new Display(head, false, "Response body exceeds 1 MiB. Showing headers only.");
    try {
      byte[] bytes = BodyDecoder.decode(Arrays.copyOfRange(plain, bodyStart, plain.length), encoding,
          MAX_INLINE_BYTES);
      String body = RequestTransform.decode(bytes);
      if (body == null || (bytes.length > 0 && !isUtf8Text(media))
          || body.chars().anyMatch(c -> c < 32 && c != '\r' && c != '\n' && c != '\t'))
        return new Display(head, false, "Response body is binary or is not supported UTF-8 text. Showing headers only.");
      String statusLine = head.lines().findFirst().orElse("");
      if (!statusLine.matches("HTTP/[^ ]+ 204(?: .*|$)")) {
        if (method.equalsIgnoreCase("HEAD")) {
          if (length.matches("[0-9]+")) editableHead.append("Content-Length: ").append(length).append('\n');
        } else {
          editableHead.append("Content-Length: ").append(bytes.length).append('\n');
        }
      }
      String text = editableHead.append('\n').append(body).toString();
      try {
        Content.parseRaw(text);
        return new Display(text, true, "Stored response · editable UTF-8 view");
      } catch (IllegalArgumentException excluded) {
        return new Display(text, false, excluded.getMessage());
      }
    } catch (IOException e) {
      return new Display(head, false, "Response body cannot be decoded for inline editing. Showing headers only.");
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
    Content.Response parsed = Content.parseRaw(text);
    byte[] body = parsed.body();
    if (body.length > MAX_INLINE_BYTES) throw new IllegalArgumentException("Response body exceeds 1 MiB.");
    if (method.equalsIgnoreCase("HEAD") && body.length != 0)
      throw new IllegalArgumentException("A response to HEAD cannot contain a body.");
    StringBuilder head = new StringBuilder(text.substring(0, text.indexOf('\n')).stripTrailing()).append("\r\n");
    String representationLength = null;
    for (Content.Header h : parsed.headers()) {
      String lower = h.name().toLowerCase(Locale.ROOT);
      if (body.length > 0 && lower.equals("content-type") && !isUtf8Text(h.value()))
        throw new IllegalArgumentException("Inline editing requires a UTF-8 text Content-Type.");
      if (!FRAMING.contains(lower) && !VALIDATORS.contains(lower))
        head.append(h.name()).append(": ").append(h.value()).append("\r\n");
      if (method.equalsIgnoreCase("HEAD") && lower.equals("content-length")) {
        if (representationLength != null || !h.value().matches("[0-9]+"))
          throw new IllegalArgumentException("Invalid Content-Length for HEAD.");
        representationLength = h.value();
      }
    }
    if (parsed.status() != 204) {
      if (!method.equalsIgnoreCase("HEAD")) head.append("Content-Length: ").append(body.length).append("\r\n");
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
