package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;

/** Where the user has locked their bicycle, so that a way can lead past it. It stays on the phone. */
final class LockedBike
{
  private static final String PREFS_NAME = "hvv_locked_bike";
  private static final String PREF_LAT = "lat";
  private static final String PREF_LON = "lon";
  private static final String PREF_NEAR = "near";
  private static final String PREF_SINCE = "since";

  @Nullable
  private static LockedBike sBike;
  private static boolean sLoaded;

  final double mLat;
  final double mLon;
  /** The station or the place next to it, or nothing. */
  @NonNull
  final String mNear;
  final long mSince;

  LockedBike(double lat, double lon, @NonNull String near, long since)
  {
    mLat = lat;
    mLon = lon;
    mNear = near;
    mSince = since;
  }

  /** The bicycle that is locked somewhere, or null. */
  @MainThread
  @Nullable
  static LockedBike get(@NonNull Context context)
  {
    if (!sLoaded)
    {
      sLoaded = true;
      final SharedPreferences prefs = prefs(context);
      if (prefs.contains(PREF_LAT) && prefs.contains(PREF_LON))
        sBike = new LockedBike(Double.longBitsToDouble(prefs.getLong(PREF_LAT, 0)),
                               Double.longBitsToDouble(prefs.getLong(PREF_LON, 0)), prefs.getString(PREF_NEAR, ""),
                               prefs.getLong(PREF_SINCE, 0));
    }
    return sBike;
  }

  /** Remembers where the bicycle is, or forgets it with null. */
  @MainThread
  static void set(@NonNull Context context, @Nullable LockedBike bike)
  {
    sLoaded = true;
    sBike = bike;
    final SharedPreferences.Editor editor = prefs(context).edit().clear();
    if (bike != null)
    {
      editor.putLong(PREF_LAT, Double.doubleToRawLongBits(bike.mLat))
          .putLong(PREF_LON, Double.doubleToRawLongBits(bike.mLon))
          .putString(PREF_NEAR, bike.mNear)
          .putLong(PREF_SINCE, bike.mSince);
    }
    editor.apply();
    MyPlaces.showOnMap(context);
  }

  /** The same bicycle at another place next to the one where it was thought to be. */
  @NonNull
  LockedBike at(double lat, double lon)
  {
    return new LockedBike(lat, lon, mNear, mSince);
  }

  double distanceTo(double lat, double lon)
  {
    return HvvDepartures.distanceMeters(mLat, mLon, lat, lon);
  }

  /** What to call the place in a heading, such as "Your bike at Burgstraße". */
  @NonNull
  String getTitle(@NonNull Context context)
  {
    return mNear.isEmpty() ? context.getString(R.string.hvv_bike_title)
                           : context.getString(R.string.hvv_bike_title_at, mNear);
  }

  /** The place as a way leads there. Its name goes into sentences such as "Walk to your bike at Burgstraße". */
  @NonNull
  TransitSource.Destination asPlace(@NonNull Context context)
  {
    final String name = mNear.isEmpty() ? context.getString(R.string.hvv_bike_goal)
                                        : context.getString(R.string.hvv_bike_goal_at, mNear);
    return new TransitSource.Destination(HvvDepartures.stopKey(mLat, mLon), mLat, mLon, name, false);
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
