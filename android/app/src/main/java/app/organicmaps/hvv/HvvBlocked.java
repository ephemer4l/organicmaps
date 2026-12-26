package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import androidx.annotation.AnyThread;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.hvv.HvvBikes;
import app.organicmaps.sdk.hvv.HvvWalks;
import app.organicmaps.sdk.util.log.Logger;
import java.util.Arrays;
import java.util.List;
import org.json.JSONException;

/**
 * Lets all walks and rides lead around the places where the user doesn't get through, for as long as they are
 * remembered.
 */
@MainThread
final class HvvBlocked
{
  private static final String TAG = HvvBlocked.class.getSimpleName();
  private static final String PREFS_NAME = "hvv_blocked";
  private static final String PREF_PLACES = "places";

  @Nullable
  private static HvvBlockedPlaces sPlaces;
  /** The lines across the blocked ways of walks one after another, for the threads that search. */
  @NonNull
  private static volatile double[] sLines = {};

  private HvvBlocked() {}

  /** Tells the searches what is blocked. It has to run again after they have been prepared. */
  static void apply(@NonNull Context context)
  {
    if (places(context).expire(System.currentTimeMillis()))
      store(context);
    sLines = getLines(context, HvvMeans.ON_FOOT);
    HvvWalks.nativeSetBlocked(sLines);
    HvvBikes.nativeSetBlocked(getLines(context, HvvMeans.BY_BIKE));
    OfflineWalks.forgetWays();
    BikeWays.MAPS.forget();
  }

  @NonNull
  private static double[] getLines(@NonNull Context context, @NonNull HvvMeans means)
  {
    final List<HvvBlockedPlaces.Place> blocked = get(context);
    final double[] lines = new double[4 * blocked.size()];
    int size = 0;
    for (HvvBlockedPlaces.Place place : blocked)
    {
      if (!place.isFor(means))
        continue;
      System.arraycopy(place.mLine, 0, lines, size, 4);
      size += 4;
    }
    return Arrays.copyOf(lines, size);
  }

  /** Whether a walk leads through one of the places. */
  @AnyThread
  static boolean isOn(@NonNull double[] path)
  {
    final double[] lines = sLines;
    for (int i = 0; i + 3 < lines.length; i += 4)
    {
      for (int k = 0; k + 3 < path.length; k += 2)
      {
        if (HvvGeo.cross(path[k], path[k + 1], path[k + 2], path[k + 3], lines[i], lines[i + 1], lines[i + 2],
                         lines[i + 3]))
          return true;
      }
    }
    return false;
  }

  @NonNull
  static List<HvvBlockedPlaces.Place> get(@NonNull Context context)
  {
    return places(context).getSure();
  }

  /** Whether the user is where a way is blocked already. */
  static boolean isNear(@NonNull Context context, double lat, double lon, @NonNull HvvMeans means)
  {
    return places(context).isNear(lat, lon, means);
  }

  /**
   * Remembers that the user goes another way.
   *
   * @param line the line across the way that they don't take, or null if they have only missed a turn.
   * @param isAsked whether they have said that they don't get through, and haven't only turned away.
   */
  static void remember(@NonNull Context context, @Nullable double[] line, @NonNull HvvMeans means, boolean isAsked)
  {
    if (line == null)
      return;
    final String name = Framework.nativeGetAddress((line[0] + line[2]) / 2, (line[1] + line[3]) / 2);
    final long now = System.currentTimeMillis();
    if (isAsked)
      places(context).report(line, now, name == null ? "" : name);
    final boolean isNew = isAsked || places(context).suspect(line, now, means, name == null ? "" : name);
    store(context);
    if (isNew)
      apply(context);
  }

  /** Whoever gets through where it was blocked has shown that it's open again. */
  static void onPosition(@NonNull Context context, @NonNull Location location, @NonNull HvvMeans means)
  {
    final float accuracy = location.hasAccuracy() ? location.getAccuracy() : Float.MAX_VALUE;
    if (!places(context).onPosition(location.getLatitude(), location.getLongitude(), accuracy, means))
      return;
    store(context);
    apply(context);
  }

  static void open(@NonNull Context context, @NonNull HvvBlockedPlaces.Place place)
  {
    places(context).open(place);
    store(context);
    apply(context);
  }

  @NonNull
  private static HvvBlockedPlaces places(@NonNull Context context)
  {
    if (sPlaces == null)
      sPlaces = HvvBlockedPlaces.fromJson(prefs(context).getString(PREF_PLACES, null));
    return sPlaces;
  }

  private static void store(@NonNull Context context)
  {
    try
    {
      prefs(context).edit().putString(PREF_PLACES, places(context).toJson().toString()).apply();
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not store the blocked ways", e);
    }
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
