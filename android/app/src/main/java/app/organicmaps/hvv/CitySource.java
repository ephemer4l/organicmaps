package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.cities.Api;
import app.organicmaps.cities.Call;
import app.organicmaps.cities.City;
import app.organicmaps.cities.CityException;
import app.organicmaps.cities.Departure;
import app.organicmaps.cities.Place;
import app.organicmaps.cities.Ride;
import app.organicmaps.cities.Search;
import app.organicmaps.cities.Stop;
import app.organicmaps.cities.Time;
import app.organicmaps.cities.Vehicle;
import app.organicmaps.sdk.util.log.Logger;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONException;

/**
 * Turns what a {@link City} answers into what the rest of the app works with. A city only knows rides. This adds the
 * walks to them on the downloaded maps, and it leaves out the connections that the user can't get to or doesn't want.
 */
final class CitySource implements TransitSource
{
  private static final String TAG = CitySource.class.getSimpleName();
  /** In front of the city's id in the id of its source, and in front of both in the names of its trips. */
  private static final String PREFIX = "city:";
  private static final long REFRESH_INTERVAL_MS = 60_000;
  /** A departure that left longer ago than this is no longer on the board. */
  private static final long DEPARTED_SLACK_MS = 60_000;
  /** The city may reckon with somebody who walks a bit faster. */
  private static final long HURRY_MS = 90_000;
  private static final int MIN_CHANGE_S = 60;
  /** Whoever changes to a stop this close doesn't have to be told the way. */
  private static final double SAME_PLACE_M = 30;
  /** A shape that begins or ends further than this from its stop is that of the whole trip. */
  private static final double AT_STOP_M = 150;
  private static final double SAME_PASS_M = 20;
  /** A search for a ride that is known begins this long before it leaves. */
  private static final long SEARCH_EARLY_MS = 2 * 60_000;

  /** Something to ask the city. */
  private interface Question<T>
  {
    @Nullable
    T ask() throws IOException, JSONException;
  }

  @NonNull
  private final City mCity;
  @NonNull
  private final Api mApi;
  @NonNull
  private final OfflineWalks.Finder mWalks;

  CitySource(@NonNull City city, @NonNull Api api)
  {
    this(city, api, OfflineWalks.MAPS);
  }

  @VisibleForTesting
  CitySource(@NonNull City city, @NonNull Api api, @NonNull OfflineWalks.Finder walks)
  {
    mCity = city;
    mApi = api;
    mWalks = walks;
  }

  /** The id of the city whose source has the given id, or null if it is another source. */
  @Nullable
  static String cityOf(@NonNull String sourceId)
  {
    return sourceId.startsWith(PREFIX) ? sourceId.substring(PREFIX.length()) : null;
  }

  /** The id of the source that has given a trip its name, or null if no city has. */
  @Nullable
  static String idOfTrip(@NonNull String tripId)
  {
    final int end = tripId.startsWith(PREFIX) ? tripId.indexOf(':', PREFIX.length()) : -1;
    return end < 0 ? null : tripId.substring(0, end);
  }

  @NonNull
  @Override
  public String getId()
  {
    return PREFIX + mCity.getId();
  }

  @NonNull
  @Override
  public String getCreditName()
  {
    return mCity.getCreditName();
  }

  @NonNull
  @Override
  public String getCreditUrl()
  {
    return mCity.getCreditUrl();
  }

  @Override
  public long getRefreshIntervalMs()
  {
    return REFRESH_INTERVAL_MS;
  }

  @Override
  public boolean canLeaveOutLongDistance()
  {
    return true;
  }

  /** The pace rounded to a tenth, which is as much as a stranger needs to know. */
  @Override
  public double getPlanningPace()
  {
    return Math.round(HvvPace.get() * 10) / 10.0;
  }

