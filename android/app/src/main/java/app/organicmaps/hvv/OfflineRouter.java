package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Plans connections on the offline timetable with RAPTOR. A search goes round by round. The first round reaches every
 * stop that one ride from the stops near the start gets to, the next one every stop that a change and a second ride
 * get to, and so on. A round keeps a stop only where it gets there earlier than any round before.
 *
 * <p>A search forward finds the earliest arrival from a time on. A connection shouldn't have the user wait at a stop
 * for nothing, so the same search then goes backward from that arrival and finds the latest departure that still
 * makes it. Arriving by a time goes the other way round.
 *
 * <p>Where it makes for a better connection, the user walks from one station to another between two rides. A second
 * search with such walks follows each one without them, and it only looks for what is better than that.
 *
 * <p>A change costs more than the time it takes. What a round can arrive at has to make up for that, and as soon as it
 * can't anymore, the search is over.
 *
 * <p>Times count in seconds from the base of a {@link OfflineTimetable.DayView}.
 */
final class OfflineRouter
{
  /** Rides in one connection at most. */
  static final int MAX_RIDES = 8;
  /** Changing at the same stop takes this long. */
  static final int CHANGE_S = 60;
  /** A change counts as this much travel time, as it does for {@link GtiRoute}. */
  static final int CHANGE_COST_S = (int) (GtiRoute.CHANGE_COST_MS / 1000);
  /** A connection that is faster but has more changes is told too if it isn't worse than the best one by more. */
  private static final int WORSE_S = 15 * 60;
  /** How many searches there are at most for each connection that is wanted. */
  private static final int MAX_SEARCHES = 3;
  /** A search looks this far past its time. */
  static final int HORIZON_S = 8 * 60 * 60;

  /** What the vehicles of a pattern do with bicycles. Some trains take them, but not at the closed hours. */
  private static final byte NO_BIKES = 0;
  private static final byte BIKES = 1;
  private static final byte BIKES_SOMETIMES = 2;

  private static final int INF = Integer.MAX_VALUE;
  private static final int NEG = Integer.MIN_VALUE;

  /** The stops near one end of a connection, and how many seconds walking between them and that end takes. */
  static final class Ends
  {
    final int[] mStops;
    final int[] mSeconds;

    Ends(@NonNull int[] stops, @NonNull int[] seconds)
    {
      mStops = stops;
      mSeconds = seconds;
    }
  }

  /** One step of a connection. */
  static final class Part
  {
    static final int ACCESS = 0;
    static final int RIDE = 1;
    /** A footpath of the timetable. */
    static final int FOOT = 2;
    static final int EGRESS = 3;
    /** A walk to another station, see {@link StationWalks}. */
    static final int WALK = 4;

    final int mKind;
    /** The stop that a ride or a walk starts at, or the stop that the walk to the destination leaves. */
    final int mFrom;
    /** The stop that a ride or a walk ends at, or the stop that the walk from the start goes to. */
    final int mTo;
    final int mPattern;
    /** The trip of a ride, as its index in the day view. */
    final int mInstance;
    final int mBoard;
    final int mAlight;
    /** How long a walk takes. */
    final int mSeconds;

    Part(int kind, int from, int to, int pattern, int instance, int board, int alight, int seconds)
    {
      mKind = kind;
      mFrom = from;
      mTo = to;
      mPattern = pattern;
      mInstance = instance;
      mBoard = board;
      mAlight = alight;
      mSeconds = seconds;
    }
  }

  /** A connection: when it leaves the start, when it gets to the destination, and its steps in order. */
  static final class Journey
  {
    final int mDeparture;
    final int mArrival;
    @NonNull
    final List<Part> mParts;

    Journey(int departure, int arrival, @NonNull List<Part> parts)
    {
      mDeparture = departure;
      mArrival = arrival;
      mParts = parts;
    }

    int countRides()
    {
      int rides = 0;
      for (Part part : mParts)
        rides += part.mKind == Part.RIDE ? 1 : 0;
      return rides;
    }

    /** Whether it has a walk from one station to another. */
    private boolean hasWalk()
    {
      for (Part part : mParts)
      {
        if (part.mKind == Part.WALK)
          return true;
      }
      return false;
    }

    /** What its changes and the walks between stations cost besides their time, in seconds. */
    private int getCost()
    {
      double cost = (countRides() - 1) * CHANGE_COST_S;
      for (Part part : mParts)
        cost += part.mKind == Part.WALK ? part.mSeconds * GtiRoute.WALK_COST : 0;
      return (int) cost;
    }

    private boolean isBeatenBy(@NonNull Journey other)
    {
      return GtiRoute.isBeaten(mDeparture, mArrival, getCost(), other.mDeparture, other.mArrival, other.getCost());
    }
  }

