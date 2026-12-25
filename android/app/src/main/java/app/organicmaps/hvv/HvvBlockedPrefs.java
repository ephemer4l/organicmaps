package app.organicmaps.hvv;

import android.content.Context;
import android.text.format.DateUtils;
import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import app.organicmaps.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** The part of the settings where the user opens blocked ways again. It is only there if there are any. */
public final class HvvBlockedPrefs
{
  private static final String KEY_CATEGORY = "HvvBlockedWays";
  /** After everything but the updates. */
  private static final int ORDER = 99;

  private HvvBlockedPrefs() {}

  public static void addTo(@NonNull PreferenceFragmentCompat fragment)
  {
    final Context context = fragment.requireContext();
    if (fragment.findPreference(KEY_CATEGORY) != null || HvvBlocked.get(context).isEmpty())
      return;
    final PreferenceCategory category = new PreferenceCategory(context);
    category.setKey(KEY_CATEGORY);
    category.setTitle(R.string.hvv_blocked_ways);
    category.setOrder(ORDER);
    fragment.getPreferenceScreen().addPreference(category);
    for (HvvBlockedPlaces.Place place : HvvBlocked.get(context))
      addPlace(context, category, place);
  }

  private static void addPlace(@NonNull Context context, @NonNull PreferenceCategory category,
                               @NonNull HvvBlockedPlaces.Place place)
  {
    final Preference preference = new Preference(context);
    preference.setPersistent(false);
    preference.setSingleLineTitle(false);
    preference.setTitle(place.mName.isEmpty() ? context.getString(R.string.hvv_way_blocked) : place.mName);
    final String until = DateUtils.formatDateTime(context, place.mSince + HvvBlockedPlaces.MAX_AGE_MS,
                                                  DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_NO_YEAR);
    preference.setSummary(context.getString(R.string.hvv_blocked_until, until));
    preference.setOnPreferenceClickListener(clicked -> {
      new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
          .setTitle(R.string.hvv_blocked_open)
          .setMessage(place.mName)
          .setPositiveButton(R.string.hvv_blocked_open_yes,
                             (dialog, which) -> {
                               HvvBlocked.open(context, place);
                               category.removePreference(clicked);
                             })
          .setNegativeButton(R.string.cancel, null)
          .show();
      return true;
    });
    category.addPreference(preference);
  }
}
