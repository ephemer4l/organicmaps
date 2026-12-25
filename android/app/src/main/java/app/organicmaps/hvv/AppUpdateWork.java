package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import app.organicmaps.sdk.util.log.Logger;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Looks for an update of the app, downloads it, and installs it while nobody uses the app. */
public final class AppUpdateWork extends Worker
{
  private static final String TAG = AppUpdateWork.class.getSimpleName();
  private static final String DAILY_WORK = "HvvAppUpdate";
  private static final String INSTALL_WORK = "HvvAppInstall";
  /** Whether the user waits for it, so that it doesn't matter whether the app is in use. */
  private static final String KEY_IS_ASKED = "asked";
  /** Whether only an update that is there already has to be installed. */
  private static final String KEY_IS_READY = "ready";
  /** The app may only have been left for a moment. */
  private static final long INSTALL_DELAY_MIN = 2;
  private static final int MAX_ATTEMPTS = 3;

  public AppUpdateWork(@NonNull Context context, @NonNull WorkerParameters params)
  {
    super(context, params);
  }

  /** Lets the app look for updates once a day while it is on Wi-Fi, or stops that if the user doesn't want it. */
  static void schedule(@NonNull Context context)
  {
    if (!AppUpdater.isAvailable())
      return;
    final WorkManager manager = WorkManager.getInstance(context);
    if (!AppUpdater.isEnabled(context))
    {
      manager.cancelUniqueWork(DAILY_WORK);
      return;
    }
    final Constraints constraints =
        new Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build();
    manager.enqueueUniquePeriodicWork(
        DAILY_WORK, ExistingPeriodicWorkPolicy.KEEP,
        new PeriodicWorkRequest.Builder(AppUpdateWork.class, 1, TimeUnit.DAYS).setConstraints(constraints).build());
  }

  /** Installs an update that has waited for the user to leave the app, unless they come back soon. */
  static void installSoon(@NonNull Context context)
  {
    if (AppUpdater.isEnabled(context) && AppUpdater.getReady(context) != null)
      install(context, new Data.Builder().putBoolean(KEY_IS_READY, true).build(), NetworkType.NOT_REQUIRED,
              INSTALL_DELAY_MIN);
  }

  /** Downloads an update on any network and installs it, since the user has asked for it. */
  static void installNow(@NonNull Context context)
  {
    install(context, new Data.Builder().putBoolean(KEY_IS_ASKED, true).build(), NetworkType.CONNECTED, 0);
  }

  private static void install(@NonNull Context context, @NonNull Data data, @NonNull NetworkType network,
                              long delayMinutes)
  {
    final OneTimeWorkRequest request =
        new OneTimeWorkRequest.Builder(AppUpdateWork.class)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(network).build())
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setInputData(data)
            .build();
    WorkManager.getInstance(context).enqueueUniqueWork(INSTALL_WORK, ExistingWorkPolicy.REPLACE, request);
  }

  @NonNull
  @Override
  public Result doWork()
  {
    final Context context = getApplicationContext();
    final boolean isAsked = getInputData().getBoolean(KEY_IS_ASKED, false);
    if (!AppUpdater.isAvailable() || (!isAsked && !AppUpdater.isEnabled(context)))
      return Result.success();
    try
    {
      final boolean isReady = getInputData().getBoolean(KEY_IS_READY, false);
      final AppUpdate update = isReady ? AppUpdater.getReady(context) : AppUpdater.look(context);
      if (update == null || (!isAsked && AppUpdater.isHopeless(context, update)))
        return Result.success();
      if (!isReady)
        AppUpdater.download(context, update);

      if (!AppUpdater.canInstall(context))
      {
        if (!isReady)
          AppUpdateAlerts.showNotAllowed(context, update);
      }
      else if (isAsked || !AppUpdater.isInUse(context))
        AppUpdater.install(context, update);
      return Result.success();
    }
    catch (AppUpdater.OtherKeyException e)
    {
      AppUpdateAlerts.showOtherKey(context);
      return Result.success();
    }
    catch (IOException | RuntimeException e)
    {
      Logger.w(TAG, "Could not update the app", e);
      if (isAsked)
        AppUpdateAlerts.showFailure(context, String.valueOf(e.getMessage()));
      return !isAsked && getRunAttemptCount() < MAX_ATTEMPTS ? Result.retry() : Result.success();
    }
  }
}