  @NonNull
  private final OfflineTimetable mTable;
  @NonNull
  private final OfflineTimetable.DayView mView;
  private final int mStops;

  // The labels of each round and stop. One is the time a ride gets there, with what the ride was and whether it was
  // boarded after a footpath. The other is the time a footpath from another stop gets there, and that stop. In round 0
  // the second one is the walk from the start, with its seconds in place of the stop. A backward search keeps the
  // latest times instead: when a ride leaves, and when to set off on a footpath to it.
  private final int[][] mRide;
  private final int[][] mRidePattern;
  private final int[][] mRideInstance;
  private final int[][] mRideBoard;
  private final int[][] mRideAlight;
  private final boolean[][] mRideViaFoot;
  private final int[][] mFoot;
  private final int[][] mFootOther;
  // The best label of each kind at a stop over all rounds so far. Footpaths go on from rides alone, so a ride label
  // can be beaten only by an earlier ride. A footpath label is beaten by an earlier footpath, and by a ride that leaves
  // time to change after it. Going backward, the latest labels are the best.
  private final int[] mBestRide;
  private final int[] mBestFoot;
  private final boolean[] mMarked;
  private final boolean[] mMarkedNext;
  private final int[] mFirstPosition;
  private final int[] mPatternQueue;
  /** The walks from one station to another, or null if nobody walks that far between two rides. */
  @Nullable
  private StationWalks mWalks;
  /** The trips of the day view that can't be taken, or null if all can. */
  @Nullable
  private BitSet mSkipped;
  /** The patterns of the lines that the user doesn't want to take, or null if they take any. */
  @Nullable
  private BitSet mUnwanted;
  /** For each pattern whether it takes bicycles, or null if the user has none with them. */
  @Nullable
  private byte[] mBikes;
  /** The hours at which the trains in the city take no bicycles, each with its start and its end. */
  private int[][] mClosed = new int[0][];

  OfflineRouter(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view)
  {
    mTable = table;
    mView = view;
    mStops = table.stopCount();
    final int rounds = MAX_RIDES + 1;
    mRide = new int[rounds][mStops];
    mRidePattern = new int[rounds][mStops];
    mRideInstance = new int[rounds][mStops];
    mRideBoard = new int[rounds][mStops];
    mRideAlight = new int[rounds][mStops];
    mRideViaFoot = new boolean[rounds][mStops];
    mFoot = new int[rounds][mStops];
    mFootOther = new int[rounds][mStops];
    mBestRide = new int[mStops];
    mBestFoot = new int[mStops];
    mMarked = new boolean[mStops];
    mMarkedNext = new boolean[mStops];
    mFirstPosition = new int[table.patternCount()];
    mPatternQueue = new int[table.patternCount()];
  }

  /** Leaves out a trip of the day view, because it is canceled or out of reach. */
  void skip(int instance)
  {
    if (mSkipped == null)
      mSkipped = new BitSet();
    mSkipped.set(instance);
  }

  /** Leaves out a whole line. */
  void skipLine(@NonNull String line)
  {
    if (mUnwanted == null)
      mUnwanted = new BitSet();
    for (int p = 0; p < mTable.patternCount(); p++)
    {
      if (OfflineRide.isSameLine(line, OfflineSource.lineName(mTable, mTable.mPatternRoute[p])))
        mUnwanted.set(p);
    }
  }

  /** Whether the user can't take any trip of a pattern. */
  private boolean isOut(int pattern)
  {
    return (mBikes != null && mBikes[pattern] == NO_BIKES) || (mUnwanted != null && mUnwanted.get(pattern));
  }

  /** The user may walk to another station between two rides where that makes for a better connection. */
  void walkBetweenStations(@NonNull StationWalks walks)
  {
    mWalks = walks;
  }

  /** The user has their bicycle with them, so that only what takes it along counts. See {@link BikeRules}. */
  void takeBike()
  {
    mBikes = new byte[mTable.patternCount()];
    for (int p = 0; p < mBikes.length; p++)
    {
      final int route = mTable.mPatternRoute[p];
      final String type = OfflineSource.simpleType(mTable.mRouteType[route]);
      final String line = OfflineSource.lineName(mTable, route);
      if (BikeRules.takesBikes(type, line))
        mBikes[p] = BikeRules.hasClosedHours(type, line) ? BIKES_SOMETIMES : BIKES;
    }
    final List<int[]> closed = new ArrayList<>();
    for (int day = mView.mDay - 1; day <= mView.mDay + 2; day++)
    {
      for (long[] times : BikeRules.getClosedTimes(day))
        closed.add(new int[] {(int) (times[0] - mView.mBase), (int) (times[1] - mView.mBase)});
    }
    mClosed = closed.toArray(new int[0][]);
  }

