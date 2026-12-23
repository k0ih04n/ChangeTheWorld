# Architecture — v0.5.6

## Components

| Component | Responsibility |
|---|---|
| `Extension` | Discoverable Montoya entry point, native spoof capability check, one HTTP registration and unload cleanup |
| `Rule` / `Rule.Compiled` | Immutable schema-3 scope (protocol/ports/methods, host and path modes, conditions, scope gate), execution mode, replacement source, immediate metadata; compiled patterns, port ranges and method sets |
| `MatchCondition` / `MatchInput` | AND/NOT conditions on query parameters, headers, cookies and the first 64 KiB of the body; short-lived lazy view of the Montoya request used only while matching |
| `TimedCharSequence` | Deadline-bounded CharSequence that aborts runaway regexes (50 ms in matching, 5 s in editor Replace all) |
| `RuleEngine` | Atomic ordered configuration snapshots; first enabled match; `explain` for the rule tester; Target-scope predicate and rate-limited regex-timeout diagnostics |
| `OverrideHttpHandler` | Pipeline owner: Router (its tool scope) then Mock (Proxy only), request-stage ownership, native spoof, once-only upstream replacement, history notes and failure policies |
| `Router`, `Route`, `RouterPanel` | Route profiles, tool scope, request re-targeting and request-only Router UI |
| `RequestTransform`, `RequestTransformPanel`, `RouterTestPanel` | Ordered request conditions/replacements, editor and explicit live test |
| `PendingOverrides` | Bounded expiring response-mode decisions keyed by documented general HTTP request/response IDs |
| `ResponseOverrides` | Stateless native message serialization, upstream body replacement and scoped request cache headers |
| `Content` | Swing-independent bounded file provider, raw/configured header validation, immediate generation and header normalization |
| `Configuration` / `ProjectStore` | Versioned JSON, schema-1 migration, native project persistence, no preferences |
| `Workspace` | Ordered bounded background worker for rule validation/activation, project load/save and import/export; UI lifecycle |
| `ProjectBundle` / `SettingsPanel` | Versioned ChangeTheWorld project zip with selectable Mock rules, Router routes, workspaces, Offline recordings/snapshots and optional local files; in-extension transfer UI |
| `MainPanel` / `CodeEditor` | EDT Swing source workspace, rule filter and condition table, syntax editor with large-content mode and background document loading, execution selector, metadata, Save/Discard and diagnostics |
| `TrafficMenu` / `BodyDecoder` | Narrow traffic drafts and bounded decoded body export |
| `Diagnostics` | Thread-safe successful hit counts, execution mode in logs, sanitized bounded activity |

## Request and response paths

