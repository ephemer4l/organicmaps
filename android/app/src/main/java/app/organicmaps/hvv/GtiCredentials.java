package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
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
 * The Geofox GTI username and password.
 *
 * <p>Both live in the app's private preferences, but the password is encrypted with an AES key that is created
 * inside Android's keystore and never leaves it. A copy of the preferences file therefore does not reveal the
 * password, and after a backup is restored onto another phone the password simply has to be entered again.
 */
public final class GtiCredentials
{
  private static final String TAG = GtiCredentials.class.getSimpleName();

  private static final String PREFS_NAME = "hvv_gti";
  private static final String PREF_USER = "user";
  private static final String PREF_PASSWORD = "password";

  private static final String KEYSTORE = "AndroidKeyStore";
  private static final String KEY_ALIAS = "hvv_gti_password";
  private static final String TRANSFORMATION = "AES/GCM/NoPadding";
  private static final int GCM_TAG_BITS = 128;

  // The prefix records how the password was stored, so that reading it never has to guess.
  private static final String PREFIX_KEYSTORE = "k1:";
  private static final String PREFIX_PLAIN = "p1:";

  @NonNull
  private final String mUser;
  @NonNull
  private final String mPassword;

  private GtiCredentials(@NonNull String user, @NonNull String password)
  {
    mUser = user;
    mPassword = password;
  }

  @NonNull
  public String getUser()
  {
    return mUser;
  }

  @NonNull
  public String getPassword()
  {
    return mPassword;
  }

  /**
   * @return the stored credentials, or null if there are none or if the password can no longer be decrypted.
   */
  @Nullable
  public static GtiCredentials load(@NonNull Context context)
  {
    final SharedPreferences prefs = prefs(context);
    final String user = prefs.getString(PREF_USER, null);
    final String stored = prefs.getString(PREF_PASSWORD, null);
    if (user == null || user.isEmpty() || stored == null)
      return null;

    try
    {
      final String password;
      if (stored.startsWith(PREFIX_KEYSTORE) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
        password = decrypt(stored.substring(PREFIX_KEYSTORE.length()));
      else if (stored.startsWith(PREFIX_PLAIN))
        password = stored.substring(PREFIX_PLAIN.length());
      else
        return null;
      return password.isEmpty() ? null : new GtiCredentials(user, password);
    }
    catch (GeneralSecurityException | IllegalArgumentException e)
    {
      Logger.w(TAG, "The stored GTI password cannot be decrypted", e);
      return null;
    }
  }

  /** The stored username, used to fill in the dialog even when the password has become unreadable. */
  @Nullable
  public static String loadUser(@NonNull Context context)
  {
    return prefs(context).getString(PREF_USER, null);
  }

  /**
   * Stores the credentials, replacing any earlier ones.
   *
   * @return false if the keystore refused to encrypt the password; nothing is stored then.
   */
  public static boolean save(@NonNull Context context, @NonNull String user, @NonNull String password)
  {
    final String stored;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
    {
      try
      {
        stored = PREFIX_KEYSTORE + encrypt(password);
      }
      catch (GeneralSecurityException e)
      {
        Logger.e(TAG, "Cannot encrypt the GTI password", e);
        return false;
      }
    }
    else
    {
      // Android 5 cannot create app-only AES keys in the keystore, so the private app storage is the only
      // protection there.
      stored = PREFIX_PLAIN + password;
    }
    prefs(context).edit().putString(PREF_USER, user).putString(PREF_PASSWORD, stored).apply();
    return true;
  }

  public static void clear(@NonNull Context context)
  {
    prefs(context).edit().remove(PREF_USER).remove(PREF_PASSWORD).apply();
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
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
      throw new GeneralSecurityException("The stored password is malformed");

    final Cipher cipher = Cipher.getInstance(TRANSFORMATION);
    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(GCM_TAG_BITS, in, 1, ivLength));
    final byte[] plain = cipher.doFinal(in, 1 + ivLength, in.length - 1 - ivLength);
    return new String(plain, StandardCharsets.UTF_8);
  }
}
