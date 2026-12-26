package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.hvv.HvvBikes;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Finds the ways by bicycle on the downloaded maps, at the pace that {@link HvvBikePace} has learned. */
final class BikeWays
{
  /** The type of a leg that the user rides themselves. */
  static final String LEG_TYPE = "BICYCLE";
  /** How fast the app takes people to ride through a city, in meters per second. */
  private static final double USUAL_MPS = 4.4;
  /** How much longer such a way is than the straight line. */
  private static final double DETOUR = 1.3;
  /** Nobody is sent further than this on a bicycle, in a straight line. */
  static final double MAX_RIDE_M = 20_000;
  private static final int CACHE_SIZE = 60;

  /** Finds a way as {@link HvvBikes#nativeFind} does. */
  interface Source
  {
    @WorkerThread
    @Nullable
    double[] find(double fromLat, double fromLon, double toLat, double toLon);
  }

  static final class Way
  {
    /** The way where there is none. */
    static final Way NONE = new Way(OfflineWalks.NO_WAY, new double[0]);

    final int mSeconds;
    /** Latitude and longitude pairs. */
    @NonNull
    final double[] mPoints;

    Way(int seconds, @NonNull double[] points)
    {
      mSeconds = seconds;
      mPoints = points;
    }

    boolean exists()
    {
      return mPoints.length >= 4;
    }
  }

  static final BikeWays MAPS =
      new BikeWays((fromLat, fromLon, toLat, toLon) -> HvvBikes.nativeFind(fromLat, fromLon, toLat, toLon, null));

  @NonNull
  private final Source mSource;
  /** The ways found last. Searches for the same place come one after another. */
  private final Map<String, Way> mCache = new LinkedHashMap<String, Way>(CACHE_SIZE, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, Way> eldest)
    {
      return size() > CACHE_SIZE;
    }
  };

  @VisibleForTesting
  BikeWays(@NonNull Source source)
  {
    mSource = source;
  }

  /** The best way between two points, {@link Way#NONE} if there is none, or null if the maps can't tell. */
  @WorkerThread
  @Nullable
  Way get(double fromLat, double fromLon, double toLat, double toLon)
  {
    final StringBuilder name = new StringBuilder();
    // Five decimals are a meter.
    for (double number : new double[] {fromLat, fromLon, toLat, toLon})
      name.append(Math.round(number * 1e5)).append(',');
    final String key = name.toString();
    synchronized (mCache)
    {
      final Way known = mCache.get(key);
      if (known != null)
        return known;
    }
    final double[] found = mSource.find(fromLat, fromLon, toLat, toLon);
    // A map that is missing now may be there the next time.
    if (found == null)
      return null;
    final Way way =
        found.length < 5 ? Way.NONE : new Way((int) Math.round(found[0]), Arrays.copyOfRange(found, 1, found.length));
    synchronized (mCache)
    {
      mCache.put(key, way);
    }
    return way;
  }

  /** The way between two points as a leg, or null if there is none or if it is too far. */
  @WorkerThread
  @Nullable
  GtiLeg ride(double fromLat, double fromLon, @NonNull TransitSource.Destination to, long leaveMillis)
  {
    if (HvvDepartures.distanceMeters(fromLat, fromLon, to.mLat, to.mLon) > MAX_RIDE_M)
      return null;
    final Way way = get(fromLat, fromLon, to.mLat, to.mLon);
    return way == null || !way.exists() ? null : leg(way, to.mName, leaveMillis);
  }

  @NonNull
  static GtiLeg leg(@NonNull Way way, @Nullable String toName, long leaveMillis)
  {
    return new GtiLeg(LEG_TYPE, null, null, null, toName, null, leaveMillis, leaveMillis + way.mSeconds * 1000L, 0, 0,
                      false, way.mPoints, 0);
  }

  /** The way between two points for {@link HvvPlanner}, which asks for a time to leave at or to be there by. */
  @WorkerThread
  @NonNull
  List<GtiRoute> find(@NonNull TransitSource.Start from, @NonNull TransitSource.Destination to,
                      @NonNull TransitSource.Options options, long now)
  {
    final long time = options.mTimeMillis != 0 ? options.mTimeMillis : now;
    final GtiLeg leg = ride(from.mLat, from.mLon, to, time);
    if (leg == null)
      return Collections.emptyList();
    final long early = options.mArriveBy ? leg.getArrivalMillis() - leg.getDepartureMillis() : 0;
    return Collections.singletonList(asRoute(leg.shiftedBy(-early)));
  }

  /** Finds ways from anywhere to where a ride leads, for somebody who has left its way. */
  @NonNull
  static HvvDetour.Finder finderTo(@NonNull GtiLeg ride)
  {
    final double[] path = ride.getPath();
    final int n = path.length;
    return (lat, lon, closed) ->
    {
      final double[] found = HvvBikes.nativeFind(lat, lon, path[n - 2], path[n - 1], closed);
      return found == null || found.length < 5 ? null : Arrays.copyOfRange(found, 1, found.length);
    };
  }

  @NonNull
  static GtiRoute asRoute(@NonNull GtiLeg leg)
  {
    return new GtiRoute(Collections.singletonList(leg), -1);
  }

  /** About how long a ride takes for which nobody has looked at the streets yet. */
  static int estimate(double meters)
  {
    return (int) Math.round(meters / getLinePace());
  }

  /** How fast the user gets along in a straight line, in meters per second. */
  private static double getLinePace()
  {
    return USUAL_MPS * HvvBikePace.get() / DETOUR;
  }

  /**
   * The rides to stations or from them for {@link OfflineWalks}.
   *
   * @param extra how many seconds pass between the ride and the platform.
   * @param dislike how much longer a ride counts than it takes, so that the user isn't sent far for a minute less.
   */
  @NonNull
  OfflineWalks.Finder asFinder(int extra, double dislike)
  {
    return new OfflineWalks.Finder() {
      private final Map<double[], Integer> mSeconds = new IdentityHashMap<>();

      @WorkerThread
      @Nullable
      @Override
      public double[] find(double fromLat, double fromLon, double toLat, double toLon)
      {
        final Way way = get(fromLat, fromLon, toLat, toLon);
        if (way == null)
          return null;
        mSeconds.put(way.mPoints, way.mSeconds);
        return way.mPoints;
      }

      @Override
      public int secondsOf(@NonNull double[] way)
      {
        final Integer seconds = mSeconds.get(way);
        return seconds == null ? OfflineWalks.NO_WAY : (int) (seconds * dislike) + extra;
      }

      @Override
      public double getPace()
      {
        return getLinePace() * DETOUR / dislike;
      }
    };
  }

  /** Forgets the ways found last, since they may be blocked by now, or take another time. */
  void forget()
  {
    synchronized (mCache)
    {
      mCache.clear();
    }
  }

  static boolean isRide(@NonNull GtiLeg leg)
  {
    return LEG_TYPE.equals(leg.getType());
  }
}
