package app.organicmaps.hvv;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;
import app.organicmaps.BuildConfig;
import app.organicmaps.R;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.IOException;

/** The part of the settings about updates of the app. Only builds that can update themselves have it. */
public final class AppUpdatePrefs
{
  private static final String TAG = AppUpdatePrefs.class.getSimpleName();
  private static final String KEY_CATEGORY = "HvvUpdates";
  /** After everything else. */
  private static final int ORDER = 100;

  private AppUpdatePrefs() {}

  public static void addTo(@NonNull PreferenceFragmentCompat fragment)
  {
    if (!AppUpdater.isAvailable() || fragment.findPreference(KEY_CATEGORY) != null)
      return;
    final Context context = fragment.requireContext();
    final PreferenceCategory category = new PreferenceCategory(context);
    category.setKey(KEY_CATEGORY);
    category.setTitle(R.string.hvv_update_channel);
    category.setOrder(ORDER);
    fragment.getPreferenceScreen().addPreference(category);

    final SwitchPreferenceCompat automatic = new SwitchPreferenceCompat(context);
    automatic.setPersistent(false);
    automatic.setSingleLineTitle(false);
    automatic.setTitle(R.string.hvv_update_automatic);
    automatic.setSummary(R.string.hvv_update_automatic_text);
    automatic.setChecked(AppUpdater.isEnabled(context) && AppUpdater.canInstall(context));
    automatic.setOnPreferenceChangeListener((preference, value) -> {
      final boolean isEnabled = (Boolean) value;
      AppUpdater.setEnabled(context, isEnabled);
      AppUpdateWork.schedule(context);
      if (isEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !AppUpdater.canInstall(context))
        fragment.startActivity(AppUpdateAlerts.allowIntent(context));
      return true;
    });
    category.addPreference(automatic);

    final Preference look = new Preference(context);
    look.setPersistent(false);
    look.setSingleLineTitle(false);
    look.setTitle(R.string.hvv_update_look);
    showLastLook(context, look);
    look.setOnPreferenceClickListener(preference -> {
      look(fragment, look);
      return true;
    });
    category.addPreference(look);
  }

  private static void showLastLook(@NonNull Context context, @NonNull Preference look)
  {
    final long at = AppUpdater.getCheckedAt(context);
    final String version = context.getString(R.string.hvv_update_version, BuildConfig.VERSION_NAME);
    final String time = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME);
    look.setSummary(at == 0 ? version : version + '\n' + context.getString(R.string.hvv_update_looked_at, time));
  }

  private static void look(@NonNull PreferenceFragmentCompat fragment, @NonNull Preference look)
  {
    final Context context = fragment.requireContext().getApplicationContext();
    look.setEnabled(false);
    look.setSummary(R.string.hvv_update_looking);
    HvvDepartures.execute(() -> {
      AppUpdate update = null;
      String error = null;
      try
      {
        update = AppUpdater.look(context);
      }
      catch (IOException | RuntimeException e)
      {
        Logger.w(TAG, "Could not look for an update", e);
        error = String.valueOf(e.getMessage());
      }
      final AppUpdate found = update;
      final String problem = error;
      UiThread.run(() -> {
        look.setEnabled(true);
        showLastLook(context, look);
        if (!fragment.isAdded())
          return;
        if (found != null)
          offer(fragment.requireContext(), found);
        else
          Toast.makeText(context, problem != null ? problem : context.getString(R.string.hvv_update_none),
                         Toast.LENGTH_LONG)
              .show();
      });
    });
  }

  private static void offer(@NonNull Context context, @NonNull AppUpdate update)
  {
    final String size = Formatter.formatShortFileSize(context, update.mSize);
    final String news = TextUtils.join("\n", update.mNews);
    new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
        .setTitle(context.getString(R.string.hvv_update_offer, update.mVersionName, size))
        .setMessage(news.isEmpty() ? null : news)
        .setPositiveButton(R.string.hvv_update_install,
                           (dialog, which) -> {
                             if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !AppUpdater.canInstall(context))
                               context.startActivity(AppUpdateAlerts.allowIntent(context));
                             AppUpdateWork.installNow(context);
                             Toast.makeText(context, R.string.hvv_update_downloading, Toast.LENGTH_LONG).show();
                           })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }
}
