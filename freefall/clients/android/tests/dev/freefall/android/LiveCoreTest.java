package dev.freefall.android;

import java.util.Arrays;

public final class LiveCoreTest {
  static int count;

  static void check(boolean good, String reason) {
    if (!good) throw new AssertionError(reason);
    count++;
  }

  public static void main(String[] args) {
    Pcm24 direct = new Pcm24(24000);
    check(
        Arrays.equals(
            direct.convert(new short[] {-32768, 32767, 0}, 3),
            new byte[] {0, (byte) 128, (byte) 255, 127, 0, 0}),
        "PCM16 little-endian and extremes");
    Pcm24 half = new Pcm24(48000);
    check(half.convert(new short[] {1000}, 1).length == 0, "odd read retains phase");
    check(
        Arrays.equals(half.convert(new short[] {3000, 5000}, 2), new byte[] {(byte) 208, 7}),
        "48 to 24 kHz pairs average");
    check(
        Arrays.equals(half.convert(new short[] {7000}, 1), new byte[] {112, 23}),
        "phase retained across reads");
    try {
      new Pcm24(16000);
      throw new AssertionError("unknown format");
    } catch (IllegalArgumentException e) {
      count++;
    }
    SpeechEdges edges = new SpeechEdges();
    byte[] voice = new byte[1920];
    for (int i = 0; i < voice.length; i += 2) {
      voice[i] = 16;
      voice[i + 1] = 39;
    }
    check(!edges.start(new byte[1920], 0), "silence does not interrupt");
    check(edges.start(voice, 100), "speech onset");
    check(!edges.start(voice, 200), "no duplicate onset while speaking");
    check(!edges.start(new byte[1920], 600), "silence rearms");
    check(edges.start(voice, 650), "second utterance can interrupt");
    SafetyClearance clearance = new SafetyClearance();
    clearance.reviewed("a", 1, "allow", .1);
    check(clearance.consume("a", 1), "reviewed safe action can run without another prompt");
    check(!clearance.consume("a", 1), "single-use authority");
    for (double score : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -1, .6, 1}) {
      clearance.reviewed("b", 1, "allow", score);
      check(!clearance.consume("b", 1), "no clearance for invalid/high risk");
    }
    clearance.reviewed("c", 1, "confirm", .1);
    check(!clearance.consume("c", 1), "pending confirmation is not approval");
    clearance.approved("d", 1);
    check(!clearance.consume("d", 2), "approval cannot cross utterance revision");
    clearance.approved("e", 2);
    clearance.clear();
    check(!clearance.consume("e", 2), "barge-in revokes old approval");
    System.out.println(
        "PASS: " + count + " PCM format, continuous speech and reviewed-action cases");
  }
}
