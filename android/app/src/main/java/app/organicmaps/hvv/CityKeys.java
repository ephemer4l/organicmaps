package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.cities.City;
import java.util.HashMap;
import java.util.Map;

/** What the user has entered for {@link City#getKeys}. {@link HvvVault} encrypts all of it. */
final class CityKeys
{
  private static final String PREFS_NAME = "hvv_cities";

  private CityKeys() {}

  /** The keys of a city by their names, or null as long as one of them is missing. A city without any has them all. */
  @Nullable
  static Map<String, String> load(@NonNull Context context, @NonNull City city)
  {
    final Map<String, String> keys = new HashMap<>();
    for (String name : city.getKeys())
    {
      final String key = load(context, city, name);
      if (key == null)
        return null;
      keys.put(name, key);
    }
    return keys;
  }

  @Nullable
  static String load(@NonNull Context context, @NonNull City city, @NonNull String name)
  {
    final String stored = prefs(context).getString(nameOf(city, name), null);
    final String key = stored == null ? null : HvvVault.open(stored);
    return key == null || key.isEmpty() ? null : key;
  }

  /** @return false if the keystore refused to encrypt one of them. Nothing is stored then. */
  static boolean save(@NonNull Context context, @NonNull City city, @NonNull Map<String, String> keys)
  {
    final SharedPreferences.Editor editor = prefs(context).edit();
    for (Map.Entry<String, String> key : keys.entrySet())
    {
      final String stored = HvvVault.seal(key.getValue());
      if (stored == null)
        return false;
      editor.putString(nameOf(city, key.getKey()), stored);
    }
    editor.apply();
    return true;
  }

  static void clear(@NonNull Context context, @NonNull City city)
  {
    final SharedPreferences.Editor editor = prefs(context).edit();
    for (String name : city.getKeys())
      editor.remove(nameOf(city, name));
    editor.apply();
  }

  @NonNull
  private static String nameOf(@NonNull City city, @NonNull String key)
  {
    return city.getId() + '/' + key;
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
