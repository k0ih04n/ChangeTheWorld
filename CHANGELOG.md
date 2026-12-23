# Changelog

## Unreleased

- Router prepares the request before Mock matches it. Existing Mock rules that overlap a route need to match the routed host, port and path when those values change. A failing Router request transform drops the request before Mock can respond immediately. Offline recording and lookup still use the original request.
- Added a table and editor for Router Request Match & Replace and a table for Mock Response Match & Replace. Mock Test can use a sample response, fetch upstream explicitly, or generate an immediate response locally.
- Body replacements in Router and Mock preserve UTF-8 bytes and use the matching Content-Length. Mock decodes gzip and deflate for text body conditions and replacements. Unreadable bodies fail body conditions including NOT. The no-cache option also applies to Response Match & Replace.
- Saved Offline Strict mode blocks requests from the selected tools while the replay index loads. It resumes normal replay once the index is ready.
- Mock configuration saves use schema 4 and read schemas 1–3. Keep a backup before opening the project in an older extension version, which rejects schema 4 rather than interpreting Response Match & Replace as a full override.

## 0.5.6 — 2026-12-23

- Fixed Proxy import into a fresh project, preserved capture order for replay-equivalent requests, and made recording timestamps strictly increasing across fast writes and reloads. Regex budgets now start after value loading, and timeout counts are shown separately.
- Imported recordings with an invalid far-future timestamp no longer stop later recordings from being saved.
- Clarified that Proxy history can contain locally generated or modified responses. Split Router handler tests into a top-level class so Surefire XML totals match the actual testcase count.
- Added explicit Apply rules, Start importing and Cancel actions to the Proxy history import dialog. The dialog stays open with live scan/import progress and final or cancelled counts; cancellation preserves completed imports and refreshes the replay index. Progress timers stop on completion, error, close and unload.
- Added project-local Proxy history import rules for request/response metadata, headers and bodies, AND/OR and NOT conditions, presets and Target scope filtering.
- Added an editable import preview with explicit repeated-request selection (prefer 2xx with body, newest/oldest match, or manual), capture-time ordering, protected existing recordings and a pre-import snapshot. Filters are applied before choosing a repeated response.
- Fixed Router initialization failing with `Invalid service` when a saved host pattern was used as a service address for the Test sample. Regex/wildcard patterns now use a reserved sample host, exact hosts are validated without DNS, and native sample errors leave Original editable with an inline message.
- Fixed overlapping enable/disable confirmations across Router, Offline, Workspace, clipboard and project transfer actions. The latest message replaces the previous one at the bottom right of the owning window.
- Notifications stay inside the usable screen, handle long Unicode text, and release their windows, timers and listeners when dismissed, when their source tab hides, or on unload. Action labels remain visible before long names.

- Router updates an existing HTTP/2 `:authority` when targeting another origin, keeps a present Host header consistent, and updates an existing `:scheme` when the destination protocol changes. Keep original preserves the original authority.
- Added request-handler regression checks for selected and unselected Proxy, Repeater, Intruder, Scanner, Extensions and Target traffic.
- Grouped Mock response content, status, headers and cache policy under Response; request matching, conditions and the saved-rule tester stay together.
- Moved New rule / New route and Actions menus beside their lists, with consistent Discard / Save buttons at the bottom right.
- Split Router editing into Route settings, Match & replace and Test. New route and Edit open the route settings; Focus editor opens response content.
- Separated Offline collection/import controls from replay mode, options and DNS actions, and made filtering expand with the window.
- Standardized table spacing and resizing, and aligned Hits, Status, Size, Served and Recorded headings with their values.
- Workspace controls move above the tabs when the window is narrow. Transform cards keep their buttons compact and visible while wide fields scroll independently.
- Updated English and Vietnamese usage documentation. Configuration schemas are unchanged.

## 0.5.5 — 2026-12-17

