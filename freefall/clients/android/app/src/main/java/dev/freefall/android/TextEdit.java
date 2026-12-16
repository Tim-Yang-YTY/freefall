package dev.freefall.android;

/** Insert at the cursor / replace the selected range, preserving the rest. */
final class TextEdit {
  static String fingerprint(String value) {
    try {
      byte[] hash =
          java.security.MessageDigest.getInstance("SHA-256")
              .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      return java.util.Base64.getEncoder().encodeToString(hash);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String insert(String original, int start, int end, String text) {
    if (original == null || start < 0 || end < start || end > original.length())
      throw new IllegalArgumentException("Selection changed or unavailable");
    return original.substring(0, start) + text + original.substring(end);
  }
}
