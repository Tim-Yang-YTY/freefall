package dev.freefall.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Pairing secret encrypted with a non-exportable Android Keystore key. */
final class TokenVault {
  private static final String ALIAS = "freefall-pairing";

  private static SecretKey key() throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
    KeyGenerator generator =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
    generator.init(
        new KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build());
    return generator.generateKey();
  }

  static void save(Context c, String token) throws Exception {
    save(c, token, Store.url(c));
  }

  static void save(Context c, String token, String endpoint) throws Exception {
    if (token.isEmpty()) {
      Store.p(c).edit().remove("pairing").remove("pairing_endpoint").apply();
      return;
    }
    if (token.length() < 32 || !token.matches("[!-~]+"))
      throw new IllegalArgumentException(
          "Pairing token needs at least 32 non-whitespace ASCII characters");
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE, key());
    String origin = Wire.valid(endpoint).toString();
    cipher.updateAAD(origin.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    String value =
        Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
            + ":"
            + Base64.encodeToString(
                cipher.doFinal(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                Base64.NO_WRAP);
    Store.p(c).edit().putString("pairing", value).putString("pairing_endpoint", origin).apply();
  }

  static String read(Context c) throws Exception {
    String value = Store.p(c).getString("pairing", "");
    if (value.isEmpty()) return "";
    String origin = Wire.valid(Store.url(c)).toString();
    if (!origin.equals(Store.p(c).getString("pairing_endpoint", "")))
      throw new IllegalStateException("Pairing token belongs to another endpoint. Save it again.");
    String[] parts = value.split(":", -1);
    if (parts.length != 2)
      throw new IllegalStateException("Pairing secret unavailable. Save it again in Settings.");
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        Cipher.DECRYPT_MODE,
        key(),
        new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
    cipher.updateAAD(origin.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return new String(
        cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
        java.nio.charset.StandardCharsets.UTF_8);
  }
}
