package changetheworld;

import burp.api.montoya.MontoyaApi;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;

/** One bounded I/O queue; shutdown cancels queued work and stops the UI timer. */
public final class Workspace implements AutoCloseable {
  public final MontoyaApi api;
  public final RuleEngine engine;
  public final Router router;
  public final Replayer replayer;
  static final long REPLAY_QUOTA = 512L * 1024 * 1024;
  public final Diagnostics diagnostics;
  private final ProjectStore store;
  private final ThreadPoolExecutor io =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(16),
          r -> {
            Thread t = new Thread(r, "ChangeTheWorld-IO");
            t.setDaemon(true);
            return t;
          });
  /**
   * Recording has its own worker so bursts never reject the user's actions. Its backlog is bounded
   * in bytes by {@link Replayer#MAX_QUEUED_BYTES}, so the queue itself needs no count limit.
   */
  private final ThreadPoolExecutor recorder =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.MILLISECONDS,
          new java.util.concurrent.LinkedBlockingQueue<>(),
          r -> {
            Thread t = new Thread(r, "ChangeTheWorld-record");
            t.setDaemon(true);
            return t;
          });
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicBoolean saveRequested = new AtomicBoolean();
  private final AtomicBoolean routerSaveRequested = new AtomicBoolean();
  private final Object activationLock = new Object();
  private volatile MainPanel panel;
  private volatile CollectionsPanel collections;
  private volatile RouterPanel routes;
  private volatile WorkspaceBar bar;
  private volatile javax.swing.JTabbedPane tabs;
  private volatile SettingsPanel settings;
  private volatile Profiles.Library profiles = Profiles.Library.empty();
  private final Replayer.Config startupReplay;

  public Workspace(MontoyaApi api) {
    this(api, api.scope()::isInScope);
  }

  public Workspace(MontoyaApi api, Predicate<String> inScope) {
    this(api, inScope, false);
  }

  /** Burp's startup callback must not scan recorded payloads on its loading thread. */
  public static Workspace forExtension(MontoyaApi api) {
    return new Workspace(api, api.scope()::isInScope, true);
  }

  private Workspace(MontoyaApi api, Predicate<String> inScope, boolean deferReplayStore) {
    this.api = api;
    diagnostics = new Diagnostics(api.logging());
    engine =
        new RuleEngine(
            inScope,
            (rule, reason) ->
                diagnostics.message(reason + " while matching rule " + rule.id(), true));
    router = new Router(inScope);
    ProjectStore candidate = null;
    try {
      candidate = new ProjectStore(api.persistence().extensionData());
    } catch (RuntimeException e) {
      diagnostics.message(
          "Project persistence unavailable; session only. Export a project package before unloading.", true);
    }
    store = candidate;
    replayer = new Replayer(deferReplayStore ? null : openReplayStore(), this::record, inScope);
    startupReplay = deferReplayStore && store != null ? readStartupReplay() : null;
    if (startupReplay != null) replayer.guardStrictStartup(startupReplay);
  }

  private Replayer.Config readStartupReplay() {
    try {
      return store.loadReplay();
    } catch (RuntimeException e) {
      diagnostics.message("Saved Offline settings could not be read at startup.", true);
      return null;
    }
  }

  private ReplayStore openReplayStore() {
    if (store == null) return null;
    try {
      return store.openReplayStore(REPLAY_QUOTA);
    } catch (RuntimeException e) {
      diagnostics.message("Offline collections could not be loaded; replay disabled ("
          + e.getClass().getSimpleName() + ").", true);
      return null;
    }
  }

  public ProjectStore store() {
    return store;
  }

  public boolean isClosed() {
    return closed.get();
  }

  public void start() {
    background(
        () -> {
          if (store != null)
            try {
              engine.update(store.load());
            } catch (RuntimeException e) {
              engine.update(
                  new Configuration(
                      Configuration.SCHEMA_VERSION, false, false, java.util.List.of()));
              diagnostics.message(
                  "Saved configuration could not be loaded; engine disabled. Existing data retained"
                      + " until an explicit save. " + configurationError(e),
                  true);
            }
          if (store != null)
            try {
              router.update(store.loadRouter());
            } catch (RuntimeException e) {
              router.update(Router.Config.empty().with(false, "", java.util.Map.of(), null));
              diagnostics.message(
                  "Saved router configuration could not be loaded; router disabled. Existing data"
                      + " retained until an explicit save.",
                  true);
            }
          if (store != null)
            try {
              profiles = store.loadProfiles();
            } catch (RuntimeException e) {
              diagnostics.message("Saved workspaces could not be loaded.", true);
            }
          if (closed.get()) return;
          if (replayer.store() == null) replayer.attachStore(openReplayStore());
          if (closed.get()) return;
          if (store != null)
            try {
              replayer.update(startupReplay == null ? store.loadReplay() : startupReplay);
            } catch (RuntimeException e) {
              diagnostics.message(
                  "Saved offline settings could not be loaded; replay is off.", true);
            }
          onEdt(
              () -> {
                panel = new MainPanel(this);
                tabs = new javax.swing.JTabbedPane();
                tabs.addTab("Mock", panel);
                tabs.setToolTipTextAt(0, "Replace responses with inline text, a local file or a raw response.");
                routes = new RouterPanel(this);
                tabs.addTab("Router", routes);
                tabs.setToolTipTextAt(1, "Send matching requests to another host, scheme, port or path.");
                collections = new CollectionsPanel(this);
                tabs.addTab("Offline", collections);
                tabs.setToolTipTextAt(2, "Record responses and replay them without the server.");
                bar = new WorkspaceBar(this);
                settings = new SettingsPanel(this, panel, bar::reload);
                settings.addHierarchyListener(e -> {
                  if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0
                      && settings.isShowing()) settings.refresh();
                });
                tabs.addTab("Settings", settings);
                tabs.setToolTipTextAt(3, "Export or import project data and view storage settings.");
                var root = tabRow(tabs, bar);
                api.userInterface().applyThemeToComponent(root);
                panel.applyEditorTheme();
                api.userInterface().registerSuiteTab("ChangeTheWorld", root);
                api.userInterface().registerContextMenuItemsProvider(new TrafficMenu(this, panel, routes, collections));
              });
        });
  }

  private static String configurationError(RuntimeException error) {
    Throwable cause = error;
    while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
    return "Cause: " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
  }

  public void update(Configuration config) {
    synchronized (activationLock) {
      if (closed.get()) return;
      saveRequested.set(true);
      engine.update(config);
      diagnostics.retainRules(config.rules());
    }
    background(
        () -> {
          if (store != null)
            try {
              store.save(config);
            } catch (RuntimeException e) {
              diagnostics.message(
                  "Project save failed; configuration remains active in memory. Export a project package for"
                      + " backup.",
                  true);
            }
          if (config.debug())
            diagnostics.message(
                "Configuration activated: rules="
                    + config.rules().size()
                    + " engine="
                    + config.enabled(),
                false);
        });
  }

  /** Keep workspace controls beside the tabs, or above them when the window is narrow. */
  static javax.swing.JComponent tabRow(javax.swing.JTabbedPane tabs, javax.swing.JComponent chip) {
    var root = new javax.swing.JLayeredPane() {
      @Override public void doLayout() {
        tabs.setBounds(0, 0, getWidth(), getHeight());
        java.awt.Dimension size = chip.getPreferredSize();
        int tabWidth = 0;
        for (int i = 0; i < tabs.getTabCount(); i++) {
          java.awt.Rectangle bounds = tabs.getBoundsAt(i);
          if (bounds != null) tabWidth += bounds.width;
        }
        boolean separateRow = tabWidth + size.width + 24 > getWidth();
        int top = separateRow ? size.height + 8 : 0;
        tabs.setBounds(0, top, getWidth(), Math.max(0, getHeight() - top));
        int row = Math.max(size.height, tabs.getUI() == null ? size.height
            : tabs.getTabCount() == 0 || tabs.getBoundsAt(0) == null ? size.height : tabs.getBoundsAt(0).height);
        int chipWidth = Math.min(size.width, Math.max(0, getWidth() - 12));
        chip.setBounds(Math.max(0, getWidth() - chipWidth - 6),
            separateRow ? 4 : Math.max(0, (row - size.height) / 2), chipWidth, size.height);
      }

      @Override public java.awt.Dimension getPreferredSize() {
        return tabs.getPreferredSize();
      }
    };
    root.add(tabs, javax.swing.JLayeredPane.DEFAULT_LAYER);
    root.add(chip, javax.swing.JLayeredPane.PALETTE_LAYER);
    return root;
  }

  public Profiles.Library profiles() {
    return profiles;
  }

  /** Saves the workspace list in the project off the EDT. */
  public void saveProfiles(Profiles.Library library) {
    profiles = library;
    background(
        () -> {
          if (store != null)
            try {
              store.saveProfiles(library);
            } catch (RuntimeException e) {
              diagnostics.message("Workspace save failed; kept for this session.", true);
            }
        });
  }

  /** One-click switch: every module takes its setting from the profile. EDT. */
  public void activate(Profiles.Profile profile, Runnable onEdtDone) {
    Configuration mock = engine.configuration();
    if (mock.enabled() != profile.mock())
      apply(
          () -> new Configuration(
              Configuration.SCHEMA_VERSION, profile.mock(), mock.debug(), mock.rules()),
          applied -> {
            if (panel != null) panel.externalChange(applied);
          },
          error -> diagnostics.message("Workspace mock switch failed: " + error, true));
    updateRouter(profile.applyTo(router.config()));
    if (routes != null) routes.reload();
    saveProfiles(profiles.activate(profile.name()));
    updateReplay(
        profile.applyTo(replayer.config()),
        () -> {
          if (collections != null) collections.loadSettings();
          onEdtDone.run();
        });
    diagnostics.message("Workspace " + profile.name() + ": " + profile.summary(), false);
  }

  /** Activates a router configuration now and saves it in the project off the EDT. */
  public void updateRouter(Router.Config config) {
    synchronized (activationLock) {
      if (closed.get()) return;
      routerSaveRequested.set(true);
      router.update(config);
    }
    background(
        () -> {
          if (store != null)
            try {
              store.saveRouter(config);
            } catch (RuntimeException e) {
              diagnostics.message(
                  "Router save failed; routes remain active in memory for this session.", true);
            }
        });
  }

  /** Activates offline settings (index rebuilt off the EDT) and saves them in the project. */
  public void updateReplay(Replayer.Config config, Runnable onEdtDone) {
    background(
        () -> {
          replayer.update(config);
          if (store != null)
            try {
              store.saveReplay(config);
            } catch (RuntimeException e) {
              diagnostics.message("Offline settings save failed; active for this session.", true);
            }
          onEdt(onEdtDone);
        });
  }

  public void apply(
      Supplier<Configuration> build,
      Consumer<Configuration> onEdtSuccess,
      Consumer<String> onEdtError) {
    if (closed.get()) return;
    try {
      io.execute(
          () -> {
            if (closed.get()) return;
            try {
              Configuration config = build.get();
              synchronized (activationLock) {
                if (closed.get()) return;
                saveRequested.set(true);
                engine.update(config);
                diagnostics.retainRules(config.rules());
              }
              if (store != null)
                try {
                  store.save(config);
                } catch (RuntimeException e) {
                  diagnostics.message(
                      "Project save failed; configuration remains active in memory. Export a project package"
                          + " for backup.",
                      true);
                }
              if (config.debug())
                diagnostics.message(
                    "Configuration activated: rules="
                        + config.rules().size()
                        + " engine="
                        + config.enabled(),
                    false);
              onEdt(() -> onEdtSuccess.accept(config));
            } catch (RuntimeException | StackOverflowError e) {
              // Deeply nested regexes can overflow Pattern.compile; never leave the UI locked.
              String message = e.getMessage();
              onEdt(
                  () ->
                      onEdtError.accept(
                          message == null || message.isBlank()
                              ? e.getClass().getSimpleName()
                              : message));
            }
          });
    } catch (RejectedExecutionException e) {
      diagnostics.message("I/O queue full; operation not queued. Retry the action.", true);
      onEdt(() -> onEdtError.accept("I/O queue full. Retry the action."));
    }
  }

  public void background(Runnable task) {
    background(task, message -> { if (panel != null) panel.error(message); });
  }

  void background(Runnable task, java.util.function.Consumer<String> onEdtError) {
    if (closed.get()) return;
    try {
      io.execute(
          () -> {
            if (!closed.get())
              try {
                task.run();
              } catch (Exception e) {
                diagnostics.message(
                    "Background operation failed (" + e.getClass().getSimpleName() + ")", true);
                onEdt(
                    () -> {
                      onEdtError.accept(
                            "Operation failed: "
                                + e.getClass().getSimpleName()
                                + ". Check file permissions and configuration.");
                    });
              }
          });
    } catch (RejectedExecutionException e) {
      diagnostics.message("I/O queue full; operation not queued. Retry the action.", true);
      onEdt(
          () -> {
            onEdtError.accept("I/O queue full. Retry the action.");
          });
    }
  }

  private void record(Runnable task) {
    if (closed.get()) throw new RejectedExecutionException("unloaded");
    recorder.execute(task); // the task releases its byte budget itself, so it always runs
  }

  /** Opens this extension's Settings tab. */
  void openSettings() {
    if (tabs != null && settings != null) tabs.setSelectedComponent(settings);
  }

  void mockChanged(Configuration config) { if (panel != null) panel.externalChange(config); }
  void routerChanged() { if (routes != null) routes.reload(); }
  void offlineChanged() { if (collections != null) collections.loadSettings(); }

  public void onEdt(Runnable task) {
    SwingUtilities.invokeLater(
        () -> {
          if (!closed.get()) task.run();
        });
  }

  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) return;
    changetheworld.ui.Toast.dismiss();
    Configuration latest;
    Router.Config latestRouter;
    synchronized (activationLock) {
      latest = engine.configuration();
      latestRouter = router.config();
      router.update(Router.Config.empty().with(false, "", java.util.Map.of(), null));
      engine.update(
          new Configuration(
              Configuration.SCHEMA_VERSION, false, false, java.util.List.of()));
    }
    try {
      replayer.update(replayer.config().with(Replay.Mode.OFF, replayer.config().collection(),
          null, false, null));
    } catch (RuntimeException ignored) {
      // Unloading must not fail because the index could not be rebuilt.
    }
    io.getQueue().clear();
    recorder.getQueue().clear();
    recorder.shutdown();
    // Flush the latest explicit save instead of losing queued settings during a reload.
    if ((saveRequested.get() || routerSaveRequested.get()) && store != null)
      io.execute(
          () -> {
            try {
              if (saveRequested.get()) store.save(latest);
              if (routerSaveRequested.get()) store.saveRouter(latestRouter);
            } catch (RuntimeException e) {
              diagnostics.message(
                  "Final project save failed; retain a JSON backup before unloading.", true);
            }
          });
    io.shutdown();
    if (!SwingUtilities.isEventDispatchThread()) {
      try {
        if (!io.awaitTermination(2, TimeUnit.SECONDS)) io.shutdownNow();
        // a recording already running finishes its store write before Burp drops the project API
        if (!recorder.awaitTermination(2, TimeUnit.SECONDS)) recorder.shutdownNow();
      } catch (InterruptedException e) {
        io.shutdownNow();
        recorder.shutdownNow();
        Thread.currentThread().interrupt();
      }
    }
    SwingUtilities.invokeLater(
        () -> {
          if (panel != null) panel.close();
          if (collections != null) collections.close();
          if (bar != null) bar.close();
        });
  }
}
