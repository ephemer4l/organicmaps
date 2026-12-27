package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Plans connections inside the HVV area without internet, on the timetables that {@link OfflineStore} has. Nothing
 * here is live, so a followed connection goes by the timetable alone. A departure board can show the timetable too
 * when the live sources can't be reached.
 *
 * <p>HVV publishes the timetable under the Datenlizenz Deutschland. The license asks for HVV to be named with a link
 * to the dataset, and the credit under the connections does both.
 */
final class OfflineSource implements TransitSource
{
  static final String ID = "offline";
  /** Nobody walks further than this to a stop or from one, in meters along the way. */
  static final double MAX_TO_STOP_M = 1500;
  /** How far away in a straight line such a stop is, in meters. */
  static final double REACH_M = MAX_TO_STOP_M / HvvTrip.DETOUR;
  /** Walking all the way is offered when it takes this long at most. */
  static final int MAX_WALK_S = 30 * 60;
  /** A connection makes no sense if walking all the way is as fast. For longer walks than this, nobody looks. */
  static final int LONGEST_WALK_S = 60 * 60;
  /** A point without a stop that near walks to its nearest few stops up to this many meters. */
  static final double FAR_M = 3000;
  static final int FAR_STOPS = 3;
  /** A search is done again this often at most when the walks of what it found take another time than estimated. */
  private static final int MAX_ROUNDS = 12;
  /** A stop id from a ride names its stop only if the stop lies this close to where the ride had it. */
  private static final double SAME_STOP_M = 50;
  private static final String CREDIT_NAME = "hvv (dl-de/by-2-0)";
  /** The license, for the credit when the timetable names no page. */
  private static final String LICENSE_URL = "https://www.govdata.de/dl-de/by-2-0";
  static final String STOP_PREFIX = "o";
  private static final String STATION_PREFIX = "t";
  static final String TRIP_PREFIX = "offline:";
  /** The live boards keep a vehicle this long after it has left, and the timetable's board does the same. */
  private static final int DEPARTED_SLACK_S = 60;

  /** What keeps the timetables on the phone from planning a trip. */
  enum Obstacle
  {
    NONE,
    /** The trip begins or ends outside the HVV area. */
    OUTSIDE_AREA,
    /** The phone has no timetable at all. */
    NO_TIMETABLE,
    /** The timetables end before the day of the trip. */
    ENDED,
    /** The timetables begin after the day of the trip. */
    NOT_STARTED
  }

  @NonNull
  private final Context mContext;
  /** "de" or "en", for the names of platforms. */
  @NonNull
  private final String mLanguage;

  OfflineSource(@NonNull Context context, @NonNull String language)
  {
    mContext = context.getApplicationContext();
    mLanguage = language;
  }

  /** Whether the timetable can show the departures at a place now: it lies in the HVV area, and today is covered. */
  static boolean hasDepartures(@NonNull Context context, double lat, double lon)
  {
    return canPlan(context, lat, lon, lat, lon, 0);
  }

  /** Whether a stop's id is one of this source's. */
  static boolean isStopId(@NonNull String id)
  {
    if (id.length() < 2 || !id.startsWith(STOP_PREFIX))
      return false;
    for (int i = STOP_PREFIX.length(); i < id.length(); i++)
    {
      if (id.charAt(i) < '0' || id.charAt(i) > '9')
        return false;
    }
    return true;
  }

  /**
   * Whether the timetable can plan between two points at a time. Both have to lie in the HVV area, and the timetable
   * has to cover the day.
   *
   * @param timeMillis the time to leave at or to arrive by, or 0 for now.
   */
  static boolean canPlan(@NonNull Context context, double fromLat, double fromLon, double toLat, double toLon,
                         long timeMillis)
  {
    final long time = timeMillis != 0 ? timeMillis : System.currentTimeMillis();
    return obstacle(OfflineStore.get(context), fromLat, fromLon, toLat, toLon, time) == Obstacle.NONE;
  }

  /** What keeps the timetables from planning between two points at a time. */
  @NonNull
  static Obstacle obstacle(@NonNull OfflineStore store, double fromLat, double fromLon, double toLat, double toLon,
                           long timeMillis)
  {
    if (!HvvDepartures.isInArea(fromLat, fromLon) || !HvvDepartures.isInArea(toLat, toLon))
      return Obstacle.OUTSIDE_AREA;
    if (store.header(timeMillis) != null)
      return Obstacle.NONE;
    if (store.headers().isEmpty())
      return Obstacle.NO_TIMETABLE;
    return lastDayBefore(store, timeMillis) >= 0 ? Obstacle.ENDED : Obstacle.NOT_STARTED;
  }

