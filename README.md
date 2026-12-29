# ChangeTheWorld: Mock & Replay

**English** · [Tiếng Việt](README.vi.md)

A Java 21 Burp Suite extension for replacing **Proxy response bodies** with inline UTF-8 text, current local file bytes or a complete raw HTTP response. Built with **Maven** and Montoya **2026.7**.

The extension uses Burp's HTTP stack and existing SOCKS/upstream configuration. **Mock applies to Proxy traffic.** Router and Offline use their own tool settings, which can include traffic from other Burp tools.

**Not the same as Proxy Match and Replace.** Burp's Match and Replace edits text inside messages that still go to the real server. ChangeTheWorld returns complete responses without contacting the server, serves bodies from local files, matches with structured rules and conditions, routes requests to another environment, and records/replays whole applications offline.

## Build and install

Requirements: JDK 21+, Maven 3.9+, network access to Maven Central for the first build; Burp with support for the Montoya 2026.7 API and Java 21. The extension checks the native spoof factory on load and logs an explicit update-required message if unsupported, without registering handlers. Compatibility in a running Burp instance remains to be manually verified.

```sh
mvn clean verify
```

Load **`target/ChangeTheWorld-0.5.6.jar`** through **Extensions → Installed → Add → Java → Select file**. Use the shaded JAR, not `original-ChangeTheWorld-0.5.6.jar`. Montoya is a `provided` dependency and is excluded from the distributable. Gson and RSyntaxTextArea are bundled in private relocated packages; no separate editor installation is needed.

The starter used Gradle. It was deliberately migrated to Maven at the user's request; the original starter is preserved in the first Git commit.

## Rules and matching

Open the **ChangeTheWorld** tab. Add a rule, edit the right-hand form and click **Save**. **Discard** restores the saved rule (or resets a new draft). Changing the selection prompts before discarding edits. Duplicates are new drafts until saved. **New rule** and **Actions** sit above the rule list; Actions can duplicate, enable/disable, move or delete a rule. Global enable applies immediately. Project transfer and debug diagnostics are in **Settings**.

The compact multi-line rule list shows enabled state, name, methods, host/ports, path, override type, condition count and successful hit count. Type in the filter box to narrow the list by name, host, path, methods or ports. Click the **On** checkbox to enable/disable a rule. **Ctrl+N** creates a rule; with the list focused, **Ctrl+D** duplicates and **Delete** deletes (with confirmation). The row being edited shows **●** while it has unsaved changes. Saving validates and activates in the background; editing is locked until it finishes, and validation errors appear on the form.

The first enabled matching rule wins. A failing upstream-mode rule returns the original response; a failing immediate rule returns a local error without contacting upstream. Later rules are not tried. Everything is decided once, when the request is sent.

### Request flow

1. **Router** applies the first matching route and prepares the destination and request.
2. **Mock** matches the prepared Proxy request. If no route applies, it matches the original request. **Respond immediately** returns a local response at this point.
3. **Offline** looks up recordings using the original client request. If the request goes upstream, Burp sends the prepared request. **Replace upstream response** or **Response Match & Replace** then processes the response using the selected Mock rule. Request conditions in Response Match & Replace use the prepared request.

If Router sends `api.example.test/v1/users` to `uat.example.test/v2/users`, set the Mock conditions to `uat.example.test` and `/v2/users`. In the Mock rule's **Test** tab, enter the request as it would look after Router.

Response Match & Replace supports UTF-8 text, including gzip and deflate responses. Body conditions inspect up to 64 KiB of decoded text. Body replacement accepts up to 1 MiB before and after decoding. Unsupported encodings, oversized bodies and invalid UTF-8 make body conditions fail even with NOT. Enable **Disable cache and conditional/range requests for this rule** if a matching request needs a fresh upstream response body instead of a 304.

