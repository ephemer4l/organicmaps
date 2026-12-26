package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;
import app.organicmaps.R;

/** The part of the settings about Hamburg's traffic lights. */
public final class LightPrefs
{
  private static final String KEY_CATEGORY = "HvvLights";
  /** After everything but the blocked ways and the updates. */
  private static final int ORDER = 98;

  private LightPrefs() {}

  public static void addTo(@NonNull PreferenceFragmentCompat fragment)
  {
    if (fragment.findPreference(KEY_CATEGORY) != null)
      return;
    final Context context = fragment.requireContext();
    final PreferenceCategory category = new PreferenceCategory(context);
    category.setKey(KEY_CATEGORY);
    category.setTitle(R.string.hvv_lights);
    category.setOrder(ORDER);
    fragment.getPreferenceScreen().addPreference(category);

    final Preference list = new Preference(context);
    list.setPersistent(false);
    list.setSingleLineTitle(false);
    list.setTitle(R.string.hvv_lights_list);
    list.setVisible(LightStore.isEnabled(context));
    showSize(context, list);
    list.setOnPreferenceClickListener(preference -> {
      final Context app = context.getApplicationContext();
      LightStore.download(app, () -> showSize(app, list));
      showSize(app, list);
      return true;
    });

    final SwitchPreferenceCompat show = new SwitchPreferenceCompat(context);
    show.setPersistent(false);
    show.setSingleLineTitle(false);
    show.setTitle(R.string.hvv_lights_show);
    show.setSummary(R.string.hvv_lights_show_text);
    show.setChecked(LightStore.isEnabled(context));
    show.setOnPreferenceChangeListener((preference, value) -> {
      LightStore.setEnabled(context, (Boolean) value);
      list.setVisible((Boolean) value);
      return true;
    });
    category.addPreference(show);
    category.addPreference(list);
  }

  private static void showSize(@NonNull Context context, @NonNull Preference list)
  {
    final int size = LightStore.getSize(context);
    if (LightStore.isLoading())
      list.setSummary(R.string.hvv_lights_loading);
    else if (size == 0)
      list.setSummary(R.string.hvv_lights_missing);
    else
      list.setSummary(context.getString(R.string.hvv_lights_size, size));
  }
}