  /** The closed hours of a pattern that a time falls into, or null. */
  @Nullable
  private int[] getClosed(int pattern, int time)
  {
    if (mBikes == null || mBikes[pattern] != BIKES_SOMETIMES)
      return null;
    for (int[] hours : mClosed)
    {
      if (time >= hours[0] && time < hours[1])
        return hours;
    }
    return null;
  }

  /** Whether a bicycle has to be off a train by a time. */
  private boolean isTooLateForBike(int pattern, int time)
  {
    final int[] closed = getClosed(pattern, time);
    return closed != null && time > closed[0] + BikeRules.GRACE_S;
  }

  /** The first trip that leaves a position at a time or later and that the user can get on, or -1. */
  private int firstToTake(int pattern, int position, int time, int first, int end)
  {
    int instance = firstLeaving(position, time, first, end);
    while (instance >= 0)
    {
      final int[] closed = getClosed(pattern, mTable.departure(mView, instance, position));
      if (closed == null)
        break;
      instance = firstLeaving(position, closed[1], first, end);
    }
    return instance;
  }

  /** The last trip that gets to a position at a time or earlier and that the user can be on until then, or -1. */
  private int lastToTake(int pattern, int position, int time, int first, int end)
  {
    int instance = lastArriving(position, time, first, end);
    while (instance >= 0 && isTooLateForBike(pattern, mTable.arrival(mView, instance, position)))
    {
      final int[] closed = getClosed(pattern, mTable.arrival(mView, instance, position));
      instance = closed == null ? -1 : lastArriving(position, closed[0] + BikeRules.GRACE_S, first, end);
    }
    return instance;
  }

  /**
   * The best connections that leave from a time on, in the order they leave. Each arrives as early as it can for its
   * departure and its number of rides, and leaves as late as it can for its arrival.
   *
   * @param maxSeconds how long a connection takes at most.
   */
  @NonNull
  List<Journey> leavingAt(@NonNull Ends start, @NonNull Ends destination, int time, int count, int maxSeconds)
  {
    List<Journey> journeys = new ArrayList<>();
    int cursor = time;
    for (int i = 0; cursor != INF && isGoingOn(i, count, journeys); i++)
    {
      // The next search begins after the first of these that leaves, so that it doesn't miss any.
      int next = INF;
      for (Journey first : firstAfter(start, destination, cursor))
      {
        final List<Journey> later =
            backward(start, destination, first.mArrival, first.mDeparture, first.countRides(), 0, NEG, first.hasWalk());
        final Journey journey = later.isEmpty() ? first : later.get(0);
        if (journey.mArrival - journey.mDeparture <= maxSeconds)
          journeys.add(journey);
        next = Math.min(next, journey.mDeparture + 60);
      }
      journeys = GtiRoute.withoutBeaten(journeys, Journey::isBeatenBy);
      cursor = next;
    }
    return pickBest(journeys, count, (a, b) -> Integer.compare(weighedArrival(a), weighedArrival(b)));
  }

  /**
   * The best connections that arrive by a time, in the order they leave. Each leaves as late as it can for its arrival
   * and its number of rides, and arrives as early as it can for its departure.
   *
   * @param maxSeconds how long a connection takes at most.
   */
  @NonNull
  List<Journey> arrivingBy(@NonNull Ends start, @NonNull Ends destination, int time, int count, int maxSeconds)
  {
    List<Journey> journeys = new ArrayList<>();
    int cursor = time;
    for (int i = 0; cursor != NEG && isGoingOn(i, count, journeys); i++)
    {
      int next = NEG;
      for (Journey last : lastBefore(start, destination, cursor))
      {
        final List<Journey> earlier =
            forward(start, destination, last.mDeparture, last.mArrival, last.countRides(), 0, INF, last.hasWalk());
        final Journey journey = earlier.isEmpty() ? last : earlier.get(0);
        if (journey.mArrival - journey.mDeparture <= maxSeconds)
          journeys.add(journey);
        next = Math.max(next, journey.mArrival - 60);
      }
      journeys = GtiRoute.withoutBeaten(journeys, Journey::isBeatenBy);
      cursor = next;
    }
    return pickBest(journeys, count, (a, b) -> Integer.compare(weighedDeparture(b), weighedDeparture(a)));
  }

