package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The Geofox GTI username and password.
 *
 * <p>Both live in the app's private preferences, and the password is encrypted by {@link HvvVault}.
 */
public final class GtiCredentials
{
  private static final String PREFS_NAME = "hvv_gti";
  private static final String PREF_USER = "user";
  private static final String PREF_PASSWORD = "password";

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

    final String password = HvvVault.open(stored);
    return password == null || password.isEmpty() ? null : new GtiCredentials(user, password);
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
    final String stored = HvvVault.seal(password);
    if (stored == null)
      return false;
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
}
