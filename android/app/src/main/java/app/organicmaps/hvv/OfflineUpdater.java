package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import androidx.core.util.Consumer;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.File;
import java.io.IOException;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Downloads new timetables for planning without internet. A workflow in the app's repository packs each timetable that
 * HVV publishes and puts it into a release there, next to a small file that describes it. The app looks at that file
 * once a day and downloads a timetable that is newer than the ones it has. Where data costs money, it only looks when
 * its own timetables end within days.
 */
final class OfflineUpdater
{
  private static final String TAG = OfflineUpdater.class.getSimpleName();
  private static final String RELEASE_URL =
      "https://github.com/ephemer4l/organicmaps/releases/download/hvv-timetable/";
  private static final String FILE = "hvv_timetable_v" + OfflineTimetable.VERSION;
  private static final long CHECK_INTERVAL_MS = 24 * 60 * 60_000L;
  /** After a look that failed, or was cut short, the next one waits this long. */
  private static final long RETRY_INTERVAL_MS = 60 * 60_000L;
  /** Without a timetable for the day this far ahead, the app looks for one on mobile data too. */
  private static final long NEEDED_AHEAD_MS = 3 * 24 * 60 * 60_000L;
  private static final long MAX_UNPACKED_BYTES = 256L * 1024 * 1024;
  private static final String PREFS_NAME = "hvv_timetable";
  private static final String PREF_CHECKED_AT = "checked_at";
  private static final String PREF_TRIED_AT = "tried_at";

  private static boolean sRunning;

  private OfflineUpdater() {}

  /** Looks for a newer timetable in the background if the last look was long enough ago. */
  @MainThread
  static void checkIfDue(@NonNull Context context)
  {
    final SharedPreferences prefs =
        context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    final long now = System.currentTimeMillis();
    if (sRunning || isWithin(prefs.getLong(PREF_CHECKED_AT, 0), CHECK_INTERVAL_MS, now)
        || isWithin(prefs.getLong(PREF_TRIED_AT, 0), RETRY_INTERVAL_MS, now) || !HvvNetwork.isConnected())
      return;
    final OfflineStore store = OfflineStore.get(context);
    if (HvvNetwork.isMetered(context) && store.header(now) != null && store.header(now + NEEDED_AHEAD_MS) != null)
      return;
    check(context, null);
  }

  /**
   * Looks for a newer timetable right away.
   *
   * @param onDone gets whether the timetable on the phone is the latest one now.
   */
  @MainThread
  static void checkNow(@NonNull Context context, @NonNull Consumer<Boolean> onDone)
  {
    if (sRunning || !HvvNetwork.isConnected())
      onDone.accept(false);
    else
      check(context, onDone);
  }

  @MainThread
  private static void check(@NonNull Context context, @Nullable Consumer<Boolean> onDone)
  {
    final SharedPreferences prefs =
        context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    final OfflineStore store = OfflineStore.get(context);
    final long now = System.currentTimeMillis();
    sRunning = true;
    prefs.edit().putLong(PREF_TRIED_AT, now).apply();
    new Thread(() -> {
      boolean done = false;
      try
      {
        store.clean(now);
        if (update(store, RELEASE_URL))
          store.clean(now);
        done = true;
      }
      catch (IOException | RuntimeException | OutOfMemoryError e)
      {
        Logger.w(TAG, "Could not bring the offline timetable up to date: " + e);
      }
      final boolean checked = done;
      UiThread.run(() -> {
        sRunning = false;
        if (checked)
          prefs.edit().putLong(PREF_CHECKED_AT, now).apply();
        if (onDone != null)
          onDone.accept(checked);
      });
    }, "hvv-timetable").start();
  }

  /** Whether a moment lies less than some time ago. One in the future comes from a clock that was wrong. */
  private static boolean isWithin(long then, long millis, long now)
  {
    return then <= now && now - then < millis;
  }

  /**
   * Downloads the timetable that is out if it is newer than the ones on the phone.
   *
   * @return whether there is a new timetable on the phone now.
   */
  @VisibleForTesting
  @WorkerThread
  static boolean update(@NonNull OfflineStore store, @NonNull String baseUrl) throws IOException
  {
    final String feed;
    final long packedAt;
    final String sha256;
    try
    {
      final JSONObject info = new JSONObject(HvvDownload.text(baseUrl + FILE + ".json"));
      feed = info.getString("feed");
      packedAt = info.getLong("packed_at");
      sha256 = info.getString("sha256");
    }
    catch (JSONException e)
    {
      throw new IOException("The description of the timetable can't be read", e);
    }
    if (!isNews(store.headers(), feed, packedAt))
      return false;

    final File partial = store.partialFile();
    final long started = System.currentTimeMillis();
    final String found = HvvDownload.file(baseUrl + FILE + ".bin.gz", partial, MAX_UNPACKED_BYTES, true);
    if (!found.equalsIgnoreCase(sha256))
      throw new IOException("The timetable came with another content than announced");
    store.install(partial);
    Logger.i(TAG, "Downloaded a new timetable in " + (System.currentTimeMillis() - started) + " ms");
    return true;
  }

  /** Whether a timetable is packed later than all others and comes from another feed than each of them. */
  private static boolean isNews(@NonNull List<OfflineTimetable.Header> headers, @NonNull String feed, long packedAt)
  {
    for (OfflineTimetable.Header header : headers)
    {
      if (header.mPackedAtMillis >= packedAt || header.mUrl.equals(feed))
        return false;
    }
    return true;
  }
}
