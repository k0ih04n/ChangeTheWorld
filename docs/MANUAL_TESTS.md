# Manual integration checklist

**Status: NOT RUN.** No live Burp/browser integration session was available during implementation. Automated mocks are not substitutes for these checks. Use only localhost or explicitly authorized test applications. A local test application may listen as the upstream target; the extension must not create a mock listener or require an extra Burp listener.

Record Burp edition/version, JVM/OS, browser/version, target, HTTP protocol, proxy configuration, date and evidence for each result. Never include credentials/cookies/body captures in Git.

| Check | Procedure and expected result | Status |
|---|---|---|
| Installation | Load shaded JAR; tab/menu appear; no initialization errors | Pending |
| Runtime capability | Load in a Burp with spoof support; in an unsupported runtime, explicit update-required error and no traffic handlers | Pending |
| Slow upstream / immediate | Serve an authorized endpoint with a long delay; immediate rule returns local bytes promptly, endpoint records zero matching HTTP requests | Pending |
| Stopped upstream | Stop the authorized application; immediate rule still returns configured content. Record any DNS/connect/TLS preparation behavior | Pending |
| Immediate HTTPS/H2/routing | Repeat immediate mode on HTTPS/H1/H2 and with SOCKS/upstream proxy on/off; inspect endpoint logs and connection behavior separately | Pending |
| Immediate file failure | Missing/unreadable/oversized file returns local no-store 502 with no path disclosure and zero upstream request; capacity failure behaves the same | Pending |
| Immediate metadata | Inline/File configurable status, MIME, CORS/CSP; Raw configured status/headers; no implicit captured cookie replay | Pending |
| Immediate HEAD/range | HEAD has representation length with no body; range/conditional request receives configured full response | Pending |
| Execution mode migration | Upgrade schema-1 project and import backup: old rules remain upstream mode; mode/status/headers Save/Discard/duplicate/reload work | Pending |
| Single request ownership | Change mode/rule/enable while traffic is in flight; immediate response is never reprocessed, upstream decision applied once | Pending |
| Embedded browser | Create inline rule from History; save, reload; edited body and hit counter agree | Pending |
| External Chromium | Use existing Burp Proxy; repeat inline and file overrides | Pending |
| HTTP | Exact HTTP rule modifies only the selected scheme/host/port/method/path | Pending |
| HTTPS | Repeat over authorized TLS endpoint; normal Burp CA setup only | Pending |
| HTTP/1.1 | Inspect full, compressed and binary responses; length/framing/headers correct | Pending |
| HTTP/2 | Repeat via an HTTP/2-capable endpoint; no protocol errors | Pending |
| SOCKS disabled | Overrides work with ordinary routing and no extra listener | Pending |
| SOCKS enabled | Enable already-authorized SOCKS routing in Burp; overrides work and request follows existing routing | Pending |
| Upstream HTTP proxy | Repeat using existing authorized upstream proxy; extension changes no routing | Pending |
| External JavaScript editor | Export selected JS body, Save rule, edit file twice and reload twice; each new body is served | Pending |
| Binary file | Override an authorized image/resource; compare exact received bytes | Pending |
| Compression | Replace gzip/br upstream response; replacement is plain and Content-Encoding/Transfer-Encoding are absent | Pending |
| Compressed export | gzip/zlib deflate export becomes source bytes; br export refuses safely with explanation | Pending |
| Rule priority | Two matching rules; first enabled wins; moving/toggling changes outcome | Pending |
| Queries and scope | Query toggle, regex full matches, method/port mismatch; unrelated host remains unchanged | Pending |
| Upstream-mode fail-open | Delete/chmod/oversize selected file; original response returned and error shown; no second rule applied | Pending |
| Upstream-mode status policy | HEAD and original 1xx/204/205/206/304 unchanged, diagnostic skip; normal 200 raw override supports an empty 204 without length | Pending |
| Cache setting | Only matching no-cache rule removes conditional/range headers; cookies/Authorization preserved | Pending |
| UTF-8 body replacement | Use `Tiếng é` in a Router request body and in a Mock upstream response body. Change an ASCII word in each, then compare the exact wire bytes and Content-Length against UTF-8 | Pending |
| Mock compressed body replacement | Serve gzip and deflate text from a local test server. Match a response body value and change it, then check decoded UTF-8 bytes, Content-Length and removal of Content-Encoding. A no-op keeps the encoded response. An unreadable or unsupported body must also fail a NOT condition | Pending |
| Mock Match & Replace cache | Send a conditional Proxy request that would receive 304. Turn on the matching rule's no-cache option and verify upstream receives a request without cache-condition headers and the full response can be transformed | Pending |
| Routed Mock scope | Route an authorized test request to a different service and path, and add a request header. Check that both Mock scope and Response Match & Replace conditions see the routed request. Configure an invalid Router replacement and verify it drops before an immediate Mock can respond | Pending |
| Offline Strict startup | Reopen a copy of a project with saved Strict mode and a large collection. Send a request from a selected tool during loading, then after the index is ready. Check that upstream receives nothing, followed by normal replay behavior | Pending |
| Mock schema upgrade | Open a copy of a schema 3 project with Mock rules. Save a Response Match & Replace rule and reopen in the new build. Load the copy in the previous release and verify schema 4 is rejected and the Mock engine is disabled | Pending |
| Security headers | Inline/File retains CSP/Set-Cookie; no automatic unrelated security header removal | Pending |
| Mock tool scope | With Router and Offline off, a matching Mock request sent from Repeater/Intruder/Scanner remains untouched | Pending |
| Router tool scope | Enable a narrow route between two authorized test origins. Select Proxy, then Repeater, then each needed tool explicitly; confirm the destination receives matching requests. Deselect a tool and confirm its destination stays unchanged | Pending |
| Router HTTP/2 authority | With Target host policy, route an HTTP/2 request between authorized test origins; verify `:authority` and any Host header identify the destination. Change HTTP/HTTPS and verify `:scheme`; Keep original must preserve authority | Pending |
| Router sample initialization | Save a regex host such as `^(api\|cdn)\.test$`, select it first, then unload/reload. Router and all tabs must load without `Invalid service`. Test uses `example.test`; edit Original to a concrete matching host. Selecting/loading routes sends no traffic; an existing Original request survives selection changes | Pending |
| Rule rendering after theme | Load/reload extension; switch Burp light/dark themes and enlarge the UI font; all four rule lines stay separated and readable | Pending |
| Source workspace | Verify compact rules, Response/Match tabs, drawer controls and Focus restore on Burp light/dark themes and a narrow window | Pending |
| UI task groups | Mock: Conditions / Response / Test. Switch Mock full response on and off and check the no-cache setting in both views. Router: Route settings / Match & replace / Test. Offline: collection/import is separate from replay/DNS | Pending |
| Table alignment | Resize tables and drag column dividers; the final column stays at the table edge. Hits, Status, Size, Served and Recorded headings align with their values | Pending |
| Notification lifecycle | Toggle routes quickly, then try Copy, workspace changes, Offline actions and project import/export. Only the latest confirmation appears at the bottom right; changing tabs, moving/minimizing/closing the owner and unloading dismiss it | Pending |
| Notification sizing | Use a long route/workspace name, large fonts and a secondary monitor. Feedback stays inside the usable screen, keeps the action visible and does not render supplied text as HTML | Pending |
| Proxy import rules | Start from a new project with no collection, apply rules and import. Use a test host with repeated 200/401/500 responses. Combine host, method, header/body and response status/type rules using AND/OR/NOT; preview must exclude mismatches before choosing duplicates. Verify presets, history response content, locally generated/modified responses and Target scope options | Pending |
| Proxy import capture ordering | Import old/new captures with different ignored cache-busters, reordered query parameters and different POST bodies. Replay a canonical-equivalent request or unmatched POST body: the newest capture must win, including after reopening the project | Pending |
| Proxy import regex accounting | A slow body load must not consume the regex evaluation budget. A regex timeout must be counted separately from filtered mismatches and must not pass via NOT; another matching OR condition may still select the response | Pending |
| Proxy import selection | Check prefer-2xx/newest/oldest/manual against capture times and IDs, select an older version manually, and confirm only that version is imported. Different POST bodies remain separate. Keep existing must protect an entry added after preview; replacement must have a restorable snapshot | Pending |
| Proxy import lifecycle | Change criteria after preview: Start importing must disable until Apply rules runs again. Close/unload during a task: no late UI results or further entries; an in-progress write may finish and completed imports remain. Switch active collection while the dialog is open: imports still target its displayed collection. Reload project: valid filters/options restore only in that project | Pending |
| Proxy import progress and Cancel | Configure rules first: no scan/import until Apply rules. Observe live scan counts, then Start importing and observe processed/total and added/kept/skipped in the same open dialog. Cancel each phase, including near completion; completed imports remain, future entries stop and Start importing stays disabled until rules are applied again. Close/unload must stop progress timers; worker rejection/errors must restore controls | Pending |
| Proxy import limits | Test gzip/deflate and unsupported response encodings with body and NOT rules; rules inspect only the first 64 KiB. Oversized bodies are skipped. More than 20,000 matches shows a cap warning; quota errors stop the batch, report counts and preserve existing data | Pending |
| Offline response editor | In a disposable project, record a gzip UTF-8 response with a known marker. Select it in Offline, find the marker in the read-only Burp editor, then use Edit and Cancel. Save a change and replay it. Restore the previous response from its snapshot. Verify that a gzip HEAD response retains Content-Encoding and its representation length when edited | Pending |
| Offline preview queue | While importing, hold Down in the recordings table. Verify the latest selection loads and unrelated saves still work. Retry a failed preview by clicking the same row | Pending |
| Offline recording filters | In Hybrid, test new hosts with the option off and on, compare matching assets with excluded JSON, and turn Record misses off to verify misses still reach upstream. Export and reimport the collection and check its filters. Test common font MIME types, WebAssembly, and the HTML toggle in Static assets | Pending |
| Offline inline edit retention | Keep a Before delete and Before import snapshot. Save more than five inline edits and verify those two snapshots still exist. Try a save over quota and confirm neither recordings nor snapshots change | Pending |
| Narrow shell | Narrow the tab below the combined width of tabs and workspace controls; controls move to their own row and all four tabs remain clickable | Pending |
| Inline code editing | Confirm line numbers, JS/JSON/HTML/CSS colors, fold, current-line/bracket highlights, Ctrl+F/H, regex groups, Replace all, undo and Ctrl+S | Pending |
| Save/Discard | New draft inactive until Save; Discard/selection prompt work; raw editor validates input | Pending |
| Reload | Save rules/global state/order; unload/reload; project configuration restored | Pending |
| Reopen project | Restart Burp and reopen file project; restore configuration and file links | Pending |
| Project isolation | Open another project; prior project's rules absent | Pending |
| Temporary project | Export JSON; restart/new temporary project; import restores rules after confirmation | Pending |
| Import robustness | Malformed/future schema/duplicate IDs rejected; existing rules retained | Pending |
| Concurrency | Parallel browser requests with file edits; no corrupted bodies/shared mutable state | Pending |
| Unload | No remaining timer/worker/listener; no later override; latest save restored on reload | Pending |

For routing tests, inspect OS listeners before and after loading the extension. No additional extension-owned listener should appear. Confirm Burp upstream/SOCKS settings are unchanged. Any failure must include a sanitized reproduction and real observed result, not an inferred pass.