| Field | Options |
|---|---|
| Protocol | `http`, `https` or `any` |
| Host | **Exact** (case-insensitive) · **Wildcard** `*.example.com` (any subdomain depth, not the apex; `*` alone = any host) · **Regex** (whole value, case-insensitive) |
| Ports | `443`, `80,443`, `8000-8100` or `*` |
| Methods | `GET`, `GET,POST` or `*` (normalized to uppercase) |
| Path | **Exact** · **Prefix** · **Glob** (`**` crosses `/`, `*` and `?` do not, e.g. `/static/**/*.js`) · **Regex** (whole value); all case-sensitive |
| Query string | On: compare path and query exactly, including order and encoding. Off: ignore the incoming query (exact rule paths drop their query when saved) |
| Conditions | Any number of rows, all required (AND); **NOT** inverts one row. Field: query parameter, header, cookie or body; operator: exists, equals, contains or regex |
| Target scope | Optional: match only URLs in Burp's Target scope |

Condition details: header names are case-insensitive, query parameter and cookie names are case-sensitive. Values compare case-sensitively; use `(?i)` in a regex for case-insensitive matching. A repeated header or parameter passes if any value passes. Query parameter values are URL-decoded first. Body conditions look at the first 64 KiB of the request body decoded as UTF-8; **exists** means the body is non-empty. Condition regexes **search** the value (anchor with `^…$`), while host and path regexes must match the whole value.

Regex is trusted user configuration, but every host, path and condition regex is bounded at 50 ms per evaluation: a timeout counts as no match and is logged at most once per rule per minute. Patterns compile when configuration is saved/restored, never per request. Match input is limited to 16 KiB paths and 1 KiB hosts. Immediate rules never match CONNECT or TRACE.

Traffic-created rules default to the original protocol, exact hostname, port, method, complete path/query, no conditions and cache disabling. Review before Save; no rule is activated just by opening a draft.

**Testing rules:** right-click a request → **ChangeTheWorld → Test rules against this request**, or enter a method and URL in the tab's tester. A dialog lists every rule in order with match/fail and the first failing check, and highlights the winner. It uses the saved configuration (unsaved edits are not included). A URL test has no headers, cookies or body, so those conditions report "not evaluated".

## Respond immediately — bypass slow application responses

1. Select an existing rule (or create a narrowly scoped one).
2. On **Response**, set **Execution → Respond immediately**.
3. Choose Inline Body, Local File or Raw HTTP Response and configure the replacement content.
4. For Inline/File, set **Content-Type** explicitly for the resource, e.g. `application/javascript`, `text/html; charset=utf-8` or `application/json`. On **Response → Headers & cache**, set **Response status** (default 200) and optional **Response headers**, one per line. Raw HTTP uses the status/headers in its native editor.
5. **Save**, then reload. The activity entry includes `execution=IMMEDIATE`. The native spoof action supplies the response without waiting for an original HTTP response.

Existing rules, imported schema-1 rules and new drafts default to **Replace upstream response**. You must select Respond immediately to get the new behavior. Changing modes is explicit and only takes effect after Save. Duplicate preserves the selected mode. Status/header configuration applies to immediate Inline/File rules; raw responses use their own full message.

Immediate Inline defaults to `200 OK` and `text/plain; charset=utf-8`; immediate Local File defaults to `200 OK` and `application/octet-stream`. Set the media type appropriate to the browser resource. No original headers are available: configure CORS/CSP or other needed headers explicitly. Captured Content-Type is preserved in traffic drafts; cookies or arbitrary captured response headers are never replayed automatically for Inline/File. Raw response headers remain entirely user-controlled.

If a matching immediate rule cannot read a file, exceeds concurrency capacity or cannot generate its response, it returns a generic local **502** with `Cache-Control: no-store`. It **does not fall back to upstream**, so failures do not reintroduce server timeouts or send an unexpected request. If the native error response itself cannot be constructed, the request is dropped and the failure logged. Detailed file paths/bodies are not returned in the error page. The activity entry reports the failure; successful hit count does not increase.

Immediate HEAD returns representation headers/length with no body. Inline/File status 204/205 requires empty content; 204 omits Content-Length. Full responses are served even when incoming headers contain Range/conditional validators; no partial 206 or conditional 304 is synthesized. CONNECT/TRACE immediate rules are rejected. Other methods use the exact method configured in the rule.

Browser-to-Burp connectivity and HTTPS trust/handshake are still necessary. Montoya documents HTTP request suppression; connection preparation, DNS/TLS behavior, actual HTTP/2 framing and SOCKS/upstream-proxy interaction must still be verified in the installed Burp version. Unmatched resources continue through the network. This extension does not make an entire application work offline unless every required resource is supplied locally.

## Layout

