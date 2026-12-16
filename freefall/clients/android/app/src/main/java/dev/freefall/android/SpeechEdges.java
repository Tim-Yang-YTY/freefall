package dev.freefall.android;

/** Speech onset only triggers interruption; it never invents or executes a command. */
final class SpeechEdges {
  boolean speaking;
  long lastVoice;

  boolean start(byte[] pcm, long now) {
    if (pcm.length < 2) return false;
    double sum = 0;
    int count = 0;
    for (int i = 0; i + 1 < pcm.length; i += 8) {
      int sample = (short) ((pcm[i] & 255) | (pcm[i + 1] << 8));
      sum += (double) sample * sample;
      count++;
    }
    boolean voice = count > 0 && Math.sqrt(sum / count) / 32768 > .018;
    if (!voice) {
      if (now - lastVoice > 350) speaking = false;
      return false;
    }
    lastVoice = now;
    boolean start = !speaking;
    speaking = true;
    return start;
  }

  void reset() {
    speaking = false;
    lastVoice = 0;
  }
}