  @WorkerThread
  @Nullable
  @Override
  public GtiStation findStation(double lat, double lon, @NonNull String stopName) throws GtiException
  {
    final List<Stop> stops = ask(() -> mCity.findStops(mApi, lat, lon));
    if (stops == null)
      return null;
    final List<GtiStation> stations = new ArrayList<>();
    for (Stop stop : stops)
    {
      final double distance = HvvDepartures.distanceMeters(lat, lon, stop.getLat(), stop.getLon());
      stations.add(new GtiStation(stop.getId(), stop.getName(), null, null, stop.getLat(), stop.getLon(),
                                  (int) Math.round(distance)));
    }
    return HvvDepartures.pickStation(stations, stopName);
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int lookAheadMinutes)
      throws GtiException
  {
    final Stop stop = new Stop(station.getId(), station.getName(), station.getLat(), station.getLon());
    final List<Departure> found = ask(() -> mCity.findDepartures(mApi, stop, lookAheadMinutes));
    if (found == null)
      throw new GtiException(GtiException.Kind.SERVER, getCreditName() + " has no departures");
    final long now = System.currentTimeMillis();
    final List<Departure> departures = new ArrayList<>();
    for (Departure departure : found)
    {
      final Time time = departure.getTime();
      if (time.getExpectedMillis() >= now - DEPARTED_SLACK_MS
          && time.getPlannedMillis() <= now + lookAheadMinutes * 60_000L)
        departures.add(departure);
    }
    Collections.sort(departures,
                     (a, b) -> Long.compare(a.getTime().getExpectedMillis(), b.getTime().getExpectedMillis()));

    final List<GtiDeparture> board = new ArrayList<>();
    for (Departure departure : departures.subList(0, Math.min(maxDepartures, departures.size())))
    {
      final Time time = departure.getTime();
      final String type = typeOf(departure.getLine().getVehicle());
      board.add(new GtiDeparture(departure.getLine().getName(), departure.getDirection(), type,
                                 (int) Math.floorDiv(time.getPlannedMillis() - now, 60_000L), delaySeconds(time),
                                 departure.isCancelled(), platform(departure.getPlatform(), type), null,
                                 TransitousSource.parseColor(departure.getLine().getColor())));
    }
    return board;
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiRoute> getRoutes(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options)
      throws GtiException
  {
    final long time = options.mTimeMillis != 0 ? options.mTimeMillis : System.currentTimeMillis();
    final Search search =
        new Search(new Place(from.mLat, from.mLon, from.mStopName, from.mStopId),
                   new Place(to.mLat, to.mLon, to.mName, null), time, options.mArriveBy, count, getPlanningPace());
    final List<List<Ride>> found = ask(() -> mCity.findConnections(mApi, search));
    final List<GtiRoute> routes = new ArrayList<>();
    if (found == null)
      return routes;
    for (List<Ride> rides : found)
    {
      final GtiRoute route = rides.isEmpty() ? null : toRoute(rides, from, to, options, time);
      if (route != null)
        routes.add(route);
    }
    Collections.sort(routes, (a, b) -> Long.compare(a.getStartMillis(), b.getStartMillis()));
    // The last ones are the best for arriving in time.
    while (routes.size() > count)
      routes.remove(options.mArriveBy ? 0 : routes.size() - 1);
    addWalk(routes, from, to, count, options, time);
    return HvvTracks.onStreets(routes);
  }

  /** Adds the walk all the way if nobody gets there sooner. */
  private void addWalk(@NonNull List<GtiRoute> routes, @NonNull Start from, @NonNull Destination to, int count,
                       @NonNull Options options, long time)
  {
    if (from.mStopId != null || routes.isEmpty())
      return;
    final double line = HvvDepartures.distanceMeters(from.mLat, from.mLon, to.mLat, to.mLon);
    long earliest = Long.MAX_VALUE;
    long latest = Long.MIN_VALUE;
    for (GtiRoute route : routes)
    {
      earliest = Math.min(earliest, route.getEndMillis());
      latest = Math.max(latest, route.getStartMillis());
    }
    final long straight = Math.round(line / getPlanningPace() * 1000);
    if (options.mArriveBy ? time - straight < latest : time + straight > earliest)
      return;
    final OfflineWalks.Walk walk = OfflineWalks.between(mWalks, from.mLat, from.mLon, to.mLat, to.mLon);
    final long millis = walk.mSeconds * 1000L;
    if (walk.mSeconds == OfflineWalks.NO_WAY || (options.mArriveBy ? time - millis < latest : time + millis > earliest))
      return;
    final long begin = options.mArriveBy ? time - millis : time;
    final GtiRoute route = new GtiRoute(
        Collections.singletonList(walkLeg("FOOTPATH", from.mStopName, to.mName, begin, walk.mSeconds, walk.mWay)),
        walk.mSeconds / 60);
    routes.add(options.mArriveBy ? routes.size() : 0, route);
    if (routes.size() > count)
      routes.remove(options.mArriveBy ? 0 : routes.size() - 1);
  }

  /** The rides with the walks in between, or null if the user can't get to them or doesn't want one of them. */
  @Nullable
  private GtiRoute toRoute(@NonNull List<Ride> rides, @NonNull Start from, @NonNull Destination to,
                           @NonNull Options options, long time)
  {
    for (Ride ride : rides)
    {
      if (options.mRegionalOnly && ride.getLine().getVehicle() == Vehicle.LONG_DISTANCE_TRAIN)
        return null;
    }
    final List<GtiLeg> legs = new ArrayList<>();
    final GtiLeg first = toLeg(rides.get(0));
    final Stop begin = firstOf(rides.get(0)).getStop();
    final boolean isThere =
        from.mStopId != null && (from.mStopId.equals(begin.getId()) || isClose(from.mLat, from.mLon, begin));
    if (!isThere)
    {
      final OfflineWalks.Walk walk = OfflineWalks.between(mWalks, from.mLat, from.mLon, begin.getLat(), begin.getLon());
      final long leave = first.getDepartureMillis() - walk.mSeconds * 1000L;
      if (walk.mSeconds == OfflineWalks.NO_WAY || (!options.mArriveBy && leave < time - HURRY_MS))
        return null;
      legs.add(walkLeg("FOOTPATH", from.mStopName, begin.getName(), leave, walk.mSeconds, walk.mWay));
    }
    legs.add(first);
    for (int i = 1; i < rides.size(); i++)
    {
      final GtiLeg next = toLeg(rides.get(i));
      legs.add(change(rides.get(i - 1), legs.get(legs.size() - 1), rides.get(i), next));
      legs.add(next);
    }
    final GtiLeg last = legs.get(legs.size() - 1);
    final Stop end = lastOf(rides.get(rides.size() - 1)).getStop();
    long arrival = last.getArrivalMillis();
    if (!(to.mIsStop && isClose(to.mLat, to.mLon, end)))
    {
      final OfflineWalks.Walk walk = OfflineWalks.between(mWalks, end.getLat(), end.getLon(), to.mLat, to.mLon);
      if (walk.mSeconds == OfflineWalks.NO_WAY)
        return null;
      legs.add(walkLeg("FOOTPATH", end.getName(), to.mName, arrival, walk.mSeconds, walk.mWay));
      arrival += walk.mSeconds * 1000L;
    }
    if (options.mArriveBy && arrival > time + HURRY_MS)
      return null;
    return new GtiRoute(legs, (int) ((arrival - legs.get(0).getDepartureMillis()) / 60_000));
  }

  /** What the user does between two rides. */
  @NonNull
  private GtiLeg change(@NonNull Ride before, @NonNull GtiLeg arriving, @NonNull Ride after, @NonNull GtiLeg leaving)
  {
    final Call from = lastOf(before);
    final Call to = firstOf(after);
    final Stop a = from.getStop();
    final Stop b = to.getStop();
    final long arrival = arriving.getArrivalMillis();
    if (from.getPlatform() != null && from.getPlatform().equals(to.getPlatform()) && a.getName().equals(b.getName()))
      return walkLeg("CHANGE_SAME_PLATFORM", a.getName(), b.getName(), arrival, 0,
                     new double[] {a.getLat(), a.getLon(), b.getLat(), b.getLon()});
    double[] way = {a.getLat(), a.getLon(), b.getLat(), b.getLon()};
    int seconds = MIN_CHANGE_S;
    if (HvvDepartures.distanceMeters(a.getLat(), a.getLon(), b.getLat(), b.getLon()) > SAME_PLACE_M)
    {
      final OfflineWalks.Walk walk = OfflineWalks.between(mWalks, a.getLat(), a.getLon(), b.getLat(), b.getLon());
      way = walk.mWay;
      if (walk.mSeconds != OfflineWalks.NO_WAY)
        seconds = Math.max(seconds, walk.mSeconds);
    }
    // The city knows its stations better, and it takes the change to be long enough.
    final long gap = Math.max(leaving.getPlannedDepartureMillis() - arriving.getPlannedArrivalMillis(),
                              leaving.getDepartureMillis() - arrival);
    return walkLeg("CHANGE", a.getName(), b.getName(), arrival, (int) Math.max(0, Math.min(seconds, gap / 1000)), way);
  }

  @WorkerThread
  @Nullable
  @Override
  public GtiLeg refreshRide(@NonNull GtiLeg ride) throws GtiException
  {
    final String tripId = ride.getTripId();
    final String prefix = getId() + ':';
    if (tripId != null && tripId.startsWith(prefix))
    {
      final Ride trip = ask(() -> mCity.findTrip(mApi, tripId.substring(prefix.length())));
      if (trip != null)
        return onTrip(ride, trip, System.currentTimeMillis());
    }
    return searchAgain(ride);
  }

  /** Finds a ride with its latest times among the connections from the one of its stops to the other. */
  @Nullable
  private GtiLeg searchAgain(@NonNull GtiLeg ride) throws GtiException
  {
    final double[] path = ride.getPath();
    final int n = path.length;
    if (n < 4 || ride.getPlannedDepartureMillis() == GtiLeg.UNKNOWN_TIME)
      return null;
    final Search search = new Search(new Place(path[0], path[1], ride.getFromName(), ride.getFromStopId()),
                                     new Place(path[n - 2], path[n - 1], ride.getToName(), ride.getToStopId()),
                                     ride.getPlannedDepartureMillis() - SEARCH_EARLY_MS, false,
                                     HvvConnections.MAX_CONNECTIONS, getPlanningPace());
    final List<List<Ride>> found = ask(() -> mCity.findConnections(mApi, search));
    if (found == null)
      return null;
    final List<GtiRoute> routes = new ArrayList<>();
    for (List<Ride> rides : found)
    {
      final List<GtiLeg> legs = new ArrayList<>();
      for (Ride other : rides)
        legs.add(toLeg(other));
      if (!legs.isEmpty())
        routes.add(new GtiRoute(legs, -1));
    }
    final GtiLeg live = HvvLiveRides.pick(routes, ride);
    // The line on the map stays as it is.
    return live == null ? null : live.withPath(path);
  }

  /** The ride with the latest times of its trip, or null if the trip doesn't call at its stops. */
  @VisibleForTesting
  @Nullable
  GtiLeg onTrip(@NonNull GtiLeg ride, @NonNull Ride trip, long now)
  {
    final List<Call> calls = trip.getCalls();
    final int board = findCall(calls, 0, ride.getFromStopId(), ride.getFromName(), ride.getPlannedDepartureMillis());
    final int alight =
        board < 0 ? -1
                  : findCall(calls, board + 1, ride.getToStopId(), ride.getToName(), ride.getPlannedArrivalMillis());
    if (alight < 0)
      return null;
    final Call from = calls.get(board);
    final Call to = calls.get(alight);
    final Time departure = from.getDeparture() != null ? from.getDeparture() : from.getArrival();
    final Time arrival = to.getArrival() != null ? to.getArrival() : to.getDeparture();
    if (departure == null || arrival == null)
      return null;

    final List<GtiLeg.Stop> stops = new ArrayList<>();
    final long[] planned = new long[alight + 1];
    boolean isLive = false;
    for (int i = 0; i <= alight; i++)
    {
      final Call call = calls.get(i);
      stops.add(toStop(call));
      final Time time = call.getDeparture() != null ? call.getDeparture() : call.getArrival();
      planned[i] = time == null ? GtiLeg.UNKNOWN_TIME : time.getPlannedMillis();
      isLive |= time != null && time.isLive();
    }
    final double[] shape = trip.getShape();
    final HvvCourse.Track track = shape != null && shape.length >= 4
                                    ? new HvvCourse.Track(0, alight, cut(shape, calls.get(0), to))
                                    : new HvvCourse.Track(board, alight, ride.getPath());
    final HvvCourse course = new HvvCourse(stops, board, planned, isLive, now, Collections.singletonList(track))
                                 .withTracksOf(ride.getCourse());
    final String platform = platform(from.getPlatform(), ride.getType());
    return new GtiLeg(ride.getType(), ride.getLine(), ride.getDirection(), ride.getFromName(), ride.getToName(),
                      platform != null ? platform : ride.getPlatform(), departure.getPlannedMillis(),
                      arrival.getPlannedMillis(), delaySeconds(departure), delaySeconds(arrival),
                      trip.isCancelled() || from.isCancelled() || to.isCancelled(), ride.getPath(), ride.getColor())
        .withStops(stopsBetween(calls, board, alight))
        .withTrip(ride.getTripId(), ride.getFromStopId(), ride.getToStopId())
        .withNotices(trip.getNotices().isEmpty() ? ride.getNotices() : noticesOf(trip))
        .withCourse(course);
  }

  /** The call at a stop, by its id or else by its name. A line in a ring has two of them, so the time tells. */
  private static int findCall(@NonNull List<Call> calls, int begin, @Nullable String id, @Nullable String name,
                              long planned)
  {
    for (boolean byId : new boolean[] {true, false})
    {
      int best = -1;
      long bestApart = Long.MAX_VALUE;
      for (int i = begin; i < calls.size(); i++)
      {
        final Call call = calls.get(i);
        final Stop stop = call.getStop();
        final boolean isSame =
            byId ? stop.getId().equals(id)
                 : name != null && HvvDepartures.normalize(name).equals(HvvDepartures.normalize(stop.getName()));
        if (!isSame)
          continue;
        final Time time = call.getDeparture() != null ? call.getDeparture() : call.getArrival();
        final long apart =
            time == null || planned == GtiLeg.UNKNOWN_TIME ? i : Math.abs(time.getPlannedMillis() - planned);
        if (apart < bestApart)
        {
          best = i;
          bestApart = apart;
        }
      }
      if (best >= 0)
        return best;
    }
    return -1;
  }

  /** A ride as the app shows it. */
  @VisibleForTesting
  @NonNull
  GtiLeg toLeg(@NonNull Ride ride)
  {
    final List<Call> calls = ride.getCalls();
    final Call from = firstOf(ride);
    final Call to = lastOf(ride);
    final Time departure = from.getDeparture() != null ? from.getDeparture() : from.getArrival();
    final Time arrival = to.getArrival() != null ? to.getArrival() : to.getDeparture();
    if (departure == null || arrival == null)
      throw new IllegalArgumentException("The ride on " + ride.getLine().getName() + " has no times at its ends");
    final String type = typeOf(ride.getLine().getVehicle());
    final double[] shape = ride.getShape();
    final String tripId = ride.getTripId();
    return new GtiLeg(type, ride.getLine().getName(), ride.getDirection(), from.getStop().getName(),
                      to.getStop().getName(), platform(from.getPlatform(), type), departure.getPlannedMillis(),
                      arrival.getPlannedMillis(), delaySeconds(departure), delaySeconds(arrival),
                      ride.isCancelled() || from.isCancelled() || to.isCancelled(),
                      shape != null && shape.length >= 4 ? cut(shape, from, to) : line(calls),
                      TransitousSource.parseColor(ride.getLine().getColor()))
        .withStops(stopsBetween(calls, 0, calls.size() - 1))
        .withTrip(tripId == null ? null : getId() + ':' + tripId, from.getStop().getId(), to.getStop().getId())
        .withNotices(noticesOf(ride));
  }

  /** The stops of a ride on the way, without those that the vehicle leaves out. */
  @NonNull
  private static List<GtiLeg.Stop> stopsBetween(@NonNull List<Call> calls, int first, int last)
  {
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    for (Call call : calls.subList(first + 1, last))
    {
      if (!call.isCancelled())
        stops.add(toStop(call));
    }
    return stops;
  }

  @NonNull
  private static GtiLeg.Stop toStop(@NonNull Call call)
  {
    final Stop stop = call.getStop();
    return new GtiLeg.Stop(stop.getName(), stop.getId(), stop.getLat(), stop.getLon(), expected(call.getArrival()),
                           expected(call.getDeparture()));
  }

  private static long expected(@Nullable Time time)
  {
    return time == null ? GtiLeg.UNKNOWN_TIME : time.getExpectedMillis();
  }

  private static int delaySeconds(@NonNull Time time)
  {
    return (int) ((time.getExpectedMillis() - time.getPlannedMillis()) / 1000);
  }

  @NonNull
  private static List<HvvNotice> noticesOf(@NonNull Ride ride)
  {
    final List<HvvNotice> notices = new ArrayList<>();
    for (Ride.Notice notice : ride.getNotices())
    {
      if (notice.getTitle() != null || notice.getText() != null)
        notices.add(new HvvNotice(null, null, notice.getTitle(), notice.getText(), notice.getUrl()));
    }
    // The same notice can come more than once.
    return HvvNotice.merge(Collections.emptyList(), notices);
  }

  /** The part of a shape between two stops. The shape of a ride can be that of its whole trip. */
  @NonNull
  private static double[] cut(@NonNull double[] shape, @NonNull Call from, @NonNull Call to)
  {
    final HvvGeo.Path path = new HvvGeo.Path(shape);
    final Stop a = from.getStop();
    final Stop b = to.getStop();
    final int n = shape.length;
    if (isClose(shape[0], shape[1], a, AT_STOP_M) && isClose(shape[n - 2], shape[n - 1], b, AT_STOP_M))
      return shape;
    final HvvGeo.Projection begin = path.projectFirst(a.getLat(), a.getLon(), 0, SAME_PASS_M);
    final HvvGeo.Projection end = path.projectFirst(b.getLat(), b.getLon(), begin.mAlong, SAME_PASS_M);
    final double[] part = path.between(begin.mAlong, end.mAlong);
    return part.length >= 4 ? part : new double[] {a.getLat(), a.getLon(), b.getLat(), b.getLon()};
  }

  /** Straight lines from stop to stop, for a ride without a shape. */
  @NonNull
  private static double[] line(@NonNull List<Call> calls)
  {
    final double[] line = new double[2 * calls.size()];
    for (int i = 0; i < calls.size(); i++)
    {
      line[2 * i] = calls.get(i).getStop().getLat();
      line[2 * i + 1] = calls.get(i).getStop().getLon();
    }
    return line;
  }

  private static boolean isClose(double lat, double lon, @NonNull Stop stop)
  {
    return isClose(lat, lon, stop, SAME_PLACE_M);
  }

  private static boolean isClose(double lat, double lon, @NonNull Stop stop, double meters)
  {
    return HvvDepartures.distanceMeters(lat, lon, stop.getLat(), stop.getLon()) <= meters;
  }

  @NonNull
  private static Call firstOf(@NonNull Ride ride)
  {
    return ride.getCalls().get(0);
  }

  @NonNull
  private static Call lastOf(@NonNull Ride ride)
  {
    return ride.getCalls().get(ride.getCalls().size() - 1);
  }

  @NonNull
  private static GtiLeg walkLeg(@NonNull String type, @Nullable String from, @Nullable String to, long begin,
                                int seconds, @NonNull double[] way)
  {
    return new GtiLeg(type, null, null, from, to, null, begin, begin + seconds * 1000L, 0, 0, false, way, 0);
  }

  /** What GTI calls such a vehicle, as the rest of the app does. */
  @NonNull
  private static String typeOf(@NonNull Vehicle vehicle)
  {
    switch (vehicle)
    {
    case BUS: return "BUS";
    case FERRY: return "SHIP";
    default: return "TRAIN";
    }
  }

  /** A platform that is only a number gets the word for it. */
  @Nullable
  private String platform(@Nullable String platform, @NonNull String type)
  {
    if (platform == null || platform.isEmpty())
      return null;
    return platform.length() <= 3 ? TransitousSource.platform(platform, type, mApi.getLanguage()) : platform;
  }

  /** Asks the city, and makes the app's own exceptions of its errors. */
  @WorkerThread
  @Nullable
  private <T> T ask(@NonNull Question<T> question) throws GtiException
  {
    try
    {
      return question.ask();
    }
    catch (CityException e)
    {
      switch (e.getKind())
      {
      case KEYS: throw new GtiException(GtiException.Kind.AUTH, e.getMessage(), e);
      case TOO_MANY: throw new GtiException(GtiException.Kind.RATE_LIMIT, e.getMessage(), e);
      default: throw new GtiException(GtiException.Kind.SERVER, getCreditName() + ": " + e.getMessage(), e);
      }
    }
    catch (IOException e)
    {
      // Somebody else can still answer if only this server is gone.
      final GtiException.Kind kind = HvvNetwork.isConnected() ? GtiException.Kind.SERVER : GtiException.Kind.NETWORK;
      throw new GtiException(kind, getCreditName() + ": " + e.getMessage(), e);
    }
    catch (JSONException | RuntimeException e)
    {
      Logger.e(TAG, "Could not read the answer of " + mCity.getId(), e);
      throw new GtiException(GtiException.Kind.SERVER, getCreditName() + ": " + e.getMessage(), e);
    }
  }
}