The ChangeTheWorld tab has four sub-tabs: **Mock**, **Router**, **Offline** and **Settings**. Settings contains project transfer, storage and diagnostics; open it directly or from **Workspace ▾ → Settings…**. Three pills show the live state (`Mock on · Route uat · Offline Hybrid · shop`), next to the **Workspace ▾** chip. These controls move above the tabs when space is limited. Creation and **Actions** menus sit next to the Mock and Router lists. Offline groups collection/import controls separately from replay mode, options and DNS actions, with an expanding filter below. Tables fill their available width and align numeric headings with their values. Row actions also remain available in **right-click menus**, with shortcuts: Enter edits, Delete removes, Ctrl+C copies, Alt+↑/↓ reorders. Confirmations appear briefly at the bottom right of the owning window. Only the latest message is shown; it closes when its source tab hides or the extension unloads, and long text is shortened to fit the usable screen.

## Router — send traffic to another environment

The **Router** tab sends matching requests to another scheme, host, port or path prefix through Burp's own HTTP stack, so hostname overrides, upstream proxies and TLS settings still apply. Typical use: a mobile app hard-coded to PROD talks to UAT without being rebuilt.

- **Profiles** are named lists of routes. Pick the active one in the combo box; the switch takes effect for the next request. *New* copies the current routes.
- **Profile ▾** switches, creates, duplicates, renames or deletes profiles. **Tools ▾** is Proxy by default; tick Repeater, Intruder, Scanner and so on to route their requests with the same profile.
- The route form has three parts:
  - **Route settings**: **Request match** groups host, path, protocol, ports, methods and scope. **Destination & headers** groups the **Target**, Host header, credential stripping and response mapping. A target can be `https://api.uat.example:8443`; any omitted part keeps the original, so `https://` only switches the scheme, while `uat.example` only changes the host. **Configure…** opens a Host / Port / Use HTTPS popup.
  - **Match & replace**: ordered **Request Match & Replace** rules. Each rule can have multiple AND/NOT conditions on path, method, host, protocol, port, header, query parameter or body, and up to 32 ordered Replace actions editing path, method, header, query parameter or UTF-8 body. Conditions are checked once per rule; each action sees the request produced by the previous action. Literal and regex replacement affect all matches. Old prefix rewrites and single-action rules are migrated when saved configuration loads.
  - **Test**: edit an HTTP request in Burp's native **Original** editor, switch to the read-only **Modified** editor to preview the request after all rules and its destination, and optionally change the test destination with the pencil button. The equal-width **Response** pane uses Burp's read-only HTTP editor. **Run** explicitly sends the modified request and shows the real response. The test uses the selected route's unsaved form values; its target override is temporary. If Router is enabled for extension-generated traffic, Run is disabled to avoid routing the test again.
- **Routes**: the first enabled match wins. Matching works like mock rules (host exact, wildcard or regex; path prefix, glob or regex; ports; methods; scope). An empty target field keeps the original value. Switching http↔https maps ports 80↔443.
- **Host header** follows the target by default. Optional **Strip Authorization and Cookie** keeps one environment's credentials away from another. Optional **Rewrite redirects and cookies to client host** maps `Location` and `Content-Location` back to the client origin, removes `Set-Cookie` `Domain`, and removes `Secure` when the client used HTTP.
- If a request transform cannot safely create a valid request, the request is dropped and the extension logs the failure; it is never sent partially transformed. A condition that does not match simply skips its rule. In Proxy history, routed items carry a note `CTW route <name> → <target>`, and mocked items carry `CTW mock <name>`.
- Right-click a request → **ChangeTheWorld → Route this host to…** adds a route for that host.

Notes: the original host must resolve (Burp resolves DNS before extensions see the request; add a hostname override if needed). `text/event-stream` responses are not passed to extensions, so they are routed but not rewritten.

## Offline — record and replay an application

The **Offline** tab keeps collections of recorded responses inside the Burp project and serves them without contacting the server.

