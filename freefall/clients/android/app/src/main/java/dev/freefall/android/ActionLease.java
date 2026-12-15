package dev.freefall.android;

import java.util.HashSet;
import java.util.Set;

/** Main-thread task authority. Approval cannot outlive the task it belongs to. */
final class ActionLease {
  private long revision;
  private boolean armed;
  private final Set<String> seen = new HashSet<>();

  long revision() {
    return revision;
  }

  void newSession() {
    seen.clear();
    invalidate();
  }

  long arm() {
    armed = true;
    return ++revision;
  }

  void invalidate() {
    armed = false;
    revision++;
  }

  boolean valid(long ticket) {
    return armed && revision == ticket;
  }

  boolean claim(String id) {
    return armed && id != null && !id.isEmpty() && seen.add(id);
  }
}
