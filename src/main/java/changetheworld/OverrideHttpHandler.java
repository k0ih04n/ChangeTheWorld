package changetheworld;

import burp.api.montoya.core.Annotations;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.handler.*;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Semaphore;

/** One request-stage owner per transaction: Mock (Proxy only) and Router (its tool scope). */
public final class OverrideHttpHandler implements HttpHandler, AutoCloseable {
  private final RuleEngine engine;
  private final Router router;
  private final Replayer replayer;
  private final Diagnostics diagnostics;
  private final PendingOverrides pending = new PendingOverrides();
  private final Semaphore processing;
  private volatile boolean closed;

  public OverrideHttpHandler(RuleEngine engine, Diagnostics diagnostics) {
    this(engine, new Router(), diagnostics, new Semaphore(4));
  }

  public OverrideHttpHandler(RuleEngine engine, Router router, Diagnostics diagnostics) {
    this(engine, router, diagnostics, new Semaphore(4));
  }

  OverrideHttpHandler(RuleEngine engine, Diagnostics diagnostics, Semaphore processing) {
    this(engine, new Router(), diagnostics, processing);
  }

  OverrideHttpHandler(
      RuleEngine engine, Router router, Diagnostics diagnostics, Semaphore processing) {
    this(engine, router, null, diagnostics, processing);
  }

  public OverrideHttpHandler(
      RuleEngine engine, Router router, Replayer replayer, Diagnostics diagnostics) {
    this(engine, router, replayer, diagnostics, new Semaphore(4));
  }

  OverrideHttpHandler(
      RuleEngine engine,
      Router router,
      Replayer replayer,
      Diagnostics diagnostics,
      Semaphore processing) {
    this.engine = engine;
    this.router = router;
    this.replayer = replayer;
    this.diagnostics = diagnostics;
    this.processing = processing;
  }

  /** Exercises the actual Burp factory before allowing traffic to use immediate mode. */
  public static void verifySpoofSupport() {
    var action =
        RequestToBeSentAction.spoof(HttpResponse.httpResponse("HTTP/1.1 204 No Content\r\n\r\n"));
    if (action == null || action.action() != RequestAction.SPOOF_RESPONSE)
      throw new UnsupportedOperationException("Native response spoofing unavailable");
  }