1. **Fill a collection**: *Import from Proxy history…* (request/response rules and preview), *Import HAR…*, or right-click requests → **ChangeTheWorld → Add to offline collection**. Raw responses are stored compressed, and each distinct response is stored once. Proxy imports let you choose which response to keep for a repeated request; other imports and live recording replace the existing recording for the same request.
2. **Pick a mode**:
   - **Strict**: recorded requests are served locally. Anything else on a recorded host gets a local `504` (marked `X-CTW-Offline: miss`) and appears in the *Missing* list. It never goes to the network.
   - **Hybrid** serves recorded requests locally and fetches misses. **Record misses** beside Hybrid saves eligible responses. **Replay options → Recording filters** limits what each collection saves by host, path, method, status, or Content-Type. **Record new hosts that match the filter** opts into recording new origins. Project bundles carry the collection's filter.
   - **Record**: everything goes to the server and every response updates the recordings ("refresh"). Hosts already in the collection and hosts in Burp's Target scope are captured, so an empty collection can be filled by just browsing an in-scope app.
   - **Off**.
   Only hosts present in the collection are affected; other traffic passes through untouched.
3. **Go offline** switches to Strict and pins every recorded host to `127.0.0.1` in Burp's hostname resolution overrides. Burp resolves DNS before extensions see a request, so this makes recorded hosts work with no network at all. **Back online** switches to Hybrid and removes only the overrides CTW added.

Matching uses the original request's method, scheme, host, port, path and query. Query parameter order is ignored, and the *Ignored query params* list (cache busters like `_`, `ts`, `cb`) is dropped. Several recordings of the same POST are told apart by request body; otherwise the newest stored recording wins. HEAD is answered from the GET recording. A full **Replace upstream response** rule can overlay a replayed response. **Response Match & Replace** runs on live upstream responses. Replayed items get a `CTW replay <collection> #<id>` note in Proxy history.

**Import from Proxy history**

- Add rules for request host, URL, path/query, method, headers, query parameters, cookies and body; or response status, Content-Type, headers and body. Combine all rules (AND) or any rule (OR), with NOT per rule. Equals, Contains, Exists and Regex are available. Header names are case-insensitive; values are case-sensitive (`(?i)` enables case-insensitive regex searches).
- Presets add rules for 2xx responses, JSON Content-Type or a non-empty response body. For example: **Request host contains `api.test`**, **Response status equals `200`**, and **Response body does not contain `expired`** excludes later error responses before duplicate selection.
- Import reads the responses stored in Proxy history and can be limited to Target scope. History may include locally generated or modified responses, such as CTW Mock/Replay or Strict 504 replies; select the desired data using the import rules. Body rules inspect the first 64 KiB as UTF-8; response rules decode gzip/deflate. Unsupported encodings or unavailable body data do not match, including NOT rules.
- **Add preset → Static assets** keeps CSS, JavaScript, images, fonts, and WebAssembly by Content-Type. **Include HTML pages** adds HTML and XHTML. The preset narrows the result even when the custom rules use OR.
- Each regex gets a 50 ms matching budget after reading/decoding its values. The dialog reports regex timeouts separately from ordinary filtered responses. A timed-out condition cannot pass through NOT; another matching OR condition can still accept the response.
- Configure the rules, then click **Apply rules** to scan and preview; click **Start importing** only after choosing the responses. Applying rules does not write recordings. Repeated requests can prefer a 2xx response with a body (default), the newest matching response, the oldest matching response, or manual selection. Newest/oldest use Proxy capture time, with history ID breaking ties. You can change the checked response; choosing another version unchecks the previous one.
- The dialog stays open with live progress: scanned/matched/filtered counts while applying rules, then processed/total and added/kept/skipped counts during import. **Cancel** stops the scan or import; completed writes remain in the collection, and the final counts remain visible. Cancellation waits for the current operation to return before allowing another task. Configuration is locked while a task runs; apply the rules again before another import.
- **Keep existing recordings** is on by default and is checked again when writing. Turn it off to replace existing recordings; a snapshot preserves the collection before import. The destination name is fixed when the dialog opens and is created if needed, including in a fresh project. Valid preview settings are remembered in the current Burp project.
- A repeated request means the same method, scheme, host, port, raw path/query and request body. Different POST bodies remain separate. Selected responses are written in ascending capture-time/history-ID order so the latest capture remains the replay fallback when ignored query parameters, reordered queries or an unmatched request body make several recordings eligible. Preview is limited to the first 20,000 matches; narrow the rules if the limit is reached. Changing rules/options invalidates the preview and requires applying the rules again. Closing the dialog requests cancellation of its outstanding task. These rules apply to Proxy history import.