  /**
   * The connections for leaving at a time. One with a walk from one station to another counts only if it is better than
   * all the others.
   */
  @NonNull
  private List<Journey> firstAfter(@NonNull Ends start, @NonNull Ends destination, int time)
  {
    final int limit = time + HORIZON_S;
    final List<Journey> found = forward(start, destination, time, limit, MAX_RIDES, WORSE_S, INF, false);
    if (mWalks == null)
      return found;
    int least = INF;
    for (Journey journey : found)
      least = Math.min(least, weighedArrival(journey));
    for (Journey journey : forward(start, destination, time, limit, MAX_RIDES, 0, least, true))
    {
      if (journey.hasWalk() && weighedArrival(journey) < least)
        found.add(journey);
    }
    return found;
  }

  /** The same for arriving by a time. */
  @NonNull
  private List<Journey> lastBefore(@NonNull Ends start, @NonNull Ends destination, int time)
  {
    final int limit = time - HORIZON_S;
    final List<Journey> found = backward(start, destination, time, limit, MAX_RIDES, WORSE_S, NEG, false);
    if (mWalks == null)
      return found;
    int most = NEG;
    for (Journey journey : found)
      most = Math.max(most, weighedDeparture(journey));
    for (Journey journey : backward(start, destination, time, limit, MAX_RIDES, 0, most, true))
    {
      if (journey.hasWalk() && weighedDeparture(journey) > most)
        found.add(journey);
    }
    return found;
  }

  /** Whether another search is worth it after some. Not each of them finds a connection that somebody would take. */
  private static boolean isGoingOn(int searches, int count, @NonNull List<Journey> found)
  {
    return searches < count || (searches < MAX_SEARCHES * count && found.size() < count);
  }

  @NonNull
  private static List<Journey> pickBest(@NonNull List<Journey> journeys, int count, @NonNull Comparator<Journey> order)
  {
    Collections.sort(journeys, order);
    final List<Journey> best = new ArrayList<>(journeys.subList(0, Math.min(count, journeys.size())));
    Collections.sort(best, (a, b) -> Integer.compare(a.mDeparture, b.mDeparture));
    return best;
  }

  private static int weighedArrival(@NonNull Journey journey)
  {
    return journey.mArrival + journey.getCost();
  }

  private static int weighedDeparture(@NonNull Journey journey)
  {
    return journey.mDeparture - journey.getCost();
  }

  /**
   * The best connection when leaving at a time. It arrives first, but each change has to save some time.
   *
   * @param limit the latest arrival that counts.
   * @return the connection, or null if none arrives by the limit.
   */
  @Nullable
  Journey forward(@NonNull Ends start, @NonNull Ends destination, int time, int limit)
  {
    final List<Journey> found = forward(start, destination, time, limit, MAX_RIDES, 0, INF, false);
    return found.isEmpty() ? null : found.get(0);
  }

  /** The same with walks from one station to another. */
  @Nullable
  Journey forwardWalking(@NonNull Ends start, @NonNull Ends destination, int time, int limit)
  {
    final List<Journey> found = forward(start, destination, time, limit, MAX_RIDES, 0, INF, true);
    return found.isEmpty() ? null : found.get(0);
  }

