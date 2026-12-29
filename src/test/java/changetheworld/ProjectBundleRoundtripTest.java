package changetheworld;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import burp.api.montoya.MontoyaApi;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectBundleRoundtripTest {
  @TempDir Path dir;

  @Test void exportsSelectedRuleRouteAndOfflineSnapshot() throws Exception {
    ReplayStoreTest setup = new ReplayStoreTest();
    setup.installFactory();
    Workspace work = null;
    try {
      MontoyaApi api = mock(MontoyaApi.class, RETURNS_DEEP_STUBS);
      when(api.persistence().extensionData()).thenReturn(ReplayStoreTest.fake());
      work = new Workspace(api, url -> true);
      Rule selected = new Rule(UUID.randomUUID(), true, "selected", "http", "example.com", 80,
          "GET", "/", false, Rule.MatchMode.EXACT, Rule.OverrideType.INLINE_BODY,
          "hello", "", "text/plain", false);
      Rule omitted = selected.withId(UUID.randomUUID(), "omitted");
      work.engine.update(new Configuration(Configuration.SCHEMA_VERSION, true, false,
          List.of(selected, omitted)));
      Route route = Route.of("send", "example.com", "https", "target.example", 443);
      work.router.update(work.router.config().withRoutes("Default", List.of(route)));
      ReplayStore store = work.replayer.store();
      store.create("Saved");
      var recordingFilter = new RecordingFilter(List.of(), false, true, true, true);
      store.setRecordingFilter("Saved", recordingFilter);
      store.add("Saved", ReplayStoreTest.draft("/hello", "HTTP/1.1 200 OK\r\n\r\nhello"));
      store.snapshot("Saved", "before", false);
      Path zip = dir.resolve("backup.ctw-project.zip");
      ProjectBundle.write(work, new ProjectBundle.Selection(Set.of(selected.id()),
          Map.of("Default", Set.of(route.id())), Set.of(), Set.of("Saved"), true), zip);
      ProjectBundle.Data data = ProjectBundle.read(zip);
      assertEquals(List.of(selected.id()), data.mock().rules().stream().map(Rule::id).toList());
      assertEquals(List.of(route.id()), data.router().routes().stream().map(Route::id).toList());
      assertEquals(1, data.collections().get("Saved").snapshots().size());
      assertEquals(recordingFilter, data.collections().get("Saved").recordingFilter());
      assertEquals("HTTP/1.1 200 OK\r\n\r\nhello", new String(data.responses().values().iterator().next(),
          StandardCharsets.ISO_8859_1));
      assertTrue(Files.size(zip) > 0);
      ProjectBundle.apply(work, data, new ProjectBundle.Overrides(false, false, false, false),
          null, () -> {});
      assertEquals(3, work.engine.configuration().rules().size());
      assertFalse(work.engine.configuration().rules().get(2).enabled());
      assertTrue(work.router.config().profiles().containsKey("Default (2)"));
      assertEquals(1, store.count("Saved"));
      assertEquals(1, store.count("Saved (2)"));
      assertEquals(1, store.snapshots("Saved (2)").size());
      assertEquals(recordingFilter, store.recordingFilter("Saved (2)"));
      store.add("Saved", ReplayStoreTest.draft("/new", "HTTP/1.1 201 Created\r\n\r\nnew"));
      ProjectBundle.apply(work, data, new ProjectBundle.Overrides(false, false, false, true),
          null, () -> {});
      Replay.Snapshot beforeImport = store.snapshots("Saved").stream()
          .filter(s -> s.name().equals("Before project import")).findFirst().orElseThrow();
      assertTrue(beforeImport.auto());
      assertEquals(2, beforeImport.count());
      assertEquals(1, store.count("Saved"));
      store.restore("Saved", beforeImport.id());
      assertEquals(Set.of("/hello", "/new"), store.exchanges("Saved").stream()
          .map(Replay.Exchange::path).collect(java.util.stream.Collectors.toSet()));
      List<ProjectBundle.SnapshotData> autos = java.util.stream.IntStream.range(0, 10)
          .mapToObj(i -> new ProjectBundle.SnapshotData("Imported auto " + i, true,
              data.collections().get("Saved").exchanges())).toList();
      ProjectBundle.Data withAutos = new ProjectBundle.Data(data.mock(), data.router(),
          data.workspaces(), data.replay(), Map.of("Saved", new ProjectBundle.CollectionData(
              data.collections().get("Saved").exchanges(), autos)), data.responses(), data.files());
      ProjectBundle.apply(work, withAutos, new ProjectBundle.Overrides(false, false, false, true),
          null, () -> {});
      assertEquals("Before project import", store.snapshots("Saved").getFirst().name());
    } finally {
      if (work != null) work.close();
      setup.restoreFactory();
    }
  }
}