Thanks to [@k0ih04n](https://github.com/k0ih04n) for this release ([#4](https://github.com/nquangit/ChangeTheWorld/pull/4)).

- Added a Settings tab after Offline with project Export/Import dialogs. Exports can select individual Mock rules, Router profiles and routes, workspaces, Offline collections with snapshots, and local files.
- Removed the superseded library and Mock JSON import/export commands.
- Project import adds by default, offers Override per component, imports Mock rules disabled, and preserves the active settings unless explicitly requested.
- The `.ctw-project.zip` package validates its manifest and response/file checksums before import.
- Offline Override import takes an automatic snapshot of the existing collection before replacing its recordings.
- Each Router Request Match & Replace rule can contain up to 32 ordered Replace actions. Conditions are evaluated once per rule; each action sees the request produced by the previous action.
- Router Test previews every action. A failing action drops the request and diagnostics identify its rule and action number.
- Existing Router schema 1 and 2 configurations migrate their single action into a one-item list; new saves use schema 3.
- Router now supports ordered, request-only Match & Replace rules per route with multiple conditions. The old prefix rewrite migrates to a request rule when Router configuration loads.
- Router Test previews Original/Modified requests and the destination, permits a temporary target override, and sends a real request only when Run is pressed.
- Router Test now embeds Burp's native HTTP request and response editors in equal-width panes. Original is editable; Modified and Response are read only.
- Request Match & Replace clarifies that Name is used only for header and query parameter edits, and explains each replace mode on hover.
- Router can optionally map target redirects and cookies back to the client origin; existing route settings retain this option during migration. A failed request transformation drops the request instead of sending a partially modified message. New routes have it on by default, as before.

## 0.5.4 — 2026-12-13

Changes from the BApp Store review.

- Removed the `spike/p0` test extension from the repository; it exposed an unauthenticated control endpoint through the proxy and was never part of the build.
- Settings (library import/export, storage, diagnostics) moved from a sub-tab to Burp's own Settings window (`registerSettingsPanel`); open them from **Workspace ▾ → Settings…** or the ChangeTheWorld menu.
- The Mock tab no longer decodes the whole raw response every second: the raw editor is compared only for 10 s after an edit-like key or right-click.
- README and submission text explain how the extension differs from Proxy Match and Replace.

## 0.5.3 — 2026-12-13

- Renamed the extension to **ChangeTheWorld: Mock & Replay** (the name shown in Burp's Extensions list and the BApp Store); the tab and menus keep the short name ChangeTheWorld.

## 0.5.2 — 2026-12-13

BApp Store hardening.

- Edit in IDE: the edited file's extension now always comes from a short list of inert types (`.json`, `.css`, `.txt`, `.bin`), never from the URL, so a site under test cannot make the OS run a script (`.hta`, `.bat`, `.js` on Windows). The editor is opened with the "edit" action first.
- Text from traffic, HAR files and imported bundles or libraries is never rendered as HTML in tables, lists, menus, buttons or toasts. New collection names may not contain `<`, `>` or control characters; existing ones still load.
- Request and response bodies over 32 MiB are skipped before being copied (recording, history import, replay body matching). Proxy history import is filtered inside Burp and capped at 20,000 items.
- Recording runs on its own worker with a 64 MiB backlog, so traffic bursts no longer fill the I/O queue that saves and imports use; dropped recordings are reported.
- The Offline table no longer waits for the replay store's lock on the Swing thread.
- Imports stop after the extension is unloaded; the Snapshots and Compare dialogs are closed on unload; the rule tester dialog is owned by the Burp window.
- Added an MIT license.

## 0.5.1 — 2026-12-11

- Fixed a rule staying "Unsaved" after Save (and the discard prompt that followed). Burp's raw editor never clears its modified flag, so the raw view is now compared by content; copy, select-all and right-click no longer count as edits.
- Switching a rule between Inline body and Raw HTTP response carries the body across. Raw gets the inline body with Content-Length updated and its own status/headers kept; a new raw response is built from the status, headers and Content-Type fields.
- Removed HTML from labels (Burp does not render it in extensions); hints are plain text.
- Sizing under Burp's FlatLaf and UI scaling: primary buttons match Burp's button height, the editor toolbar wraps instead of clipping, Router form labels line up, and the target error takes no space until there is one.

## 0.5.0 — 2026-12-11

- Cleaner UI following Corestra's conventions:
  - Row actions moved to right-click menus with shortcuts.
  - Toolbars keep only primary actions.
  - Router uses Profile ▾ / Tools ▾ menus and a single `scheme://host:port` target field with Advanced options collapsed.
  - Offline uses a mode switch, Collection ▾ / Import ▾ menus, an Options dialog and one Go offline ⇄ Back online button.
  - The workspace bar became a status chip in the tab row.
  - A new Settings tab holds library and mock JSON import/export, storage, diagnostics and offline DNS.
  - Feedback appears as toasts.

## 0.4.0 — 2026-12-11

- Router tab: route profiles that re-target requests (scheme, host, port, path prefix, Host header, optional auth strip) through Burp's HTTP stack, with Location/Set-Cookie mapped back on responses, a URL tester and a "Route this host to…" menu item.
- Per-tool router scope (Proxy by default; Repeater, Intruder, Scanner, Extensions and Target optional). Mock rules remain Proxy-only.
- Offline tab: project-stored collections of recorded responses (deduplicated, compressed, 512 MiB quota) filled from Proxy history, HAR files or the context menu; Strict and Hybrid replay with a Missing list, Hybrid recording of misses, ignored query parameters, mock overlay on replayed responses, and Go offline/Back online that pins recorded hosts in Burp's hostname overrides.
- Offline P4: Record mode (always fetch and refresh recordings, including in-scope hosts), named and automatic snapshots (newest 10 automatic kept) with restore and compare, collection diff with Burp Comparer, Edit in IDE with save-to-apply, per-recording served counts, and `.ctw.zip` bundle export/import with optional Set-Cookie redaction.
- Workspaces: named combinations of mock on/off, router profile and tools, and offline mode, collection and tools, switched from a bar above the tabs or from Burp's ChangeTheWorld menu. The bar shows the live module status. The library export/import JSON carries mock rules, router profiles and workspaces between projects.
- Mock and route decisions add a note to the item's annotations in Proxy history.

## 0.3.0 — 2026-12-10

- Advanced matching (configuration schema 3): protocol `any`, port lists/ranges and method lists, wildcard hosts (`*.example.com`), prefix and glob paths (`/static/**/*.js`), plus AND/NOT conditions on query parameters, headers, cookies and the first 64 KiB of the request body, and an optional Burp Target-scope gate. All conditions are still evaluated once, at request time.
- Rule tester: "Test rules against this request" in the traffic context menu and a URL tester in the tab show which rule wins and the first failing condition of every other rule.
- Regex safety: host, path and condition regexes are bounded at 50 ms per evaluation; a timeout counts as no match and is logged at most once per rule per minute. Condition regexes search (`find`); host/path regexes still match the whole value.
- Large-content editor: content over 1 MiB or with a line over 10,000 characters turns off folding, syntax highlighting, bracket/current-line highlights and wrap (re-enable on demand). Documents over 256 KiB are built off the Swing EDT; switching rules cancels stale loads; Save is refused while loading.
- Format JSON, and Replace all running in the background with stale-result detection and a 5-second regex deadline.
- Rule validation, activation and project save run on the background worker with editing locked while pending; the editor is no longer reloaded after Save. Validation errors show on the form instead of dialogs. The refresh timer redraws only when diagnostics change.
- Rule list: filter box, clickable On column, unsaved marker, Ctrl+N new rule, and Ctrl+D / Delete when the list has focus.
- Schema 1 and 2 configurations migrate to schema 3 automatically under the existing project key. 0.2.x cannot read schema 3: export a JSON backup before upgrading if you may downgrade.

## 0.2.0 — 2026-11-17

- Added per-rule Respond immediately execution through Montoya's native request-stage spoof action: matching HTTP requests are suppressed without a helper server or extra port.
- Added configurable immediate Inline/File status and response headers, with explicit MIME defaults; Raw HTTP retains complete message editing.
- Immediate failures return a generic local no-store 502, with no upstream fallback; if native response construction fails, drop rather than leak the request.
- Centralized both execution modes in one HttpHandler filtered strictly to Proxy traffic. Response-mode decisions are captured at request time and consumed once using documented HTTP message IDs, avoiding cross-API callback ordering and duplicate processing.
- Bounded pending decisions by count, retained payload estimate and TTL; clear on unload.
- Migrated schema 1 to schema 2 while retaining old rules in upstream mode and the existing project storage key. Added a startup native-factory capability check.
- Added immediate content/action, migration, failure, resource-bound and in-flight rule-edit regressions. Live Burp networking tests remain pending.

## 0.1.2 — 2026-11-16

- Fixed overlapping/clipped rule text after Burp applies single-line table theme defaults.
- Enforced a font-aware minimum row height for all four rule lines, including per-row theme overrides and font/row-margin changes.
- Rule renderers now follow the table's current font, including larger UI fonts.
- Added regression coverage that first reproduced the clipping, then verified row sizing after theme resets, UI refresh and font scaling.

## 0.1.1 — 2026-11-16

- Redesigned the workspace around Response and Match & options tabs, reclaiming code editing height.
- Compact multi-line rule rows, grouped Actions/Options menus, collapsible rules/activity and a Focus editor toggle.
- Added privately bundled RSyntaxTextArea 4.0.1 for line numbers, syntax colors, folding, bracket/current-line highlights, language/theme selection, font zoom and wrap.
- Added inline find/replace with case/whole-word/regex options, bounded match highlights, regex groups, size-checked Replace all and undo.
- Added save/search keyboard shortcuts and source-editor/layout regression tests; retained native Burp raw HTTP editing and schema 1 project compatibility.

## 0.1.0 — 2026-11-16

- Initial ChangeTheWorld release using Java 21, Maven and Montoya 2026.7.
- Proxy response overrides applied once through the native to-be-sent callback, with original upstream routing preserved.
- Ordered exact/regex rules; global and per-rule enable switches; add/edit/delete/duplicate/reorder controls.
- Inline UTF-8, live local/binary file and validated raw HTTP response replacements.
- Traffic context menu drafts and bounded decoded response-body export linked to Local File rules.
- Swing management tab, native raw response editor, Save/Discard, bounded diagnostics and successful hit counts.
- Response header normalization, conservative HEAD/special-status policy and optional scoped cache disabling.
- Versioned project JSON persistence/import/export with memory/temporary-project fallback.
- Automated core/adapter/Swing tests and explicit pending manual browser/proxy integration checklist.

The original request still reaches upstream. This release does not provide an offline mock server, other-tool interception or Brotli export decoding. Real Burp/SOCKS/upstream-proxy integration has not yet been manually verified.
