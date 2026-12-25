package app.organicmaps.hvv;

import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import app.organicmaps.sdk.util.log.Logger;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts passwords and keys for the app's preferences with an AES key that is created inside Android's keystore and
 * never leaves it. A copy of the preferences therefore doesn't reveal them, and after a backup is restored onto another
 * phone, they simply have to be entered again.
 */
final class HvvVault
{
  private static final String TAG = HvvVault.class.getSimpleName();

  private static final String KEYSTORE = "AndroidKeyStore";
  /** The name is from when the vault only had the GTI password in it. */
  private static final String KEY_ALIAS = "hvv_gti_password";
  private static final String TRANSFORMATION = "AES/GCM/NoPadding";
  private static final int GCM_TAG_BITS = 128;

  // The prefix records how a text was stored, so that reading it never has to guess.
  private static final String PREFIX_KEYSTORE = "k1:";
  private static final String PREFIX_PLAIN = "p1:";

  private HvvVault() {}

  /** The text to store for a secret, or null if the keystore refused to encrypt it. */
  @Nullable
  static String seal(@NonNull String secret)
  {
    // Android 5 cannot create app-only AES keys in the keystore, so the private app storage is the only protection
    // there.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M)
      return PREFIX_PLAIN + secret;
    try
    {
      return PREFIX_KEYSTORE + encrypt(secret);
    }
    catch (GeneralSecurityException e)
    {
      Logger.e(TAG, "Cannot encrypt a secret", e);
      return null;
    }
  }

  /** The secret in a stored text, or null if it can't be decrypted any more. */
  @Nullable
  static String open(@NonNull String stored)
  {
    try
    {
      if (stored.startsWith(PREFIX_KEYSTORE) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
        return decrypt(stored.substring(PREFIX_KEYSTORE.length()));
      return stored.startsWith(PREFIX_PLAIN) ? stored.substring(PREFIX_PLAIN.length()) : null;
    }
    catch (GeneralSecurityException | IllegalArgumentException e)
    {
      Logger.w(TAG, "A stored secret cannot be decrypted", e);
      return null;
    }
  }

  @RequiresApi(Build.VERSION_CODES.M)
  @NonNull
  private static SecretKey getOrCreateKey() throws GeneralSecurityException
  {
    final KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
    try
    {
      keyStore.load(null);
    }
    catch (IOException e)
    {
      throw new GeneralSecurityException("Cannot open the Android keystore", e);
    }

    final KeyStore.Entry entry = keyStore.getEntry(KEY_ALIAS, null);
    if (entry instanceof KeyStore.SecretKeyEntry)
      return ((KeyStore.SecretKeyEntry) entry).getSecretKey();

    final KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
    generator.init(
        new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
    return generator.generateKey();
  }

  /** Encrypts with AES-GCM and returns Base64 of: IV length (one byte), IV, ciphertext with its tag. */
  @RequiresApi(Build.VERSION_CODES.M)
  @NonNull
  private static String encrypt(@NonNull String plain) throws GeneralSecurityException
  {
    final Cipher cipher = Cipher.getInstance(TRANSFORMATION);
    // The keystore picks a fresh random IV for every encryption.
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
    final byte[] iv = cipher.getIV();
    final byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
    final byte[] out = new byte[1 + iv.length + sealed.length];
    out[0] = (byte) iv.length;
    System.arraycopy(iv, 0, out, 1, iv.length);
    System.arraycopy(sealed, 0, out, 1 + iv.length, sealed.length);
    return Base64.encodeToString(out, Base64.NO_WRAP);
  }

  @RequiresApi(Build.VERSION_CODES.M)
  @NonNull
  private static String decrypt(@NonNull String encoded) throws GeneralSecurityException
  {
    final byte[] in = Base64.decode(encoded, Base64.NO_WRAP);
    final int ivLength = in.length > 0 ? in[0] : 0;
    if (ivLength <= 0 || in.length <= 1 + ivLength)
      throw new GeneralSecurityException("The stored secret is malformed");

    final Cipher cipher = Cipher.getInstance(TRANSFORMATION);
    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(GCM_TAG_BITS, in, 1, ivLength));
    final byte[] plain = cipher.doFinal(in, 1 + ivLength, in.length - 1 - ivLength);
    return new String(plain, StandardCharsets.UTF_8);
  }
}