With Target host policy, Router updates an existing HTTP/2 `:authority` and keeps a
present `Host` header consistent. When the protocol changes, an existing `:scheme`
follows the target. Keep original preserves the authority. HTTP/1 requests continue
to use `Host`; the router does not synthesize HTTP/2 pseudo-headers for them.
See [RFC 9113 section 8.3.1](https://www.rfc-editor.org/rfc/rfc9113.html#section-8.3.1).

Register one `HttpHandler` via `api.http().registerHttpHandler(handler)`. The request callback runs Mock only for `ToolType.PROXY` and the Router only for the tools selected in the Router tab (Proxy by default); everything else returns the exact original message via continueWith. Do not register a second response modifier.

Router stage (before Mock): the first enabled route of the active profile that matches runs its ordered request transforms, then gets `withService(host, port, secure)`. Each transform tests AND/NOT conditions against the current request, and edits only the request. If the origin changes, `Host` is set to the target (or kept, per route), because Burp does not rewrite it. Routes can also strip `Authorization` and `Cookie`. Burp resolves DNS before the handler is called, so an unresolvable original host never reaches the router. Hostname overrides and upstream proxy rules apply to the routed target (spike P0). When the route enables response mapping, the response callback maps target `Location` / `Content-Location` and `Set-Cookie` attributes back to the client origin using the request-stage route decision. A request transform failure drops the request and logs the category; other route setup failures retain the original fail-open behavior. Proxy history shows the original host, so each successful decision adds an annotation note. The Test tab previews a selected route's unsaved draft and uses an explicit `Http.sendRequest` call on a background worker only after Run; it refuses Run if Router includes Extensions in its tool scope to avoid double routing.

At request time, evaluate the engine's ordered immutable snapshot once using the routed request, or the original if no route applies. The destination service supplies the match host, scheme and port; a condition on the Host header checks the actual header even if Router keeps the original authority. Each compiled rule checks cheap fields first (enabled, protocol, port, method, host, path), then conditions through a `MatchInput` that lazily reads parameters, headers, cookies or a 64 KiB body prefix from the Montoya request, then the optional Target-scope predicate. Every regex runs on a `TimedCharSequence` with a 50 ms budget; a timeout is a non-match. `PendingOverrides` stores compact metadata for recording and Mock. Response Match & Replace also retains the routed request under the existing pending budget for its Request conditions. Its response body conditions decode bounded UTF-8 text from identity, gzip or deflate data and fail when the body is unreadable, even with NOT. A change writes UTF-8 bytes directly and drops stale encoding and validators. `explain` evaluates the same snapshot rule by rule for the tester (run on the background worker) and reports the first failing check. A first winning upstream-mode rule is not bypassed for a later immediate rule.

**Immediate mode:** read current local bytes or inline/raw configuration, normalize a complete response, construct a native HttpResponse and return `RequestToBeSentAction.spoof(response, annotations)`. The route can shape the request used to select the rule, and the immediate response returns locally without an upstream send. No response-mode entry is created. A synthetic response callback therefore has nothing to consume and passes through even if the rule/configuration has since changed. Success is counted at spoof action construction, once.

**Upstream mode:** retain the selected rule and request scope under the general request's message ID, optionally strip cache/conditional/range headers for that rule, and continue the request. In `handleHttpResponseReceived`, consume that saved decision once, replace the real response body using native message methods, preserve applicable status/headers/version/annotations, and return it. Duplicate callbacks, unmatched requests, expired decisions and synthetic responses have no decision and pass through. Never re-match an in-flight response against newly edited rules.

This deliberately replaces the v0.1.x ProxyRequestHandler/ProxyResponseHandler registration with a general HttpHandler. The original Proxy-specific action interfaces lack native spoof. One API family owns both execution modes and supplies documented request/response ID correlation, eliminating assumptions about correlation/order between different handler families. Upstream replacement now occurs at general response-received time instead of the Proxy final-send stage; later Burp interception/rules or other extensions can still change the message. Validate interoperability manually.

## Offline replay

Proxy imports create the destination collection if needed, including when applying rules in a fresh project. Preview remains newest-first; writing selected responses sorts by capture time and history ID ascending. Store add/edit timestamps are strictly increasing and recover their high-water mark when loading persisted recordings, so replay fallback remains deterministic when a canonical lookup groups several raw URLs or request bodies. Proxy history is the data source and can include local or modified responses; import does not infer upstream provenance. Regex deadlines begin after value extraction, and observed timeout counts are reported separately from ordinary mismatches (including when another OR condition matches).

The import dialog owns an explicit Apply rules → selection → Start importing lifecycle. Worker callbacks publish immutable scan/write counters; a 100 ms Swing timer coalesces updates instead of queuing an EDT event for every history item. Scan progress is indeterminate because the filtered history API does not provide a total; selected imports have a known total and determinate progress. Cancellation is checked between entries and again before writes, keeps completed imports, and leaves final counts in the open dialog. Closing/unloading requests cancellation and stops the progress timer. Partial writes are reindexed even if the dialog has closed. Task-specific queue/error callbacks restore controls on rejection or failure, and cancelled apply callbacks cannot re-enable Start importing.

Proxy history import is a separate, explicit workflow (`ProxyImport`, `ProxyImportPanel`). At most 32 AND/OR/NOT conditions are compiled once and run on the workspace worker inside Burp's history predicate. At most 20,000 matching native exchanges are retained; raw responses are copied only for the final selected imports. Request bodies and decoded gzip/deflate response bodies are inspected up to 64 KiB UTF-8, with 50 ms regex deadlines; unavailable data and timeouts never pass through negation. Selection uses capture time and history ID, after filtering, and preserves separate request bodies. The preview permits one selected response per exact stored request identity and is invalidated when criteria change. Closing/unloading cancels scans through a revision token. Settings use the additive project key `changetheworld.proxy-import.v1`; existing replay configuration and schemas are unchanged. The target collection is captured when the dialog opens. Protected-existing checks and insertion share the store lock, and replacement imports take a snapshot before writing. HAR, menu imports and live recording retain their behavior.

`Replayer` decides using the original client request after Router and immediate Mock evaluation, from an immutable index of the active collection (key = method, origin, path, sorted query minus ignored parameters). Only origins present in the collection are in play. A hit is served with `RequestToBeSentAction.spoof`; chunked recordings are de-chunked at serve time; a full upstream-mode mock rule selected from the routed request is applied on top. A Strict miss returns a local no-store 504 and is listed as missing (session only, 500 entries). A Hybrid miss sends the prepared request upstream; if recording is on, the request body is kept in `PendingOverrides`, and the raw upstream response (`toByteArray`, before mock) is added on the background worker. `ReplayStore` stores responses as gzip blobs keyed by SHA-256 (shared across collections, reference-counted, garbage-collected on delete) plus one small JSON entry per exchange, so a recording writes one or two small entries. A 512 MiB compressed quota refuses new blobs. "Go offline" exports project options, adds hostname overrides to 127.0.0.1 for the collection hosts, and remembers which ones it added (`changetheworld.offline-dns.v1`) so "Back online" removes only those.

At extension startup, saved Strict mode blocks its selected tools before the HTTP handler is registered. The guard remains in place until the recording index is published, or until Strict is explicitly turned off if the store cannot be opened.

Snapshots are hidden children linked to the collection's stable id. They copy only exchange metadata and add references to shared blobs. Automatic snapshots taken before delete, import or restore are pruned to the newest 10 per collection. `ReplayEdits` exports a decoded body to `~/ChangeTheWorld/edits`, and the Offline tab's 1-second timer polls modification times on the background worker. A changed file becomes a new raw response: the original head minus `Content-Encoding`, `Transfer-Encoding` and `Content-Length`, plus a fresh length. It is stored through `replaceResponse`. Record mode returns `Fetch(true)` for known origins and for URLs in Target scope. Bundles (`ReplayBundle`) are zip files with `manifest.json` plus `responses/<sha256>`, with every limit checked on import.

## Workspaces

`Profiles.Profile` captures `Configuration.enabled`, the router's enabled flag, active profile and tools, and the replayer's mode, collection and tools. `Workspace.activate` publishes a new mock configuration only when the enabled flag changes (through the existing background `apply`), updates the router snapshot, and rebuilds the replay index on the worker. Each module keeps its own immutable snapshot, so a request already in flight is unaffected. `WorkspaceBar` sits above the module tabs. It refreshes its status line every second (the timer stops on unload) and registers a `ChangeTheWorld` JMenu in Burp's menu bar, which it deregisters on rebuild and on unload. Library import parses the mock, router and workspaces parts with their own validators before anything is applied.

## Complete response generation

Immediate Inline/File uses configured status (default 200), configured headers and Content-Type override. Default media types are text/plain UTF-8 for Inline and application/octet-stream for File. Raw HTTP uses its full configured message. No upstream status/header lookup occurs and no captured cookies/security headers are implicitly replayed. Users configure CORS/CSP or other desired headers explicitly, or use Raw HTTP.

Existing content limits/normalization apply. Content-Encoding, Transfer-Encoding, stale length, validators, digests, range metadata and hop-by-hop fields are removed. UTF-8 inline/raw charsets are normalized, file bytes remain binary-safe. A single byte-count length is set, omitted for 204. Immediate HEAD constructs GET representation metadata/length but serializes no body. Status 204/205 requires empty replacement content. Full responses may be returned to conditional/range requests; 206/304 are not synthesized. CONNECT/TRACE immediate rules are rejected. Upstream mode retains its conservative HEAD/1xx/204/205/206/304 skip policy.

Native construction uses ByteArray for the whole serialized message, preserving binary bytes and a HEAD representation length. HTTP/2 requests receive a native message with HTTP/2 version; Burp owns wire framing. Real framing/TLS/CONNECT/DNS behavior requires a live Burp test and is not proven by mocks.

## Failures and bounds

Four content-generation/replacement operations run concurrently, with nonblocking permits. Immediate provider/normalization/capacity failures generate a generic no-store local 502. Error pages contain neither original request secrets nor file paths. If even native error construction/spoof fails, drop the request. Never fall back to upstream for an immediate failure. Logs include rule ID/name/type/mode, redacted URL, failure category and result. Upstream mode retains the original response on replacement failure.

Pending upstream decisions are limited to 512 entries, an estimated 64 MiB retained payload budget and 10-minute monotonic expiry. Expiration is lazy on bounded map operations; no scheduler/thread is added. A capacity/budget rejection continues the original upstream request without override and reports it. An expired response passes through. Decisions hold immutable rule references and bounded request scope; no original response bodies are retained; in Record/Hybrid mode the request body (at most 32 MiB, checked before copying) is kept until its response is recorded. Payload estimates account conservatively for stored UTF-16 content/header strings. Reusing the same rule may be overcounted, favoring predictable limits. Entries are consumed once or cleared on unload. Rule edits/global switches affect new requests; existing saved decisions complete under their request-time rule until expiry/unload.

The background queue remains one daemon worker with 16 slots. Replay recording has its own daemon worker; its backlog is bounded to 64 MiB of queued bytes, beyond which recordings are dropped and reported, so traffic bursts never reject user actions. Both workers stop on unload. Rule/configuration validation (UTF-8 sizing, raw parsing, regex compilation), engine activation, project save and import/export run there; the UI locks editing while an operation is pending and applies results on the EDT. `CodeEditor` owns a separate daemon thread that builds documents over 256 KiB, formats JSON and runs Replace all; stale results are discarded by generation/revision checks. User-file I/O never runs on Swing's EDT. Immediate file reads happen in the request callback; slow filesystem access can delay that matching response. No watcher executes or caches file content. A network filesystem can remain slow even though the HTTP server is bypassed.

## Runtime and lifecycle

Before any handler registration, the extension constructs an unsent local 204 and invokes the native spoof factory, verifying its action is SPOOF_RESPONSE. Missing methods, unsupported factories or mismatched actions cause an explicit update-required log and no handler registration. A new Maven API dependency cannot add functionality to an older Burp runtime; no specific earliest compatible Burp build is claimed without verification.

Unload closes the HTTP handler, disables further processing and clears pending decisions, then closes Workspace: engine disabled, incidental I/O queue cancelled, latest explicitly saved configuration flushed and worker shut down. The Swing timer, editor worker thread, parser/folding/caret resources and look-and-feel listener are released. In-flight callback operations may finish; Burp handles registration disposal when unloading.

## Persistence and upgrade

Router configuration uses schema 3 under the unchanged project key `changetheworld.router.v1`.
Loading schema 1 converts each old `pathFrom`/`pathTo` prefix rewrite to an ordered
request transform while preserving the response rewrite flag. New saves and exports
write schema 3. Loading schema 2 converts each rule's single `action` to an ordered
`actions` list. Conditions are checked once per rule, then each action applies to
the current request; failures drop the request. Old extension builds cannot load it safely.

Schema **3** persists `protocol` (http/https/any), `hostMode`, `ports`, `methods`, `pathMode`, `conditions` and `inScopeOnly` in place of the old `port`, `method` and `mode`. `Configuration.fromJson` migrates the JSON tree before binding: `port` → `ports`, `method` → `methods`, `mode` → both `hostMode` and `pathMode`, empty conditions, scope gate off. Schema 2 added executionMode, responseStatus and responseHeaders; schema 1 rules default to upstream response, 200 and empty headers. Configuration payloads are normalized to schema 3 before saving/export. The stable existing project key `changetheworld.config.v1` is intentionally retained to discover old data: the key name is not the payload schema. Unsupported future schemas fail without partially activating rules. Gson record construction validates imported and restored fields.

Project isolation and temporary-project memory fallback remain native Montoya extensionData semantics; no global preferences/database. Older extension versions reject newer schemas (0.2.x rejects schema 3), so export schema-1 backups before upgrading if downgrade is needed. Hit counts, activity, editor palette and panel layout remain session-local.

## API verification and dependencies

Checked against the actual Maven Central montoya-api-2026.7.jar using javap/compilation and official sources:

- [RequestToBeSentAction](https://portswigger.github.io/burp-extensions-montoya-api/javadoc/burp/api/montoya/http/handler/RequestToBeSentAction.html): spoof suppresses the HTTP request and supplies the response.
- [HttpHandler](https://portswigger.github.io/burp-extensions-montoya-api/javadoc/burp/api/montoya/http/handler/HttpHandler.html): request-before-send and response-received lifecycle.
- [HttpRequestToBeSent](https://portswigger.github.io/burp-extensions-montoya-api/javadoc/burp/api/montoya/http/handler/HttpRequestToBeSent.html): corresponding response has an identical message ID.
- [ToolSource](https://portswigger.github.io/burp-extensions-montoya-api/javadoc/burp/api/montoya/core/ToolSource.html): explicit tool filtering.
- [HttpResponse](https://portswigger.github.io/burp-extensions-montoya-api/javadoc/burp/api/montoya/http/message/responses/HttpResponse.html): native binary message and immutable modification APIs.
- [Persistence](https://portswigger.github.io/burp-extensions-montoya-api/javadoc/burp/api/montoya/persistence/Persistence.html): project-file or memory storage.

Java 21 / Maven; Montoya is provided, not bundled. Gson 2.13.2 and RSyntaxTextArea 4.0.1 are bundled privately/relocated. JUnit and Mockito are test-only. Theme resources and tokenizer lookup are checked against the shaded JAR. No legacy Burp API or unsupported internal method is used. See [research](IMMEDIATE_RESPONSE_RESEARCH.md) for the discovery and alternatives; README and this document describe the delivered implementation.

## UI and limitations

Response/Match tabs preserve editor height. Execution choice is visible on the Response tab; immediate Inline/File status/headers appear in Match & options. Raw mode keeps Burp's native full HTTP editor. Rule rows display Immediate for that mode and enforce the font-aware four-line height invariant across Burp theme resets. The collapsible sidebar/activity and source syntax/search/replace features remain intact.

Browser-to-Burp TLS and trust must work. Unmatched requests still depend on their servers. Browser cache/service workers may skip Burp entirely. The API suppresses the HTTP request, but exact runtime connection preparation, Proxy history display and interaction with other extensions remain live-test requirements. There is no scripting, cloud sync, external process execution, extra listener or independent proxy infrastructure.
