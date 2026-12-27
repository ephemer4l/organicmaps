package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Plans on from a ride that the user is on, with the timetable in the app. The timetable knows where the vehicle goes
 * after the stop where the user meant to leave it, so a new plan can also keep them on board for longer. How late the
 * vehicle is comes from the last live times.
 */
final class OfflineRide
{
  /** A ride of another source is looked for among the trips that leave within this many seconds of its own time. */
  private static final int MATCH_S = 90;
  /** Two sources may put the same station this many meters apart. */
  private static final double MATCH_M = 250;
  /** Without the trip in the timetable, a stop of the ride stands for the timetable's stops this close to it. */
  private static final double SAME_PLACE_M = 150;
  /** A vehicle further from its timetable than this is another one. */
  private static final int MAX_LATE_S = 2 * 60 * 60;
  private static final int MAX_WALK_LOOKUPS = 5;

  /** A trip in a day view, and the positions of its pattern where a ride on it is boarded and left. */
  static final class Match
  {
    final int mPattern;
    final int mInstance;
    final int mBoard;
    final int mAlight;

    Match(int pattern, int instance, int board, int alight)
    {
      mPattern = pattern;
      mInstance = instance;
      mBoard = board;
      mAlight = alight;
    }
  }

  /** A stop that the vehicle still gets to, when it does, and the timetable's stops there with the walk to each. */
  private static final class Call
  {
    /** Whether this is the stop where the search begins. Getting off there needs no further ride. */
    final boolean mIsFirst;
    final int mTime;
    @Nullable
    final String mName;
    @Nullable
    final String mId;
    final double mLat;
    final double mLon;
    @NonNull
    final int[] mStops;
    @NonNull
    final int[] mSeconds;

    Call(boolean isFirst, int time, @Nullable String name, @Nullable String id, double lat, double lon,
         @NonNull int[] stops, @NonNull int[] seconds)
    {
      mIsFirst = isFirst;
      mTime = time;
      mName = name;
      mId = id;
      mLat = lat;
      mLon = lon;
      mStops = stops;
      mSeconds = seconds;
    }

    /** Whether a stop of the timetable is the very platform where the vehicle calls. */
    boolean isPlatform(int stop)
    {
      for (int i = 0; i < mStops.length; i++)
      {
        if (mStops[i] == stop && mSeconds[i] == 0)
          return true;
      }
      return false;
    }
  }

  /** When the user can be at each stop to board another vehicle, and which stop of the ride they come from. */
  private static final class Ready
  {
    @NonNull
    private final OfflineTimetable mTable;
    @NonNull
    private final List<Call> mCalls;
    /** The walks from one station to another, or null if the user takes none. */
    @Nullable
    private final StationWalks mWalks;
    final int[] mTimes;
    final int[] mCall;
    /** The platform where a walk to another station begins, or -1 where it is none. */
    final int[] mPlatform;

    Ready(@NonNull OfflineTimetable table, @NonNull List<Call> calls, @Nullable StationWalks walks)
    {
      mTable = table;
      mCalls = calls;
      mWalks = walks;
      mTimes = new int[table.stopCount()];
      mCall = new int[table.stopCount()];
      mPlatform = new int[table.stopCount()];
    }

    /** Works the times out, once more after a walk was looked up. */
    void set()
    {
      Arrays.fill(mTimes, Integer.MAX_VALUE);
      for (int c = 0; c < mCalls.size(); c++)
      {
        final Call call = mCalls.get(c);
        for (int i = 0; i < call.mStops.length; i++)
        {
          final int stop = call.mStops[i];
          final int there = call.mTime + call.mSeconds[i];
          keepFirst(stop, there + OfflineRouter.CHANGE_S, c, -1);
          for (int f = mTable.mFootStart[stop]; f < mTable.mFootStart[stop + 1]; f++)
            keepFirst(mTable.mFootTo[f], there + mTable.footSeconds(f), c, -1);
          if (mWalks == null)
            continue;
          final StopGrid.Around around = mWalks.around(stop);
          for (int n = 0; n < around.mStops.length; n++)
          {
            final int walk = mWalks.secondsBetween(stop, around.mStops[n], around.mMeters[n]);
            if (walk != StationWalks.NO_WAY)
              keepFirst(around.mStops[n], there + walk, c, stop);
          }
        }
      }
    }