  /**
   * The connections that arrive first when leaving at a time: one for each number of rides, if it arrives earlier than
   * all with fewer.
   *
   * @param limit the latest arrival that counts.
   * @param maxRides how many rides a connection has at most.
   * @param worse how much worse than the best one a connection may be, with the cost of its changes.
   * @param known the arrival of the best one that is known already, with the cost of its changes.
   * @param walks whether the user may walk from one station to another.
   * @return the connections, the best one first.
   */
  @NonNull
  private List<Journey> forward(@NonNull Ends start, @NonNull Ends destination, int time, int limit, int maxRides,
                                int worse, int known, boolean walks)
  {
    reset(INF);
    final int[] egress = new int[mStops];
    Arrays.fill(egress, -1);
    for (int i = 0; i < destination.mStops.length; i++)
      egress[destination.mStops[i]] = destination.mSeconds[i];
    // Nothing that gets anywhere after this can arrive in time.
    int target = limit == INF ? INF : limit + 1;

    // The walks from the start are the footpath labels of round 0.
    for (int i = 0; i < start.mStops.length; i++)
    {
      final int s = start.mStops[i];
      final int t = time + start.mSeconds[i];
      if (t < mFoot[0][s] && t < target)
      {
        mFoot[0][s] = t;
        mFootOther[0][s] = start.mSeconds[i];
        mBestFoot[s] = t;
        mMarked[s] = true;
      }
    }

    // The best arrival of each round, and the stop that the walk to the destination begins at.
    final int[] roundArrival = new int[MAX_RIDES + 1];
    final int[] roundStop = new int[MAX_RIDES + 1];
    Arrays.fill(roundArrival, INF);
    // The least that an arrival comes to with the cost of its changes. The more of them there are, the earlier a
    // connection has to arrive to count.
    int least = known;
    for (int k = 1; k <= maxRides; k++)
    {
      final int cost = (k - 1) * CHANGE_COST_S;
      if (least != INF)
        target = Math.min(target, least + worse - cost + 1);
      final int queued = queuePatterns(true);
      if (queued == 0)
        break;
      Arrays.fill(mMarkedNext, false);
      for (int q = 0; q < queued; q++)
      {
        final int p = mPatternQueue[q];
        if (isOut(p))
          continue;
        final int length = mTable.patternLength(p);
        final int first = mView.mPatternStart[p];
        final int end = mView.mPatternStart[p + 1];
        int instance = -1;
        int board = -1;
        boolean viaFoot = false;
        for (int i = mFirstPosition[p]; i < length; i++)
        {
          final int s = mTable.patternStop(p, i);
          final int flags = mTable.patternFlags(p, i);
          if (instance >= 0 && isTooLateForBike(p, mTable.arrival(mView, instance, i)))
            instance = -1;
          if (instance >= 0 && (flags & OfflineTimetable.NO_DROP_OFF) == 0)
          {
            final int arrival = mTable.arrival(mView, instance, i);
            if (arrival < mBestRide[s] && arrival < target)
            {
              mRide[k][s] = arrival;
              mRidePattern[k][s] = p;
              mRideInstance[k][s] = instance;
              mRideBoard[k][s] = board;
              mRideAlight[k][s] = i;
              mRideViaFoot[k][s] = viaFoot;
              mBestRide[s] = arrival;
              mMarkedNext[s] = true;
              // A connection of more rides only counts if it arrives earlier than all with fewer.
              if (egress[s] >= 0 && arrival + egress[s] < target)
              {
                roundArrival[k] = arrival + egress[s];
                roundStop[k] = s;
                least = Math.min(least, roundArrival[k] + cost);
                target = roundArrival[k];
              }
            }
          }
          if ((flags & OfflineTimetable.NO_PICKUP) != 0)
            continue;
          // When the round before has the user here: off a ride and ready for the next, or off a walk.
          final int afterRide = mRide[k - 1][s] == INF ? INF : mRide[k - 1][s] + CHANGE_S;
          final int afterFoot = mFoot[k - 1][s];
          final int ready = Math.min(afterRide, afterFoot);
          if (ready == INF)
            continue;
          // A trip caught here leaves no earlier than the one held, unless the one held has left already.
          if (instance >= 0 && mTable.departure(mView, instance, i) < ready)
            continue;
          final int earliest = firstToTake(p, i, ready, first, end);
          if (earliest < 0)
            continue;
          final int departure = mTable.departure(mView, earliest, i);
          if (instance < 0 || departure < mTable.departure(mView, instance, i))
          {
            instance = earliest;
            board = i;
            // Staying at the stop after a ride is less walking than coming on foot. It wins whenever it makes the trip.
            viaFoot = afterRide > departure;
          }
        }
      }
      // Footpaths from the stops that this round's rides got to. They don't lead on to more footpaths.
      for (int s = 0; s < mStops; s++)
      {
        if (!mMarkedNext[s] || mRide[k][s] == INF)
          continue;
        for (int f = mTable.mFootStart[s]; f < mTable.mFootStart[s + 1]; f++)
        {
          final int to = mTable.mFootTo[f];
          final int t = mRide[k][s] + mTable.footSeconds(f);
          final int afterRide = mBestRide[to] == INF ? INF : mBestRide[to] + CHANGE_S;
          if (t < mBestFoot[to] && t < afterRide && t < target)
          {
            mFoot[k][to] = t;
            mFootOther[k][to] = s;
            mBestFoot[to] = t;
            mMarkedNext[to] = true;
          }
        }
        if (mWalks == null || !walks)
          continue;
        final StopGrid.Around around = mWalks.around(s);
        for (int i = 0; i < around.mStops.length; i++)
        {
          final int to = around.mStops[i];
          final int walk = mWalks.secondsBetween(s, to, around.mMeters[i]);
          if (walk == StationWalks.NO_WAY)
            continue;
          final int t = mRide[k][s] + walk;
          final int afterRide = mBestRide[to] == INF ? INF : mBestRide[to] + CHANGE_S;
          if (t < mBestFoot[to] && t < afterRide && t < target)
          {
            mFoot[k][to] = t;
            mFootOther[k][to] = ~s;
            mBestFoot[to] = t;
            mMarkedNext[to] = true;
          }
        }
      }
      System.arraycopy(mMarkedNext, 0, mMarked, 0, mStops);
    }

    final List<Journey> journeys = new ArrayList<>();
    for (int k = 1; k <= maxRides; k++)
    {
      if (roundArrival[k] == INF || roundArrival[k] + (k - 1) * CHANGE_COST_S > least + worse)
        continue;
      journeys.add(forwardJourney(k, roundStop[k], egress[roundStop[k]]));
    }
    // Of two that are as good, the one with fewer changes stays in front.
    Collections.sort(journeys, (a, b) -> Integer.compare(weighedArrival(a), weighedArrival(b)));
    return journeys;
  }

