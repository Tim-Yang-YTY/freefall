package dev.freefall.android;

import java.util.Arrays;

/** Suppress identical JPEGs while keeping a bounded heartbeat and fresh action feedback. */
final class FrameGate {
  private byte[] previous;
  private long sentAt;

  void reset() {
    previous = null;
    sentAt = 0;
  }

  boolean shouldSend(byte[] jpeg, long now, boolean force) {
    if (!force && previous != null && Arrays.equals(previous, jpeg) && now - sentAt < 2000)
      return false;
    previous = jpeg.clone();
    sentAt = now;
    return true;
  }
}
