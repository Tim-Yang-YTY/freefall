package dev.freefall.android;

import java.util.Arrays;

public final class SafetyTest {
  static int count;

  static void check(boolean condition, String reason) {
    if (!condition) throw new AssertionError(reason);
    count++;
  }

  public static void main(String[] args) {
    ActionLease lease = new ActionLease();
    lease.newSession();
    long old = lease.arm();
    check(lease.claim("c1"), "new command");
    check(!lease.claim("c1"), "no replay");
    lease.invalidate();
    check(!lease.valid(old), "old approval revoked");
    check(!lease.claim("c2"), "paused command rejected");
    long next = lease.arm();
    check(lease.valid(next) && !lease.valid(old), "new task cannot reuse approval");
    check(!lease.claim("c1"), "IDs cannot replay across tasks");
    lease.newSession();
    lease.arm();
    check(lease.claim("c1"), "new session ID namespace");
    check(TextEdit.insert("hello world", 6, 11, "Tim").equals("hello Tim"), "replace selection");
    check(TextEdit.insert("hello", 5, 5, " world").equals("hello world"), "append");
    check(TextEdit.insert("abcd", 2, 2, "X").equals("abXcd"), "insert middle");
    check(TextEdit.insert("", 0, 0, "你好").equals("你好"), "unicode");
    try {
      TextEdit.insert("hello", -1, -1, "X");
      throw new AssertionError("unknown selection accepted");
    } catch (IllegalArgumentException e) {
      count++;
    }
    check(!TextEdit.fingerprint("a").equals(TextEdit.fingerprint("b")), "content binding");
    int[] before = new int[10000];
    Arrays.fill(before, 0xFFCCCCCC);
    int[] after = before.clone();
    Arrays.fill(after, 0, 100, 0xFF000000);
    check(ScreenCheck.matches(before, after, 100, 100, 50, 50, 10), "unrelated animation allowed");
    for (int y = 45; y < 55; y++) for (int x = 45; x < 55; x++) after[y * 100 + x] = 0xFF000000;
    check(!ScreenCheck.matches(before, after, 100, 100, 50, 50, 10), "changed target rejected");
    check(!ScreenCheck.matches(before, after, 100, 100, -1, 20, 10), "off-screen rejected");
    check(ScreenCheck.overlaps(50, 50, 10, 55, 55, 90, 90), "controls intersection");
    FrameGate gate = new FrameGate();
    check(gate.shouldSend(new byte[] {1}, 0, false), "first frame");
    check(!gate.shouldSend(new byte[] {1}, 650, false), "identical suppression");
    check(gate.shouldSend(new byte[] {1}, 900, true), "action feedback forced");
    check(gate.shouldSend(new byte[] {2}, 1000, false), "changed frame");
    check(gate.shouldSend(new byte[] {2}, 3000, false), "heartbeat");
    gate.reset();
    check(gate.shouldSend(new byte[] {2}, 3100, false), "new task fresh frame");
    System.out.println(
        "PASS: "
            + count
            + " task authority, target validation, text editing and frame pacing cases");
  }
}