  /**
   * The best connection that arrives by a time. It leaves last, but each change has to save some time.
   *
   * @param limit the earliest departure that counts.
   * @return the connection, or null if none leaves at the limit or later.
   */
  @Nullable
  Journey backward(@NonNull Ends start, @NonNull Ends destination, int time, int limit)
  {
    final List<Journey> found = backward(start, destination, time, limit, MAX_RIDES, 0, NEG, false);
    return found.isEmpty() ? null : found.get(0);
  }

  /**
   * The connections that leave last and still arrive by a time: one for each number of rides, if it leaves later than
   * all with fewer.
   *
   * @param limit the earliest departure that counts.
   * @param maxRides how many rides a connection has at most.
   * @param worse how much worse than the best one a connection may be, with the cost of its changes.
   * @param known the departure of the best one that is known already, with the cost of its changes.
   * @param walks whether the user may walk from one station to another.
   * @return the connections, the best one first.
   */
  @NonNull
  private List<Journey> backward(@NonNull Ends start, @NonNull Ends destination, int time, int limit, int maxRides,
                                 int worse, int known, boolean walks)
  {
    reset(NEG);
    final int[] access = new int[mStops];
    Arrays.fill(access, -1);
    for (int i = 0; i < start.mStops.length; i++)
      access[start.mStops[i]] = start.mSeconds[i];
    // Nothing that leaves anywhere before this can leave the start in time.
    int bound = limit == NEG ? NEG : limit - 1;

    // The walks to the destination are the footpath labels of round 0.
    for (int i = 0; i < destination.mStops.length; i++)
    {
      final int s = destination.mStops[i];
      final int t = time - destination.mSeconds[i];
      if (t > mFoot[0][s] && t > bound)
      {
        mFoot[0][s] = t;
        mFootOther[0][s] = destination.mSeconds[i];
        mBestFoot[s] = t;
        mMarked[s] = true;
      }
    }

    final int[] roundDeparture = new int[MAX_RIDES + 1];
    final int[] roundStop = new int[MAX_RIDES + 1];
    Arrays.fill(roundDeparture, NEG);
    // The most that a departure comes to with the cost of its changes.
    int most = known;
    for (int k = 1; k <= maxRides; k++)
    {
      final int cost = (k - 1) * CHANGE_COST_S;
      if (most != NEG)
        bound = Math.max(bound, most - worse + cost - 1);
      final int queued = queuePatterns(false);
      if (queued == 0)
        break;
      Arrays.fill(mMarkedNext, false);
      for (int q = 0; q < queued; q++)
      {
        final int p = mPatternQueue[q];
        if (isOut(p))
          continue;
        final int first = mView.mPatternStart[p];
        final int end = mView.mPatternStart[p + 1];
        int instance = -1;
        int alight = -1;
        boolean viaFoot = false;
        for (int i = mFirstPosition[p]; i >= 0; i--)
        {
          final int s = mTable.patternStop(p, i);
          final int flags = mTable.patternFlags(p, i);
          if (instance >= 0 && getClosed(p, mTable.departure(mView, instance, i)) != null)
            instance = -1;
          if (instance >= 0 && (flags & OfflineTimetable.NO_PICKUP) == 0)
          {
            final int departure = mTable.departure(mView, instance, i);
            if (departure > mBestRide[s] && departure > bound)
            {
              mRide[k][s] = departure;
              mRidePattern[k][s] = p;
              mRideInstance[k][s] = instance;
              mRideBoard[k][s] = i;
              mRideAlight[k][s] = alight;
              mRideViaFoot[k][s] = viaFoot;
              mBestRide[s] = departure;
              mMarkedNext[s] = true;
              // A connection of more rides only counts if it leaves later than all with fewer.
              if (access[s] >= 0 && departure - access[s] > bound)
              {
                roundDeparture[k] = departure - access[s];
                roundStop[k] = s;
                most = Math.max(most, roundDeparture[k] - cost);
                bound = roundDeparture[k];
              }
            }
          }
          if ((flags & OfflineTimetable.NO_DROP_OFF) != 0)
            continue;
          // The latest the user may be here for the round before: getting on its ride after a change, or setting off.
          final int beforeRide = mRide[k - 1][s] == NEG ? NEG : mRide[k - 1][s] - CHANGE_S;
          final int beforeFoot = mFoot[k - 1][s];
          final int ready = Math.max(beforeRide, beforeFoot);
          if (ready == NEG)
            continue;
          // A trip left here arrives no later than the one held, unless the one held arrives too late.
          if (instance >= 0 && mTable.arrival(mView, instance, i) > ready)
            continue;
          final int latest = lastToTake(p, i, ready, first, end);
          if (latest < 0)
            continue;
          final int arrival = mTable.arrival(mView, latest, i);
          if (instance < 0 || arrival > mTable.arrival(mView, instance, i))
          {
            instance = latest;
            alight = i;
            // As going forward, staying at the stop for the next ride wins over a footpath whenever it works.
            viaFoot = beforeRide < arrival;
          }
        }
      }
      // Footpaths to the stops where this round's rides leave from.
      for (int s = 0; s < mStops; s++)
      {
        if (!mMarkedNext[s] || mRide[k][s] == NEG)
          continue;
        for (int f = mTable.mFootInStart[s]; f < mTable.mFootInStart[s + 1]; f++)
        {
          final int from = mTable.mFootInFrom[f];
          final int t = mRide[k][s] - mTable.footInSeconds(f);
          final int beforeRide = mBestRide[from] == NEG ? NEG : mBestRide[from] - CHANGE_S;
          if (t > mBestFoot[from] && t > beforeRide && t > bound)
          {
            mFoot[k][from] = t;
            mFootOther[k][from] = s;
            mBestFoot[from] = t;
            mMarkedNext[from] = true;
          }
        }
        if (mWalks == null || !walks)
          continue;
        final StopGrid.Around around = mWalks.around(s);
        for (int i = 0; i < around.mStops.length; i++)
        {
          final int from = around.mStops[i];
          final int walk = mWalks.secondsBetween(s, from, around.mMeters[i]);
          if (walk == StationWalks.NO_WAY)
            continue;
          final int t = mRide[k][s] - walk;
          final int beforeRide = mBestRide[from] == NEG ? NEG : mBestRide[from] - CHANGE_S;
          if (t > mBestFoot[from] && t > beforeRide && t > bound)
          {
            mFoot[k][from] = t;
            mFootOther[k][from] = ~s;
            mBestFoot[from] = t;
            mMarkedNext[from] = true;
          }
        }
      }
      System.arraycopy(mMarkedNext, 0, mMarked, 0, mStops);
    }

    final List<Journey> journeys = new ArrayList<>();
    for (int k = 1; k <= maxRides; k++)
    {
      if (roundDeparture[k] == NEG || roundDeparture[k] - (k - 1) * CHANGE_COST_S < most - worse)
        continue;
      journeys.add(backwardJourney(k, roundStop[k], access[roundStop[k]]));
    }
    Collections.sort(journeys, (a, b) -> Integer.compare(weighedDeparture(b), weighedDeparture(a)));
    return journeys;
  }