  /**
   * Router prepares the request, then Mock matches it for Proxy traffic. Immediate Mock returns
   * locally. Otherwise, Offline uses the original request before any upstream send.
   */
  @Override
  public RequestToBeSentAction handleHttpRequestToBeSent(HttpRequestToBeSent original) {
    if (closed) return RequestToBeSentAction.continueWith(original, original.annotations());
    Rule.Request request;
    try {
      request = ResponseOverrides.request(original);
    } catch (Exception e) {
      diagnostics.message("Request matching failed (" + e.getClass().getSimpleName() + ")", true);
      return RequestToBeSentAction.continueWith(original, original.annotations());
    }
    Router.Applied route = null;
    try {
      route = router.resolve(new MatchInput(request, original), original.toolSource().toolType());
    } catch (Exception e) {
      diagnostics.message("Route matching failed (" + e.getClass().getSimpleName() + ")", true);
    }
    HttpRequest result = original;
    Annotations notes = original.annotations();
    if (route != null) {
      String routeName = route.route().name();
      try {
        result = Router.apply(result, route,
            reason -> diagnostics.message("Route " + routeName
                + " request transform skipped: " + reason, true));
        notes = note(notes, route.note());
      } catch (Router.TransformFailure e) {
        diagnostics.message("Route " + route.route().name() + " "
            + e.getMessage() + "; request dropped ("
            + e.getCause().getClass().getSimpleName() + ")", true);
        return RequestToBeSentAction.drop(
            note(notes, "CTW route transform failed; request dropped"));
      } catch (Exception e) {
        diagnostics.message(
            "Route " + route.route().name() + " failed (" + e.getClass().getSimpleName()
                + "); request sent to its original host",
            true);
        result = original;
        route = null;
      }
    }

    Rule rule = null;
    Rule.Request mockRequest = request;
    try {
      if (original.toolSource().isFromTool(ToolType.PROXY)) {
        if (result != original) mockRequest = ResponseOverrides.request(result);
        rule = engine.match(new MatchInput(mockRequest, result)).orElse(null);
      }
    } catch (RuntimeException e) {
      diagnostics.message("Mock matching failed (" + e.getClass().getSimpleName() + ")", true);
    }
    if (rule != null && rule.mockFullResponse() && rule.executionMode() == Rule.ExecutionMode.IMMEDIATE)
      return immediate(result, rule, mockRequest, notes);

    // Offline uses the client request so existing recordings remain addressable.
    Replayer.Decision replay = null;
    if (replayer != null)
      try {
        replay =
            replayer.decide(
                request, original.toolSource().toolType(),
                // bodies over 32 MiB are not copied (nor recorded), so they match no recorded body
                () -> original.body().length() > ReplayStore.MAX_RESPONSE
                    ? OVERSIZED_BODY : original.body().getBytes());
      } catch (Exception e) {
        diagnostics.message("Replay lookup failed (" + e.getClass().getSimpleName() + ")", true);
      }
    if (replay instanceof Replayer.Hit hit)
      return replay(original, hit, rule != null && rule.mockFullResponse() ? rule : null,
          request, mockRequest);
    if (replay instanceof Replayer.Blocked) return offline(original, request, "CTW offline miss");
    byte[] recordBody = null;
    Replayer.Capture capture = replay instanceof Replayer.Fetch fetch ? fetch.capture() : null;
    if (replay instanceof Replayer.Fetch fetch && fetch.record()
        && (capture == null || recordingMatch(capture.filter().couldRecord(request))))
      try {
        // check the size before copying: a request body over 32 MiB is not recorded
        if (original.body().length() <= ReplayStore.MAX_RESPONSE) recordBody = original.body().getBytes();
      } catch (Exception e) {
        diagnostics.message("Request body unavailable; response not recorded", true);
      }
    boolean needsOverride = rule != null || (route != null && route.route().rewriteResponse());
    HttpRequest transformInput = rule != null && !rule.mockFullResponse() ? result : null;
    HttpRequest recordingInput = recordBody != null && capture != null && capture.filter().restricted()
        ? original : null;
    int messageId = original.messageId();
    boolean pendingStored = !needsOverride && recordBody == null
        || pending.put(messageId, rule, request, mockRequest, route, recordBody, transformInput,
            capture, recordingInput);
    if (!pendingStored && needsOverride && recordBody != null)
      pendingStored = pending.put(messageId, rule, request, mockRequest, route, null, transformInput);
    if (!pendingStored) {
      if (rule != null)
        diagnostics.record(
            rule, mockRequest, false, "Pending response capacity reached; upstream override skipped");
      else diagnostics.message("Pending response capacity reached; response rewrite or recording skipped", true);
      return RequestToBeSentAction.continueWith(result, notes);
    }
    if (rule == null)
      return RequestToBeSentAction.continueWith(result, notes);
    try {
      Annotations preparedNotes = rule.mockFullResponse() ? note(notes, "CTW mock " + rule.name()) : notes;
      return RequestToBeSentAction.continueWith(
          ResponseOverrides.prepare(result, rule), preparedNotes);
    } catch (Exception e) {
      diagnostics.message(
          "Request cache preparation failed (" + e.getClass().getSimpleName() + ")", true);
      return RequestToBeSentAction.continueWith(result, notes);
    }
  }