    private void keepFirst(int stop, int time, int call, int platform)
    {
      if (time >= mTimes[stop])
        return;
      mTimes[stop] = time;
      mCall[stop] = call;
      mPlatform[stop] = platform;
    }

    /** Looks up the walk to a stop if it comes from another station. @return whether that changes the times. */
    boolean look(int stop)
    {
      return mWalks != null && mPlatform[stop] >= 0 && mWalks.look(mPlatform[stop], stop);
    }

    @NonNull
    OfflineRouter.Ends ends(int time)
    {
      int count = 0;
      final int[] stops = new int[mTimes.length];
      final int[] seconds = new int[mTimes.length];
      for (int stop = 0; stop < mTimes.length; stop++)
      {
        if (mTimes[stop] == Integer.MAX_VALUE)
          continue;
        stops[count] = stop;
        seconds[count++] = mTimes[stop] - time;
      }
      return new OfflineRouter.Ends(Arrays.copyOf(stops, count), Arrays.copyOf(seconds, count));
    }
  }

  private OfflineRide() {}

  @VisibleForTesting
  @NonNull
  static List<GtiRoute> plan(@NonNull OfflineTimetable table, @NonNull OfflineWalks.Finder finder, @NonNull GtiLeg ride,
                             @NonNull HvvReplan.Board board, @NonNull TransitSource.Destination to,
                             @NonNull List<GtiLeg> gone, @NonNull String language)
  {
    return plan(table, finder, ride, board, to, gone, Collections.emptySet(), language);
  }

  /**
   * The best connections from the stop where the search begins or from a later one of the ride: the one that arrives
   * first with the cost of its changes, one with a walk from one station to another if that is better, and the one that
   * needs no other vehicle if this one gets close enough to the destination.
   *
   * @param finder finds the ways on foot.
   * @param gone the rides that are canceled or out of reach.
   * @param without the lines that the user doesn't want to change to.
   */
  @NonNull
  static List<GtiRoute> plan(@NonNull OfflineTimetable table, @NonNull OfflineWalks.Finder finder, @NonNull GtiLeg ride,
                             @NonNull HvvReplan.Board board, @NonNull TransitSource.Destination to,
                             @NonNull List<GtiLeg> gone, @NonNull Set<String> without, @NonNull String language)
  {
    final List<GtiRoute> routes = new ArrayList<>();
    if (!table.covers(board.mArrivalMillis))
      return routes;
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(board.mArrivalMillis));
    final int time = OfflineSource.seconds(view, board.mArrivalMillis);
    final Match own = find(table, view, ride);
    final List<Call> calls = calls(table, view, ride, own, board, time);

    final OfflineRouter router = new OfflineRouter(table, view);
    final StationWalks walks = new StationWalks(table, finder);
    router.walkBetweenStations(walks);
    // The user is on this one. Its stops are where the search begins.
    if (own != null)
      router.skip(own.mInstance);
    for (GtiLeg leg : gone)
    {
      final Match match = find(table, view, leg);
      if (match != null)
        router.skip(match.mInstance);
    }
    for (String line : without)
      router.skipLine(line);
    final OfflineWalks egress =
        new OfflineWalks(table, finder, to.mLat, to.mLon,
                         OfflineSource.destinationEnds(table, to.mLat, to.mLon, OfflineSource.REACH_M), false);
    for (boolean isWalking : new boolean[] {false, true})
    {
      final Ready ready = new Ready(table, calls, isWalking ? walks : null);
      OfflineRouter.Journey journey;
      do
      {
        ready.set();
        final OfflineRouter.Ends start = ready.ends(time);
        final OfflineRouter.Ends end = egress.ends();
        if (start.mStops.length == 0 || end.mStops.length == 0)
          journey = null;
        else if (isWalking)
          journey = router.forwardWalking(start, end, time, time + OfflineRouter.HORIZON_S);
        else
          journey = router.forward(start, end, time, time + OfflineRouter.HORIZON_S);
        // Each way is looked up once, and only so many of them.
      }
      while (journey != null
             && (egress.look(journey.mParts.get(journey.mParts.size() - 1).mFrom) | walks.look(journey.mParts)
                 | ready.look(journey.mParts.get(0).mTo)));
      if (journey == null)
        continue;
      final int stop = journey.mParts.get(0).mTo;
      final Call call = calls.get(ready.mCall[stop]);
      final List<GtiLeg> legs = upTo(view, ride, board, calls, call);
      final boolean samePlatform = call.isPlatform(stop);
      final int platform = ready.mPlatform[stop];
      if (platform >= 0)
        legs.add(OfflineSource.walkLeg("FOOTPATH", call.mName, table.string(table.mStopName[stop]), view, call.mTime,
                                       walks.walkSeconds(platform, stop), walks.way(platform, stop)));
      else if (!samePlatform)
        legs.add(OfflineSource.walkLeg("CHANGE", call.mName, table.string(table.mStopName[stop]), view, call.mTime,
                                       ready.mTimes[stop] - call.mTime,
                                       new double[] {call.mLat, call.mLon, table.stopLat(stop), table.stopLon(stop)}));
      OfflineSource.addLegs(legs, table, view, journey.mParts.subList(1, journey.mParts.size()), call.mTime,
                            samePlatform && !call.mIsFirst ? stop : -1, egress, walks, to, language);
      final GtiRoute route = new GtiRoute(legs, -1);
      if (routes.isEmpty() || route.getWeighedEnd() < routes.get(0).getWeighedEnd())
        routes.add(0, route);
    }

