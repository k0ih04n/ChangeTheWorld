# Development

Use JDK 21 and Maven 3.9 or newer. The sole build definition is `pom.xml`.

## Build and test

```sh
mvn test
mvn clean verify
```

The first invocation downloads plugins/dependencies from Maven Central. Subsequent builds can use `mvn -o clean verify` once dependencies are cached. For a restricted home directory, use `-Dmaven.repo.local=/absolute/writable/cache` (the delivery run used `/tmp/changetheworld-m2`).

The final installable artifact is `target/ChangeTheWorld-0.5.6.jar`. Maven Shade relocates Gson and RSyntaxTextArea and excludes provided Montoya/test dependencies. Do not load the intermediate `original-` JAR. Inspect with `jar tf target/ChangeTheWorld-0.5.6.jar`; it must include `Extension.class` and must not include `burp/api/montoya/`.

Keep core matching/content independent of Swing. Compile regex at configuration activation; publish whole immutable snapshots. Keep file reads bounded, a general HttpHandler with strict Proxy tool filtering, single-owner request decisions, upstream fail-open behavior and immediate local-error/no-upstream-fallback behavior. Application disk I/O belongs on HTTP callback/background I/O threads, never Swing's EDT. Use the native Montoya response editor for raw response editing. Do not add a legacy Burp API or local mock server.

Mockito is loaded explicitly as a **test JVM Java agent** through Surefire, avoiding self-attachment restrictions on JDK 21. It is not part of the extension. UI tests mock native editors and run their Swing operations on the EDT. File unreadability tests skip only if POSIX permissions are unavailable or the host user can bypass them; report any such skip.

Router core and handler tests are separate top-level classes so Surefire's XML suite totals match the testcase counts. The previous nested class produced 29 testcase entries under a suite whose `tests` attribute was zero, causing XML-total aggregators to undercount by 29. Use the console result together with the XML testcase totals when comparing runs; headless runs also skip display-dependent checks.

Build artifacts, caches, IDE data and runtime logs are ignored. Do not commit captured HTTP traffic or local rule backups. Commits are unsigned through repository-local `commit.gpgsign=false`, as requested. The starter commit preserves the original Gradle files; do not reintroduce a second active build.

Manual tests require a running Burp instance and authorized endpoints. Use [MANUAL_TESTS.md](MANUAL_TESTS.md); do not mark it passed based on unit tests. Review [ARCHITECTURE.md](ARCHITECTURE.md) for API verification and design constraints.

For optional visual verification with an X server, run `mvn -Dtest=UiTest -Dctw.uiPreview=true test`. On Linux a virtual display can be used: `xvfb-run -a mvn -Dtest=UiTest -Dctw.uiPreview=true test`. This renders the real Swing source editor into `target/ui-preview.png` and `target/ui-preview-focus.png`; Burp's native editor/API are mocked. This is not a live Burp integration test. Normal unit tests remain headless-compatible.
