# P0 spike results — Montoya runtime assumptions

Date: 2026-12-11. Burp Suite **Community Edition 2026.11.3-55239** (headless, from the installed Pro
jar with Enter at the license prompt), bundled JRE 25, Montoya API 2026.7. Spike code:
`spike/p0/` (throwaway, not part of the build). It was removed from the repository before BApp submission (its test extension exposes an unauthenticated control endpoint through the proxy); recover it with `git checkout d25dc77 -- spike` and re-run `pwsh spike/p0/run-spike.ps1 -Out <dir>`. Never load it into a Burp you use for real work.

Method: a test extension (`SpikeExtension`) registers one `HttpHandler` whose behaviour is chosen per
request by a header; a harness sends traffic through the Proxy listener (127.0.0.1:8080) to local
origins that log what actually arrives (origin B: HTTP/1.1, C: TLS that records SNI, D: fake upstream
proxy). Project options (hostname overrides, upstream proxy rule, a Match & Replace rule) were applied
at runtime with `importProjectOptionsFromJson`. Raw evidence: `harness-main.jsonl`, `spike-log.jsonl`.

Community and Pro share the Proxy/HTTP engine; only the persistence-across-restart part needs Pro.

## Results

| # | Assumption | Result | Evidence |
|---|---|---|---|
| A1 | `withService` changes the real destination | **Confirmed** | Route to `127.0.0.1:18081` reached origin B; https→http works (`https://prod-tls…` → B); TLS route reached C. |
| A1 | Burp rewrites `Host` after `withService` | **No** — must set it | Without `withUpdatedHeader("Host")` origin received `Host: prod-a.invalid`. |
| A1 | SNI follows the routed host; self-signed upstream accepted | **Confirmed** | C recorded SNI `sni-target.test`; its self-signed cert was accepted (default settings). |
| A1 | Path rewrite | **Confirmed** | `withPath` → origin got `/rewritten/a1e`. |
| A2 | Hostname resolution overrides apply to the routed host | **Confirmed** | `resolve-me.test` (override → 127.0.0.1) reached B. |
| A2 | Upstream proxy rules apply to the routed host | **Confirmed** | Rule for `via-upstream.test` sent the request to fake proxy D. |
| A3 | HTTP/2 client → routed HTTP/1.1 origin; spoof over HTTP/2 | **Confirmed** | Client negotiated HTTP/2 with Burp; B served HTTP/1.1; spoof returned 200 over HTTP/2. Note: the handler saw `httpVersion() = HTTP/1.1` for the HTTP/2 client request. |
| A4 | Proxy history shows the routed destination | **No** | History `request()`, `finalRequest()` and `httpService()` all show the **original** host; `edited()=false`. Only the annotation notes set by the handler reveal routing. Spoofed responses do appear in history (status 200). |
| A5 | Proxy Match & Replace runs before the `HttpHandler` | **Confirmed** | Handler already saw `X-MR: added` on Proxy requests; not applied to EXTENSIONS traffic. |
| A6 | Spoof works without DNS for the original host | **No** | Unresolvable host (`offline.invalid`, http and https): Burp returns its own "Unknown host" page and **never calls the handler**; history entry has no response. |
| A6 | Spoof needs a reachable upstream | **No pre-connect** | With a hostname override, spoof succeeded for a closed port (16 ms) and a black-hole IP `10.255.255.1` (16 ms http / 94 ms https): Burp does not connect before the handler. |
| A7 | Spoof/route for non-Proxy tools | **Confirmed for EXTENSIONS**; Repeater/Intruder/Scanner **pending** | `api.http().sendRequest` traffic was routed and spoofed (`tool = EXTENSIONS`). Repeater needs the GUI (manual step below). |
| A8 | Handler sees WebSocket upgrades; routing an upgrade works | **Confirmed** | Handler saw `Upgrade: websocket`; routed upgrade returned 101 from B and frames echoed. Frames do not pass through `HttpHandler`. |
| A8 | Streaming responses reach `handleHttpResponseReceived` | **No** | `text/event-stream` was streamed to the client (first byte 21 ms, total 3.06 s) and the response callback was **never invoked**; history still records it. |
| A9 | `PersistedObject` with large binary data | **Fast in a temporary project**; durability **pending** | 2,000 × 32 KiB (62 MiB) `setByteArray` in 222 ms, read + SHA-256 verify in 46 ms, key listing 1 ms, no measurable heap growth (data appears not to be held on the Java heap). Survival across restart/crash needs a Pro project file. |
| A10 | `Proxy.history()` cost | **Cheap** | 2,024 entries in 2 ms, filtered in 4 ms, no heap growth; iterating all response bodies 19 ms. |

## Design consequences

1. **Offline Strict needs DNS to succeed.** Burp resolves the client's host before any handler runs.
   "Go offline" must make every collection host resolvable: CTW adds Burp hostname-resolution
   overrides (any IP, e.g. `127.0.0.1`) for the collection's hosts when going offline and removes
   only the entries it added when going back online. `importProjectOptionsFromJson` replaces the
   whole list, so read-merge-write and keep a record of what CTW added. Same for Router targets
   that only exist in a lab DNS. Spoofing then needs no upstream at all.
2. **Router must set `Host` itself** (policy default: target host). SNI follows the service host.
3. **Proxy history hides routing.** Every routed or replayed transaction gets annotation notes
   (e.g. `CTW route → http://127.0.0.1:18081`) and optionally a highlight; the Trace panel is the
   source of truth.
4. **SSE / streamed responses cannot be recorded or replaced** at response stage (no callback).
   Record should mark such requests as "streamed, not captured"; replay of a recorded stream is out
   of scope. Mock Immediate can still serve a static body for them.
5. **Match & Replace output is what the pipeline sees** for Proxy traffic; document that CTW matches
   after Burp's own rules.
6. **Collection storage in the project looks viable**: writes/reads are fast and stay off-heap in a
   temporary project. Confirm durability (below) before committing to it.
7. Control headers used by CTW itself must be stripped before forwarding (the spike's own
   `X-Spike-Scenario` header reached the origins).

## Pending: manual check with Burp Pro (≈5 minutes)

Needs a licensed Burp Pro GUI, so it was not automated. Steps (harness commands run from the repo root):

1. Start Burp Pro with a **new disk project** (e.g. `spike-p0.burp`), listener on 127.0.0.1:8080.
2. Extensions → Add → Java → `spike/p0/target/ctw-spike.jar`.
3. `java -cp spike/p0/target/ctw-spike.jar ctwspike.Harness persist-write <outDir> 8080 A 2000 32768`
4. **Kill** Burp from Task Manager (simulated crash). Reopen the same project; the extension reloads.
5. `java -cp spike/p0/target/ctw-spike.jar ctwspike.Harness persist-read <outDir> 8080 A` → `present`, `digestOk`.
6. `… persist-write <outDir> 8080 B 2000 32768`, then close Burp normally, reopen, `… persist-read <outDir> 8080 B`.
7. Note the project file size before/after step 3.
8. Repeater: send a request through Proxy to `http://127.0.0.1:18081/__spike/repeater-prepare`
   (or open the URL in Burp's browser); two Repeater tabs appear. Click **Send** in each; expect
   `{"spoofed":true,"tool":"REPEATER"}` and, for the route tab, a connection error to
   `127.0.0.1:18081` unless the harness origins are running (`… Harness main` starts them).
