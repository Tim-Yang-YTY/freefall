package dev.freefall.android;

/** Compare only the target patch; unrelated animations do not invalidate approval. */
final class ScreenCheck {
  static boolean matches(int[] before, int[] after, int w, int h, int x, int y, int radius) {
    if (w <= 0
        || h <= 0
        || before.length != w * h
        || after.length != w * h
        || x < 0
        || y < 0
        || x >= w
        || y >= h
        || radius < 1) return false;
    int different = 0, total = 0;
    long sum = 0;
    for (int j = Math.max(0, y - radius); j <= Math.min(h - 1, y + radius); j++) {
      for (int i = Math.max(0, x - radius); i <= Math.min(w - 1, x + radius); i++) {
        int a = before[j * w + i], b = after[j * w + i];
        int d =
            (Math.abs(((a >> 16) & 255) - ((b >> 16) & 255))
                    + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255))
                    + Math.abs((a & 255) - (b & 255)))
                / 3;
        total++;
        sum += d;
        if (d > 36) different++;
      }
    }
    return different <= total * .08 && sum <= total * 10L;
  }

  static boolean overlaps(int x, int y, int r, int left, int top, int right, int bottom) {
    return x + r >= left && x - r < right && y + r >= top && y - r < bottom;
  }
}