**Versions and editing**
- **Snapshots…** freezes the collection under a name (for example `v1.2`), compares a snapshot with the current state, restores it, or deletes it. Before every delete, import or restore CTW takes an automatic snapshot. The newest 10 automatic snapshots are kept, so there is nothing to clean up by hand. Snapshots share stored bodies, so they cost almost no space.
- **Compare with collection…** lists added, removed and changed recordings between two collections, for example two app versions. Double-click a changed row to open both responses in Burp Comparer.
- Select a recording to inspect its response in Burp's editor. Use **Find** to search and **Edit → Save** to edit supported UTF-8 text up to 1 MiB. The last five successful inline edits have automatic snapshots, kept separately from import and delete snapshots. The view decodes supported gzip/deflate text for search and editing.
- **Edit in IDE** writes the selected recording's body, decompressed, to `~/ChangeTheWorld/edits/` and opens it with the system editor. Every save updates the recording within a second (headers are kept, and `Content-Length` is fixed). A status line shows what was applied.
- The **Served** column counts how often each recording was replayed this session (coverage). The footer shows how many were served.
- **Export…** writes the collection, or only the selected rows, to a `.ctw.zip` bundle. `Set-Cookie` headers are removed by default before sharing. **Import bundle…** adds a bundle to the current collection, after checking sizes, paths and hashes.

Storage is capped at 512 MiB per project; when full, new recordings are refused (shown in the status line and diagnostics) and existing ones keep working. Deleting recordings or collections frees their space automatically.

## Workspaces — switch environment and scenario in one step

The **Workspace ▾** chip at the right of the tab row saves the current combination of settings as a named **workspace**:
- mock on or off;
- the active router profile and its tools;
- the offline mode, collection and tools.

Pick a workspace in the bar, or in Burp's top menu **ChangeTheWorld**, to switch every module at once. The next request uses the new settings; requests already in flight keep their decision. The right side of the bar always shows the live state, for example `Mock on · Route uat (Proxy, Repeater) · Offline Hybrid: shop`.

- **Save current as…**, **Update** and **Delete** are in the chip's menu. Delete removes only the combination; rules, routes and recordings stay.
- **Settings → Export project… / Import project…** create a `.ctw-project.zip` package containing selected Mock rules, Router profiles and routes, workspaces, Offline recordings and snapshots, and optional local files. Export lets you select individual rules and routes. Import previews component counts and adds by default; each component has its own Override checkbox. Imported Mock rules start disabled. The current active workspace and module settings stay active unless you select **Restore active workspace and module settings**. This is a ChangeTheWorld data package, not a Burp project file.

Everything is stored in the Burp project; nothing goes to global preferences.

## Editing workspace

**Response** is the default tab and gives most of the window to the **Content** editor; **Headers & cache** keeps response metadata and cache policy together. **Match & conditions** contains host/path/port/method, query, Target scope, conditions and a saved-rule tester that sends no network request. Rule name and a scope summary stay visible above the tabs. The rule sidebar can be resized or hidden with **Rules**. Activity is collapsed by default; open it with **Activity**. **Focus editor** hides both side panels and restores your visibility choices when turned off. **Discard** and **Save** sit at the bottom right. **Ctrl+S / Cmd+S** saves the rule.

Inline Body uses a native Swing RSyntaxTextArea editor with:

- Line numbers, syntax colors, current-line and matching-bracket highlights, folding, auto-indent and undo/redo.
- Automatic language detection from Content-Type/path (JavaScript, JSON, HTML, CSS, XML), plus a manual language selector.
- Auto/light/dark editor themes, a readable 14-point minimum initial font, font zoom and optional line wrap.
- **Ctrl+F / Cmd+F** opens Find; **Ctrl+H / Cmd+H** opens Replace. Enter/F3 goes forward; Shift+F3 goes backward; Esc closes search.
- Case-sensitive, whole-word and Java-regex matching; Replace and Replace all support capture groups such as `$1` in regex mode. Ctrl+Z undoes replacements. Replace all is size checked before changing the buffer.

