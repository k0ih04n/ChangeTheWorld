package changetheworld;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import changetheworld.ui.RowActions;
import changetheworld.ui.StyledButton;
import changetheworld.ui.TableStyle;
import changetheworld.ui.UiLayout;
import java.awt.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.*;
import javax.swing.event.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;

public final class MainPanel extends JPanel implements AutoCloseable {
  private final Workspace work;
  private final Consumer<List<RuleEngine.Explanation>> testPresenter;
  private final List<Window> testDialogs = new ArrayList<>();
  private boolean closed;
  private final RuleTable table;
  private final RulesTable model = new RulesTable();
  private final TableRowSorter<RulesTable> sorter;
  private List<Rule> displayedRules;
  private final JCheckBox global = new JCheckBox("Enable overrides"),
      debug = new JCheckBox("Debug diagnostics");
  private final JTextField name = new JTextField(),
      host = new JTextField(),
      ports = new JTextField("443"),
      methods = new JTextField("GET"),
      path = new JTextField("/"),
      file = new JTextField(),
      contentType = new JTextField(),
      filter = new JTextField(),
      testMethod = new JTextField("GET"),
      testUrl = new JTextField("https://example.test/");
  private final JComboBox<String> protocol =
      new JComboBox<>(new String[] {"http", "https", "any"});
  private final JComboBox<Rule.HostMode> hostMode = new JComboBox<>(Rule.HostMode.values());
  private final JComboBox<Rule.PathMode> pathMode = new JComboBox<>(Rule.PathMode.values());
  private final JComboBox<Rule.ExecutionMode> execution =
      new JComboBox<>(Rule.ExecutionMode.values());
  private final JSpinner responseStatus = new JSpinner(new SpinnerNumberModel(200, 200, 599, 1));
  private final JTextArea responseHeaders = new JTextArea(5, 40);
  private final JPanel responseMetadata = new JPanel(new GridBagLayout());
  private final JLabel executionHint = new JLabel();
  private final JComboBox<Rule.OverrideType> type = new JComboBox<>(Rule.OverrideType.values());
  private final JCheckBox enabled = new JCheckBox("Rule enabled", true),
      query = new JCheckBox("Match query string", true),
      inScopeOnly = new JCheckBox("Only in Burp Target scope"),
      cache = new JCheckBox("Disable cache and conditional/range requests for this rule");
  private final ConditionTable conditions = new ConditionTable(this::changed);
  private final org.fife.ui.rsyntaxtextarea.RSyntaxTextArea inline;
  private final JTextArea activity = new JTextArea();
  private final CodeEditor sourceEditor;
  private MockRuleTestPanel ruleTest;
  private final JTabbedPane detailTabs = new JTabbedPane();
  private final JCheckBox mockFullResponse = new JCheckBox("Mock full response", true);
  private final JPanel responseModes = new JPanel(new CardLayout());
  private ResponseTransformPanel responseTransforms;
  private List<ResponseTransform> storedResponseTransforms = List.of();
  private final JTabbedPane responseTabs = new JTabbedPane();
  private final JToggleButton rulesToggle = new JToggleButton("Rules", true),
      activityToggle = new JToggleButton("Activity"),
      focusToggle = new JToggleButton("Focus editor");
  private final JLabel scope = new JLabel(), ruleCount = new JLabel();
  private final JLabel validationError = new JLabel();
  private final List<Component> rawSignalComponents = new ArrayList<>();
  private final java.awt.event.KeyListener rawKeyListener =
      new java.awt.event.KeyAdapter() {
        @Override
        public void keyTyped(java.awt.event.KeyEvent e) {
          rawInteraction();
        }

        @Override
        public void keyPressed(java.awt.event.KeyEvent e) {
          int key = e.getKeyCode(), modifiers = e.getModifiersEx();
          if (key == java.awt.event.KeyEvent.VK_BACK_SPACE
              || key == java.awt.event.KeyEvent.VK_DELETE
              || ((modifiers
                          & (java.awt.event.KeyEvent.CTRL_DOWN_MASK
                              | java.awt.event.KeyEvent.META_DOWN_MASK))
                      != 0
                  && (key == java.awt.event.KeyEvent.VK_V
                      || key == java.awt.event.KeyEvent.VK_X))) rawInteraction();
        }
      };
  private final java.awt.event.MouseListener rawMouseListener =
      new java.awt.event.MouseAdapter() {
        @Override
        public void mousePressed(java.awt.event.MouseEvent e) {
          if (e.isPopupTrigger() || SwingUtilities.isRightMouseButton(e)) rawInteraction();
        }
      };
  private final JButton saveButton = StyledButton.primary("Save"),
      discardButton = StyledButton.neutral("Discard"),
      ruleActionsButton = StyledButton.neutral("Actions ▾"),
      addButton = changetheworld.ui.StyledButton.primary("+ New rule");
  private final JButton testButton = new JButton("Test");
  private final JPanel sidebar;
  private final JSplitPane masterSplit, verticalSplit;
  private int rulesWidth = 330;
  private final java.beans.PropertyChangeListener themeListener =
      e -> {
        if ("lookAndFeel".equals(e.getPropertyName()))
          SwingUtilities.invokeLater(this::applyEditorTheme);
      };
  private final HttpResponseEditor raw;
  private final JPanel cards = new JPanel(new CardLayout());
  private final JLabel status = new JLabel("Select a rule or Add. Changes take effect after Save.");
  private final javax.swing.Timer timer;
  private UUID editing;
  private boolean loading, dirty, pending;
  /** Raw editor text as last loaded, saved or synced; Burp's isModified() never resets on its own. */
  private String rawBaseline = "";
  /** Last edit-like key or right-click in the raw editor (nanoTime); 0 = none since load. */
  private long rawTouchedAt;
  static final long RAW_CHECK_WINDOW_NANOS = 10_000_000_000L;
  private Rule.OverrideType shownType = Rule.OverrideType.INLINE_BODY;
  private long editRevision, diagnosticsVersion = -1;

  public MainPanel(Workspace work) {
    this(work, null);
  }