  /** Serves a recording without contacting upstream; an upstream mock rule overlays it. */
  private RequestToBeSentAction replay(
      HttpRequestToBeSent original, Replayer.Hit hit, Rule rule, Rule.Request request,
      Rule.Request mockRequest) {
    Annotations notes =
        note(
            original.annotations(),
            "CTW replay " + replayer.config().collection() + " #"
                + hit.exchange().id().substring(0, Math.min(8, hit.exchange().id().length())));
    HttpResponse response;
    try {
      response =
          HttpResponse.httpResponse(ByteArray.byteArray(Replayer.normalize(hit.raw())))
              .withHttpVersion("HTTP/2".equals(original.httpVersion()) ? "HTTP/2" : "HTTP/1.1");
    } catch (Exception | LinkageError e) {
      diagnostics.message(
          "Recorded response unusable (" + e.getClass().getSimpleName() + "); answered locally",
          true);
      return offline(original, request, "CTW replay failed");
    }
    if (rule != null)
      try {
        response = ResponseOverrides.replace(response, rule, mockRequest);
        notes = note(notes, "CTW mock " + rule.name());
        diagnostics.record(rule, mockRequest, true, null);
      } catch (Exception e) {
        diagnostics.record(
            rule, mockRequest, false, "Mock over replay failed (" + e.getClass().getSimpleName() + ")");
      }
    return RequestToBeSentAction.spoof(response, notes);
  }

  /** Local 504 for offline misses: the request must never fall back to the network. */
  private RequestToBeSentAction offline(
      HttpRequestToBeSent original, Rule.Request request, String noteText) {
    try {
      return RequestToBeSentAction.spoof(
          ResponseOverrides.nativeResponse(
              Replayer.blocked(request.method(), request.safeUrl()), original.httpVersion()),
          note(original.annotations(), noteText));
    } catch (Exception | LinkageError e) {
      return RequestToBeSentAction.drop(original.annotations());
    }
  }

  /** Adds a note visible in Proxy history; annotations never affect the traffic itself. */
  static Annotations note(Annotations annotations, String text) {
    if (annotations == null) return null;
    try {
      String existing = annotations.notes();
      return annotations.withNotes(
          existing == null || existing.isBlank() ? text : existing + " | " + text);
    } catch (RuntimeException e) {
      return annotations;
    }
  }

  private final java.util.concurrent.atomic.AtomicLong nextRecordingTimeoutLog =
      new java.util.concurrent.atomic.AtomicLong();

