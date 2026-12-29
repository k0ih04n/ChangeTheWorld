package changetheworld;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Versioned, self-contained backup of selected ChangeTheWorld project data. */
final class ProjectBundle {
  private static final Gson JSON = new Gson();
  private static final long MAX_BYTES = 1024L * 1024 * 1024;
  private static final int MAX_ENTRIES = 50_000;

  record Selection(Set<UUID> mocks, Map<String, Set<UUID>> routes, Set<String> workspaces,
      Set<String> collections, boolean localFiles) {}
  record SnapshotData(String name, boolean auto, List<Replay.Exchange> exchanges) {}
  record CollectionData(List<Replay.Exchange> exchanges, List<SnapshotData> snapshots,
      RecordingFilter recordingFilter) {
    CollectionData(List<Replay.Exchange> exchanges, List<SnapshotData> snapshots) {
      this(exchanges, snapshots, RecordingFilter.defaults());
    }

    CollectionData {
      if (recordingFilter == null) recordingFilter = RecordingFilter.defaults();
    }
  }
  record Data(Configuration mock, Router.Config router, Profiles.Library workspaces,
      Replayer.Config replay, Map<String, CollectionData> collections, Map<String, byte[]> responses,
      Map<String, byte[]> files) {}
  record Overrides(boolean mock, boolean router, boolean workspaces, boolean offline) {}

  private ProjectBundle() {}