  MainPanel(Workspace work, Consumer<List<RuleEngine.Explanation>> testPresenter) {
    super(new BorderLayout(0, 8));
    this.work = work;
    this.testPresenter =
        testPresenter == null ? this::showTestResults : testPresenter;
    displayedRules = config().rules();
    setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
    raw = work.api.userInterface().createHttpResponseEditor();
    installRawSignals(raw.uiComponent());
    sourceEditor = new CodeEditor(work.api.userInterface().currentEditorFont());
    inline = sourceEditor.textArea();
    table = new RuleTable(model);
    table.setName("rules.table");
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    sorter = new TableRowSorter<>(model);
    for (int i = 0; i < model.getColumnCount(); i++) sorter.setSortable(i, false);
    table.setRowSorter(sorter);
    table.setRowHeight(88);
    TableStyle.apply(table);
    TableStyle.rightAlign(table, 2);
    table.getColumnModel().getColumn(0).setMinWidth(30);
    table.getColumnModel().getColumn(0).setMaxWidth(34);
    table.getColumnModel().getColumn(1).setPreferredWidth(245);
    table.getColumnModel().getColumn(1).setCellRenderer(new RuleCell());
    table.getColumnModel().getColumn(2).setMinWidth(48);
    table.getColumnModel().getColumn(2).setPreferredWidth(56);
    table.getColumnModel().getColumn(2).setMaxWidth(72);
    global.setSelected(config().enabled());
    debug.setSelected(config().debug());

    JPanel top = UiLayout.toolbar(UiLayout.group(null, global),
        UiLayout.group("View", rulesToggle, activityToggle, focusToggle));
    addButton.setName("rules.add");
    addButton.setToolTipText("New rule (Ctrl+N). Right-click a rule for more actions.");
    addButton.addActionListener(e -> newDraft(defaultRule()));
    add(top, BorderLayout.NORTH);
    global.addActionListener(e -> replaceRules(config().rules(), () -> {}));
    debug.addActionListener(e -> replaceRules(config().rules(), () -> {}));

    sidebar = new JPanel(new BorderLayout(0, 6));
    sidebar.setMinimumSize(new Dimension(240, 0));
    sidebar.setPreferredSize(new Dimension(330, 400));
    JPanel listHeader = new JPanel(new BorderLayout());
    ruleCount.setFont(ruleCount.getFont().deriveFont(Font.BOLD));
    listHeader.add(ruleCount, BorderLayout.NORTH);
    listHeader.add(UiLayout.toolbar(UiLayout.group(null, addButton, ruleActionsButton)), BorderLayout.CENTER);
    // The Actions button shares the row menu and keyboard shortcuts.
    RowActions ruleActions = RowActions.on(table)
        .add("New rule", () -> newDraft(defaultRule()))
        .edit("Edit conditions", () -> {
          if (selected() != null) detailTabs.setSelectedIndex(0);
        })
        .item("Duplicate", this::duplicate)
        .item("Enable / Disable", this::toggle)
        .item("Move up", KeyStroke.getKeyStroke("alt UP"), () -> {
          if (filter.getText().isBlank()) move(-1);
        })
        .item("Move down", KeyStroke.getKeyStroke("alt DOWN"), () -> {
          if (filter.getText().isBlank()) move(1);
        })
        .remove("Delete…", this::delete);
    ruleActions.install();
    ruleActionsButton.addActionListener(e -> ruleActions.menu().show(ruleActionsButton, 0, ruleActionsButton.getHeight()));
    JPanel listTop = new JPanel(new BorderLayout(0, 5));
    listTop.add(listHeader, BorderLayout.NORTH);
    JPanel filterRow = new JPanel(new BorderLayout(6, 0));
    filter.setName("rules.filter");
    filter.putClientProperty("JTextField.placeholderText", "Name, host, path or method…");
    filter.setToolTipText("Filter by rule name, host, path, methods or ports");
    JLabel filterLabel = new JLabel("Filter");
    filterLabel.setLabelFor(filter);
    filterRow.add(filterLabel, BorderLayout.WEST);
    filterRow.add(filter, BorderLayout.CENTER);
    listTop.add(filterRow, BorderLayout.SOUTH);
    sidebar.add(listTop, BorderLayout.NORTH);
    JScrollPane rulesScroll = new JScrollPane(table);
    rulesScroll.setBorder(BorderFactory.createLineBorder(borderColor()));
    sidebar.add(rulesScroll, BorderLayout.CENTER);
    JLabel orderHint = new JLabel("First enabled match wins");
    orderHint.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 0));
    sidebar.add(orderHint, BorderLayout.SOUTH);

    JPanel detail = new JPanel(new BorderLayout(0, 6));
    detail.setMinimumSize(new Dimension(0, 0));
    JPanel heading = new JPanel(new BorderLayout(8, 4));
    JPanel nameRow = new JPanel(new BorderLayout(8, 0));
    nameRow.add(new JLabel("Rule name"), BorderLayout.WEST);
    nameRow.add(name, BorderLayout.CENTER);
    nameRow.add(enabled, BorderLayout.EAST);
    name.setName("rule.name");
    enabled.setName("rule.enabled");
    heading.add(nameRow, BorderLayout.NORTH);
    scope.setMinimumSize(new Dimension(0, 18));
    scope.setBorder(BorderFactory.createEmptyBorder(1, 2, 3, 0));
    heading.add(scope, BorderLayout.SOUTH);
    detail.add(heading, BorderLayout.NORTH);

    cards.add(sourceEditor, Rule.OverrideType.INLINE_BODY.name());
    JPanel files = new JPanel(new BorderLayout(8, 10));
    files.setBorder(BorderFactory.createEmptyBorder(16, 12, 12, 12));
    JPanel fileRow = new JPanel(new BorderLayout(8, 0));
    fileRow.add(file, BorderLayout.CENTER);
    JButton browse = new JButton("Browse…");
    browse.addActionListener(e -> browse());
    fileRow.add(browse, BorderLayout.EAST);
    JPanel fileHeading = new JPanel(new BorderLayout(0, 6));
    fileHeading.add(new JLabel("Linked local file"), BorderLayout.NORTH);
    fileHeading.add(fileRow, BorderLayout.CENTER);
    files.add(fileHeading, BorderLayout.NORTH);
    JTextArea fileHelp =
        new JTextArea(
            "Edit this file in your external editor, then reload the page.\n\n"
                + "The latest bytes are read for every matching response.\n"
                + "Text and binary files are supported, up to 16 MiB.");
    fileHelp.setEditable(false);
    fileHelp.setOpaque(false);
    fileHelp.setFont(getFont());
    files.add(fileHelp, BorderLayout.CENTER);
    cards.add(files, Rule.OverrideType.LOCAL_FILE.name());
    cards.add(raw.uiComponent(), Rule.OverrideType.RAW_HTTP_RESPONSE.name());
    JPanel response = new JPanel(new BorderLayout(0, 4));
    response.setMinimumSize(new Dimension(0, 0));
    JPanel responseOptions = new JPanel(new BorderLayout(12, 0));
    responseOptions.setBorder(BorderFactory.createEmptyBorder(6, 4, 5, 4));
    JPanel kind = new JPanel(new BorderLayout(6, 0));
    kind.add(new JLabel("Override"), BorderLayout.WEST);
    kind.add(type, BorderLayout.CENTER);
    responseOptions.add(kind, BorderLayout.WEST);
    JPanel mime = new JPanel(new BorderLayout(6, 0));
    mime.add(new JLabel("Content-Type"), BorderLayout.WEST);
    mime.add(contentType, BorderLayout.CENTER);
    contentType.setToolTipText("Leave blank to preserve the original media type");
    responseOptions.add(mime, BorderLayout.CENTER);
    JPanel executionRow = new JPanel(new BorderLayout(10, 0));
    JPanel executionChoice = new JPanel(new BorderLayout(6, 0));
    executionChoice.add(new JLabel("Execution"), BorderLayout.WEST);
    executionChoice.add(execution, BorderLayout.CENTER);
    executionRow.add(executionChoice, BorderLayout.WEST);
    executionRow.add(executionHint, BorderLayout.CENTER);
    executionRow.setBorder(BorderFactory.createEmptyBorder(5, 4, 0, 4));
    execution.setName("rule.execution");
    responseStatus.setName("rule.responseStatus");
    responseHeaders.setName("rule.responseHeaders");
    JPanel responseTop = new JPanel(new BorderLayout());
    responseTop.add(executionRow, BorderLayout.NORTH);
    responseTop.add(responseOptions, BorderLayout.SOUTH);
    response.add(responseTop, BorderLayout.NORTH);
    responseTabs.setName("rule.responseTabs");
    responseTabs.addTab("Content", cards);
    JPanel policy = new JPanel(new BorderLayout(0, 8));
    field(responseMetadata, 0, "Response status", responseStatus);
    responseHeaders.setFont(work.api.userInterface().currentEditorFont());
    responseHeaders.setToolTipText("One header per line. Raw HTTP responses use their own status and headers.");
    field(responseMetadata, 1, "Response headers", new JScrollPane(responseHeaders));
    policy.add(responseMetadata, BorderLayout.NORTH);
    policy.add(UiLayout.group(null, cache), BorderLayout.CENTER);
    JPanel policyPage = new JPanel(new BorderLayout());
    JTextArea policyHint = new JTextArea("Status and custom headers apply to immediate Inline/File responses. "
        + "Raw HTTP responses use the status and headers in their content.");
    policyHint.setEditable(false);
    policyHint.setFocusable(false);
    policyHint.setOpaque(false);
    policyHint.setLineWrap(true);
    policyHint.setWrapStyleWord(true);
    policyHint.setFont(UIManager.getFont("Label.font"));
    policyHint.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
    policy.add(policyHint, BorderLayout.SOUTH);
    policyPage.add(policy, BorderLayout.NORTH);
    JScrollPane policyScroll = new JScrollPane(policyPage);
    policyScroll.setBorder(null);
    responseTabs.addTab("Headers & cache", policyScroll);
    response.add(responseTabs, BorderLayout.CENTER);
    type.setRenderer(
        new DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> list, Object value, int index, boolean selected, boolean focus) {
            return super.getListCellRendererComponent(
                list,
                value instanceof Rule.OverrideType t ? typeName(t) : value,
                index,
                selected,
                focus);
          }
        });
    JPanel responsePage = new JPanel(new BorderLayout(0, 3));
    JPanel modeHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3));
    mockFullResponse.setName("mock.fullResponse");
    modeHeader.add(mockFullResponse);
    mockFullResponse.addActionListener(e -> { updateResponseMode(); changed(); });
    responsePage.add(modeHeader, BorderLayout.NORTH);
    responseModes.add(response, Rule.ResponseMode.FULL.name());
    responsePage.add(responseModes, BorderLayout.CENTER);
    detailTabs.setName("mock.detailTabs");
    detailTabs.addTab("Conditions", matchingPanel());
    detailTabs.addTab("Response", responsePage);
    JPanel testPage = new JPanel(new BorderLayout());
    detailTabs.addTab("Test", testPage);
    detailTabs.addChangeListener(e -> {
      if (detailTabs.getSelectedComponent() != testPage) return;
      if (ruleTest == null) {
        ruleTest = new MockRuleTestPanel(work, this::captureDraft);
        testPage.add(ruleTest, BorderLayout.CENTER);
      }
      refreshRuleTestMode();
    });
    detail.add(detailTabs, BorderLayout.CENTER);

    JPanel actions = new JPanel(new BorderLayout(8, 0));
    JPanel saveActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
    saveButton.setName("rule.save");
    saveButton.setToolTipText("Save rule (Ctrl+S)");
    saveButton.addActionListener(e -> save());
    discardButton.addActionListener(
        e -> {
          Rule r =
              config().rules().stream()
                  .filter(x -> x.id().equals(editing))
                  .findFirst()
                  .orElse(null);
          load(r == null ? defaultRule() : r);
          selectId(editing);
        });
    saveActions.add(discardButton);
    saveActions.add(saveButton);
    JPanel feedback = new JPanel(new BorderLayout(0, 2));
    validationError.setName("rule.error");
    validationError.setVisible(false);
    updateErrorColor();
    feedback.add(validationError, BorderLayout.NORTH);
    status.setName("rule.status");
    status.setMinimumSize(new Dimension(0, 20));
    feedback.add(status, BorderLayout.CENTER);
    actions.add(saveActions, BorderLayout.EAST);
    actions.add(feedback, BorderLayout.CENTER);
    detail.add(actions, BorderLayout.SOUTH);
    bindSave(detail);
    bindShortcuts();

    masterSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sidebar, detail);
    masterSplit.setBorder(null);
    masterSplit.setContinuousLayout(true);
    masterSplit.setResizeWeight(0);
    masterSplit.setDividerLocation(330);
    activity.setEditable(false);
    activity.setFont(work.api.userInterface().currentEditorFont());
    activity.setRows(6);
    JPanel activityPanel = new JPanel(new BorderLayout(0, 4));
    activityPanel.setMinimumSize(new Dimension(0, 0));
    JPanel activityHeading = new JPanel(new BorderLayout());
    activityHeading.add(new JLabel("Override activity"), BorderLayout.WEST);
    button(
        activityHeading,
        "Close",
        () -> {
          activityToggle.setSelected(false);
          updateLayout();
        });
    activityPanel.add(activityHeading, BorderLayout.NORTH);
    activityPanel.add(new JScrollPane(activity), BorderLayout.CENTER);
    verticalSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, masterSplit, activityPanel);
    verticalSplit.setResizeWeight(1);
    verticalSplit.setContinuousLayout(true);
    verticalSplit.setBorder(null);
    add(verticalSplit, BorderLayout.CENTER);
    rulesToggle.addActionListener(e -> updateLayout());
    activityToggle.addActionListener(e -> updateLayout());
    focusToggle.addActionListener(
        e -> {
          if (focusToggle.isSelected()) {
            detailTabs.setSelectedIndex(1);
            responseTabs.setSelectedIndex(0);
          }
          updateLayout();
        });
    focusToggle.setName("rules.focusEditor");
    updateLayout();

    DocumentListener listener =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            changed();
          }

          public void removeUpdate(DocumentEvent e) {
            changed();
          }

          public void changedUpdate(DocumentEvent e) {
            changed();
          }
        };
    for (JTextField f : List.of(name, host, ports, methods, path, file, contentType))
      f.getDocument().addDocumentListener(listener);
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                updateFilter();
              }

              public void removeUpdate(DocumentEvent e) {
                updateFilter();
              }

              public void changedUpdate(DocumentEvent e) {
                updateFilter();
              }
            });
    sourceEditor.addContentListener(this::changed);
    responseHeaders.getDocument().addDocumentListener(listener);
    type.addActionListener(e -> {
      Rule.OverrideType now = (Rule.OverrideType) type.getSelectedItem();
      syncContent(shownType, now);
      shownType = now;
    });
    for (var box : List.of(protocol, hostMode, pathMode, type, execution))
      box.addActionListener(
          e -> {
            updateExecutionControls();
            changed();
            ((CardLayout) cards.getLayout())
                .show(cards, ((Rule.OverrideType) type.getSelectedItem()).name());
          });
    for (var box : List.of(enabled, query, inScopeOnly, cache))
      box.addActionListener(e -> changed());
    responseStatus.addChangeListener(e -> changed());
    table
        .getSelectionModel()
        .addListSelectionListener(
            e -> {
              Rule selected = selected();
              if (!e.getValueIsAdjusting()
                  && !loading
                  && selected != null
                  && !selected.id().equals(editing)) {
                if (confirmDiscard()) load(selected);
                else selectId(editing);
              }
            });
    load(defaultRule());
    updateRuleCount();
    timer =
        new javax.swing.Timer(1000, e -> refreshDiagnostics());
    timer.start();
    UIManager.addPropertyChangeListener(themeListener);
  }

  private JPanel matchingPanel() {
    JPanel fields = new JPanel(new GridBagLayout());
    fields.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
    int row = 0;
    field(fields, row++, "Protocol", protocol);
    field(fields, row++, "Destination host", pair(host, hostMode));
    field(fields, row++, "Ports", ports);
    field(fields, row++, "Methods", methods);
    field(fields, row++, "Path", pair(path, pathMode));
    field(fields, row++, "Query string", query);
    field(fields, row, "Target scope", inScopeOnly);
    protocol.setName("rule.protocol");
    host.setName("rule.host");
    hostMode.setName("rule.hostMode");
    ports.setName("rule.ports");
    methods.setName("rule.methods");
    path.setName("rule.path");
    pathMode.setName("rule.pathMode");
    query.setName("rule.matchQuery");
    inScopeOnly.setName("rule.inScopeOnly");
    ports.setToolTipText("Examples: 443, 80,443, 8000-8100, or *");
    methods.setToolTipText("Examples: GET, GET,POST, or *");
    hostMode.setToolTipText("Wildcard uses * for a whole hostname label, for example *.example.com");
    pathMode.setToolTipText("Glob uses * within one path segment, ** across segments, and ? for one character");

    JPanel conditionPanel = new JPanel(new BorderLayout(0, 5));
    conditionPanel.setBorder(BorderFactory.createEmptyBorder(0, 12, 8, 12));
    JPanel conditionHeading = new JPanel(new BorderLayout());
    conditionHeading.add(new JLabel("Conditions"), BorderLayout.WEST);
    JPanel conditionActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
    JButton addCondition = StyledButton.neutral("Add condition");
    addCondition.setName("rule.conditionAdd");
    addCondition.addActionListener(e -> conditions.addCondition());
    JButton removeCondition = StyledButton.neutral("Remove");
    removeCondition.setName("rule.conditionRemove");
    removeCondition.addActionListener(e -> conditions.removeSelectedCondition());
    conditionActions.add(addCondition);
    conditionActions.add(removeCondition);
    conditionHeading.add(conditionActions, BorderLayout.EAST);
    conditionPanel.add(conditionHeading, BorderLayout.NORTH);
    JScrollPane conditionScroll = new JScrollPane(conditions);
    conditionScroll.setPreferredSize(new Dimension(640, 150));
    conditionPanel.add(conditionScroll, BorderLayout.CENTER);
    JLabel conditionHint = new JLabel("All conditions must match (AND). NOT inverts one condition.");
    conditionHint.putClientProperty("html.disable", Boolean.TRUE);
    conditionPanel.add(conditionHint, BorderLayout.SOUTH);

    JPanel wrapper = new JPanel(new BorderLayout());
    JPanel optionsFields = new JPanel(new BorderLayout());
    optionsFields.add(fields, BorderLayout.NORTH);
    optionsFields.add(conditionPanel, BorderLayout.CENTER);
    wrapper.add(optionsFields, BorderLayout.NORTH);
    JPanel testRow = new JPanel(new BorderLayout(6, 0));
    testRow.setBorder(BorderFactory.createEmptyBorder(8, 12, 12, 12));
    testMethod.setName("rule.testMethod");
    testMethod.setPreferredSize(new Dimension(72, testMethod.getPreferredSize().height));
    testUrl.setName("rule.testUrl");
    testButton.setName("rule.testButton");
    testButton.addActionListener(e -> testUrl());
    testRow.add(testMethod, BorderLayout.WEST);
    testRow.add(testUrl, BorderLayout.CENTER);
    testRow.add(testButton, BorderLayout.EAST);
    wrapper.add(UiLayout.section("Test saved rules · no network request", testRow), BorderLayout.SOUTH);
    JPanel panel = new JPanel(new BorderLayout());
    JScrollPane scroll = new JScrollPane(wrapper);
    scroll.setBorder(null);
    panel.add(scroll, BorderLayout.CENTER);
    return panel;
  }

  private static JPanel pair(JComponent field, JComponent mode) {
    JPanel panel = new JPanel(new BorderLayout(6, 0));
    panel.add(field, BorderLayout.CENTER);
    panel.add(mode, BorderLayout.EAST);
    return panel;
  }

  private static Color borderColor() {
    Color c = UIManager.getColor("Separator.foreground");
    return c == null ? new Color(218, 222, 228) : c;
  }

  private static String typeName(Rule.OverrideType t) {
    return switch (t) {
      case INLINE_BODY -> "Inline body";
      case LOCAL_FILE -> "Local file";
      case RAW_HTTP_RESPONSE -> "Raw HTTP response";
    };
  }

  private static String modeName(Enum<?> mode) {
    String value = mode.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    return Character.toUpperCase(value.charAt(0)) + value.substring(1);
  }

  private static JMenuItem menuItem(JPopupMenu menu, String title, Runnable action) {
    JMenuItem item = new JMenuItem(title);
    item.addActionListener(e -> action.run());
    menu.add(item);
    return item;
  }

  private void bindSave(JComponent component) {
    for (String stroke : List.of("control S", "meta S")) {
      component
          .getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
          .put(KeyStroke.getKeyStroke(stroke), "save-rule");
    }
    component
        .getActionMap()
        .put(
            "save-rule",
            new javax.swing.AbstractAction() {
              public void actionPerformed(java.awt.event.ActionEvent e) {
                save();
              }
            });
  }

  private void bindShortcuts() {
    bind(this, WHEN_IN_FOCUSED_WINDOW, "control N", "new-rule", () -> newDraft(defaultRule()));
    bind(this, WHEN_IN_FOCUSED_WINDOW, "meta N", "new-rule", () -> newDraft(defaultRule()));
    bind(table, WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "control D", "duplicate-rule", this::duplicate);
  }

  private void bind(
      JComponent component, int condition, String stroke, String key, Runnable action) {
    component.getInputMap(condition).put(KeyStroke.getKeyStroke(stroke), key);
    component
        .getActionMap()
        .put(
            key,
            new AbstractAction() {
              public void actionPerformed(java.awt.event.ActionEvent e) {
                if (!pending) action.run();
              }
            });
  }

  private void updateFilter() {
    String value = filter.getText().trim().toLowerCase(Locale.ROOT);
    sorter.setRowFilter(
        value.isEmpty()
            ? null
            : new RowFilter<>() {
              @Override
              public boolean include(Entry<? extends RulesTable, ? extends Integer> entry) {
                Rule rule = displayedRules.get(entry.getIdentifier());
                return List.of(
                        rule.name(), rule.host(), rule.path(), rule.methods(), rule.ports())
                    .stream()
                    .anyMatch(field -> field.toLowerCase(Locale.ROOT).contains(value));
              }
            });
  }

  void refreshDiagnostics() {
    if (!loading && !dirty && rawDirty()) changed();
    long current = work.diagnostics.version();
    if (current == diagnosticsVersion) return;
    diagnosticsVersion = current;
    if (model.getRowCount() > 0) model.fireTableRowsUpdated(0, model.getRowCount() - 1);
    List<String> events = work.diagnostics.events();
    activity.setText(String.join("\n", events));
    activity.setCaretPosition(activity.getDocument().getLength());
    activityToggle.setText("Activity (" + events.size() + ")");
  }

  /** Reflects a configuration activated elsewhere (workspace switch, library import). EDT. */
  void externalChange(Configuration applied) {
    global.setSelected(applied.enabled());
    debug.setSelected(applied.debug());
    displayedRules = applied.rules();
    model.fireTableDataChanged();
    updateRuleCount();
  }

  private void updateRuleCount() {
    ruleCount.setText("Override rules · " + displayedRules.size());
  }

  private void updateScope() {
    String text =
        methods.getText()
            + "  "
            + protocol.getSelectedItem()
            + "://"
            + host.getText()
            + ":"
            + ports.getText()
            + path.getText();
    scope.setText(text);
    scope.setToolTipText(text);
    sourceEditor.setContentHint(contentType.getText(), path.getText());
  }

  private void updateResponseMode() {
    Rule.ResponseMode mode = responseMode();
    if (mode == Rule.ResponseMode.MATCH_REPLACE && responseTransforms == null) {
      responseTransforms = new ResponseTransformPanel(work.api.userInterface(), this::changed);
      responseTransforms.setRules(storedResponseTransforms);
      JCheckBox transformCache = new JCheckBox(cache.getText());
      transformCache.setName("mock.transformNoCache");
      transformCache.setModel(cache.getModel());
      JPanel transformsPage = new JPanel(new BorderLayout());
      transformsPage.add(UiLayout.group(null, transformCache), BorderLayout.NORTH);
      transformsPage.add(responseTransforms, BorderLayout.CENTER);
      responseModes.add(transformsPage, mode.name());
    }
    ((CardLayout) responseModes.getLayout()).show(responseModes, mode.name());
    refreshRuleTestMode();
  }

  private Rule.ResponseMode responseMode() {
    return mockFullResponse.isSelected() ? Rule.ResponseMode.FULL : Rule.ResponseMode.MATCH_REPLACE;
  }

  private void refreshRuleTestMode() {
    if (ruleTest != null) ruleTest.setImmediate(mockFullResponse.isSelected()
        && execution.getSelectedItem() == Rule.ExecutionMode.IMMEDIATE);
  }

  private void updateExecutionControls() {
    refreshRuleTestMode();
    boolean immediate = execution.getSelectedItem() == Rule.ExecutionMode.IMMEDIATE;
    responseMetadata.setVisible(
        immediate && type.getSelectedItem() != Rule.OverrideType.RAW_HTTP_RESPONSE);
    executionHint.setText(
        immediate
            ? "No upstream HTTP request · local errors return 502"
            : "Wait for upstream response, then replace");
    contentType.setToolTipText(
        immediate
            ? "Inline defaults to text/plain; Local File defaults to application/octet-stream"
            : "Leave blank to preserve the original media type");
    revalidate();
  }

  public void applyEditorTheme() {
    sourceEditor.applyTheme();
    updateErrorColor();
  }

  private void updateErrorColor() {
    Color color = UIManager.getColor("Actions.Red");
    if (color == null) color = UIManager.getColor("OptionPane.errorDialog.titlePane.foreground");
    if (color == null) {
      Color background = UIManager.getColor("Panel.background");
      boolean dark =
          background != null
              && background.getRed() * 299
                      + background.getGreen() * 587
                      + background.getBlue() * 114
                  < 128000;
      color = dark ? new Color(255, 120, 120) : new Color(180, 32, 32);
    }
    validationError.setForeground(color);
  }

  private void updateLayout() {
    boolean focus = focusToggle.isSelected(),
        showRules = rulesToggle.isSelected() && !focus,
        showActivity = activityToggle.isSelected() && !focus;
    if (sidebar.isVisible() && !showRules)
      rulesWidth = Math.max(240, masterSplit.getDividerLocation());
    sidebar.setVisible(showRules);
    masterSplit.setDividerSize(showRules ? 7 : 0);
    masterSplit.setDividerLocation(showRules ? rulesWidth : 0);
    verticalSplit.getBottomComponent().setVisible(showActivity);
    verticalSplit.setDividerSize(showActivity ? 7 : 0);
    verticalSplit.setDividerLocation(showActivity ? 0.76 : 1.0);
    rulesToggle.setEnabled(!focus);
    activityToggle.setEnabled(!focus);
    revalidate();
    repaint();
  }

  /** Burp may apply single-line table defaults after this panel has been constructed. */
  static final class RuleTable extends JTable {
    private UUID dirtyRule;

    RuleTable(javax.swing.table.TableModel model) {
      super(model);
    }

    private int minimumRuleHeight() {
      Font font = getFont();
      if (font == null) font = UIManager.getFont("Table.font");
      if (font == null) font = new Font(Font.DIALOG, Font.PLAIN, 12);
      int lineHeight =
          Math.max(
              getFontMetrics(font).getHeight(),
              getFontMetrics(font.deriveFont(Font.BOLD)).getHeight());
      Font metadata = font.deriveFont((float) Math.max(11, font.getSize() - 1));
      lineHeight = Math.max(lineHeight, getFontMetrics(metadata).getHeight());
      // Four lines, three layout gaps, vertical padding, and the table row margin.
      return Math.max(88, 4 * lineHeight + 3 + 12 + getRowMargin());
    }

    @Override
    public void setRowHeight(int height) {
      super.setRowHeight(Math.max(height, minimumRuleHeight()));
    }

    @Override
    public void setRowHeight(int row, int height) {
      super.setRowHeight(row, Math.max(height, minimumRuleHeight()));
    }

    @Override
    public void setFont(Font font) {
      super.setFont(font);
      super.setRowHeight(minimumRuleHeight());
    }

    @Override
    public void setRowMargin(int margin) {
      super.setRowMargin(margin);
      super.setRowHeight(Math.max(getRowHeight(), minimumRuleHeight()));
    }

    void setDirtyRule(UUID id) {
      if (Objects.equals(dirtyRule, id)) return;
      dirtyRule = id;
      repaint();
    }

    boolean isDirty(UUID id) {
      return Objects.equals(dirtyRule, id);
    }
  }

  static final class RuleCell extends JPanel implements javax.swing.table.TableCellRenderer {
    private final JLabel title = new JLabel(),
        target = new JLabel(),
        requestPath = new JLabel(),
        kind = new JLabel();

    RuleCell() {
      super(new GridLayout(4, 1, 0, 1));
      setBorder(BorderFactory.createEmptyBorder(6, 7, 6, 4));
      for (JLabel l : List.of(title, target, requestPath, kind)) {
        l.putClientProperty("html.disable", Boolean.TRUE);
        add(l);
      }
    }

    @Override
    public Component getTableCellRendererComponent(
        JTable table, Object value, boolean selected, boolean focus, int row, int column) {
      Rule r = (Rule) value;
      Font font = table.getFont();
      title.setFont(font.deriveFont(Font.BOLD));
      target.setFont(font);
      requestPath.setFont(font);
      kind.setFont(font.deriveFont((float) Math.max(11, font.getSize() - 1)));
      Color bg = selected ? table.getSelectionBackground() : table.getBackground(),
          fg = selected ? table.getSelectionForeground() : table.getForeground();
      Color secondary = selected ? fg : UIManager.getColor("Label.disabledForeground");
      setBackground(bg);
      title.setForeground(r.enabled() ? fg : secondary);
      for (JLabel l : List.of(target, requestPath, kind)) l.setForeground(secondary);
      title.setText((table instanceof RuleTable rules && rules.isDirty(r.id()) ? "● " : "") + r.name());
      target.setText(r.methods() + "  " + r.host() + ":" + r.ports());
      requestPath.setText(r.path());
      String matchKind =
          r.executionMode() == Rule.ExecutionMode.IMMEDIATE
              ? "Immediate"
              : modeName(r.hostMode()) + "/" + modeName(r.pathMode());
      kind.setText(
          typeName(r.type())
              + " · "
              + matchKind
              + (r.conditions().isEmpty() ? "" : " · " + r.conditions().size() + " conditions"));
      setToolTipText(r.protocol() + "://" + r.host() + ":" + r.ports() + r.path());
      return this;
    }
  }

  private Configuration config() {
    return work.engine.configuration();
  }

  private void changed() {
    if (!loading) {
      updateScope();
      editRevision++;
      setDirty(true);
      clearValidationError();
      status.setText(pending ? "Saving…" : "Unsaved changes — Save or Discard");
    }
  }

  private void setDirty(boolean value) {
    dirty = value;
    table.setDirtyRule(value ? editing : null);
  }

  private void clearValidationError() {
    validationError.setText("");
    validationError.setVisible(false);
  }

  private void validationError(String text) {
    validationError.setText(text);
    validationError.setVisible(true);
  }

  private void installRawSignals(Component component) {
    rawSignalComponents.add(component);
    component.addKeyListener(rawKeyListener);
    component.addMouseListener(rawMouseListener);
    if (component instanceof Container container)
      for (Component child : container.getComponents()) installRawSignals(child);
  }

  private void rawInteraction() {
    rawTouchedAt = System.nanoTime();
    // Copy, select-all or a context menu are not edits: the 1 s poll compares real content.
    if (type.getSelectedItem() == Rule.OverrideType.RAW_HTTP_RESPONSE
        && validationError.isVisible()) clearValidationError();
  }

  /** True only when the raw editor's text differs from what was last loaded or saved. */
  private boolean rawDirty() {
    if (type.getSelectedItem() != Rule.OverrideType.RAW_HTTP_RESPONSE || !raw.isModified())
      return false;
    // decoding up to 16 MiB every second is too costly: only shortly after an edit-like gesture
    if (rawTouchedAt == 0 || System.nanoTime() - rawTouchedAt > RAW_CHECK_WINDOW_NANOS) return false;
    try {
      return !rawText().equals(rawBaseline);
    } catch (RuntimeException e) {
      return true;
    }
  }

  private void setRaw(String text) {
    raw.setResponse(nativeResponse(text));
    rawBaseline = text;
  }

  /**
   * Carries the body across when the override type switches between Inline body and Raw HTTP
   * response, so edits made in one view show up in the other.
   */
  private void syncContent(Rule.OverrideType from, Rule.OverrideType to) {
    if (loading || from == to || sourceEditor.isLoading()) return;
    try {
      if (from == Rule.OverrideType.INLINE_BODY && to == Rule.OverrideType.RAW_HTTP_RESPONSE) {
        String current;
        try {
          current = rawText();
        } catch (RuntimeException e) {
          current = "";
        }
        String text = withBody(current, inline.getText(), contentType.getText(),
            ((Number) responseStatus.getValue()).intValue(), responseHeaders.getText());
        raw.setResponse(nativeResponse(text));
      } else if (from == Rule.OverrideType.RAW_HTTP_RESPONSE
          && to == Rule.OverrideType.INLINE_BODY) {
        String text = rawText();
        int split = text.indexOf("\r\n\r\n");
        String body = split < 0 ? "" : text.substring(split + 4);
        if (!body.equals(inline.getText()))
          sourceEditor.setSource(body, contentType.getText(), path.getText());
      }
    } catch (RuntimeException e) {
      validationError("Could not copy the body: " + e.getMessage());
    }
  }

  /**
   * Replaces the body of a raw response (building one from the status, headers and
   * Content-Type fields when it has none) and keeps Content-Length in step.
   */
  static String withBody(String rawResponse, String body, String contentType, int status,
      String extraHeaders) {
    String head;
    int split = rawResponse == null ? -1 : rawResponse.indexOf("\r\n\r\n");
    if (split >= 0) {
      head = rawResponse.substring(0, split);
    } else {
      StringBuilder h = new StringBuilder("HTTP/1.1 ").append(status).append(' ')
          .append(reason(status));
      String type = contentType == null || contentType.isBlank()
          ? "text/plain; charset=utf-8" : contentType.trim();
      h.append("\r\nContent-Type: ").append(type);
      for (String line : (extraHeaders == null ? "" : extraHeaders).split("\\R")) {
        if (line.isBlank() || line.regionMatches(true, 0, "content-length:", 0, 15)) continue;
        if (line.regionMatches(true, 0, "content-type:", 0, 13)) continue;
        h.append("\r\n").append(line.trim());
      }
      head = h.toString();
    }
    String length = "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length;
    String[] lines = head.split("\r\n", -1);
    StringBuilder out = new StringBuilder(lines[0]);
    boolean replaced = false;
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].regionMatches(true, 0, "content-length:", 0, 15)) {
        out.append("\r\n").append(length);
        replaced = true;
      } else {
        out.append("\r\n").append(lines[i]);
      }
    }
    if (!replaced) out.append("\r\n").append(length);
    return out.append("\r\n\r\n").append(body).toString();
  }

  private static String reason(int status) {
    return switch (status) {
      case 200 -> "OK";
      case 201 -> "Created";
      case 204 -> "No Content";
      case 301 -> "Moved Permanently";
      case 302 -> "Found";
      case 304 -> "Not Modified";
      case 400 -> "Bad Request";
      case 401 -> "Unauthorized";
      case 403 -> "Forbidden";
      case 404 -> "Not Found";
      case 500 -> "Internal Server Error";
      case 502 -> "Bad Gateway";
      case 503 -> "Service Unavailable";
      default -> "Status";
    };
  }

  private void setPending(boolean value) {
    pending = value;
    saveButton.setEnabled(!value);
    discardButton.setEnabled(!value);
    addButton.setEnabled(!value);
    ruleActionsButton.setEnabled(!value);
    global.setEnabled(!value);
    debug.setEnabled(!value);
    filter.setEnabled(!value);
    table.setEnabled(!value);
    if (value) status.setText("Saving…");
  }

  private boolean confirmDiscard() {
    return !(dirty || rawDirty())
        || JOptionPane.showConfirmDialog(
                this,
                "Discard unsaved rule changes?",
                "ChangeTheWorld",
                JOptionPane.OK_CANCEL_OPTION)
            == JOptionPane.OK_OPTION;
  }

  private static void field(JPanel panel, int row, String label, Component component) {
    GridBagConstraints c = new GridBagConstraints();
    c.gridy = row;
    c.gridx = 0;
    c.anchor = GridBagConstraints.WEST;
    c.insets = new Insets(2, 5, 2, 5);
    panel.add(new JLabel(label), c);
    c.gridx = 1;
    c.weightx = 1;
    c.fill = GridBagConstraints.HORIZONTAL;
    panel.add(component, c);
  }

  private static void button(Container panel, String label, Runnable action) {
    JButton b = new JButton(label);
    b.addActionListener(e -> action.run());
    panel.add(b);
  }

  public void error(String text) {
    validationError(text);
    status.setText("Operation failed");
  }

  private Rule defaultRule() {
    return new Rule(
        UUID.randomUUID(),
        true,
        "New override",
        "https",
        "example.test",
        Rule.HostMode.EXACT,
        "443",
        "GET",
        "/",
        Rule.PathMode.EXACT,
        true,
        List.of(),
        false,
        Rule.OverrideType.INLINE_BODY,
        "",
        "",
        "",
        false,
        Rule.ExecutionMode.UPSTREAM_RESPONSE,
        200,
        "");
  }

  private Rule selected() {
    int view = table.getSelectedRow();
    int i = view < 0 ? -1 : table.convertRowIndexToModel(view);
    return i < 0 || i >= displayedRules.size() ? null : displayedRules.get(i);
  }

  private void selectId(UUID id) {
    loading = true;
    try {
      table.clearSelection();
      for (int i = 0; i < displayedRules.size(); i++)
        if (id != null && displayedRules.get(i).id().equals(id)) {
          int view = table.convertRowIndexToView(i);
          if (view >= 0) table.setRowSelectionInterval(view, view);
          break;
        }
    } finally {
      loading = false;
    }
  }

  private void load(Rule r) {
    if (ruleTest != null) ruleTest.invalidateResult();
    loading = true;
    try {
      loadMetadata(r);
      sourceEditor.setSource(
          r.type() == Rule.OverrideType.INLINE_BODY ? r.content() : "", r.contentType(), r.path());
      setRaw(
          r.type() == Rule.OverrideType.RAW_HTTP_RESPONSE
              ? r.content()
              : withBody("", r.content() == null || r.type() != Rule.OverrideType.INLINE_BODY
                  ? "" : r.content(), r.contentType(), r.responseStatus(), r.responseHeaders()));
      shownType = r.type();
      ((CardLayout) cards.getLayout()).show(cards, r.type().name());
      updateScope();
      setDirty(false);
      clearValidationError();
      status.setText("Save activates this rule. Discard restores saved values.");
    } finally {
      loading = false;
    }
  }

  private void loadMetadata(Rule r) {
    editing = r.id();
    name.setText(r.name());
    host.setText(r.host());
    ports.setText(r.ports());
    methods.setText(r.methods());
    path.setText(r.path());
    file.setText(r.file());
    contentType.setText(r.contentType());
    protocol.setSelectedItem(r.protocol());
    hostMode.setSelectedItem(r.hostMode());
    pathMode.setSelectedItem(r.pathMode());
    type.setSelectedItem(r.type());
    enabled.setSelected(r.enabled());
    query.setSelected(r.matchQuery());
    conditions.setConditions(r.conditions());
    mockFullResponse.setSelected(r.mockFullResponse());
    storedResponseTransforms = r.responseTransforms();
    if (responseTransforms != null) responseTransforms.setRules(storedResponseTransforms);
    updateResponseMode();
    inScopeOnly.setSelected(r.inScopeOnly());
    cache.setSelected(r.noCache());
    execution.setSelectedItem(r.executionMode());
    responseStatus.setValue(r.responseStatus());
    responseHeaders.setText(r.responseHeaders());
    updateExecutionControls();
    ((CardLayout) cards.getLayout()).show(cards, r.type().name());
    updateScope();
  }

  public void newDraft(Rule r) {
    newDraft(r, null);
  }

  public void newDraft(Rule r, String rawSeed) {
    if (pending) return;
    if (!confirmDiscard()) return;
    selectId(null);
    load(r);
    if (rawSeed != null) setRaw(rawSeed);
    detailTabs.setSelectedIndex(rawSeed == null ? 0 : 1);
    responseTabs.setSelectedIndex(0);
    setDirty(true);
    status.setText("New rule — review scope and Save to activate");
    focusTab();
  }

  public void focusTab() {
    Component child = this;
    for (Container parent = getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof JTabbedPane tabs) tabs.setSelectedComponent(child);
      child = parent;
    }
    requestFocusInWindow();
  }

  private void applyConfiguration(
      Supplier<Configuration> build,
      Consumer<Configuration> success,
      Consumer<String> failure) {
    if (pending) return;
    clearValidationError();
    setPending(true);
    work.apply(
        build,
        applied -> {
          setPending(false);
          displayedRules = applied.rules();
          model.fireTableDataChanged();
          updateRuleCount();
          status.setText("Configuration saved");
          success.accept(applied);
        },
        message -> {
          setPending(false);
          status.setText("Changes were not saved");
          failure.accept(message);
        });
  }

  private void replaceRules(List<Rule> rules, Runnable success) {
    List<Rule> snapshot = List.copyOf(rules);
    boolean globallyEnabled = global.isSelected(), diagnosticsEnabled = debug.isSelected();
    applyConfiguration(
        () ->
            new Configuration(
                Configuration.SCHEMA_VERSION,
                globallyEnabled,
                diagnosticsEnabled,
                snapshot),
        applied -> {
          selectId(editing);
          success.run();
        },
        message -> {
          global.setSelected(config().enabled());
          debug.setSelected(config().debug());
          validationError("Configuration rejected: " + message);
          status.setText("Changes were not saved");
        });
  }

  private java.util.function.Supplier<Rule> captureDraft() {
    if (editing == null) throw new IllegalArgumentException("Select or add a Mock rule first.");
    if (sourceEditor.isLoading()) throw new IllegalArgumentException("Editor is still loading");
    Rule.OverrideType source = (Rule.OverrideType) type.getSelectedItem();
    String content = source == Rule.OverrideType.RAW_HTTP_RESPONSE ? rawText() : inline.getText();
    UUID id = editing;
    boolean ruleEnabled = enabled.isSelected(), matchQuery = query.isSelected(), noCache = cache.isSelected();
    String ruleName = name.getText(), scheme = (String) protocol.getSelectedItem();
    String hostname = host.getText(), portRange = ports.getText();
    String methodList = methods.getText(), requestPath = path.getText();
    String localFile = file.getText(), mime = contentType.getText(), headers = responseHeaders.getText();
    List<MatchCondition> matchConditions = conditions.conditions();
    Rule.ResponseMode mode = responseMode();
    List<ResponseTransform> transforms = responseTransforms == null
        ? storedResponseTransforms : responseTransforms.rules();
    int statusCode = ((Number) responseStatus.getValue()).intValue();
    Rule.HostMode hostMatch = (Rule.HostMode) hostMode.getSelectedItem();
    Rule.PathMode pathMatch = (Rule.PathMode) pathMode.getSelectedItem();
    Rule.ExecutionMode runMode = (Rule.ExecutionMode) execution.getSelectedItem();
    boolean scopeOnly = inScopeOnly.isSelected();
    return () -> new Rule(id, ruleEnabled, ruleName, scheme, hostname, hostMatch, portRange,
        methodList, requestPath, pathMatch, matchQuery, matchConditions, scopeOnly,
        source, content, localFile, mime, noCache, runMode, statusCode, headers, mode, transforms);
  }

  private void save() {
    if (pending) return;
    if (sourceEditor.isLoading()) {
      status.setText("Editor is still loading");
      return;
    }
    try {
      var draft = captureDraft();
      UUID savedId = editing;
      long savedRevision = editRevision;
      boolean globallyEnabled = global.isSelected(), diagnosticsEnabled = debug.isSelected();
      Configuration base = config();
      applyConfiguration(
          () -> {
            Rule saved = draft.get();
            List<Rule> rules = new ArrayList<>(base.rules());
            int index = -1;
            for (int i = 0; i < rules.size(); i++)
              if (rules.get(i).id().equals(saved.id())) index = i;
            if (index < 0) rules.add(saved);
            else rules.set(index, saved);
            return new Configuration(
                Configuration.SCHEMA_VERSION, globallyEnabled, diagnosticsEnabled, rules);
          },
          applied -> {
            Rule normalized = applied.rules().stream().filter(rule -> rule.id().equals(savedId))
                .findFirst().orElseThrow();
            boolean unchanged = Objects.equals(editing, savedId) && editRevision == savedRevision;
            if (unchanged && normalized.type() == Rule.OverrideType.RAW_HTTP_RESPONSE)
              try {
                unchanged = normalized.content().equals(rawText());
              } catch (RuntimeException e) {
                unchanged = false;
              }
            if (unchanged) {
              loading = true;
              try {
                loadMetadata(normalized);
              } finally {
                loading = false;
              }
              if (normalized.type() == Rule.OverrideType.RAW_HTTP_RESPONSE) setRaw(normalized.content());
              setDirty(false);
              clearValidationError();
              status.setText("Rule saved and activated");
            } else {
              setDirty(true);
              status.setText("Unsaved changes — Save or Discard");
            }
            selectId(savedId);
          },
          message -> {
            validationError("Rule not saved: " + message);
            status.setText("Changes were not saved");
          });
    } catch (RuntimeException e) {
      validationError("Rule not saved: " + e.getMessage());
      status.setText("Changes were not saved");
    }
  }

  private void testUrl() {
    String selectedMethod = testMethod.getText(), selectedUrl = testUrl.getText();
    testButton.setEnabled(false);
    runTest(() -> urlInput(selectedMethod, selectedUrl), testButton);
  }

  boolean debugEnabled() {
    return debug.isSelected();
  }

  void setDebug(boolean value) {
    if (pending || debug.isSelected() == value) return;
    debug.setSelected(value);
    replaceRules(config().rules(), () -> {});
  }

  void testRequest(HttpRequest request) {
    runTest(() -> new MatchInput(ResponseOverrides.request(request), request), null);
  }

  private void runTest(Supplier<MatchInput> input, JButton trigger) {
    work.background(
        () -> {
          try {
            List<RuleEngine.Explanation> result = work.engine.explain(input.get());
            work.onEdt(
                () -> {
                  if (trigger != null) trigger.setEnabled(true);
                  testPresenter.accept(result);
                });
          } catch (RuntimeException e) {
            String message = e.getMessage();
            work.onEdt(
                () -> {
                  if (trigger != null) trigger.setEnabled(true);
                  validationError(
                      "Could not test rules: "
                          + (message == null || message.isBlank()
                              ? e.getClass().getSimpleName()
                              : message));
                });
          }
        });
  }

  private static MatchInput urlInput(String method, String value) {
    try {
      String normalizedMethod = method.trim().toUpperCase(Locale.ROOT);
      if (normalizedMethod.isEmpty() || normalizedMethod.chars().anyMatch(Character::isWhitespace))
        throw new IllegalArgumentException("Enter one HTTP method");
      URI uri = URI.create(value.trim());
      String scheme = Objects.requireNonNullElse(uri.getScheme(), "").toLowerCase(Locale.ROOT);
      if (!Set.of("http", "https").contains(scheme) || uri.getHost() == null)
        throw new IllegalArgumentException("Enter an absolute http or https URL");
      int port = uri.getPort() >= 0 ? uri.getPort() : scheme.equals("https") ? 443 : 80;
      String target = uri.getRawPath();
      if (target == null || target.isEmpty()) target = "/";
      if (uri.getRawQuery() != null) target += "?" + uri.getRawQuery();
      return new MatchInput(new Rule.Request(scheme, uri.getHost(), port, normalizedMethod, target));
    } catch (IllegalArgumentException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Enter a valid URL", e);
    }
  }

  private static HttpResponse nativeResponse(String text) {
    return HttpResponse.httpResponse(ByteArray.byteArray(text.getBytes(StandardCharsets.UTF_8)));
  }

  private String rawText() {
    HttpResponse r = raw.getResponse();
    if (r == null) throw new IllegalArgumentException("Raw response is empty");
    if (r.toByteArray().length() > Content.MAX_BODY)
      throw new IllegalArgumentException("Raw response exceeds 16 MiB");
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
          .decode(java.nio.ByteBuffer.wrap(r.toByteArray().getBytes()))
          .toString();
    } catch (java.nio.charset.CharacterCodingException e) {
      throw new IllegalArgumentException(
          "Raw body must be UTF-8 text; use Local File for binary content");
    }
  }

  private void delete() {
    Rule r = selected();
    if (pending || r == null || !confirmDiscard()) return;
    if (JOptionPane.showConfirmDialog(
            this, "Delete selected rule?", "ChangeTheWorld", JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) return;
    var rules = new ArrayList<>(config().rules());
    int deletedIndex = rules.indexOf(r);
    rules.remove(r);
    AtomicReference<Rule> emptyDraft = new AtomicReference<>();
    boolean globallyEnabled = global.isSelected(), diagnosticsEnabled = debug.isSelected();
    applyConfiguration(
        () -> {
          if (rules.isEmpty()) emptyDraft.set(defaultRule());
          return new Configuration(
              Configuration.SCHEMA_VERSION, globallyEnabled, diagnosticsEnabled, rules);
        },
        applied -> {
          Rule next =
              applied.rules().isEmpty()
                  ? emptyDraft.get()
                  : applied.rules().get(Math.min(deletedIndex, applied.rules().size() - 1));
          load(next);
          selectId(applied.rules().isEmpty() ? null : next.id());
        },
        message -> {
          validationError("Rule was not deleted: " + message);
          status.setText("Changes were not saved");
        });
  }

  private void duplicate() {
    Rule r = selected();
    if (pending || r == null) return;
    boolean discard = dirty || rawDirty();
    if (discard && !confirmDiscard()) return;
    if (discard || !Objects.equals(editing, r.id())) load(r);
    loading = true;
    try {
      editing = UUID.randomUUID();
      name.setText(r.name() + " (copy)");
    } finally {
      loading = false;
    }
    selectId(null);
    setDirty(true);
    status.setText("Duplicated rule — review and Save to activate");
    focusTab();
  }

  private void toggle() {
    Rule r = selected();
    if (r != null) toggle(r, !r.enabled());
  }

  private void toggle(Rule rule, boolean value) {
    if (pending || rule.enabled() == value) return;
    boolean discard =
        Objects.equals(editing, rule.id()) && (dirty || rawDirty());
    if (discard && !confirmDiscard()) {
      int row = displayedRules.indexOf(rule);
      if (row >= 0) model.fireTableCellUpdated(row, 0);
      return;
    }
    Configuration base = config();
    boolean globallyEnabled = global.isSelected(), diagnosticsEnabled = debug.isSelected();
    AtomicReference<Rule> updated = new AtomicReference<>();
    applyConfiguration(
        () -> {
          List<Rule> rules = new ArrayList<>(base.rules());
          int index = -1;
          for (int i = 0; i < rules.size(); i++)
            if (rules.get(i).id().equals(rule.id())) index = i;
          if (index < 0) throw new IllegalArgumentException("Rule no longer exists");
          Rule changed = rules.get(index).withEnabled(value);
          updated.set(changed);
          rules.set(index, changed);
          return new Configuration(
              Configuration.SCHEMA_VERSION, globallyEnabled, diagnosticsEnabled, rules);
        },
        applied -> {
          if (Objects.equals(editing, rule.id())) {
            if (discard) load(updated.get());
            else {
              loading = true;
              try {
                enabled.setSelected(value);
              } finally {
                loading = false;
              }
            }
          }
          selectId(editing);
          status.setText(value ? "Rule enabled" : "Rule disabled");
        },
        message -> {
          validationError("Rule was not changed: " + message);
          status.setText("Changes were not saved");
        });
  }

  private void move(int delta) {
    Rule r = selected();
    if (pending || r == null || !filter.getText().isBlank()) return;
    var rules = new ArrayList<>(config().rules());
    int i = rules.indexOf(r), j = i + delta;
    if (j < 0 || j >= rules.size()) return;
    Collections.swap(rules, i, j);
    replaceRules(rules, () -> selectId(r.id()));
  }

  private void browse() {
    JFileChooser chooser = new JFileChooser();
    if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
      file.setText(chooser.getSelectedFile().getAbsolutePath());
  }

  private void showTestResults(List<RuleEngine.Explanation> results) {
    if (closed) return;
    JDialog dialog = RuleTestResults.show(this, results);
    testDialogs.add(dialog);
    dialog.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowClosed(java.awt.event.WindowEvent e) {
            testDialogs.remove(dialog);
          }
        });
  }

  /** Visible for tests: rule-test dialogs still open. */
  int openTestDialogs() {
    return testDialogs.size();
  }

  @Override
  public void close() {
    closed = true;
    // Modeless dialogs are top-level windows and would outlive an unloaded extension.
    for (Window dialog : List.copyOf(testDialogs)) dialog.dispose();
    testDialogs.clear();
    timer.stop();
    sourceEditor.close();
    for (Component component : rawSignalComponents) {
      component.removeKeyListener(rawKeyListener);
      component.removeMouseListener(rawMouseListener);
    }
    rawSignalComponents.clear();
    UIManager.removePropertyChangeListener(themeListener);
  }

  private final class RulesTable extends AbstractTableModel {
    private final String[] columns = {"On", "Rule / target", "Hits"};

    public int getRowCount() {
      return displayedRules.size();
    }

    public int getColumnCount() {
      return columns.length;
    }

    public String getColumnName(int c) {
      return columns[c];
    }

    public Class<?> getColumnClass(int c) {
      return c == 0 ? Boolean.class : c == 2 ? Long.class : Rule.class;
    }

    @Override
    public boolean isCellEditable(int row, int column) {
      return column == 0 && !pending;
    }

    @Override
    public void setValueAt(Object value, int row, int column) {
      if (column != 0 || pending || !(value instanceof Boolean selected)) return;
      List<Rule> rules = displayedRules;
      if (row >= 0 && row < rules.size()) toggle(rules.get(row), selected);
    }

    public Object getValueAt(int i, int c) {
      Rule r = displayedRules.get(i);
      return switch (c) {
        case 0 -> r.enabled();
        case 1 -> r;
        default -> work.diagnostics.hits(r.id());
      };
    }
  }
}