  private void reset(int empty)
  {
    for (int k = 0; k <= MAX_RIDES; k++)
    {
      Arrays.fill(mRide[k], empty);
      Arrays.fill(mFoot[k], empty);
    }
    Arrays.fill(mBestRide, empty);
    Arrays.fill(mBestFoot, empty);
    Arrays.fill(mMarked, false);
  }

  /**
   * Puts the patterns through the marked stops into the queue, each with the position to scan it from. That is the
   * first marked stop going forward and the last one going backward.
   *
   * @return how many patterns are queued.
   */
  private int queuePatterns(boolean forward)
  {
    int queued = 0;
    Arrays.fill(mFirstPosition, -1);
    for (int s = 0; s < mStops; s++)
    {
      if (!mMarked[s])
        continue;
      for (int at = mTable.mStopPatternStart[s]; at < mTable.mStopPatternStart[s + 1]; at++)
      {
        final int p = mTable.mStopPatterns[at];
        final int position = mTable.mStopPatternPos[at];
        if (mView.mPatternStart[p] == mView.mPatternStart[p + 1])
          continue;
        if (mFirstPosition[p] < 0)
        {
          mFirstPosition[p] = position;
          mPatternQueue[queued++] = p;
        }
        else if (forward ? position < mFirstPosition[p] : position > mFirstPosition[p])
          mFirstPosition[p] = position;
      }
    }
    return queued;
  }