  private boolean recordingMatch(ProxyImport.FilterCheck check) {
    if (check.timedOut()) {
      long now = System.nanoTime();
      long next = nextRecordingTimeoutLog.get();
      if ((next == 0 || now - next >= 0) && nextRecordingTimeoutLog.compareAndSet(next,
          now + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)))
        diagnostics.message("Offline recording filter regex timed out.", true);
    }
    return check.matched();
  }

  private RequestToBeSentAction immediate(
      HttpRequest input, Rule rule, Rule.Request request, Annotations notes) {
    boolean acquired = processing.tryAcquire();
    try {
      if (!acquired) throw new IllegalStateException("Override capacity reached");
      HttpResponse result =
          ResponseOverrides.nativeResponse(
              Content.immediate(rule, request), input.httpVersion());
      var action =
          RequestToBeSentAction.spoof(
              result, note(notes, "CTW mock " + rule.name()));
      diagnostics.record(rule, request, true, null);
      return action;
    } catch (Exception | LinkageError e) {
      diagnostics.record(
          rule,
          request,
          false,
          "Immediate response failed (" + e.getClass().getSimpleName() + "); upstream suppressed");
      try {
        byte[] body =
            "ChangeTheWorld could not generate this local response. See extension diagnostics.\n"
                .getBytes(StandardCharsets.UTF_8);
        var headers =
            List.of(
                new Content.Header("Content-Type", "text/plain; charset=utf-8"),
                new Content.Header("Cache-Control", "no-store"),
                new Content.Header("Content-Length", Integer.toString(body.length)));
        if (request.method().equalsIgnoreCase("HEAD")) body = new byte[0];
        return RequestToBeSentAction.spoof(
            ResponseOverrides.nativeResponse(
                new Content.Response(502, "Bad Gateway", headers, body), input.httpVersion()),
            notes);
      } catch (Exception | LinkageError failure) {
        diagnostics.message(
            "Native local error response unavailable; request dropped to prevent upstream fallback",
            true);
        return RequestToBeSentAction.drop(notes);
      }
    } finally {
      if (acquired) processing.release();
    }
  }

  /** Stands in for a body too large to copy; no recorded (empty or real) body hashes the same. */
  private static final byte[] OVERSIZED_BODY =
      "\u0000ctw-oversized-request-body\u0000".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);

  @Override
  public ResponseReceivedAction handleHttpResponseReceived(HttpResponseReceived original) {
    // Only messages that got a request-stage decision are touched, whatever the tool.
    if (closed) return ResponseReceivedAction.continueWith(original, original.annotations());
    PendingOverrides.Decision decision = pending.take(original.messageId());
    // Immediate, unmatched, expired and duplicate callbacks have no pending decision.
    if (decision == null)
      return ResponseReceivedAction.continueWith(original, original.annotations());
    if (decision.recordBody() != null && replayer != null && recordable(original.statusCode())
        && original.body().length() <= ReplayStore.MAX_RESPONSE)
      try {
        Replayer.Capture capture = decision.capture();
        if (capture == null) {
          replayer.record(decision.request(), decision.recordBody(), original.toByteArray().getBytes(),
              diagnostics);
        } else if (!capture.filter().restricted() || recordingMatch(
            capture.filter().recordingMatch(decision.recordingInput(), original))) {
          replayer.record(decision.request(), decision.recordBody(), original.toByteArray().getBytes(),
              diagnostics, capture);
        }
      } catch (Exception e) {
        diagnostics.message("Recording failed (" + e.getClass().getSimpleName() + ")", true);
      }
    HttpResponse base = original;
    if (decision.route() != null)
      try {
        base = Router.rewrite(original, decision.route());
      } catch (Exception e) {
        diagnostics.message("Route response rewrite failed (" + e.getClass().getSimpleName() + ")", true);
      }
    if (decision.rule() == null)
      return ResponseReceivedAction.continueWith(base, original.annotations());
    boolean acquired = processing.tryAcquire();
    try {
      if (!acquired) throw new IllegalStateException("Override capacity reached");
      Rule rule = decision.rule();
      if (!rule.mockFullResponse()) {
        HttpResponse modified = ResponseTransform.applyAll(rule.responseTransforms(),
            decision.transformInput(), original, base,
            reason -> diagnostics.message("Response rule skipped: " + reason, true)).response();
        if (modified != base) diagnostics.record(rule, decision.mockRequest(), true, null);
        return ResponseReceivedAction.continueWith(modified, modified == base ? original.annotations()
            : note(original.annotations(), "CTW mock " + rule.name()));
      }
      HttpResponse result = ResponseOverrides.replace(base, rule, decision.mockRequest());
      var action = ResponseReceivedAction.continueWith(result, original.annotations());
      diagnostics.record(decision.rule(), decision.mockRequest(), true, null);
      return action;
    } catch (Exception e) {
      String reason =
          e instanceof java.io.IOException
              ? e.getMessage()
              : "Response processing failed (" + e.getClass().getSimpleName() + ")";
      diagnostics.record(decision.rule(), decision.mockRequest(), false, reason);
      return ResponseReceivedAction.continueWith(base, original.annotations());
    } finally {
      if (acquired) processing.release();
    }
  }

  /** Partial, revalidation and informational answers are not useful recordings. */
  private static boolean recordable(int status) {
    return status >= 200 && status != 206 && status != 304;
  }

  @Override
  public void close() {
    closed = true;
    pending.clear();
  }
}
