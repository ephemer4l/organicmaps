package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The walks from one station to another that are too long for the timetable's footpaths. With them, a connection can
 * leave a train where the next line runs a few streets away, which often saves a change.
 *
 * <p>How long they are is estimated from the straight line. Once a search uses one, its way is looked up, and what that
 * tells counts for all the platforms of the two stations. Each search has walks of its own.
 */
final class StationWalks
{
  /** Nobody walks further than this from one station to another, in meters along the way. */
  static final double MAX_M = OfflineSource.MAX_TO_STOP_M;
  /** How far apart in a straight line such stations are, in meters. */
  static final double REACH_M = MAX_M / HvvTrip.DETOUR;
  /** Up to this distance the timetable has the footpaths, unless there is none. */
  static final double NEAR_M = 300;
  static final int NO_WAY = 1 << 28;
  /** Getting out of one station and to the right platform of the other takes this long. */
  private static final int EXTRA_S = 90;
  /** Nobody walks as fast as planned all the time. */
  private static final double RESERVE = 0.1;
  /** A walk that takes this many seconds more or less than thought doesn't change what a search finds. */
  private static final int SAME_WALK_S = 20;
  private static final int MAX_LOOKUPS = 16;

  @NonNull
  private final OfflineTimetable mTable;
  @NonNull
  private final OfflineWalks.Finder mFinder;
  @NonNull
  private final StopGrid mGrid;
  private final double mPace;
  /** The ways looked up so far by their stops. An empty one stands for a straight line. */
  private final Map<Long, double[]> mWays = new HashMap<>();
  /**
   * How much longer than the straight line the way between two stations is, as far as it was looked up. It is infinite
   * if there is none.
   */
  private final Map<Long, Double> mDetours = new HashMap<>();
  /** The stations with a way that was looked up. */
  private final BitSet mKnown = new BitSet();

  StationWalks(@NonNull OfflineTimetable table, @NonNull OfflineWalks.Finder finder)
  {
    mTable = table;
    mFinder = finder;
    mGrid = table.grid();
    mPace = finder.getPace();
  }

  /** The stops around one that somebody could walk to, or from. */
  @NonNull
  StopGrid.Around around(int stop)
  {
    return mGrid.around(stop);
  }

  /**
   * How many seconds after getting to a stop the user can be at another one, or before leaving it, or {@link #NO_WAY}.
   *
   * @param meters how far apart they are in a straight line.
   */
  int secondsBetween(int stop, int other, float meters)
  {
    final int station = mTable.mStopStation[stop];
    final int next = mTable.mStopStation[other];
    double detour = HvvTrip.DETOUR;
    if (mKnown.get(station) && mKnown.get(next))
    {
      final Double known = mDetours.get(pairOf(station, next));
      detour = known == null ? detour : known;
    }
    final double way = meters * detour;
    return way > MAX_M ? NO_WAY : EXTRA_S + (int) Math.round(way / mPace * (1 + RESERVE));
  }

  /** How many seconds the walk itself takes. */
  int walkSeconds(int from, int to)
  {
    return (int) Math.round(new HvvGeo.Path(way(from, to)).length()
                            / mPace *(isLookedUp(from, to) ? 1 : HvvTrip.DETOUR));
  }

  private boolean isLookedUp(int from, int to)
  {
    final double[] way = mWays.get(pairOf(from, to));
    return way != null && way.length >= 4;
  }

  /** The way from one stop to another, or the straight line if no other is known. */
  @NonNull
  double[] way(int from, int to)
  {
    final double[] way = mWays.get(pairOf(from, to));
    if (way != null && way.length >= 4)
      return way;
    return new double[] {mTable.stopLat(from), mTable.stopLon(from), mTable.stopLat(to), mTable.stopLon(to)};
  }

  /**
   * Looks up the ways of the walks in a connection unless that has been done.
   *
   * @return whether one takes another time than thought, so that a search has to be done again.
   */
  @WorkerThread
  boolean look(@NonNull List<OfflineRouter.Part> parts)
  {
    boolean isOther = false;
    for (OfflineRouter.Part part : parts)
      isOther |= part.mKind == OfflineRouter.Part.WALK && look(part.mFrom, part.mTo);
    return isOther;
  }

  @WorkerThread
  boolean look(int from, int to)
  {
    final long pair = pairOf(from, to);
    if (mWays.containsKey(pair) || mWays.size() >= MAX_LOOKUPS)
      return false;
    final double[] line = way(from, to);
    final double[] way = mFinder.find(line[0], line[1], line[2], line[3]);
    mWays.put(pair, way == null ? new double[0] : way);
    // Without the map, the estimate stays.
    if (way == null)
      return false;
    final float meters = (float) HvvDepartures.distanceMeters(line[0], line[1], line[2], line[3]);
    final int before = secondsBetween(from, to, meters);
    final int station = mTable.mStopStation[from];
    final int next = mTable.mStopStation[to];
    final double detour =
        way.length < 4 ? Double.POSITIVE_INFINITY : Math.max(1, new HvvGeo.Path(way).length() / Math.max(1, meters));
    mDetours.put(pairOf(station, next), detour);
    mDetours.put(pairOf(next, station), detour);
    mKnown.set(station);
    mKnown.set(next);
    return Math.abs(secondsBetween(from, to, meters) - before) > SAME_WALK_S;
  }

  private static long pairOf(int from, int to)
  {
    return (long) from << 32 | to;
  }
}