  /**
   * The first trip of a pattern in the day view that leaves a position at a time or later, or -1. No trip of a
   * pattern overtakes another, so their times at each position are in order.
   */
  private int firstLeaving(int position, int time, int first, int end)
  {
    int lo = first;
    int hi = end;
    while (lo < hi)
    {
      final int mid = (lo + hi) >>> 1;
      if (mTable.departure(mView, mid, position) < time)
        lo = mid + 1;
      else
        hi = mid;
    }
    while (mSkipped != null && lo < end && mSkipped.get(lo))
      lo++;
    return lo < end ? lo : -1;
  }

  /** The last trip of a pattern in the day view that gets to a position at a time or earlier, or -1. */
  private int lastArriving(int position, int time, int first, int end)
  {
    int lo = first;
    int hi = end;
    while (lo < hi)
    {
      final int mid = (lo + hi) >>> 1;
      if (mTable.arrival(mView, mid, position) <= time)
        lo = mid + 1;
      else
        hi = mid;
    }
    while (mSkipped != null && lo > first && mSkipped.get(lo - 1))
      lo--;
    return lo > first ? lo - 1 : -1;
  }

  /** Follows the labels back from the stop where the walk to the destination begins. */
  @NonNull
  private Journey forwardJourney(int round, int stop, int egressSeconds)
  {
    final List<Part> parts = new ArrayList<>();
    parts.add(new Part(Part.EGRESS, stop, -1, -1, -1, -1, -1, egressSeconds));
    int k = round;
    int s = stop;
    boolean viaFoot = false;
    while (true)
    {
      if (k == 0)
      {
        parts.add(new Part(Part.ACCESS, -1, s, -1, -1, -1, -1, mFootOther[0][s]));
        break;
      }
      if (viaFoot)
      {
        final int other = mFootOther[k][s];
        final int from = other < 0 ? ~other : other;
        parts.add(footPart(other < 0, from, s, mFoot[k][s] - mRide[k][from]));
        s = from;
        viaFoot = false;
        continue;
      }
      final int p = mRidePattern[k][s];
      final int board = mRideBoard[k][s];
      final int boardStop = mTable.patternStop(p, board);
      parts.add(new Part(Part.RIDE, boardStop, s, p, mRideInstance[k][s], board, mRideAlight[k][s], 0));
      viaFoot = mRideViaFoot[k][s];
      s = boardStop;
      k--;
    }
    Collections.reverse(parts);
    return timed(parts);
  }

  /** Follows the labels on from the stop where the walk from the start ends. */
  @NonNull
  private Journey backwardJourney(int round, int stop, int accessSeconds)
  {
    final List<Part> parts = new ArrayList<>();
    parts.add(new Part(Part.ACCESS, -1, stop, -1, -1, -1, -1, accessSeconds));
    int k = round;
    int s = stop;
    boolean viaFoot = false;
    while (true)
    {
      if (k == 0)
      {
        parts.add(new Part(Part.EGRESS, s, -1, -1, -1, -1, -1, mFootOther[0][s]));
        break;
      }
      if (viaFoot)
      {
        final int other = mFootOther[k][s];
        final int to = other < 0 ? ~other : other;
        parts.add(footPart(other < 0, s, to, mRide[k][to] - mFoot[k][s]));
        s = to;
        viaFoot = false;
        continue;
      }
      final int p = mRidePattern[k][s];
      final int alight = mRideAlight[k][s];
      final int alightStop = mTable.patternStop(p, alight);
      parts.add(new Part(Part.RIDE, s, alightStop, p, mRideInstance[k][s], mRideBoard[k][s], alight, 0));
      viaFoot = mRideViaFoot[k][s];
      s = alightStop;
      k--;
    }
    return timed(parts);
  }

  @NonNull
  private static Part footPart(boolean isWalk, int from, int to, int seconds)
  {
    return new Part(isWalk ? Part.WALK : Part.FOOT, from, to, -1, -1, -1, -1, seconds);
  }

  /**
   * The connection's times. It leaves when the walk to its first ride has to begin, and it arrives when the walk
   * after its last ride ends. Every connection that a search finds has a ride.
   */
  @NonNull
  private Journey timed(@NonNull List<Part> parts)
  {
    int first = 0;
    while (parts.get(first).mKind != Part.RIDE)
      first++;
    int last = parts.size() - 1;
    while (parts.get(last).mKind != Part.RIDE)
      last--;
    int departure = mTable.departure(mView, parts.get(first).mInstance, parts.get(first).mBoard);
    for (int i = 0; i < first; i++)
      departure -= parts.get(i).mSeconds;
    int arrival = mTable.arrival(mView, parts.get(last).mInstance, parts.get(last).mAlight);
    for (int i = last + 1; i < parts.size(); i++)
      arrival += parts.get(i).mSeconds;
    return new Journey(departure, arrival, parts);
  }
}
