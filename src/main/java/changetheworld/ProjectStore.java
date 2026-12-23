package changetheworld;

import burp.api.montoya.persistence.PersistedObject;

/** Called only off the Swing EDT. Never writes global preferences. */
public final class ProjectStore {
  private static final String KEY = "changetheworld.config.v1";
  private static final String ROUTER_KEY = "changetheworld.router.v1";
  private static final String REPLAY_KEY = "changetheworld.replay.v1.config";
  private static final String DNS_KEY = "changetheworld.offline-dns.v1";
  private static final String PROFILES_KEY = "changetheworld.workspaces.v1";
  private static final String PROXY_IMPORT_KEY = "changetheworld.proxy-import.v1";

  public Profiles.Library loadProfiles() {
    String json = data.getString(PROFILES_KEY);
    return json == null ? Profiles.Library.empty() : Profiles.Library.fromJson(json);
  }

  public void saveProfiles(Profiles.Library library) {
    data.setString(PROFILES_KEY, library.toJson());
  }
  private final PersistedObject data;

  public ProjectStore(PersistedObject data) {
    this.data = data;
  }

  ReplayStore openReplayStore(long quota) {
    return new ReplayStore(data, quota);
  }

  public Configuration load() {
    String json = data.getString(KEY);
    return json == null ? Configuration.empty() : Configuration.fromJson(json);
  }

  public void save(Configuration configuration) {
    data.setString(KEY, configuration.toJson());
  }

  public Router.Config loadRouter() {
    String json = data.getString(ROUTER_KEY);
    return json == null ? Router.Config.empty() : Router.Config.fromJson(json);
  }

  public void saveRouter(Router.Config config) {
    data.setString(ROUTER_KEY, config.toJson());
  }

  public Replayer.Config loadReplay() {
    String json = data.getString(REPLAY_KEY);
    return json == null ? Replayer.Config.empty() : Replayer.Config.fromJson(json);
  }

  public void saveReplay(Replayer.Config config) {
    data.setString(REPLAY_KEY, config.toJson());
  }

  ProxyImport.Options loadProxyImport() {
    String json = data.getString(PROXY_IMPORT_KEY);
    return json == null ? ProxyImport.Options.defaults() : ProxyImport.Options.fromJson(json);
  }

  void saveProxyImport(ProxyImport.Options options) {
    data.setString(PROXY_IMPORT_KEY, options.toJson());
  }

  /** Hosts CTW pinned in Burp's hostname overrides, so Back online removes only those. */
  public java.util.List<String> pinnedHosts() {
    String value = data.getString(DNS_KEY);
    return value == null || value.isBlank() ? java.util.List.of() : java.util.List.of(value.split("\n"));
  }

  public void setPinnedHosts(java.util.Collection<String> hosts) {
    if (hosts.isEmpty()) data.deleteString(DNS_KEY);
    else data.setString(DNS_KEY, String.join("\n", hosts));
  }
}
