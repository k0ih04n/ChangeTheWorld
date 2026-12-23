# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

ChangeTheWorld is a Java 21 / Maven / Montoya 2026.7 Burp extension that replaces **Proxy** responses with inline text, local file bytes or a full raw HTTP response. README, docs/ARCHITECTURE.md and docs/DEVELOPMENT.md are authoritative; read them before non-trivial changes.

## Build and test

`pom.xml` is the sole active build (JDK 21, Maven 3.9+). Leftover `gradle/`, `.gradle/`, `build/` dirs on disk are ignored starter remnants — never reintroduce a Gradle build.

```sh
mvn test                                   # unit tests (headless)
mvn clean verify                           # tests + shaded jar
mvn -Dtest=CoreTest test                   # one test class
mvn -Dtest=CoreTest#methodName test        # one test method
mvn -o clean verify                        # offline once deps are cached
mvn -Dtest=UiTest -Dctw.uiPreview=true test   # renders target/ui-preview*.png (needs a display)
```

- Load `target/ChangeTheWorld-0.5.6.jar` in Burp, never `original-ChangeTheWorld-0.5.6.jar`. The jar must contain `Extension.class` and must not contain `burp/api/montoya/` (Montoya is `provided`; Gson and RSyntaxTextArea are shaded into `changetheworld.internal.*`).
- Mockito runs as a Surefire `-javaagent` from the local Maven repo (see `pom.xml` argLine); a custom `-Dmaven.repo.local` must still contain mockito-core 5.20.0.
- UI tests mock Burp's native editors and run Swing work on the EDT.
- CI (`.github/workflows/ci.yml`) runs `mvn clean verify` plus the jar-content check on pushes to main and on PRs. Releasing: changes land on main through PRs (their titles and authors become the release notes); bump the pom `version` and `finalName`, add a `## <version> — <date>` section to CHANGELOG.md, then push a tag `v<version>`. `release.yml` refuses a tag that doesn't match the pom version and publishes `ChangeTheWorld.jar` and `SHA256SUMS.txt` with GitHub-generated notes (PRs, contributors, full changelog link).
- Unit tests do not prove live Burp behavior; docs/MANUAL_TESTS.md needs a running Burp and must not be marked passed from unit tests.

## Architecture (big picture)

Entry point `src/main/java/Extension.java`; everything else in `src/main/java/changetheworld/`.

