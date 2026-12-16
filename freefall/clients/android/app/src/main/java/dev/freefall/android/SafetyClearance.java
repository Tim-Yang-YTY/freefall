package dev.freefall.android;

import java.util.HashMap;
import java.util.Map;

/** Consume a trusted brain safety result once, within its local task revision. */
final class SafetyClearance {
  final Map<String, Long> allowed = new HashMap<>();

  void clear() {
    allowed.clear();
  }

  void reviewed(String id, long revision, String outcome, double risk) {
    if (id == null || id.isEmpty()) return;
    if ("allow".equals(outcome) && Double.isFinite(risk) && risk >= 0 && risk < .6) {
      if (allowed.size() > 128) allowed.clear();
      allowed.put(id, revision);
    } else allowed.remove(id);
  }

  void approved(String id, long revision) {
    if (id != null && !id.isEmpty()) allowed.put(id, revision);
  }

  boolean consume(String id, long revision) {
    Long ticket = allowed.remove(id);
    return ticket != null && ticket == revision;
  }
}