**Large content:** content over 1 MiB, or with any line longer than 10,000 characters (typical minified JavaScript), opens in large-content mode: folding, syntax colors, bracket/current-line highlights and wrap are off, and a banner offers **Enable highlighting** if you accept the cost. Content over 256 KiB is loaded in the background (the editor shows an empty read-only buffer and "Loading…"); switching rules cancels a stale load, and **Save** is refused until loading finishes.

**Format JSON** pretty-prints strict JSON (numbers keep their original text) as one undoable edit. **Replace all** and large JSON formatting run in the background; if you edit the text meanwhile, the result is discarded with "Text changed; run again". Replace all regexes stop after 5 seconds.

Search highlights at most 500 occurrences. For buffers above 2 MiB, only the current search selection is highlighted. Search executes on demand, avoiding a full scan on every keystroke. These source-editor features apply to **Inline Body**; **Raw HTTP Response** retains Burp's native response editor and its own search controls. Local File rules continue to use your external editor.

## Override types

**Inline Body**: enter UTF-8 text. In Replace upstream response mode, original status, applicable headers, cookies and security headers are retained. In immediate mode the configured status/headers are used. Existing declared charset parameters are normalized to UTF-8. Blank Content-Type preserves the original media type; a value explicitly overrides it.

**Local File**: choose an absolute file path with Browse. File bytes are read afresh on every hit, including binary content. External editor saves therefore affect subsequent responses without recreating the rule. In upstream mode Content-Type is preserved unless explicitly supplied; in immediate mode it comes from configuration or the binary default. Choose a charset consistent with your file. Missing, unreadable, non-regular or oversized files fail safely. No file contents are executed, watched or served by a local listener.

**Raw HTTP Response**: use Burp's native HTTP response editor. Enter a status line, headers, blank line and UTF-8 body. Example:

```http
HTTP/1.1 200 OK
Content-Type: application/json; charset=utf-8

{"featureEnabled":true}
```

Malformed headers/status, compressed or chunked raw bodies, raw 1xx/206/304 and raw Content-Range are rejected. Use Local File for binary content. Raw headers intentionally replace the original header set, so include any cookies/security headers you want to retain. Content-Length is normalized. Upstream mode retains the original HTTP version; immediate mode uses the request's HTTP/1.1 or HTTP/2 message version. Burp controls negotiated wire framing; the raw status line does not change it.

## JavaScript workflow

1. Browse an authorized application through Burp and locate its JavaScript response in **Proxy → HTTP history**.
2. Right-click → **ChangeTheWorld → Export Body and Create Local File Override…**.
3. Select a file such as `/absolute/path/testing/app.js`. Confirm writing the file. The extension opens a narrowly scoped Local File draft in its tab; review and **Save**.
4. Modify that file with your external editor and save it.
5. Reload the page. Check the ChangeTheWorld activity panel and increasing hit count. In browser DevTools → Network, inspect the received JavaScript and verify the edited bytes. Add an innocuous unique comment such as `/* CTW local edit */` to make comparison easy.
6. Edit/save/reload again: the next matching response reads the new file bytes.

The **Create Override** context action instead seeds an Inline Body draft from the response and prepares its raw-response editor with the original status/headers and decoded text. Select another override type before saving. For original special statuses, the raw draft starts as a full 200 response. A selection without a response produces an empty draft. Multiple selections use the first message.

Body export supports identity, gzip and zlib-wrapped deflate, with a decompression size limit. Brotli (`br`), stacked encodings and raw-deflate exports are unsupported: capture an uncompressed response or choose an existing local file. Existing Local File and Inline Body overrides can still replace compressed upstream responses without decompressing them. Inline capture requires valid UTF-8; binary/non-UTF-8 content should use the file workflow. A selected file may be written even if the subsequent draft is discarded.

## HTTP correctness and cache policy

