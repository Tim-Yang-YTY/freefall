package dev.freefall.android;

/** PCM16 mono to 24 kHz little-endian, retaining phase across short reads. */
final class Pcm24 {
  final int rate;
  boolean havePending;
  short pending;

  Pcm24(int inputRate) {
    if (inputRate != 24000 && inputRate != 48000)
      throw new IllegalArgumentException("Unsupported capture rate");
    rate = inputRate;
  }

  byte[] convert(short[] input, int count) {
    if (count < 0 || count > input.length) throw new IllegalArgumentException("Invalid samples");
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(count * 2);
    for (int i = 0; i < count; i++) {
      int v = input[i];
      if (rate == 48000) {
        if (!havePending) {
          pending = input[i];
          havePending = true;
          continue;
        }
        v = (pending + v) / 2;
        havePending = false;
      }
      out.write(v & 255);
      out.write((v >> 8) & 255);
    }
    return out.toByteArray();
  }
}
