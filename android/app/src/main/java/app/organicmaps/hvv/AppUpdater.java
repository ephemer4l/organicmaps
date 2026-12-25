package app.organicmaps.hvv;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ProcessLifecycleOwner;
import app.organicmaps.BuildConfig;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONException;

/**
 * Keeps the app up to date without a store. A workflow in the app's repository puts each build into a release there,
 * next to a small file that describes it. {@link AppUpdateWork} looks at that file once a day, downloads a newer build
 * and installs it while nobody uses the app. Android only asks the user once whether the app may do that.
 *
 * <p>Only the builds of that workflow know where to look. In all others, none of this happens.
 */
final class AppUpdater
{
  /** The update is signed with another key, so Android won't put it in place of this app. */
  static final class OtherKeyException extends IOException
  {
    private static final long serialVersionUID = 1L;
  }

  private static final String TAG = AppUpdater.class.getSimpleName();
  private static final String INFO_FILE = "hvv-app.json";
  private static final String DIRECTORY = "hvv_update";
  private static final String PARTIAL_FILE = "partial";
  private static final String PREFS_NAME = "hvv_app_update";
  private static final String PREF_ENABLED = "enabled";
  private static final String PREF_CHECKED_AT = "checked_at";
  /** The description of the update that has been downloaded, and is there to be installed. */
  private static final String PREF_READY = "ready";
  /** How often the installation of a version has failed. */
  private static final String PREF_FAILED_CODE = "failed_code";
  private static final String PREF_FAILED_COUNT = "failed_count";
  private static final int MAX_FAILURES = 3;
  private static final long MAIN_THREAD_TIMEOUT_S = 10;

  private AppUpdater() {}

  /** Whether this build knows where to look for newer ones. */
  static boolean isAvailable()
  {
    return !BuildConfig.HVV_UPDATES.isEmpty();
  }

  /** Whether the app looks for updates by itself and installs them. */
  static boolean isEnabled(@NonNull Context context)
  {
    return isAvailable() && prefs(context).getBoolean(PREF_ENABLED, true);
  }

  static void setEnabled(@NonNull Context context, boolean isEnabled)
  {
    prefs(context).edit().putBoolean(PREF_ENABLED, isEnabled).apply();
  }

  /** When the app last looked for updates, or 0. */
  static long getCheckedAt(@NonNull Context context)
  {
    return prefs(context).getLong(PREF_CHECKED_AT, 0);
  }

  /** Whether the user has allowed this app to install apps. Before Android 8, that is one switch for all of them. */
  static boolean canInstall(@NonNull Context context)
  {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.getPackageManager().canRequestPackageInstalls();
  }

  /** The newer build that is out, or null if there is none. */
  @WorkerThread
  @Nullable
  static AppUpdate look(@NonNull Context context) throws IOException
  {
    final AppUpdate update;
    try
    {
      update = new AppUpdate(HvvDownload.text(BuildConfig.HVV_UPDATES + INFO_FILE));
    }
    catch (JSONException e)
    {
      throw new IOException("The description of the update can't be read", e);
    }
    prefs(context).edit().putLong(PREF_CHECKED_AT, System.currentTimeMillis()).apply();
    return update.isFor(BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT) ? update : null;
  }

  /** Downloads an update unless that has been done. */
  @WorkerThread
  static void download(@NonNull Context context, @NonNull AppUpdate update) throws IOException
  {
    final File file = fileOf(context, update);
    if (!file.exists())
    {
      forget(context);
      final File directory = file.getParentFile();
      if (directory == null || (!directory.isDirectory() && !directory.mkdirs()))
        throw new IOException("There is no place for the update");
      final File partial = new File(directory, PARTIAL_FILE);
      final String found = HvvDownload.file(BuildConfig.HVV_UPDATES + update.mFile, partial, update.mSize, false);
      if (!found.equalsIgnoreCase(update.mSha256))
        throw new IOException("The update came with another content than announced");
      check(context, partial, update);
      if (!partial.renameTo(file))
        throw new IOException("The update can't be renamed");
    }
    prefs(context).edit().putString(PREF_READY, update.toString()).apply();
  }

  /** The update that has been downloaded and not been installed yet, or null. */
  @Nullable
  static AppUpdate getReady(@NonNull Context context)
  {
    final String json = prefs(context).getString(PREF_READY, null);
    if (json == null)
      return null;
    try
    {
      final AppUpdate update = new AppUpdate(json);
      return update.isFor(BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT) && fileOf(context, update).exists() ? update
                                                                                                               : null;
    }
    catch (JSONException e)
    {
      return null;
    }
  }

  /**
   * The description of the update that has just been installed, or null if this isn't the first start after one. It is
   * forgotten with that.
   */
  @Nullable
  static AppUpdate takeInstalled(@NonNull Context context)
  {
    final String json = prefs(context).getString(PREF_READY, null);
    forget(context);
    try
    {
      final AppUpdate update = json == null ? null : new AppUpdate(json);
      return update != null && update.mVersionCode == BuildConfig.VERSION_CODE ? update : null;
    }
    catch (JSONException e)
    {
      return null;
    }
  }

  /** Deletes what has been downloaded. */
  private static void forget(@NonNull Context context)
  {
    prefs(context).edit().remove(PREF_READY).apply();
    final File[] files = directory(context).listFiles();
    for (File file : files == null ? new File[0] : files)
    {
      if (!file.delete())
        Logger.w(TAG, "Could not delete " + file);
    }
  }

