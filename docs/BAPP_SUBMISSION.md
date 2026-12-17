# BApp Store submission

Submit by opening a **New extension submission** issue on
https://github.com/PortSwigger/extension-portal (Issues → New issue). The portal parses the body
literally: the issue **title** is the extension name only, and the body keeps the `###` headings
below. Track review at https://github.com/orgs/PortSwigger/projects/1/views/1. Contact:
bapps@portswigger.net. Updates later go through a pull request against PortSwigger's fork.

## Checklist before submitting

- [x] Public, non-fork repo with all source: https://github.com/nquangit/ChangeTheWorld
- [x] Montoya API referenced as a Maven `provided` artifact; dependencies shaded into one jar
- [x] Slow work off the EDT and off `HttpHandler` (single I/O worker, bounded file reads)
- [x] Unload closes the handler, clears pending decisions, stops worker/timers/menu
- [x] No own networking: no listeners, no extra outbound requests
- [x] Dialogs owned by the Burp frame (via the panel's window ancestor)
- [x] Proxy history import filters inside Burp (`history(ProxyHistoryFilter)`)
- [x] Unit tests (`mvn clean verify`), CI on push/PR
- [x] LICENSE: MIT (`LICENSE`)
- [ ] docs/MANUAL_TESTS.md run in a live Burp (Pro and Community)
- [ ] Uniqueness: closest BApp is **HTTP Mock** (regex rules forwarded to a local mock server).
      Overview below states the difference.

## Issue

Title:

```
ChangeTheWorld: Mock & Replay
```

Body:

```markdown
### Extension URL

https://github.com/nquangit/ChangeTheWorld

### Version number

0.5.5

### Select additional compatible products and features

- [x] Community
- [ ] DAST
- [ ] Burp AI

### Author display name

Huỳnh Ngọc Quang

### Contact details (optional)

_No response_

### Discord username (optional)

_No response_

### I confirm that the following is true:

(tick both boxes in the issue form; their labels are fixed by the template)

### Extension overview

ChangeTheWorld: Mock & Replay replaces Proxy responses with inline text, local file bytes or a complete raw HTTP
response, routes requests to another environment, and records/replays an application offline.
Unlike mock tools that forward traffic to a local mock server, it opens no listener and makes no
extra outbound request: "Respond immediately" rules return the response through Montoya's native
spoof action without contacting the server at all, and "Replace upstream response" rules swap the
body of the real response. Every decision is made once at request time; failures in upstream mode
return the original response, failures in immediate mode return a local 502 and never fall back to
the network.

How it differs from Burp's built-in Proxy Match and Replace: Match and Replace edits strings or
regex matches inside messages that still travel to and from the real server. ChangeTheWorld:

- returns a complete, fabricated response without contacting the server at all (native spoof), so
  slow, broken or offline back ends are bypassed;
- serves the body of a local file, re-read on every request, so a script or page can be edited in
  an IDE and reloaded in the browser;
- matches with structured rules (host/port/method/path modes, query, header, cookie and body
  conditions, Target scope) and explains every match with a rule tester;
- routes matching requests to another environment (host, port, scheme, path), fixing Host,
  Location, Content-Location and Set-Cookie on the way back;
- records whole applications and replays them offline (strict or hybrid), with snapshots, diff and
  shareable `.ctw.zip` bundles.

### Key features

- Ordered mock rules (first match wins): protocol, host (exact/wildcard/regex), ports, methods,
  path (exact/prefix/glob/regex), query, header/cookie/parameter/body conditions, Target scope
- Content from inline text, a local file (read fresh each time) or a raw HTTP response
- Respond immediately (no upstream request) or replace the upstream response
- Rule drafts from any request/response via the context menu; rule tester explains every match
- Router: named profiles that send matching requests to another host/port/path, fixing Host,
  Location, Content-Location and Set-Cookie on the way back; opt-in per Burp tool
- Offline record/replay collections (strict or hybrid), HAR/Proxy-history import, snapshots,
  diff, `.ctw.zip` bundles
- Workspaces switch mock, router and replay settings in one step
- All configuration is stored in the Burp project; JSON import/export

### Usage instructions

1. Open the ChangeTheWorld tab and add a rule (or right-click a request → ChangeTheWorld →
   Create Override).
2. Set the match (host, path, methods…) and choose the replacement: inline body, local file or raw
   HTTP response.
3. Choose execution: Replace upstream response (default) or Respond immediately.
4. Save. Matching Proxy traffic is replaced; Proxy history notes show `CTW mock …`.
5. Router and Offline tabs work the same way; the workspace chip switches between saved setups.

Full documentation: https://github.com/nquangit/ChangeTheWorld#readme
```
