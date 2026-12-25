package app.organicmaps.hvv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.IntentCompat;
import app.organicmaps.sdk.util.log.Logger;

/** Hears from Android what becomes of an update, and whether the app has just been updated. */
public final class AppUpdateReceiver extends BroadcastReceiver
{
  static final String ACTION_STATUS = "app.organicmaps.hvv.UPDATE_STATUS";
  private static final String TAG = AppUpdateReceiver.class.getSimpleName();

  @Override
  public void onReceive(@NonNull Context context, @Nullable Intent intent)
  {
    final String action = intent == null ? null : intent.getAction();
    if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
    {
      final AppUpdate update = AppUpdater.takeInstalled(context);
      if (update != null)
        AppUpdateAlerts.showInstalled(context, update);
    }
    else if (ACTION_STATUS.equals(action))
      onStatus(context, intent);
  }

  private static void onStatus(@NonNull Context context, @NonNull Intent intent)
  {
    final int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
    switch (status)
    {
    case PackageInstaller.STATUS_PENDING_USER_ACTION:
      // Android wants to hear it from the user, as it always does before Android 12.
      final Intent confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent.class);
      if (confirm != null)
        AppUpdateAlerts.showReady(context, confirm);
      break;
    case PackageInstaller.STATUS_SUCCESS:
    case PackageInstaller.STATUS_FAILURE_ABORTED: break;
    default:
      final String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
      Logger.w(TAG, "The update wasn't installed: " + status + " " + message);
      AppUpdater.onFailed(context);
      AppUpdateAlerts.showFailure(context, message == null ? String.valueOf(status) : message);
    }
  }
}
