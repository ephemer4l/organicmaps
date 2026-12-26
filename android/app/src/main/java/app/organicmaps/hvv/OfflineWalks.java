package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.hvv.HvvWalks;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The walks between a point and the stops around it. The timetable only knows how far away the stops lie in a straight
 * line, and a river or a railway in between makes for a long way round. Finding all the real ways would take too long.
 * So a search begins with estimates, the walks of what it finds are looked up, and it is done again if one of them
 * takes another time than estimated.
 */
final class OfflineWalks
{
  /** Finds the way between two points, on foot unless it says otherwise. */
  interface Finder
  {
    /**
     * @return latitude and longitude pairs along the way, an empty array if there is no way, or null if that can't be
     *     told.
     */
    @WorkerThread
    @Nullable
    double[] find(double fromLat, double fromLon, double toLat, double toLon);

    /** How many seconds a way takes that this has found. */
    default int secondsOf(@NonNull double[] way)
    {
      return OfflineWalks.secondsOf(way);
    }

    /** How fast the user gets along these ways, in meters per second. */
    default double getPace()
    {
      return HvvPace.get();
    }
  }

  /** Tells nothing, so the estimates stay. */
  static final Finder NONE = (fromLat, fromLon, toLat, toLon) -> null;
  /** Finds the way on the downloaded maps. */
  static final Finder MAPS = (fromLat, fromLon, toLat, toLon)
      -> findOnMaps(new double[] {fromLat, fromLon, 0}, new double[] {toLat, toLon, 0});

  /** A walk that takes this many seconds more or less than estimated doesn't change what a search finds. */
  private static final int SAME_WALK_S = 20;
  /** Stops this close to one whose walk is known have a similar walk. */
  private static final double NEIGHBOUR_M = 600;
  /** Without a way on the map, a stop this close is taken to be there all the same. */
  private static final double NEXT_DOOR_M = 150;
  private static final int MAX_LOOKUPS = 12;
  private static final int CACHE_SIZE = 100;
  static final int NO_WAY = Integer.MAX_VALUE;