- **One general `HttpHandler`** (`OverrideHttpHandler`), registered once. Router applies the first matching route for its selected tools, then Mock evaluates the prepared request for `ToolType.PROXY`. An immediate Mock replies locally. Offline looks up the original client request, and saved Strict tools stay blocked while the replay index loads. A response uses its saved request-stage decision. Do not add a second handler/modifier.
- **Router** (`Router`, `Route`, `RouterPanel`, `RequestTransform`): named profiles of ordered routes (first match wins, matching reuses `Rule`'s compiled matcher). Each selected route runs ordered request-only Match & Replace rules, each with ordered actions, before `withService`; Burp does not rewrite `Host`, so the router sets it. Optional response mapping rewrites target redirects and cookie attributes back to the client origin. A failed request transform drops the request; other route setup failures retain original-request fail-open behavior. Stored under project key `changetheworld.router.v1` with schema 3 migration from old path rewrites and single actions. Both modules add an annotation note (`CTW mock …`, `CTW route … → …`) since Proxy history still shows the original host.
- **Decision made once, at request time.** `RuleEngine` publishes immutable ordered snapshots of precompiled `Rule.Compiled`; first enabled match wins, later rules are never tried. In-flight responses are never re-matched against edited rules.
- **Two execution modes:**
  - *Immediate* — build a complete native `HttpResponse` (`Content` normalizes headers/length/encoding) and return `RequestToBeSentAction.spoof(...)`. No upstream request. Any failure → generic local no-store 502 (or drop); **never fall back to upstream**.
  - *Upstream* (default) — store the decision in `PendingOverrides` keyed by message ID (bounded: 512 entries / ~64 MiB / 10-min lazy expiry), continue the request, then consume it once in `handleHttpResponseReceived` and swap the body via `ResponseOverrides`. Any failure → original response (**fail-open**).
- **Offline/Replay** (`Replayer`, `ReplayStore`, `ReplayImport`, `OfflineDns`, `CollectionsPanel`): pipeline order Mock immediate > Replay > Router. A replay hit is spoofed (upstream mock overlays it); a Strict miss on a recorded host gets a local 504 and never reaches the network; Hybrid misses go upstream and are recorded from the raw upstream response before any rewrite/mock. `ReplayStore` keeps gzip blobs (deduped by SHA-256) and one small JSON entry per exchange under project child `changetheworld.replay.v1`; settings under `changetheworld.replay.v1.config`. Never record CTW-generated responses. Snapshots (`s.<uuid>` children, auto ones pruned to 10) share blobs; `ReplayEdits` (edit-in-IDE, `~/ChangeTheWorld/edits`) and `ReplayBundle` (`.ctw.zip`, validated import) build on `ReplayStore`. Record mode captures known hosts plus Target-scope URLs.
- **Workspaces** (`Profiles`, `WorkspaceBar`): a profile only references module settings (mock enabled, router profile and tools, replay mode, collection and tools). `Workspace.activate` applies all three; requests already in flight keep their request-stage decision. Stored under project key `changetheworld.workspaces.v1`. `ProjectBundle` writes and validates the `ctw-project` zip package, including Offline snapshots and optional local files. Import adds by default and preserves active settings. A Burp menu bar entry (deregistered on unload) mirrors the switcher.
- **Load-time capability check:** `Extension` builds a local 204 and verifies the spoof factory returns `SPOOF_RESPONSE`; if not, it logs "update required" and registers nothing.
- **Persistence:** `Configuration`/`ProjectStore` store versioned JSON (schema 2, migrates schema 1) in Montoya project `extensionData` under the key `changetheworld.config.v1` (key name ≠ schema version; keep it). No global preferences.
- **Threading:** `Workspace` owns a single daemon background I/O worker (16-slot queue) for import/export/project data, plus a separate recording worker (backlog bounded to 64 MiB of bytes, drops when over). Immediate-mode file reads happen in the HTTP callback, bounded by 4 nonblocking permits. No application disk I/O on Swing's EDT.
- **UI conventions (from Corestra):** `changetheworld.ui` holds `RowActions` (right-click row menus; Enter edits, Delete removes), `MenuGroup`, `EmptyHint`, `Toast`, `StyledButton`, `UiTheme`, `WrapLayout`. Toolbars keep only primary actions; rare options go in menus, dialogs or collapsed sections. The workspace chip sits in the tab row (`Workspace.tabRow`). `SettingsPanel` is the fourth ChangeTheWorld tab, after Offline, and is opened from the workspace chip or the Burp menu. `ShellPreviewTest` with `-Dctw.uiPreview=true` (needs a display) renders `target/shell-*.png`; add `-Dctw.laf=com.formdev.flatlaf.FlatLightLaf -Dmaven.test.additionalClasspath=<path to burpsuite.jar>` (and optionally `-Dflatlaf.uiScale=1.5`) to see it with Burp's own look and feel. Never put HTML in labels: Burp does not render it for extensions.
- **UI:** `MainPanel` + `CodeEditor` (RSyntaxTextArea), `TrafficMenu`/`BodyDecoder` create rule drafts from traffic, `Diagnostics` holds session-only hit counts and sanitized activity. Keep core matching/content code Swing-independent.

## Hard constraints

Preserve Proxy-only scope for Mock (the router is opt-in per tool, default Proxy only), immutable request-stage decisions, bounded I/O, upstream fail-open and immediate local-error/no-upstream-fallback behavior. No listeners, local redirects/mock servers, automatic extra outbound requests, global preferences for project data, arbitrary scripts or legacy Burp APIs. The Router Test tab may send one explicit request only when the user presses Run. Unload must close the handler, clear pending decisions and stop the worker/timers/listeners.

Verify Montoya signatures against the actual 2026.7 artifact (e.g. `javap` on the jar) and the official Javadoc linked in docs/ARCHITECTURE.md; docs/resources.md and docs/bapp-store-requirements.md give extra context.

Do not commit captured HTTP traffic or local rule backups.