- Every replacement is uncompressed and unchunked. Stale Content-Length, Content-Encoding, Transfer-Encoding, Trailer, range metadata, validators, digests and Age are removed. Hop-by-hop headers, including Connection-nominated fields, are removed. A single Content-Length reflects the replacement byte count (omitted for raw 204).
- Original **HEAD, 1xx, 204, 205, 206 and 304** responses pass through unchanged and produce an activity entry explaining the skip. This applies to all override types in Replace upstream response mode, even a raw 200 override. Immediate mode has its own HEAD/bodyless policy above. Raw 204/205 are allowed only with an empty body when the original status is otherwise eligible.
- Optional per-rule **Disable cache** emits `Cache-Control: no-store, no-cache, must-revalidate`, `Pragma: no-cache`, `Expires: 0`. Only upstream-mode requests explicitly matching the first winning rule with this option lose If-None-Match, If-Modified-Since, If-Range and Range, and receive no-cache request headers. HEAD is untouched. Other request headers, including Authorization and Cookie, are preserved.
- Browser memory/disk caches and service workers can avoid network traffic entirely. Disable the browser cache or bypass the service worker while testing. Cache disabling cannot alter requests which never reach Burp.
- Burp handles HTTP/1.1 and HTTP/2 framing. A single general `HttpHandler` owns request-stage decisions and response-stage replacements, with explicit Proxy tool filtering. Immediate responses are handled at request time; upstream replacements consume a saved decision once. Spoofed/unmatched/duplicate responses have no pending replacement and pass through. This avoids relying on ordering between the Proxy and general HTTP callback families.

## Persistence, backup and diagnostics

Rules, order, file paths, content, engine state and debug state are saved through `api.persistence().extensionData()` under a versioned schema. Schema 3 (0.3.0) adds the advanced match fields and conditions; schema 2 added execution mode and immediate response metadata. Schema 1 and 2 are migrated automatically with the same meaning (old rules keep upstream mode, EXACT/REGEX map to the matching host and path modes); the existing project storage key is retained. Keep a Burp project backup before upgrading if you may downgrade: older extension versions reject newer schemas. Project rules never use global preferences. Hit counts/activity are session-only.

With a Burp project file, configuration belongs to that project. Without one, Montoya stores it in memory; use **Settings → Export project…** before exiting Burp and **Import project…** to restore. If native persistence is unavailable or a write fails, the live configuration remains in memory with a diagnostic warning. A malformed/future saved schema disables the engine and retains the stored data until an explicit save. Project imports validate the package before applying selected components. Exported content and file paths can be sensitive: choose an appropriate backup location.

The activity panel retains 300 events. Matched events include timestamp, rule ID/name, method, URL with query values redacted, type and success/failure. No bodies, request authorization headers or cookies are logged. Paths and user-entered rule names remain visible. Hits count successful replacements. Debug adds configuration activation information.

Limits: 16 MiB replacement/decoded body, 64 KiB raw header section, 500 rules, 32 conditions per rule (names 256, values 4,096 characters), 64 KiB of request body inspected by body conditions and approximately 32 MiB serialized configuration (with conservative overhead allowance). Four content-generation/replacement operations can run concurrently; excess immediate requests receive a local 502, while excess upstream replacements retain the real response and are logged. Pending upstream decisions are limited to 512 entries, an estimated 64 MiB retained payload budget and a 10-minute TTL. When that capacity is exhausted, the upstream request proceeds without an override; expired responses pass through. Rule edits/global enable changes apply to new requests; in-flight upstream requests use their saved rule until completion/expiry. Unload clears pending decisions. A single bounded background queue handles rule validation/activation, project save and file import/export. Disk reads for overrides run in HTTP callback threads; slow disks can delay those matching responses. Application file reads/writes never run on Swing's EDT; standard Swing file choosers handle their own filesystem browsing.

## Validation and development

```sh
mvn test
mvn clean verify
```

Tests run without Burp. They exercise matching, file updates/binary/unreadable cases, response normalization, persistence and concurrency, plus Montoya adapter behavior using test-only mocks and Swing draft/save behavior on the EDT. These do not prove real Burp or browser interoperability.

- [Immediate-response API research and implementation rationale](docs/IMMEDIATE_RESPONSE_RESEARCH.md)
- [Architecture and API verification](docs/ARCHITECTURE.md)
- [Development instructions](docs/DEVELOPMENT.md)
- [Automated test results](docs/TEST_RESULTS.md)
- [Manual integration checklist — pending](docs/MANUAL_TESTS.md)
- [Changelog](CHANGELOG.md)
- [BApp Store submission](docs/BAPP_SUBMISSION.md)

## Contributors

- [@k0ih04n](https://github.com/k0ih04n): Router request Match & Replace, Router Test and project export/import ([#4](https://github.com/nquangit/ChangeTheWorld/pull/4), 0.5.5)

## License

[MIT](LICENSE)
