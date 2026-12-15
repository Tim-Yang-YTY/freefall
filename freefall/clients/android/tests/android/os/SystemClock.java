package android.os;

/** JVM-only test shim. Never included in the Android app. */
public final class SystemClock {
  public static long elapsedRealtime() {
    return System.nanoTime() / 1000000L;
  }
}