  static void write(Workspace work, Selection selected, Path target) throws IOException {
    List<Rule> rules = work.engine.configuration().rules().stream()
        .filter(r -> selected.mocks().contains(r.id())).toList();
    Configuration oldMock = work.engine.configuration();
    Configuration mock = new Configuration(Configuration.SCHEMA_VERSION, oldMock.enabled(),
        oldMock.debug(), rules);
    Router.Config oldRouter = work.router.config();
    Map<String, List<Route>> profiles = new LinkedHashMap<>();
    selected.routes().forEach((name, ids) -> {
      List<Route> source = oldRouter.profiles().get(name);
      if (source != null) profiles.put(name, source.stream().filter(r -> ids.contains(r.id())).toList());
    });
    Router.Config router = profiles.isEmpty() ? null
        : oldRouter.with(oldRouter.enabled(), oldRouter.active(), profiles, oldRouter.tools());
    List<Profiles.Profile> ws = work.profiles().profiles().stream()
        .filter(p -> selected.workspaces().contains(p.name())).toList();
    Profiles.Library library = new Profiles.Library(Profiles.Library.SCHEMA_VERSION,
        work.profiles().active(), ws);
    ReplayStore store = work.replayer.store();
    Map<String, CollectionData> collections = new LinkedHashMap<>();
    if (store != null) for (String name : selected.collections()) {
      if (!store.collections().contains(name)) continue;
      List<SnapshotData> snapshots = new ArrayList<>();
      for (Replay.Snapshot s : store.snapshots(name))
        snapshots.add(new SnapshotData(s.name(), s.auto(), store.snapshotExchanges(s.id())));
      collections.put(name, new CollectionData(store.exchanges(name), snapshots,
          store.recordingFilter(name)));
    }
    Map<String, byte[]> files = new LinkedHashMap<>();
    if (selected.localFiles()) for (Rule r : rules)
      if (r.type() == Rule.OverrideType.LOCAL_FILE && !r.file().isBlank()) {
        Path file = Path.of(r.file());
        if (!Files.isRegularFile(file)) throw new IOException("Local file missing: " + file);
        files.put(r.id().toString(), Content.readFile(file, ReplayStore.MAX_RESPONSE));
      }
    JsonObject manifest = new JsonObject();
    manifest.addProperty("format", "ctw-project");
    manifest.addProperty("version", 1);
    manifest.add("mock", JsonParser.parseString(mock.toJson()));
    if (router != null) manifest.add("router", JsonParser.parseString(router.toJson()));
    manifest.add("workspaces", JsonParser.parseString(library.toJson()));
    manifest.add("offlineSettings", JsonParser.parseString(work.replayer.config().toJson()));
    manifest.add("collections", JSON.toJsonTree(collections));
    JsonObject fileHashes = new JsonObject();
    Path absolute = target.toAbsolutePath();
    Path temp = Files.createTempFile(absolute.getParent(), ".ctw-project-", ".tmp");
    try {
      Set<String> written = new HashSet<>();
      try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp))) {
        for (CollectionData c : collections.values()) {
          List<Replay.Exchange> all = new ArrayList<>(c.exchanges());
          c.snapshots().forEach(s -> all.addAll(s.exchanges()));
          for (Replay.Exchange e : all) if (written.add(e.responseHash())) {
            if (written.size() + files.size() + 1 > MAX_ENTRIES)
              throw new IOException("Project has too many response entries");
            byte[] raw = store.response(e.responseHash());
            if (raw == null) throw new IOException("Missing Offline response " + e.responseHash());
            put(zip, "responses/" + e.responseHash(), raw);
          }
        }
        for (var entry : files.entrySet()) {
          fileHashes.addProperty(entry.getKey(), sha256(entry.getValue()));
          put(zip, "files/" + entry.getKey(), entry.getValue());
        }
        manifest.add("fileHashes", fileHashes);
        byte[] manifestBytes = JSON.toJson(manifest).getBytes(StandardCharsets.UTF_8);
        if (manifestBytes.length > 64 << 20) throw new IOException("Project manifest exceeds 64 MiB");
        put(zip, "manifest.json", manifestBytes);
      }
      try { Files.move(temp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
      catch (AtomicMoveNotSupportedException e) { Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING); }
    } finally { Files.deleteIfExists(temp); }
  }

  static Data read(Path path) throws IOException {
    Map<String, byte[]> entries = new HashMap<>();
    long total = 0;
    try (ZipFile zip = new ZipFile(path.toFile())) {
      Enumeration<? extends ZipEntry> iterator = zip.entries();
      while (iterator.hasMoreElements()) {
        ZipEntry entry = iterator.nextElement();
        String name = entry.getName();
        if (entries.size() >= MAX_ENTRIES || entries.containsKey(name))
          throw new IOException("Too many or duplicate project entries");
        if (!name.equals("manifest.json") && !name.matches("responses/[0-9a-f]{64}")
            && !name.matches("files/[0-9a-fA-F-]{36}"))
          throw new IOException("Unexpected project entry: " + name);
        try (InputStream in = zip.getInputStream(entry)) {
          int entryLimit = name.equals("manifest.json") ? 64 << 20 : ReplayStore.MAX_RESPONSE;
          byte[] bytes = in.readNBytes(entryLimit + 1);
          if (bytes.length > entryLimit) throw new IOException("Project entry too large");
          total += bytes.length;
          if (total > MAX_BYTES) throw new IOException("Project exceeds 1 GiB uncompressed");
          entries.put(name, bytes);
        }
      }
    }
    byte[] rawManifest = entries.remove("manifest.json");
    if (rawManifest == null) throw new IOException("Missing project manifest");
    JsonObject root;
    try { root = JsonParser.parseString(new String(rawManifest, StandardCharsets.UTF_8)).getAsJsonObject(); }
    catch (RuntimeException e) { throw new IOException("Invalid project manifest", e); }
    if (!"ctw-project".equals(root.get("format").getAsString()) || root.get("version").getAsInt() != 1)
      throw new IOException("Unsupported ChangeTheWorld project package");
    Configuration mock = Configuration.fromJson(root.get("mock").toString());
    Router.Config router = root.has("router") ? Router.Config.fromJson(root.get("router").toString()) : null;
    Profiles.Library workspaces = Profiles.Library.fromJson(root.get("workspaces").toString());
    Replayer.Config replay = Replayer.Config.fromJson(root.get("offlineSettings").toString());
    Map<String, CollectionData> collections = new LinkedHashMap<>();
    JsonObject group = root.getAsJsonObject("collections");
    if (group != null) {
      if (group.size() > 128) throw new IOException("Too many Offline collections");
      for (var e : group.entrySet()) {
        CollectionData collection;
        try {
          collection = JSON.fromJson(e.getValue(), CollectionData.class);
          if (collection != null) collection.recordingFilter().compile();
        } catch (RuntimeException | StackOverflowError invalid) {
          throw new IOException("Invalid Offline collection settings", invalid);
        }
        if (collection == null || collection.exchanges() == null || collection.snapshots() == null
            || collection.exchanges().size() > MAX_ENTRIES || collection.snapshots().size() > 1000)
          throw new IOException("Invalid Offline collection metadata");
        for (SnapshotData snapshot : collection.snapshots())
          if (snapshot == null || snapshot.exchanges() == null || snapshot.exchanges().size() > MAX_ENTRIES)
            throw new IOException("Invalid Offline snapshot metadata");
        collections.put(e.getKey(), collection);
      }
    }
    Map<String, byte[]> responses = new HashMap<>(), files = new HashMap<>();
    for (var e : entries.entrySet()) {
      if (e.getKey().startsWith("responses/")) {
        String hash = e.getKey().substring(10);
        if (!hash.equals(sha256(e.getValue()))) throw new IOException("Response checksum mismatch");
        responses.put(hash, e.getValue());
      } else files.put(e.getKey().substring(6), e.getValue());
    }
    JsonObject hashes = root.getAsJsonObject("fileHashes");
    if (hashes != null) for (var e : hashes.entrySet())
      if (!files.containsKey(e.getKey()) || !sha256(files.get(e.getKey())).equals(e.getValue().getAsString()))
        throw new IOException("Local file checksum mismatch");
    for (CollectionData c : collections.values()) {
      List<Replay.Exchange> all = new ArrayList<>(c.exchanges());
      c.snapshots().forEach(s -> all.addAll(s.exchanges()));
      for (Replay.Exchange e : all) if (!responses.containsKey(e.responseHash()))
        throw new IOException("Offline response missing: " + e.responseHash());
    }
    return new Data(mock, router, workspaces, replay, collections, responses, files);
  }

  static void apply(Workspace work, Data data, Overrides replace, Path localDirectory, Runnable done)
      throws IOException {
    apply(work, data, replace, localDirectory, false, done);
  }

  static void apply(Workspace work, Data data, Overrides replace, Path localDirectory,
      boolean applySettings, Runnable done) throws IOException {
    Configuration current = work.engine.configuration();
    List<Rule> rules = new ArrayList<>(current.rules());
    if (localDirectory != null) Files.createDirectories(localDirectory);
    for (Rule incoming : data.mock().rules()) {
      Rule next = incoming.withEnabled(false);
      byte[] file = data.files().get(incoming.id().toString());
      if (file != null) {
        if (localDirectory == null) throw new IOException("Choose a folder for bundled local files");
        Path output = localDirectory.resolve(incoming.id() + ".bin");
        for (int n = 2; Files.exists(output); n++)
          output = localDirectory.resolve(incoming.id() + "-" + n + ".bin");
        Files.write(output, file, StandardOpenOption.CREATE_NEW);
        next = withFile(next, output.toString());
      }
      int index = -1;
      for (int i = 0; i < rules.size(); i++) if (rules.get(i).id().equals(next.id())) { index = i; break; }
      if (index >= 0 && replace.mock()) rules.set(index, next);
      else if (index >= 0) rules.add(next.withId(UUID.randomUUID(), uniqueRuleName(rules, next.name())));
      else rules.add(next);
    }
    Configuration mergedMock = new Configuration(Configuration.SCHEMA_VERSION,
        applySettings && !data.mock().rules().isEmpty() ? data.mock().enabled() : current.enabled(),
        applySettings && !data.mock().rules().isEmpty() ? data.mock().debug() : current.debug(), rules);
    Router.Config currentRouter = work.router.config();
    Map<String, List<Route>> routes = new LinkedHashMap<>(currentRouter.profiles());
    Map<String, String> routeNames = new HashMap<>();
    if (data.router() != null) for (var entry : data.router().profiles().entrySet()) {
      String name = entry.getKey();
      if (routes.containsKey(name) && !replace.router()) name = uniqueName(routes.keySet(), name);
      routeNames.put(entry.getKey(), name);
      routes.put(name, entry.getValue());
    }
    Router.Config mergedRouter = currentRouter.with(
        applySettings && data.router() != null ? data.router().enabled() : currentRouter.enabled(),
        applySettings && data.router() != null
            ? routeNames.getOrDefault(data.router().active(), data.router().active()) : currentRouter.active(),
        routes, applySettings && data.router() != null ? data.router().tools() : currentRouter.tools());
    ReplayStore store = work.replayer.store();
    Map<String, String> collectionNames = new HashMap<>();
    if (!data.collections().isEmpty() && store == null) throw new IOException("Offline storage unavailable");
    if (store != null && !data.collections().isEmpty()) store.checkImportSpace(data.responses());
    if (store != null) for (String name : data.collections().keySet())
      collectionNames.put(name, store.collections().contains(name) && !replace.offline()
          ? uniqueName(store.collections(), name) : name);
    for (String name : collectionNames.values())
      if (name.isBlank() || name.length() > 64 || !name.equals(name.trim())
          || name.matches(".*[<>\\p{Cntrl}].*"))
        throw new IOException("Invalid Offline collection name: " + name);
    List<Profiles.Profile> profiles = new ArrayList<>(work.profiles().profiles());
    Map<String, String> workspaceNames = new HashMap<>();
    for (Profiles.Profile p : data.workspaces().profiles()) {
      String name = p.name();
      boolean conflict = profiles.stream().anyMatch(x -> x.name().equals(p.name()));
      if (conflict && !replace.workspaces()) name = uniqueName(profiles.stream().map(Profiles.Profile::name).toList(), name);
      workspaceNames.put(p.name(), name);
      Profiles.Profile next = new Profiles.Profile(name, p.mock(), p.router(),
          routeNames.getOrDefault(p.routerProfile(), p.routerProfile()), p.routerTools(), p.replayMode(),
          collectionNames.getOrDefault(p.replayCollection(), p.replayCollection()), p.replayTools());
      if (conflict && replace.workspaces()) profiles.removeIf(x -> x.name().equals(p.name()));
      profiles.add(next);
    }
    Profiles.Library mergedProfiles = new Profiles.Library(Profiles.Library.SCHEMA_VERSION,
        applySettings && !data.workspaces().active().isEmpty()
            ? workspaceNames.getOrDefault(data.workspaces().active(), work.profiles().active())
            : work.profiles().active(), profiles);
    // Validate all configuration before changing any active module.
    for (Rule r : mergedMock.rules()) r.compile();
    for (List<Route> list : mergedRouter.profiles().values()) for (Route r : list) r.matcher().compile();
    for (CollectionData collection : data.collections().values()) collection.recordingFilter().compile();
    if (store != null) for (var entry : data.collections().entrySet()) {
      String name = collectionNames.get(entry.getKey());
      boolean exists = store.collections().contains(name);
      if (!exists) store.create(name);
      // Import source snapshots first. The pre-import safety snapshot must be the newest auto
      // snapshot so the ten-snapshot retention policy cannot prune it during this import.
      for (SnapshotData snapshot : entry.getValue().snapshots())
        store.importSnapshot(name, snapshot.name(), snapshot.auto(), snapshot.exchanges(), data.responses()::get);
      if (exists) {
        store.snapshot(name, "Before project import", true);
        store.remove(name, store.exchanges(name).stream().map(Replay.Exchange::id).toList());
      }
      for (Replay.Exchange e : entry.getValue().exchanges()) store.put(name, e, data.responses().get(e.responseHash()));
      store.setRecordingFilter(name, entry.getValue().recordingFilter());
    }
    work.update(mergedMock);
    work.onEdt(() -> work.mockChanged(mergedMock));
    work.updateRouter(mergedRouter);
    work.routerChanged();
    work.saveProfiles(mergedProfiles);
    Replayer.Config replay = work.replayer.config();
    if (applySettings && !data.collections().isEmpty())
      replay = data.replay().with(data.replay().mode(),
          collectionNames.getOrDefault(data.replay().collection(), data.replay().collection()),
          data.replay().tools(), data.replay().recordMisses(), data.replay().ignoredParams());
    work.updateReplay(replay, () -> { work.offlineChanged(); done.run(); });
  }

  private static Rule withFile(Rule r, String file) {
    return new Rule(r.id(), r.enabled(), r.name(), r.protocol(), r.host(), r.hostMode(),
        r.ports(), r.methods(), r.path(), r.pathMode(), r.matchQuery(), r.conditions(),
        r.inScopeOnly(), r.type(), r.content(), file, r.contentType(), r.noCache(),
        r.executionMode(), r.responseStatus(), r.responseHeaders(), r.responseMode(), r.responseTransforms());
  }

  private static String uniqueRuleName(List<Rule> rules, String base) {
    return base.length() > 245 ? base.substring(0, 245) + " import" : base + " import";
  }

  private static String uniqueName(Collection<String> existing, String base) {
    for (int n = 2; n < 1000; n++) {
      String suffix = " (" + n + ")";
      String name = base.substring(0, Math.min(base.length(), 64 - suffix.length())) + suffix;
      if (!existing.contains(name)) return name;
    }
    throw new IllegalArgumentException("Too many names like " + base);
  }

  private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(bytes);
    zip.closeEntry();
  }

  private static String sha256(byte[] bytes) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (Exception e) { throw new IllegalStateException(e); }
  }
}