  /** The last day before a moment that a timetable covers, in days since 1970, or -1 if they all begin later. */
  static int lastDayBefore(@NonNull OfflineStore store, long timeMillis)
  {
    int last = -1;
    for (OfflineTimetable.Header header : store.headers())
    {
      if (header.lastDay() < OfflineTimetable.dayOf(timeMillis))
        last = Math.max(last, header.lastDay());
    }
    return last;
  }

  /** The first day after a moment that a timetable covers, in days since 1970, or -1 if they all begin earlier. */
  static int firstDayAfter(@NonNull OfflineStore store, long timeMillis)
  {
    int first = -1;
    for (OfflineTimetable.Header header : store.headers())
    {
      if (header.mFirstDay > OfflineTimetable.dayOf(timeMillis) && (first < 0 || header.mFirstDay < first))
        first = header.mFirstDay;
    }
    return first;
  }

  @NonNull
  @Override
  public String getId()
  {
    return ID;
  }

  @WorkerThread
  @Nullable
  @Override
  public GtiStation findStation(double lat, double lon, @NonNull String stopName) throws GtiException
  {
    return findStation(load(System.currentTimeMillis()), lat, lon, stopName);
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int lookAheadMinutes)
      throws GtiException
  {
    final long now = System.currentTimeMillis();
    final OfflineTimetable table = load(now);
    // Another timetable may have taken over since the station was found, and it numbers its stations anew.
    final GtiStation own = indexOfStation(table, station.getId()) >= 0
                             ? station
                             : findStation(table, station.getLat(), station.getLon(), station.getName());
    return own == null ? Collections.emptyList()
                       : departures(table, own.getId(), maxDepartures, lookAheadMinutes, now, mLanguage);
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiRoute> getRoutes(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options)
      throws GtiException
  {
    final long now = System.currentTimeMillis();
    return plan(load(options.mTimeMillis != 0 ? options.mTimeMillis : now), OfflineWalks.MAPS, from, to, count, options,
                Collections.emptyList(), now, mLanguage);
  }

  /**
   * Plans the rest of a followed connection.
   *
   * @param ride the ride the user is on, or null if they are on none.
   * @param board the stop of that ride where the search begins, or null.
   * @param from where the search begins without a ride.
   * @param options what the user wants to travel on. The time is that of the ride at the board, or now.
   * @param gone the rides that are canceled or out of reach.
   */
  @WorkerThread
  @NonNull
  List<GtiRoute> getRoutesOn(@Nullable GtiLeg ride, @Nullable HvvReplan.Board board, @NonNull Start from,
                             @NonNull Destination to, @NonNull Options options, @NonNull List<GtiLeg> gone)
      throws GtiException
  {
    if (ride != null && board != null)
      return OfflineRide.plan(load(board.mArrivalMillis), OfflineWalks.MAPS, ride, board, to, gone,
                              options.mWithoutLines, mLanguage);
    return getRoutes(from, to, options.leavingAt(0), gone);
  }

  /** The same from a place at the time of the options. */
  @WorkerThread
  @NonNull
  List<GtiRoute> getRoutes(@NonNull Start from, @NonNull Destination to, @NonNull Options options,
                           @NonNull List<GtiLeg> gone) throws GtiException
  {
    final long now = System.currentTimeMillis();
    return plan(load(options.mTimeMillis != 0 ? options.mTimeMillis : now), OfflineWalks.MAPS, from, to,
                HvvConnections.MAX_CONNECTIONS, options, gone, now, mLanguage);
  }

  /** The timetable for the day of a moment. */
  @WorkerThread
  @NonNull
  private OfflineTimetable load(long millis) throws GtiException
  {
    final OfflineTimetable table = OfflineStore.get(mContext).timetable(millis);
    if (table == null)
      throw new GtiException(GtiException.Kind.SERVER, "The timetable on the phone can't be read");
    return table;
  }

  /** The station that belongs to a stop on the map. */
  @VisibleForTesting
  @Nullable
  static GtiStation findStation(@NonNull OfflineTimetable table, double lat, double lon, @NonNull String stopName)
  {
    return HvvDepartures.pickStation(stationsWithin(table, lat, lon, HvvDepartures.MAX_STATION_DISTANCE_M), stopName);
  }

  /**
   * The stations around a point, the nearest one first. A station's distance is that of its nearest platform, so a big
   * station whose middle lies far away still counts.
   */
  @NonNull
  static List<GtiStation> stationsWithin(@NonNull OfflineTimetable table, double lat, double lon, double meters)
  {
    final List<GtiStation> near = new ArrayList<>();
    for (int t = 0; t < table.stationCount(); t++)
    {
      double distance = HvvDepartures.distanceMeters(lat, lon, table.stationLat(t), table.stationLon(t));
      for (int i = table.mStationStopStart[t]; i < table.mStationStopStart[t + 1]; i++)
      {
        final int stop = table.mStationStops[i];
        distance = Math.min(distance, HvvDepartures.distanceMeters(lat, lon, table.stopLat(stop), table.stopLon(stop)));
      }
      if (distance <= meters)
      {
        final String name = table.string(table.mStationName[t]);
        near.add(new GtiStation(stationPrefix(table) + t, name != null ? name : "", null, null, table.stationLat(t),
                                table.stationLon(t), (int) Math.round(distance)));
      }
    }
    Collections.sort(near, (a, b) -> Integer.compare(a.getDistanceMeters(), b.getDistanceMeters()));
    return near;
  }

  /**
   * The departures from all platforms of a station in the order they leave, from a minute ago up to a number of
   * minutes ahead. A ride that ends at the station doesn't leave from it.
   */
  @VisibleForTesting
  @NonNull
  static List<GtiDeparture> departures(@NonNull OfflineTimetable table, @NonNull String stationId, int maxDepartures,
                                       int lookAheadMinutes, long nowMillis, @NonNull String language)
  {
    final int station = indexOfStation(table, stationId);
    if (station < 0 || !table.covers(nowMillis))
      return Collections.emptyList();
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(nowMillis));
    final int now = (int) (Math.floorDiv(nowMillis, 1000L) - view.mBase);
    final int from = now - DEPARTED_SLACK_S;
    // A departure counts while its offset in whole minutes is within the look-ahead.
    final int until = now + (lookAheadMinutes + 1) * 60;

    // Each departure as its time and where to find it: the platform, the pattern, the position and the trip.
    final List<int[]> found = new ArrayList<>();
    for (int i = table.mStationStopStart[station]; i < table.mStationStopStart[station + 1]; i++)
    {
      final int stop = table.mStationStops[i];
      for (int at = table.mStopPatternStart[stop]; at < table.mStopPatternStart[stop + 1]; at++)
      {
        final int pattern = table.mStopPatterns[at];
        final int position = table.mStopPatternPos[at];
        if (position == table.patternLength(pattern) - 1
            || (table.patternFlags(pattern, position) & OfflineTimetable.NO_PICKUP) != 0)
          continue;
        final int end = view.mPatternStart[pattern + 1];
        for (int instance = firstLeaving(table, view, pattern, position, from); instance < end; instance++)
        {
          final int departure = table.departure(view, instance, position);
          if (departure >= until)
            break;
          found.add(new int[] {departure, stop, pattern, position, instance});
        }
      }
    }
    Collections.sort(found, (a, b) -> Integer.compare(a[0], b[0]));

    final List<GtiDeparture> departures = new ArrayList<>();
    for (int[] departure : found)
    {
      if (departures.size() == maxDepartures)
        break;
      final int pattern = departure[2];
      final int route = table.mPatternRoute[pattern];
      final String type = simpleType(table.mRouteType[route]);
      final int color = table.mRouteColor[route];
      final long offset = Math.floorDiv(millis(view, departure[0]) - nowMillis, 60_000L);
      departures.add(new GtiDeparture(lineName(table, route), direction(table, pattern, view.mTrip[departure[4]]),
                                      type, (int) offset, 0, false,
                                      TransitousSource.platform(table.string(table.mStopPlatform[departure[1]]), type,
                                                                language),
                                      null, color < 0 ? 0 : 0xFF000000 | color));
    }
    return departures;
  }

