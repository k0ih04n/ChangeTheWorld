package changetheworld;

import burp.api.montoya.http.message.requests.HttpRequest;
import java.util.*;
import java.util.function.LongSupplier;

/** Bounded, expiring request-time decisions. No response callback ever re-matches new rules. */
final class PendingOverrides {
  /** Any of {@code rule}, {@code route} and {@code recordBody} may be null. */
  record Decision(
      Rule rule,
      Rule.Request request,
      Rule.Request mockRequest,
      Router.Applied route,
      byte[] recordBody,
      Replayer.Capture capture,
      HttpRequest recordingInput,
      HttpRequest transformInput,
      long expires,
      long weight) {
    boolean recordingOnly() {
      return recordBody != null && rule == null && (route == null || !route.route().rewriteResponse());
    }
  }

  private final LinkedHashMap<Integer, Decision> entries = new LinkedHashMap<>();
  private final int capacity;
  private final long budget, ttl;
  private final LongSupplier clock;
  private long used;
  private long recordingBytes;
  private int recordingEntries;

  PendingOverrides() {
    this(
        512,
        64L * 1024 * 1024,
        java.util.concurrent.TimeUnit.MINUTES.toNanos(10),
        System::nanoTime);
  }

  PendingOverrides(int capacity, long budget, long ttl, LongSupplier clock) {
    this.capacity = capacity;
    this.budget = budget;
    this.ttl = ttl;
    this.clock = clock;
  }

  private void expire() {
    long now = clock.getAsLong();
    var iterator = entries.values().iterator();
    while (iterator.hasNext()) {
      var value = iterator.next();
      if (now - value.expires >= 0) {
        release(value);
        iterator.remove();
      }
    }
  }

  synchronized boolean put(int id, Rule rule, Rule.Request request) {
    return put(id, rule, request, null, null);
  }

  synchronized boolean put(int id, Rule rule, Rule.Request request, byte[] recordBody) {
    return put(id, rule, request, null, recordBody);
  }

  synchronized boolean put(int id, Rule rule, Rule.Request request, Router.Applied route,
      byte[] recordBody) {
    return put(id, rule, request, request, route, recordBody, null);
  }

  synchronized boolean put(int id, Rule rule, Rule.Request request, Rule.Request mockRequest,
      Router.Applied route, byte[] recordBody, HttpRequest transformInput) {
    return put(id, rule, request, mockRequest, route, recordBody, transformInput, null, null);
  }

  synchronized boolean put(int id, Rule rule, Rule.Request request, Rule.Request mockRequest,
      Router.Applied route, byte[] recordBody, HttpRequest transformInput,
      Replayer.Capture capture, HttpRequest recordingInput) {
    expire();
    long weight =
        1024L
            + 2L
                * ((rule == null
                        ? 0
                        : rule.content().length()
                            + rule.responseHeaders().length()
                            + rule.file().length()
                            + rule.path().length())
                    + request.path().length()
                    + (mockRequest == request ? 0 : mockRequest.path().length()))
            + (recordBody == null ? 0 : recordBody.length)
            + (recordingInput == null || recordingInput == transformInput ? 0
                : (long) recordingInput.bodyOffset() + recordingInput.body().length())
            + (transformInput == null ? 0 : (long) transformInput.bodyOffset() + transformInput.body().length());
    if (entries.containsKey(id) || entries.size() >= capacity || used + weight > budget)
      return false;
    Decision next = new Decision(rule, request, mockRequest, route, recordBody, capture,
        recordingInput, transformInput, clock.getAsLong() + ttl, weight);
    if (next.recordingOnly()
        && (recordingEntries >= Math.max(1, capacity / 4) || recordingBytes + weight > budget / 4))
      return false;
    entries.put(id, next);
    used += weight;
    if (next.recordingOnly()) {
      recordingEntries++;
      recordingBytes += weight;
    }
    return true;
  }

  synchronized Decision take(int id) {
    expire();
    var value = entries.remove(id);
    if (value != null) release(value);
    return value;
  }

  synchronized void clear() {
    entries.clear();
    used = 0;
    recordingEntries = 0;
    recordingBytes = 0;
  }

  private void release(Decision value) {
    used -= value.weight;
    if (value.recordingOnly()) {
      recordingEntries--;
      recordingBytes -= value.weight;
    }
  }
}