    // The vehicle may get close enough to walk. The walks are looked up from the best one by the straight line on,
    // until the best one is a real one.
    final OfflineWalks.Walk[] last = new OfflineWalks.Walk[calls.size()];
    for (int c = 0; c < last.length; c++)
      last[c] = OfflineWalks.between(OfflineWalks.NONE, calls.get(c).mLat, calls.get(c).mLon, to.mLat, to.mLon);
    int best = firstThere(calls, last);
    for (int lookups = 0; best >= 0 && lookups < MAX_WALK_LOOKUPS; lookups++)
    {
      final Call call = calls.get(best);
      last[best] = OfflineWalks.between(finder, call.mLat, call.mLon, to.mLat, to.mLon);
      final int before = best;
      best = firstThere(calls, last);
      if (best == before)
        break;
    }
    if (best >= 0)
    {
      final Call call = calls.get(best);
      final List<GtiLeg> legs = upTo(view, ride, board, calls, call);
      legs.add(OfflineSource.walkLeg("FOOTPATH", call.mName, to.mName, view, call.mTime, last[best].mSeconds,
                                     last[best].mWay));
      routes.add(new GtiRoute(legs, -1));
    }
    return routes;
  }

  /** The stop of the vehicle from which a walk gets to the destination first, or -1 if each of them is too long. */
  private static int firstThere(@NonNull List<Call> calls, @NonNull OfflineWalks.Walk[] walks)
  {
    int best = -1;
    for (int c = 0; c < walks.length; c++)
    {
      if (walks[c].mSeconds <= OfflineSource.MAX_WALK_S
          && (best < 0 || calls.get(c).mTime + walks[c].mSeconds < calls.get(best).mTime + walks[best].mSeconds))
        best = c;
    }
    return best;
  }

  /**
   * Finds a ride in the timetable: a trip of the same line that leaves the same station at the same time and gets to
   * the station where the ride is left.
   */
  @VisibleForTesting
  @Nullable
  static Match find(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view, @NonNull GtiLeg ride)
  {
    final double[] path = ride.getPath();
    if (path.length < 4 || ride.getLine() == null || ride.getPlannedDepartureMillis() == GtiLeg.UNKNOWN_TIME)
      return null;
    final int departure = OfflineSource.seconds(view, ride.getPlannedDepartureMillis());
    final double endLat = path[path.length - 2];
    final double endLon = path[path.length - 1];
    Match best = null;
    double bestOff = Double.POSITIVE_INFINITY;
    for (int stop = 0; stop < table.stopCount(); stop++)
    {
      final double distance = HvvDepartures.distanceMeters(path[0], path[1], table.stopLat(stop), table.stopLon(stop));
      if (distance > MATCH_M)
        continue;
      for (int at = table.mStopPatternStart[stop]; at < table.mStopPatternStart[stop + 1]; at++)
      {
        final int pattern = table.mStopPatterns[at];
        final int board = table.mStopPatternPos[at];
        if (!isSameLine(ride.getLine(), OfflineSource.lineName(table, table.mPatternRoute[pattern])))
          continue;
        final int alight = nearestPosition(table, pattern, board + 1, table.patternLength(pattern) - 1, endLat, endLon);
        if (alight < 0 || distanceTo(table, pattern, alight, endLat, endLon) > MATCH_M)
          continue;
        final int end = view.mPatternStart[pattern + 1];
        for (int i = OfflineSource.firstLeaving(table, view, pattern, board, departure - MATCH_S); i < end; i++)
        {
          final int off = Math.abs(table.departure(view, i, board) - departure);
          if (table.departure(view, i, board) > departure + MATCH_S)
            break;
          // Among trips as close in time, the nearer platform wins.
          if (off + distance / MATCH_M < bestOff)
          {
            bestOff = off + distance / MATCH_M;
            best = new Match(pattern, i, board, alight);
          }
        }
      }
    }
    return best;
  }

  /** Whether two sources mean the same line. One may write "RE 8" where the other writes "RE8". */
  static boolean isSameLine(@NonNull String a, @NonNull String b)
  {
    return a.replace(" ", "").equalsIgnoreCase(b.replace(" ", ""));
  }

  /** The stops that the vehicle still gets to, from the one where the search begins to its last. */
  @NonNull
  private static List<Call> calls(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view,
                                  @NonNull GtiLeg ride, @Nullable Match own, @NonNull HvvReplan.Board board, int time)
  {
    final List<Call> calls = new ArrayList<>();
    if (own != null)
    {
      final GtiLeg.Stop place = board.mPlace;
      final int first = place.hasPosition() ? nearestPosition(table, own.mPattern, own.mBoard + 1, own.mAlight,
                                                              place.getLat(), place.getLon())
                                            : own.mAlight;
      final int late = time - table.arrival(view, own.mInstance, first);
      if (Math.abs(late) <= MAX_LATE_S)
      {
        for (int i = first; i < table.patternLength(own.mPattern); i++)
        {
          if ((table.patternFlags(own.mPattern, i) & OfflineTimetable.NO_DROP_OFF) != 0)
            continue;
          final int stop = table.patternStop(own.mPattern, i);
          // Up to where it was planned to be left, the ride's own source has told its stops.
          final GtiLeg.Stop known = i > own.mAlight  ? null
                                  : i == own.mAlight ? lastStop(ride)
                                                     : nearestStop(ride, table.stopLat(stop), table.stopLon(stop));
          calls.add(new Call(i == first, table.arrival(view, own.mInstance, i) + late,
                             known != null ? known.getName() : table.string(table.mStopName[stop]),
                             known != null ? known.getId() : OfflineSource.STOP_PREFIX + stop, table.stopLat(stop),
                             table.stopLon(stop), new int[] {stop}, new int[] {0}));
        }
        return calls;
      }
    }

    // The timetable doesn't have this vehicle, so the ride goes no further than its source said.
    addCall(calls, table, true, time, board.mPlace);
    final List<GtiLeg.Stop> stops = ride.getStops();
    for (int i = board.mStop + 1; stops != null && i < stops.size(); i++)
    {
      final long arrival = stops.get(i).getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stops.get(i).getArrivalMillis()
                                                                                  : stops.get(i).getLeaveMillis();
      if (arrival != GtiLeg.UNKNOWN_TIME)
        addCall(calls, table, false, OfflineSource.seconds(view, arrival), stops.get(i));
    }
    if (stops != null && board.mStop < stops.size() && ride.getArrivalMillis() != GtiLeg.UNKNOWN_TIME)
      addCall(calls, table, false, OfflineSource.seconds(view, ride.getArrivalMillis()), lastStop(ride));
    return calls;
  }

  /** The stop where a ride is left. */
  @NonNull
  private static GtiLeg.Stop lastStop(@NonNull GtiLeg ride)
  {
    final double[] path = ride.getPath();
    final int n = path.length;
    return new GtiLeg.Stop(ride.getToName(), ride.getToStopId(), n >= 2 ? path[n - 2] : Double.NaN,
                           n >= 2 ? path[n - 1] : Double.NaN, ride.getArrivalMillis(), GtiLeg.UNKNOWN_TIME);
  }

  /** The stop on the way of a ride that lies closest to a stop of the timetable, or null if none is close. */
  @Nullable
  private static GtiLeg.Stop nearestStop(@NonNull GtiLeg ride, double lat, double lon)
  {
    GtiLeg.Stop best = null;
    double bestDistance = MATCH_M;
    for (GtiLeg.Stop stop : ride.getStops() != null ? ride.getStops() : new ArrayList<GtiLeg.Stop>())
    {
      if (!stop.hasPosition())
        continue;
      final double distance = HvvDepartures.distanceMeters(lat, lon, stop.getLat(), stop.getLon());
      if (distance <= bestDistance)
      {
        bestDistance = distance;
        best = stop;
      }
    }
    return best;
  }

  private static void addCall(@NonNull List<Call> calls, @NonNull OfflineTimetable table, boolean isFirst, int time,
                              @NonNull GtiLeg.Stop place)
  {
    if (!place.hasPosition())
      return;
    int count = 0;
    final int[] stops = new int[table.stopCount()];
    final int[] seconds = new int[table.stopCount()];
    for (int stop = 0; stop < table.stopCount(); stop++)
    {
      final double distance =
          HvvDepartures.distanceMeters(place.getLat(), place.getLon(), table.stopLat(stop), table.stopLon(stop));
      if (distance <= SAME_PLACE_M)
      {
        stops[count] = stop;
        seconds[count++] = OfflineSource.walkSeconds(distance);
      }
    }
    calls.add(new Call(isFirst, time, place.getName(), place.getId(), place.getLat(), place.getLon(),
                       Arrays.copyOf(stops, count), Arrays.copyOf(seconds, count)));
  }

  /** The ride from where the search begins up to a stop, or nothing for the stop where it begins. */
  @NonNull
  private static List<GtiLeg> upTo(@NonNull OfflineTimetable.DayView view, @NonNull GtiLeg ride,
                                   @NonNull HvvReplan.Board board, @NonNull List<Call> calls, @NonNull Call last)
  {
    final List<GtiLeg> legs = new ArrayList<>();
    if (last.mIsFirst)
      return legs;
    final List<GtiLeg.Stop> between = new ArrayList<>();
    final List<Call> passed = new ArrayList<>();
    for (Call call : calls)
    {
      if (call == last)
        break;
      passed.add(call);
      if (!call.mIsFirst)
        between.add(new GtiLeg.Stop(call.mName, call.mId, call.mLat, call.mLon, OfflineSource.millis(view, call.mTime),
                                    GtiLeg.UNKNOWN_TIME));
    }
    passed.add(last);
    final double[] path = new double[passed.size() * 2];
    for (int i = 0; i < passed.size(); i++)
    {
      path[2 * i] = passed.get(i).mLat;
      path[2 * i + 1] = passed.get(i).mLon;
    }
    final long departure =
        board.mDepartureMillis != GtiLeg.UNKNOWN_TIME ? board.mDepartureMillis : board.mArrivalMillis;
    legs.add(new GtiLeg(ride.getType(), ride.getLine(), ride.getDirection(), board.mPlace.getName(), last.mName, null,
                        departure, OfflineSource.millis(view, last.mTime), 0, 0, false, path, ride.getColor())
                 .withStops(between)
                 .withTrip(ride.getTripId(), board.mPlace.getId(), last.mId));
    return legs;
  }

  /** The position of a pattern nearest to a point among the ones from first to last, or -1 if there are none. */
  private static int nearestPosition(@NonNull OfflineTimetable table, int pattern, int first, int last, double lat,
                                     double lon)
  {
    int best = -1;
    double bestDistance = Double.POSITIVE_INFINITY;
    for (int i = first; i <= last; i++)
    {
      final double distance = distanceTo(table, pattern, i, lat, lon);
      if (distance < bestDistance)
      {
        bestDistance = distance;
        best = i;
      }
    }
    return best;
  }

  private static double distanceTo(@NonNull OfflineTimetable table, int pattern, int position, double lat, double lon)
  {
    final int stop = table.patternStop(pattern, position);
    return HvvDepartures.distanceMeters(lat, lon, table.stopLat(stop), table.stopLon(stop));
  }
}