  /**
   * The first trip of a pattern in a day view that leaves a position at a time or later, or the end of the pattern's
   * trips. No trip of a pattern overtakes another, so their times at each position are in order.
   */
  static int firstLeaving(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view, int pattern,
                          int position, int time)
  {
    int lo = view.mPatternStart[pattern];
    int hi = view.mPatternStart[pattern + 1];
    while (lo < hi)
    {
      final int mid = (lo + hi) >>> 1;
      if (table.departure(view, mid, position) < time)
        lo = mid + 1;
      else
        hi = mid;
    }
    return lo;
  }

  /** The timetable has no live times. */
  @Nullable
  @Override
  public GtiLeg refreshRide(@NonNull GtiLeg ride)
  {
    return null;
  }

  @Override
  public long getRefreshIntervalMs()
  {
    return 60_000;
  }

  @NonNull
  @Override
  public String getCreditName()
  {
    return CREDIT_NAME;
  }

  @NonNull
  @Override
  public String getCreditUrl()
  {
    final List<OfflineTimetable.Header> headers = OfflineStore.get(mContext).headers();
    return !headers.isEmpty() && !headers.get(0).mPage.isEmpty() ? headers.get(0).mPage : LICENSE_URL;
  }

  /**
   * Plans the connections on a timetable. A walk all the way is offered too when it is as good as the best connection,
   * and a connection that takes longer than walking is left out.
   *
   * @param finder finds the ways to the first stop, from the last one, and all the way.
   * @param gone rides that are canceled or out of reach.
   * @param nowMillis the time to leave at when the options name none.
   */
  @VisibleForTesting
  @NonNull
  static List<GtiRoute> plan(@NonNull OfflineTimetable table, @NonNull OfflineWalks.Finder finder, @NonNull Start from,
                             @NonNull Destination to, int count, @NonNull Options options, @NonNull List<GtiLeg> gone,
                             long nowMillis, @NonNull String language) throws GtiException
  {
    final long timeMillis = options.mTimeMillis != 0 ? options.mTimeMillis : nowMillis;
    if (!table.covers(timeMillis))
      throw new GtiException(GtiException.Kind.NO_ROUTE, "The timetable on the phone has no trips that day");
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(timeMillis));
    final int time = seconds(view, timeMillis);