  /** The ways found last. Searches for the same place come one after another. */
  private static final Map<String, double[]> sCache = new LinkedHashMap<String, double[]>(CACHE_SIZE, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, double[]> eldest)
    {
      return size() > CACHE_SIZE;
    }
  };

  @NonNull
  private final OfflineTimetable mTable;
  @NonNull
  private final Finder mFinder;
  private final double mLat;
  private final double mLon;
  /** Whether the walks lead from the point to the stops. Otherwise they come from the stops to it. */
  private final boolean mOutwards;
  @NonNull
  private final int[] mStops;
  @NonNull
  private final int[] mSeconds;
  /** The ways looked up so far by their stops, or an empty one where the straight line has to do. */
  private final Map<Integer, double[]> mWays = new HashMap<>();

  /** A walk between two points: how long it takes, or {@link #NO_WAY}, and where it leads. */
  static final class Walk
  {
    final int mSeconds;
    @NonNull
    final double[] mWay;

    Walk(int seconds, @NonNull double[] way)
    {
      mSeconds = seconds;
      mWay = way;
    }
  }

  /** The walk between two points, estimated from the straight line if the finder can't tell. */
  @WorkerThread
  @NonNull
  static Walk between(@NonNull Finder finder, double fromLat, double fromLon, double toLat, double toLon)
  {
    final double meters = HvvDepartures.distanceMeters(fromLat, fromLon, toLat, toLon);
    final double[] way = finder.find(fromLat, fromLon, toLat, toLon);
    if (way != null && way.length >= 4)
      return new Walk(secondsOf(way), way);
    final int seconds = way != null && meters > NEXT_DOOR_M ? NO_WAY : OfflineSource.walkSeconds(meters);
    return new Walk(seconds, new double[] {fromLat, fromLon, toLat, toLon});
  }

  /**
   * @param estimate the stops around the point, with the seconds that the walk to each takes in a straight line.
   * @param outwards whether the walks lead from the point to the stops.
   */
  OfflineWalks(@NonNull OfflineTimetable table, @NonNull Finder finder, double lat, double lon,
               @NonNull OfflineRouter.Ends estimate, boolean outwards)
  {
    mTable = table;
    mFinder = finder;
    mLat = lat;
    mLon = lon;
    mOutwards = outwards;
    mStops = estimate.mStops;
    mSeconds = estimate.mSeconds.clone();
  }

  /** The stops that can be walked to, with the seconds that takes as far as it is known. */
  @NonNull
  OfflineRouter.Ends ends()
  {
    final int[] stops = new int[mStops.length];
    final int[] seconds = new int[mStops.length];
    int count = 0;
    for (int i = 0; i < mStops.length; i++)
    {
      if (mSeconds[i] == NO_WAY)
        continue;
      stops[count] = mStops[i];
      seconds[count++] = mSeconds[i];
    }
    return new OfflineRouter.Ends(Arrays.copyOf(stops, count), Arrays.copyOf(seconds, count));
  }

  /**
   * Looks up the walk of a stop unless that has been done.
   *
   * @return whether the walk takes another time than thought, so that a search has to be done again.
   */
  @WorkerThread
  boolean look(int stop)
  {
    final int index = indexOf(stop);
    // Right at the stop, there is nothing to walk.
    if (index < 0 || mSeconds[index] == 0 || mWays.containsKey(stop) || mWays.size() >= MAX_LOOKUPS)
      return false;
    final double lat = mTable.stopLat(stop);
    final double lon = mTable.stopLon(stop);
    final double[] way = mOutwards ? mFinder.find(mLat, mLon, lat, lon) : mFinder.find(lat, lon, mLat, mLon);
    mWays.put(stop, way == null ? new double[0] : way);
    if (way == null)
      return false;
    if (way.length < 4)
    {
      if (HvvDepartures.distanceMeters(mLat, mLon, lat, lon) <= NEXT_DOOR_M)
        return false;
      mSeconds[index] = NO_WAY;
      return true;
    }
    final int before = mSeconds[index];
    mSeconds[index] = mFinder.secondsOf(way);
    // From one stop to the next it is only so far, and that bounds the walks of the others. A way through a city is
    // about half as long again as the straight line, which is a bit more than the estimates reckon with.
    for (int i = 0; i < mStops.length; i++)
    {
      if (mSeconds[i] == NO_WAY || mWays.containsKey(mStops[i]))
        continue;
      final double apart = HvvDepartures.distanceMeters(lat, lon, mTable.stopLat(mStops[i]), mTable.stopLon(mStops[i]));
      if (apart > NEIGHBOUR_M)
        continue;
      final int between = (int) (apart * 1.5 / mFinder.getPace());
      mSeconds[i] = Math.max(mSeconds[index] - between, Math.min(mSeconds[index] + between, mSeconds[i]));
    }
    return Math.abs(mSeconds[index] - before) > SAME_WALK_S;
  }

  /** The way between the point and a stop, or the straight line if no other is known. */
  @NonNull
  double[] way(int stop)
  {
    final double[] way = mWays.get(stop);
    if (way != null && way.length >= 4)
      return way;
    final double lat = mTable.stopLat(stop);
    final double lon = mTable.stopLon(stop);
    return mOutwards ? new double[] {mLat, mLon, lat, lon} : new double[] {lat, lon, mLat, mLon};
  }

  /** How long a way takes at the user's pace. */
  static int secondsOf(@NonNull double[] way)
  {
    return (int) Math.round(new HvvGeo.Path(way).length() / HvvPace.get());
  }

  private int indexOf(int stop)
  {
    for (int i = 0; i < mStops.length; i++)
    {
      if (mStops[i] == stop)
        return i;
    }
    return -1;
  }

  /** Forgets the ways found last, since they may be blocked by now, or open again. */
  static void forgetWays()
  {
    synchronized (sCache)
    {
      sCache.clear();
    }
  }

  /**
   * Finds the best way from one of some places to one of some others, as {@link HvvWalks#nativeFind} takes them. The
   * ways found last are kept.
   */
  @WorkerThread
  @Nullable
  static double[] findOnMaps(@NonNull double[] from, @NonNull double[] to)
  {
    final StringBuilder name = new StringBuilder();
    for (double[] places : new double[][] {from, to})
    {
      // Five decimals are a meter.
      for (double number : places)
        name.append(Math.round(number * 1e5)).append(',');
      name.append(';');
    }
    final String key = name.toString();
    synchronized (sCache)
    {
      final double[] known = sCache.get(key);
      if (known != null)
        return known;
    }
    final double[] way = HvvWalks.nativeFind(from, to, null);
    // A map that is missing now may be there the next time.
    if (way != null)
    {
      synchronized (sCache)
      {
        sCache.put(key, way);
      }
    }
    return way;
  }
}
