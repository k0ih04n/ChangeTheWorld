package changetheworld;

import java.util.*;
import java.util.function.LongSupplier;

/** Bounded, expiring request-time decisions. No response callback ever re-matches new rules. */
final class PendingOverrides {
  /** Any of {@code rule}, {@code route} and {@code recordBody} may be null. */
  record Decision(
      Rule rule,
      Rule.Request request,
      Router.Applied route,
      byte[] recordBody,
      long expires,
      long weight) {}

  private final LinkedHashMap<Integer, Decision> entries = new LinkedHashMap<>();
  private final int capacity;
  private final long budget, ttl;
  private final LongSupplier clock;
  private long used;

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
        used -= value.weight;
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
                    + request.path().length())
            + (recordBody == null ? 0 : recordBody.length);
    if (entries.containsKey(id) || entries.size() >= capacity || used + weight > budget)
      return false;
    entries.put(id, new Decision(rule, request, route, recordBody, clock.getAsLong() + ttl, weight));
    used += weight;
    return true;
  }

  synchronized Decision take(int id) {
    expire();
    var value = entries.remove(id);
    if (value != null) used -= value.weight;
    return value;
  }

  synchronized void clear() {
    entries.clear();
    used = 0;
  }
}
