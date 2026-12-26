package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.json.JSONException;

/**
 * Keeps the list of Hamburg's traffic lights on the phone. It hardly ever changes, so it only comes again after two
 * months, and on Wi-Fi.
 */
@MainThread
final class LightStore
{
  private static final String TAG = LightStore.class.getSimpleName();
  private static final String FILE_NAME = "hvv_lights.bin";
  private static final String PREFS_NAME = "hvv_lights";
  private static final String PREF_ENABLED = "enabled";
  private static final String PREF_SIZE = "size";
  private static final long MAX_AGE_MS = 60L * 24 * 60 * 60_000;
  /** Where the lights are, in degrees. */
  private static final double SOUTH = 53.35;
  private static final double NORTH = 53.80;
  private static final double WEST = 9.65;
  private static final double EAST = 10.40;
  /** After a failure, it isn't tried again for this long. */
  private static final long RETRY_MS = 10 * 60_000;

  private static final Executor sExecutor = Executors.newSingleThreadExecutor();
  @Nullable
  private static LightList sList;
  private static boolean sIsLoading;
  private static long sTriedAt;

  private LightStore() {}

  /** Gets the list ready if the user rides a bicycle in Hamburg. */
  static void prepare(@NonNull Context context, @Nullable Location location)
  {
    if (Router.get() == Router.Bicycle && location != null && location.getLatitude() > SOUTH
        && location.getLatitude() < NORTH && location.getLongitude() > WEST && location.getLongitude() < EAST)
      get(context);
  }

  static boolean isEnabled(@NonNull Context context)
  {
    return prefs(context).getBoolean(PREF_ENABLED, true);
  }

  static void setEnabled(@NonNull Context context, boolean isEnabled)
  {
    prefs(context).edit().putBoolean(PREF_ENABLED, isEnabled).apply();
  }

  /** How many lights the list has, or 0 if it isn't there. */
  static int getSize(@NonNull Context context)
  {
    return getFile(context).exists() ? prefs(context).getInt(PREF_SIZE, 0) : 0;
  }

  static boolean isLoading()
  {
    return sIsLoading;
  }

  /** The list, or null as long as it isn't there. It is read and downloaded in the background if need be. */
  @Nullable
  static LightList get(@NonNull Context context)
  {
    if (!isEnabled(context))
      return null;
    final File file = getFile(context);
    final long now = System.currentTimeMillis();
    if (sIsLoading || now - sTriedAt < RETRY_MS)
      return sList;
    if (sList == null && file.exists())
      load(context, false, null);
    else if (now - file.lastModified() > MAX_AGE_MS && HvvNetwork.isConnected() && !HvvNetwork.isMetered(context))
      load(context, true, null);
    return sList;
  }

  /** Downloads the list now, whatever the network costs. */
  static void download(@NonNull Context context, @NonNull Runnable onDone)
  {
    if (!sIsLoading)
      load(context, true, onDone);
  }

  private static void load(@NonNull Context context, boolean isDownload, @Nullable Runnable onDone)
  {
    sIsLoading = true;
    final Context app = context.getApplicationContext();
    sExecutor.execute(() -> {
      LightList loaded = null;
      try
      {
        loaded = isDownload ? download(app) : LightList.read(getFile(app));
      }
      catch (IOException | JSONException | RuntimeException e)
      {
        Logger.w(TAG, "Could not get the traffic lights", e);
        // A list that can't be read is no use.
        if (!isDownload && !getFile(app).delete())
          Logger.w(TAG, "Could not delete the list of traffic lights");
      }
      final LightList list = loaded;
      UiThread.run(() -> {
        sIsLoading = false;
        if (list != null)
          sList = list;
        else if (isDownload)
          sTriedAt = System.currentTimeMillis();
        if (onDone != null)
          onDone.run();
      });
    });
  }

  @NonNull
  private static LightList download(@NonNull Context context) throws IOException, JSONException
  {
    final LightList list = LightSource.loadAll();
    final File file = getFile(context);
    final File next = new File(file.getPath() + ".new");
    list.write(next);
    if (!next.renameTo(file))
      throw new IOException("Could not keep the traffic lights");
    prefs(context).edit().putInt(PREF_SIZE, list.size()).apply();
    return list;
  }

  @NonNull
  private static File getFile(@NonNull Context context)
  {
    return new File(context.getFilesDir(), FILE_NAME);
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