  /** Whether installing a version has failed so often that it is no use. */
  static boolean isHopeless(@NonNull Context context, @NonNull AppUpdate update)
  {
    final SharedPreferences prefs = prefs(context);
    return prefs.getInt(PREF_FAILED_CODE, 0) == update.mVersionCode
        && prefs.getInt(PREF_FAILED_COUNT, 0) >= MAX_FAILURES;
  }

  static void onFailed(@NonNull Context context)
  {
    final AppUpdate update = getReady(context);
    if (update == null)
      return;
    final SharedPreferences prefs = prefs(context);
    final int before =
        prefs.getInt(PREF_FAILED_CODE, 0) == update.mVersionCode ? prefs.getInt(PREF_FAILED_COUNT, 0) : 0;
    prefs.edit().putInt(PREF_FAILED_CODE, update.mVersionCode).putInt(PREF_FAILED_COUNT, before + 1).apply();
  }

  /**
   * Whether the app is on screen or does something in the background that installing an update would end. Any thread
   * may ask.
   */
  @WorkerThread
  static boolean isInUse(@NonNull Context context)
  {
    final FutureTask<Boolean> task = new FutureTask<>(() -> isInUseNow(context));
    UiThread.run(task);
    try
    {
      return task.get(MAIN_THREAD_TIMEOUT_S, TimeUnit.SECONDS);
    }
    catch (ExecutionException | TimeoutException e)
    {
      Logger.w(TAG, "Could not tell whether the app is in use", e);
      return true;
    }
    catch (InterruptedException e)
    {
      Thread.currentThread().interrupt();
      return true;
    }
  }

  @MainThread
  private static boolean isInUseNow(@NonNull Context context)
  {
    if (ProcessLifecycleOwner.get().getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)
        || HvvTripService.isFollowing())
      return true;
    final MwmApplication app = MwmApplication.from(context);
    // The work can start the app's process without anything else in it.
    return app.getOrganicMaps().arePlatformAndCoreInitialized()
        && (RoutingController.get().isNavigating() || TrackRecorder.nativeIsTrackRecordingEnabled()
            || MapManager.isDownloading() || app.getDisplayManager().isCarDisplayUsed());
  }

  /**
   * Gives an update to Android to install it. {@link AppUpdateReceiver} hears what becomes of it. Android 12 and later
   * don't ask the user again, and the app ends without a word when its place is taken.
   */
  @WorkerThread
  static void install(@NonNull Context context, @NonNull AppUpdate update) throws IOException
  {
    final File file = fileOf(context, update);
    final PackageInstaller installer = context.getPackageManager().getPackageInstaller();
    for (PackageInstaller.SessionInfo session : installer.getMySessions())
      installer.abandonSession(session.getSessionId());

    final PackageInstaller.SessionParams params =
        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
    params.setAppPackageName(context.getPackageName());
    params.setSize(file.length());
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
      params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
    final int id = installer.createSession(params);
    try (PackageInstaller.Session session = installer.openSession(id))
    {
      try (InputStream in = new FileInputStream(file); OutputStream out = session.openWrite("app", 0, file.length()))
      {
        HvvDownload.copy(in, out, file.length());
        session.fsync(out);
      }
      final Intent intent = new Intent(context, AppUpdateReceiver.class).setAction(AppUpdateReceiver.ACTION_STATUS);
      // Android adds the status to the intent.
      final int mutable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0;
      session.commit(PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | mutable)
                         .getIntentSender());
    }
    catch (RuntimeException | IOException e)
    {
      installer.abandonSession(id);
      throw e instanceof IOException ? (IOException) e : new IOException(e);
    }
  }

  /** Makes sure that a file is the announced version of this app, and that it can take this one's place. */
  private static void check(@NonNull Context context, @NonNull File file, @NonNull AppUpdate update) throws IOException
  {
    final PackageManager manager = context.getPackageManager();
    final int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? PackageManager.GET_SIGNING_CERTIFICATES
                                                                     : PackageManager.GET_SIGNATURES;
    final PackageInfo found = manager.getPackageArchiveInfo(file.getPath(), flags);
    if (found == null || !context.getPackageName().equals(found.packageName)
        || found.versionCode != update.mVersionCode)
      throw new IOException("The update isn't the announced version of this app");
    try
    {
      final Set<Signature> theirs = signersOf(found);
      // Some versions of Android don't tell the signers of a file. They check them when they install it all the same.
      if (!theirs.isEmpty() && !theirs.containsAll(signersOf(manager.getPackageInfo(context.getPackageName(), flags))))
        throw new OtherKeyException();
    }
    catch (PackageManager.NameNotFoundException e)
    {
      throw new IOException(e);
    }
  }

  @NonNull
  private static Set<Signature> signersOf(@NonNull PackageInfo info)
  {
    Signature[] signers = info.signatures;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
    {
      if (info.signingInfo == null)
        signers = null;
      else
        signers = info.signingInfo.hasMultipleSigners() ? info.signingInfo.getApkContentsSigners()
                                                        : info.signingInfo.getSigningCertificateHistory();
    }
    return signers == null ? new HashSet<>() : new HashSet<>(Arrays.asList(signers));
  }

  @NonNull
  private static File directory(@NonNull Context context)
  {
    return new File(context.getCacheDir(), DIRECTORY);
  }

  @NonNull
  private static File fileOf(@NonNull Context context, @NonNull AppUpdate update)
  {
    return new File(directory(context), update.mFile);
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
