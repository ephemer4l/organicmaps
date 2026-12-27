package app.organicmaps.hvv;

import android.content.Context;
import android.widget.Toast;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;
import app.organicmaps.R;
import app.organicmaps.cities.Cities;
import app.organicmaps.cities.City;
import java.util.Objects;

/** The part of the settings about public transport: the logins, the ticket, the timetable and the user's own pace. */
@MainThread
public final class TransitPrefs
{
  private TransitPrefs() {}

  /** Sets up the preferences of prefs_trips.xml. */
  public static void setUp(@NonNull PreferenceFragmentCompat fragment)
  {
    final Context context = fragment.requireContext();

    final Preference login = find(fragment, R.string.pref_trips_login);
    showLogin(context, login);
    login.setOnPreferenceClickListener(preference -> {
      HvvCredentialsDialog.show(context, () -> showLogin(context, login));
      return true;
    });
    final PreferenceCategory category = find(fragment, R.string.pref_trips_transit);
    for (City city : Cities.getAll())
    {
      if (!city.getKeys().isEmpty() && category.findPreference(city.getId()) == null)
        addKeys(context, category, city, login.getOrder());
    }

    final SwitchPreferenceCompat regional = find(fragment, R.string.pref_trips_regional);
    regional.setChecked(HvvConnections.isRegionalOnly(context));
    regional.setOnPreferenceChangeListener((preference, value) -> {
      HvvConnections.setRegionalOnly(context, (Boolean) value);
      return true;
    });

    final Preference timetable = find(fragment, R.string.pref_trips_timetable);
    showTimetable(context, timetable);
    timetable.setOnPreferenceClickListener(preference -> {
      updateTimetable(context.getApplicationContext(), timetable);
      return true;
    });

    final Preference pace = find(fragment, R.string.pref_trips_pace);
    showPace(context, pace);
    pace.setOnPreferenceClickListener(preference -> {
      HvvPaceDialog.show(context, () -> showPace(context, pace));
      return true;
    });
  }

  private static void showPace(@NonNull Context context, @NonNull Preference pace)
  {
    HvvPace.load(context);
    pace.setSummary(context.getString(R.string.hvv_settings_pace_text, HvvPaceDialog.format(context, HvvPace.get()),
                                      HvvPaceDialog.format(context, HvvPace.getHurried())));
  }

  @NonNull
  private static <T extends Preference> T find(@NonNull PreferenceFragmentCompat fragment, @StringRes int key)
  {
    return Objects.requireNonNull(fragment.findPreference(fragment.getString(key)));
  }

  private static void showLogin(@NonNull Context context, @NonNull Preference login)
  {
    final GtiCredentials credentials = GtiCredentials.load(context);
    login.setSummary(credentials == null ? context.getString(R.string.hvv_settings_no_login)
                                         : context.getString(R.string.hvv_settings_login, credentials.getUser()));
  }

  /** Cities with an API of their own can need keys for it. */
  private static void addKeys(@NonNull Context context, @NonNull PreferenceCategory category, @NonNull City city,
                              int order)
  {
    final Preference keys = new Preference(context);
    keys.setKey(city.getId());
    keys.setPersistent(false);
    keys.setSingleLineTitle(false);
    keys.setOrder(order);
    keys.setTitle(context.getString(R.string.hvv_keys_title, city.getCreditName()));
    final Runnable show = ()
        -> keys.setSummary(CityKeys.load(context, city) == null ? R.string.hvv_settings_no_login
                                                                : R.string.hvv_settings_keys);
    show.run();
    keys.setOnPreferenceClickListener(preference -> {
      HvvKeysDialog.show(context, city, show);
      return true;
    });
    category.addPreference(keys);
  }

  private static void showTimetable(@NonNull Context context, @NonNull Preference timetable)
  {
    final OfflineTimetable.Header header = OfflineStore.get(context).header(System.currentTimeMillis());
    timetable.setSummary(header == null ? context.getString(R.string.hvv_settings_timetable_none)
                                        : context.getString(R.string.hvv_settings_timetable_until,
                                                            HvvUi.formatEpochDay(context, header.lastDay())));
  }

  private static void updateTimetable(@NonNull Context context, @NonNull Preference timetable)
  {
    timetable.setEnabled(false);
    timetable.setSummary(R.string.hvv_settings_timetable_looking);
    OfflineUpdater.checkNow(context, isUpToDate -> {
      timetable.setEnabled(true);
      showTimetable(context, timetable);
      Toast
          .makeText(context,
                    isUpToDate ? R.string.hvv_settings_timetable_latest : R.string.hvv_settings_timetable_failed,
                    Toast.LENGTH_SHORT)
          .show();
    });
  }
}
