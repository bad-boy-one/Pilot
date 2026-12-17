package org.javpilot.mobile;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Each feature uses its own Android Keystore alias and private preferences. */
final class LocalSecrets {
  private static synchronized SecretKey key(String alias) throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    if (store.containsAlias(alias)) return (SecretKey) store.getKey(alias, null);
    KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
    gen.init(new KeyGenParameterSpec.Builder(alias,
        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
    return gen.generateKey();
  }

  static void write(SharedPreferences.Editor edit, String alias, String value) throws Exception {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE, key(alias));
    edit.putString("iv", Base64.getEncoder().encodeToString(cipher.getIV()));
    edit.putString("secret", Base64.getEncoder().encodeToString(
        cipher.doFinal(value.getBytes(StandardCharsets.UTF_8))));
  }

  static String read(SharedPreferences prefs, String alias) throws Exception {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, key(alias), new GCMParameterSpec(128,
        Base64.getDecoder().decode(prefs.getString("iv", ""))));
    return new String(cipher.doFinal(Base64.getDecoder().decode(
        prefs.getString("secret", ""))), StandardCharsets.UTF_8);
  }
}