    // A stop that comes without a position has no walk from it.
    final double distance = HvvDepartures.distanceMeters(from.mLat, from.mLon, to.mLat, to.mLon);
    // Whoever has walked half of the way walks on.
    final double reach = Double.isNaN(distance) ? REACH_M : Math.min(REACH_M, distance / 2);
    // From a platform, the walks to the others are the timetable's own.
    final boolean isPlatform = stopOf(table, from.mStopId, from.mLat, from.mLon) >= 0;
    final OfflineWalks access = new OfflineWalks(table, isPlatform ? OfflineWalks.NONE : finder, from.mLat, from.mLon,
                                                 startEnds(table, from, reach), true);
    final OfflineWalks egress =
        new OfflineWalks(table, finder, to.mLat, to.mLon, destinationEnds(table, to.mLat, to.mLon, reach), false);
    final OfflineRouter router = new OfflineRouter(table, view);
    final StationWalks walks = new StationWalks(table, finder);
    router.walkBetweenStations(walks);
    for (GtiLeg ride : gone)
    {
      final OfflineRide.Match match = OfflineRide.find(table, view, ride);
      if (match != null)
        router.skip(match.mInstance);
    }
    for (String line : options.mWithoutLines)
      router.skipLine(line);
    final OfflineWalks.Walk onFoot = !Double.isNaN(distance) && walkSeconds(distance) <= LONGEST_WALK_S
                                       ? OfflineWalks.between(finder, from.mLat, from.mLon, to.mLat, to.mLon)
                                       : null;
    final int walk = onFoot == null ? OfflineWalks.NO_WAY : onFoot.mSeconds;
    final List<OfflineRouter.Journey> journeys =
        search(router, access, egress, walks, time, count, walk - 1, options.mArriveBy);
    final List<GtiRoute> routes = new ArrayList<>();
    // With the cost of the changes on the way, since a walk has none.
    long earliestEnd = Long.MAX_VALUE;
    long latestStart = Long.MIN_VALUE;
    for (OfflineRouter.Journey journey : journeys)
    {
      final GtiRoute route = toRoute(table, view, journey, access, egress, walks, from, to, language);
      routes.add(route);
      earliestEnd = Math.min(earliestEnd, route.getWeighedEnd());
      latestStart = Math.max(latestStart, route.getWeighedStart());
    }
    // Nothing leaves earlier than the walk when leaving at a time, so it goes first in the list. Arriving by a time,
    // nothing leaves later than the walk, so it goes last. There the connections that leave last are the ones to keep.
    // Where nothing runs, a long walk is better than no answer.
    if (walk <= MAX_WALK_S || (walk != OfflineWalks.NO_WAY && routes.isEmpty()))
    {
      final int walkStart = options.mArriveBy ? time - walk : time;
      final boolean asGood =
          options.mArriveBy ? millis(view, walkStart) >= latestStart : millis(view, walkStart + walk) <= earliestEnd;
      if (asGood)
      {
        final List<GtiLeg> legs = new ArrayList<>();
        legs.add(walkLeg("FOOTPATH", from.mStopName, to.mName, view, walkStart, walk, onFoot.mWay));
        routes.add(options.mArriveBy ? routes.size() : 0, new GtiRoute(legs, walk / 60));
      }
    }
    return routes.size() > count ? GtiRoute.pickBest(routes, count, options.mArriveBy) : routes;
  }

  /**
   * Searches with the walks as far as they are known, looks up the ones of what it finds, and does it again as long as
   * one of them takes another time than thought.
   *
   * @param walks the walks from one station to another that the router may take, or null if it takes none.
   * @param maxSeconds how long a connection takes at most.
   */
  @NonNull
  static List<OfflineRouter.Journey> search(@NonNull OfflineRouter router, @NonNull OfflineWalks access,
                                            @NonNull OfflineWalks egress, @Nullable StationWalks walks, int time,
                                            int count, int maxSeconds, boolean arriveBy)
  {
    for (int round = 0;; round++)
    {
      final OfflineRouter.Ends start = access.ends();
      final OfflineRouter.Ends end = egress.ends();
      if (start.mStops.length == 0 || end.mStops.length == 0)
        return Collections.emptyList();
      final List<OfflineRouter.Journey> journeys = arriveBy ? router.arrivingBy(start, end, time, count, maxSeconds)
                                                            : router.leavingAt(start, end, time, count, maxSeconds);
      if (round == MAX_ROUNDS)
        return journeys;
      boolean again = false;
      for (OfflineRouter.Journey journey : journeys)
      {
        again |= access.look(journey.mParts.get(0).mTo);
        again |= egress.look(journey.mParts.get(journey.mParts.size() - 1).mFrom);
        again |= walks != null && walks.look(journey.mParts);
      }
      if (!again)
        return journeys;
    }
  }

  /**
   * The stops where a search begins, with the seconds the walk to each takes. A stop of this source's own begins right
   * at its platform, and anything else is a point. The walk may go on along a footpath to the next platform.
   *
   * @param reach how far away the stops may be, in meters.
   */
  @VisibleForTesting
  @NonNull
  static OfflineRouter.Ends startEnds(@NonNull OfflineTimetable table, @NonNull Start from, double reach)
  {
    final int stop = stopOf(table, from.mStopId, from.mLat, from.mLon);
    final OfflineRouter.Ends near = stop >= 0 ? new OfflineRouter.Ends(new int[] {stop}, new int[] {0})
                                              : pointEnds(table, from.mLat, from.mLon, reach);
    return withFootpaths(table, near, true);
  }

  /**
   * The stops where the walk to a point can begin, with the seconds it takes. It may begin with a footpath from the
   * platform next to a stop near the point.
   *
   * @param reach how far away the stops may be, in meters.
   */
  @VisibleForTesting
  @NonNull
  static OfflineRouter.Ends destinationEnds(@NonNull OfflineTimetable table, double lat, double lon, double reach)
  {
    return withFootpaths(table, pointEnds(table, lat, lon, reach), false);
  }

  /**
   * The stops and the ones a footpath leads to from them, or from which a footpath leads to them. Each keeps its
   * shortest walk.
   *
   * @param outwards true at the start, where the walk may go on from the stops, and false at the destination, where
   *     it may come to them.
   */
  @NonNull
  private static OfflineRouter.Ends withFootpaths(@NonNull OfflineTimetable table, @NonNull OfflineRouter.Ends ends,
                                                  boolean outwards)
  {
    final double farthest = MAX_TO_STOP_M / HvvPace.get();
    final int[] best = new int[table.stopCount()];
    Arrays.fill(best, Integer.MAX_VALUE);
    for (int i = 0; i < ends.mStops.length; i++)
      best[ends.mStops[i]] = Math.min(best[ends.mStops[i]], ends.mSeconds[i]);
    for (int i = 0; i < ends.mStops.length; i++)
    {
      final int stop = ends.mStops[i];
      final int[] start = outwards ? table.mFootStart : table.mFootInStart;
      for (int f = start[stop]; f < start[stop + 1]; f++)
      {
        final int other = outwards ? table.mFootTo[f] : table.mFootInFrom[f];
        final int seconds = ends.mSeconds[i] + (outwards ? table.footSeconds(f) : table.footInSeconds(f));
        if (seconds <= farthest)
          best[other] = Math.min(best[other], seconds);
      }
    }
    int count = 0;
    for (int seconds : best)
    {
      if (seconds != Integer.MAX_VALUE)
        count++;
    }
    final int[] stops = new int[count];
    final int[] seconds = new int[count];
    int n = 0;
    for (int s = 0; s < best.length; s++)
    {
      if (best[s] != Integer.MAX_VALUE)
      {
        stops[n] = s;
        seconds[n++] = best[s];
      }
    }
    return new OfflineRouter.Ends(stops, seconds);
  }

  /**
   * The stop that an id from a ride of this source names, or -1. An id from an older timetable may name another stop,
   * so the stop has to lie where the ride had it.
   */
  @VisibleForTesting
  static int stopOf(@NonNull OfflineTimetable table, @Nullable String id, double lat, double lon)
  {
    final int stop = indexOf(id, STOP_PREFIX, table.stopCount());
    if (stop < 0)
      return -1;
    if (!Double.isNaN(lat) && !Double.isNaN(lon)
        && HvvDepartures.distanceMeters(lat, lon, table.stopLat(stop), table.stopLon(stop)) > SAME_STOP_M)
      return -1;
    return stop;
  }

  /** The number of the station that an id names in a timetable, or -1 if the id comes from another timetable. */
  private static int indexOfStation(@NonNull OfflineTimetable table, @NonNull String id)
  {
    return indexOf(id, stationPrefix(table), table.stationCount());
  }

  @NonNull
  private static String stationPrefix(@NonNull OfflineTimetable table)
  {
    return STATION_PREFIX + Long.toString(table.mHeader.mPackedAtMillis, 36) + ':';
  }

  /** The number in an id such as "o12" with the given prefix, or -1 if the id has another form or is out of range. */
  private static int indexOf(@Nullable String id, @NonNull String prefix, int count)
  {
    if (id == null || !id.startsWith(prefix))
      return -1;
    try
    {
      final int index = Integer.parseInt(id.substring(prefix.length()));
      return index >= 0 && index < count ? index : -1;
    }
    catch (NumberFormatException e)
    {
      return -1;
    }
  }

  /** The stops that can be walked to from a point, with the seconds that takes. */
  @NonNull
  private static OfflineRouter.Ends pointEnds(@NonNull OfflineTimetable table, double lat, double lon, double reach)
  {
    if (Double.isNaN(lat) || Double.isNaN(lon))
      return new OfflineRouter.Ends(new int[0], new int[0]);
    final int count = table.stopCount();
    final double[] distances = new double[count];
    int near = 0;
    for (int s = 0; s < count; s++)
    {
      distances[s] = HvvDepartures.distanceMeters(lat, lon, table.stopLat(s), table.stopLon(s));
      if (distances[s] <= reach)
        near++;
    }
    final int[] stops;
    if (near > 0)
    {
      stops = new int[near];
      int i = 0;
      for (int s = 0; s < count; s++)
      {
        if (distances[s] <= reach)
          stops[i++] = s;
      }
    }
    else
    {
      // Far out, the nearest few stops will do.
      final List<Integer> far = new ArrayList<>();
      for (int s = 0; s < count; s++)
      {
        if (distances[s] <= FAR_M)
          far.add(s);
      }
      Collections.sort(far, (a, b) -> Double.compare(distances[a], distances[b]));
      stops = new int[Math.min(FAR_STOPS, far.size())];
      for (int i = 0; i < stops.length; i++)
        stops[i] = far.get(i);
    }
    final int[] seconds = new int[stops.length];
    for (int i = 0; i < stops.length; i++)
      seconds[i] = walkSeconds(distances[stops[i]]);
    return new OfflineRouter.Ends(stops, seconds);
  }

  /** How long a walk takes at the user's pace, with the same detour that following a connection reckons with. */
  static int walkSeconds(double meters)
  {
    return (int) Math.round(meters * HvvTrip.DETOUR / HvvPace.get());
  }

  /** A connection that the router found, as the sections show connections. */
  @NonNull
  static GtiRoute toRoute(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view,
                          @NonNull OfflineRouter.Journey journey, @NonNull OfflineWalks access,
                          @NonNull OfflineWalks egress, @Nullable StationWalks walks, @NonNull Start from,
                          @NonNull Destination to, @NonNull String language)
  {
    final List<GtiLeg> legs = new ArrayList<>();
    final OfflineRouter.Part first = journey.mParts.get(0);
    // A search from a stop of a ride begins right there.
    if (first.mSeconds > 0)
      legs.add(walkLeg("FOOTPATH", from.mStopName, table.string(table.mStopName[first.mTo]), view, journey.mDeparture,
                       first.mSeconds, access.way(first.mTo)));
    addLegs(legs, table, view, journey.mParts.subList(1, journey.mParts.size()), journey.mDeparture, -1, egress, walks,
            to, language);
    return new GtiRoute(legs, (journey.mArrival - journey.mDeparture) / 60);
  }

  /**
   * Adds the steps of a connection after the walk to its first ride.
   *
   * @param start when the user gets to where the steps begin.
   * @param startStop the stop where a ride before the steps ends, or -1 if there is none.
   * @param egress the walks to the destination.
   * @param walks the walks from one station to another, or null if the steps have none.
   */
  static void addLegs(@NonNull List<GtiLeg> legs, @NonNull OfflineTimetable table,
                      @NonNull OfflineTimetable.DayView view, @NonNull List<OfflineRouter.Part> parts, int start,
                      int startStop, @NonNull OfflineWalks egress, @Nullable StationWalks walks,
                      @NonNull Destination to, @NonNull String language)
  {
    // When the step before ends. A change begins then.
    int lastArrival = start;
    int lastStop = startStop;
    for (OfflineRouter.Part part : parts)
    {
      switch (part.mKind)
      {
      case OfflineRouter.Part.RIDE:
      {
        // Two rides from the same stop leave from the same platform.
        if (part.mFrom == lastStop)
        {
          final double lat = table.stopLat(lastStop);
          final double lon = table.stopLon(lastStop);
          final String name = table.string(table.mStopName[lastStop]);
          legs.add(
              walkLeg("CHANGE_SAME_PLATFORM", name, name, view, lastArrival, 0, new double[] {lat, lon, lat, lon}));
        }
        legs.add(rideOf(table, view, part.mPattern, part.mInstance, part.mBoard, part.mAlight, language));
        lastArrival = table.arrival(view, part.mInstance, part.mAlight);
        lastStop = part.mTo;
        break;
      }
      case OfflineRouter.Part.FOOT:
      {
        // The changes are short, and the timetable knows best how long they take. So they stay as they are.
        legs.add(walkLeg("CHANGE", table.string(table.mStopName[part.mFrom]), table.string(table.mStopName[part.mTo]),
                         view, lastArrival, part.mSeconds,
                         new double[] {table.stopLat(part.mFrom), table.stopLon(part.mFrom), table.stopLat(part.mTo),
                                       table.stopLon(part.mTo)}));
        lastArrival += part.mSeconds;
        lastStop = -1;
        break;
      }
      case OfflineRouter.Part.WALK:
      {
        if (walks == null)
          break;
        // The router leaves some time to spare after such a walk, and the user sees that there is.
        legs.add(walkLeg("FOOTPATH", table.string(table.mStopName[part.mFrom]), table.string(table.mStopName[part.mTo]),
                         view, lastArrival, walks.walkSeconds(part.mFrom, part.mTo), walks.way(part.mFrom, part.mTo)));
        lastArrival += part.mSeconds;
        lastStop = -1;
        break;
      }
      case OfflineRouter.Part.EGRESS:
      {
        if (part.mSeconds == 0)
          break;
        final int stop = part.mFrom;
        legs.add(walkLeg("FOOTPATH", table.string(table.mStopName[stop]), to.mName, view, lastArrival, part.mSeconds,
                         egress.way(stop)));
        break;
      }
      default: break;
      }
    }
  }

  /** @param way latitude and longitude pairs along the walk. */
  @NonNull
  static GtiLeg walkLeg(@NonNull String type, @Nullable String fromName, @Nullable String toName,
                        @NonNull OfflineTimetable.DayView view, int start, int seconds, @NonNull double[] way)
  {
    return new GtiLeg(type, null, null, fromName, toName, null, millis(view, start), millis(view, start + seconds), 0,
                      0, false, way, 0);
  }

  /**
   * A ride on one of the timetable's vehicles.
   *
   * @param instance the vehicle's trip in the day view.
   * @param board the position in the pattern of the stop where the ride begins.
   * @param alight the same for the stop where it ends.
   */
  @NonNull
  static GtiLeg rideOf(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view, int pattern,
                       int instance, int board, int alight, @NonNull String language)
  {
    final int from = table.patternStop(pattern, board);
    final int to = table.patternStop(pattern, alight);
    final int trip = view.mTrip[instance];
    final int route = table.mPatternRoute[pattern];
    final String type = simpleType(table.mRouteType[route]);

    final int stops = alight - board + 1;
    final double[] path = new double[stops * 2];
    final List<GtiLeg.Stop> between = new ArrayList<>();
    for (int i = 0; i < stops; i++)
    {
      final int position = board + i;
      final int stop = table.patternStop(pattern, position);
      path[2 * i] = table.stopLat(stop);
      path[2 * i + 1] = table.stopLon(stop);
      if (i > 0 && i < stops - 1)
      {
        between.add(new GtiLeg.Stop(table.string(table.mStopName[stop]), STOP_PREFIX + stop, table.stopLat(stop),
                                    table.stopLon(stop), millis(view, table.arrival(view, instance, position)),
                                    millis(view, table.departure(view, instance, position))));
      }
    }
    final int color = table.mRouteColor[route];
    // In this timetable, the trip's number and the moment it sets off tell this vehicle apart from all others.
    final String tripId = TRIP_PREFIX + Long.toString(table.mHeader.mPackedAtMillis / 1000, 36) + ':' + trip + ':'
                        + (view.mBase + view.mStart[instance]);
    return new GtiLeg(type, lineName(table, route), direction(table, pattern, trip),
                      table.string(table.mStopName[from]), table.string(table.mStopName[to]),
                      TransitousSource.platform(table.string(table.mStopPlatform[from]), type, language),
                      millis(view, table.departure(view, instance, board)),
                      millis(view, table.arrival(view, instance, alight)), 0, 0, false, path,
                      color < 0 ? 0 : 0xFF000000 | color)
        .withStops(between)
        .withTrip(tripId, STOP_PREFIX + from, STOP_PREFIX + to);
  }

  /** The line's short name as HVV writes it on the vehicles, or its long name for a line without one. */
  @NonNull
  static String lineName(@NonNull OfflineTimetable table, int route)
  {
    String line = table.string(table.mRouteShort[route]);
    if (line == null)
      line = table.string(table.mRouteLong[route]);
    return line != null ? line : "?";
  }

  /** Where a trip goes: its headsign, or else the last stop of its pattern. */
  @Nullable
  static String direction(@NonNull OfflineTimetable table, int pattern, int trip)
  {
    final String headsign = table.string(table.mTripHeadsign[trip]);
    if (headsign != null)
      return headsign;
    return table.string(table.mStopName[table.patternStop(pattern, table.patternLength(pattern) - 1)]);
  }

  /** GTI's coarse vehicle type for a GTFS route type, with HVV's extended types among them. */
  @VisibleForTesting
  @NonNull
  static String simpleType(int routeType)
  {
    if (routeType == 3 || routeType == 11 || (routeType >= 200 && routeType < 300)
        || (routeType >= 700 && routeType < 900) || (routeType >= 1500 && routeType < 1600) || routeType == 1700)
      return "BUS";
    if (routeType == 4 || (routeType >= 1000 && routeType < 1100) || (routeType >= 1200 && routeType < 1300))
      return "SHIP";
    // Trains of every kind, trams, the U-Bahn and the few cable cars.
    return "TRAIN";
  }

  static long millis(@NonNull OfflineTimetable.DayView view, int seconds)
  {
    return (view.mBase + seconds) * 1000;
  }

  /** A moment as the seconds that a day view counts in. */
  static int seconds(@NonNull OfflineTimetable.DayView view, long millis)
  {
    return (int) (Math.floorDiv(millis, 1000L) - view.mBase);
  }
}
