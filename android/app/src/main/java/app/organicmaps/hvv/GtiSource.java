package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONException;

/** Hochbahn's GTI for a user with a Geofox login, or its mock for the username "mock". */
final class GtiSource implements TransitSource
{
  static final String ID = "gti";
  private static final int MAX_STATION_RESULTS = 10;
  private static final long REFRESH_INTERVAL_MS = 30_000;
  /** The track to the stop where a ride is boarded is searched from this many stops before it. */
  private static final int MIN_APPROACH_STOPS = 3;
  private static final int MAX_APPROACH_STOPS = 12;
  /** The search for it starts this long before the vehicle sets off, and once the map may show the vehicle. */
  private static final long APPROACH_EARLY_MS = 5 * 60_000;
  private static final int APPROACH_ROUTES = 4;
  /** Connections are searched from a little before the time that a ride leaves at. */
  private static final long SEARCH_EARLY_MS = 60_000;
  /** A ride of the same line that leaves this close to the time is the same vehicle. */
  private static final long SAME_RIDE_MS = 60_000;

  private static final int MAX_PLACES = 32;

  /** The addresses found at points, by the points' keys. */
  private static final Map<String, GtiPlace> sPlaces = new LinkedHashMap<>(16, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, GtiPlace> eldest)
    {
      return size() > MAX_PLACES;
    }
  };

  @NonNull
  private final GtiClient mClient;

  GtiSource(@NonNull GtiClient client)
  {
    mClient = client;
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
    return HvvDepartures.pickStation(
        mClient.findStationsNear(lat, lon, HvvDepartures.MAX_STATION_DISTANCE_M, MAX_STATION_RESULTS), stopName);
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int lookAheadMinutes)
      throws GtiException
  {
    return mClient.getDepartures(station, maxDepartures, lookAheadMinutes);
  }

  /**
   * GTI wants both ends as it knows them, so a position becomes the nearest address that checkName finds, and a stop
   * becomes its station. A stop of one of GTI's own rides is passed on as the station it is.
   */
  @WorkerThread
  @NonNull
  @Override
  public List<GtiRoute> getRoutes(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options)
      throws GtiException
  {
    try
    {
      final GtiPlace start = from.mStopId != null && from.mStopName != null
                               ? GtiPlace.fromStation(new GtiStation(from.mStopId, from.mStopName, null, null,
                                                                     from.mLat, from.mLon, 0))
                               : placeAt(from.mLat, from.mLon);
      final GtiStation station =
          to.mIsStop ? HvvDepartures.findStation(this, to.mKey, to.mLat, to.mLon, to.mName) : null;
      final GtiPlace dest = station != null ? GtiPlace.fromStation(station) : placeAt(to.mLat, to.mLon);
      final List<GtiRoute> routes = mClient.getRoutesToTaste(start, dest, count, options);
      return mClient.isMock() ? routes : atOwnPace(HvvTracks.onStreets(routes));
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not describe a place to GTI", e);
    }
  }

  /** GTI only knows a few paces. The walks take as long as the user needs for them, and not as somebody else does. */
  @NonNull
  private static List<GtiRoute> atOwnPace(@NonNull List<GtiRoute> routes)
  {
    final double planned = HvvPace.fromGti(GtiClient.paceWord());
    final List<GtiRoute> result = new ArrayList<>();
    for (GtiRoute route : routes)
    {
      final GtiRoute own = route.atPace(planned, HvvPace.get());
      if (own != null)
        result.add(own);
    }
    return result.isEmpty() ? routes : result;
  }

  @Override
  public boolean isMadeUp()
  {
    return mClient.isMock();
  }

  /** Asks departureCourse. The mock's rides are made up, and GTI knows nothing of them. */
  @WorkerThread
  @Nullable
  @Override
  public GtiLeg refreshRide(@NonNull GtiLeg ride) throws GtiException
  {
    final GtiLeg fresh = mClient.isMock() ? null : mClient.getCourse(ride);
    return fresh == null ? null : withApproach(fresh, System.currentTimeMillis());
  }

  /**
   * Adds the track that the vehicle takes to the stop where a ride is boarded, so that it can be shown on its way
   * there. GTI only gives tracks with connections, so the same ride is searched from one of the vehicle's stops before.
   */
  @WorkerThread
  @NonNull
  private GtiLeg withApproach(@NonNull GtiLeg ride, long now)
  {
    final HvvCourse course = ride.getCourse();
    final int from = course == null ? -1 : approachStart(course, now);
    if (from < 0)
      return ride;
    final GtiPlace start = placeOf(course.getStops().get(from));
    final GtiPlace end = placeOf(course.getStops().get(course.getBoard()));
    if (start == null || end == null)
      return ride;
    try
    {
      final Options options = Options.NOW.leavingAt(course.getPlannedMillis(from) - SEARCH_EARLY_MS);
      final GtiLeg approach = findApproach(mClient.getRoutes(start, end, APPROACH_ROUTES, options), ride, from);
      if (approach == null)
        return ride.withCourse(course.withoutTrackFrom(from));
      final double[] path = HvvTracks.onStreets(approach).getPath();
      return ride.withCourse(course.withTrack(new HvvCourse.Track(from, course.getBoard(), path)));
    }
    catch (GtiException e)
    {
      // Without the track, the vehicle moves along straight lines from stop to stop.
      final boolean isAnswer = e.getKind() == GtiException.Kind.NO_ROUTE || e.getKind() == GtiException.Kind.SERVER;
      return isAnswer ? ride.withCourse(course.withoutTrackFrom(from)) : ride;
    }
  }

  /**
   * The stop to search the track to the boarded stop from, or -1 if there is no need to. It is the one where the
   * vehicle is, unless that is so far away that another line would be faster, or so close that walking would. After a
   * search in vain, the next one waits until the vehicle has come some stops closer.
   */
  @VisibleForTesting
  static int approachStart(@NonNull HvvCourse course, long now)
  {
    final int board = course.getBoard();
    final long first = course.getPlannedMillis(0);
    if (first == GtiLeg.UNKNOWN_TIME || now < first - APPROACH_EARLY_MS || course.lastStop(now) >= board
        || now < course.getPlannedMillis(board) - HvvTrip.VEHICLE_EARLY_MS)
      return -1;
    final int nearest = Math.max(0, board - MIN_APPROACH_STOPS);
    final int from = Math.min(nearest, Math.max(course.lastStop(now), board - MAX_APPROACH_STOPS));
    if (course.getPlannedMillis(from) == GtiLeg.UNKNOWN_TIME || course.hasTrackFrom(from))
      return -1;
    final int searched = course.getSearchedFrom();
    final boolean isCloser =
        searched < 0 || from >= searched + MIN_APPROACH_STOPS || (from == nearest && from > searched);
    return isCloser ? from : -1;
  }

  /** The ride among the connections found that is the same vehicle on its way there, or null. */
  @VisibleForTesting
  @Nullable
  static GtiLeg findApproach(@NonNull List<GtiRoute> found, @NonNull GtiLeg ride, int from)
  {
    final HvvCourse course = ride.getCourse();
    final String line = ride.getLine();
    if (course == null || line == null)
      return null;
    for (GtiRoute route : found)
    {
      for (GtiLeg leg : route.getRides())
      {
        final long apart = leg.getPlannedDepartureMillis() - course.getPlannedMillis(from);
        if (leg.getLine() != null && OfflineRide.isSameLine(leg.getLine(), line) && Math.abs(apart) <= SAME_RIDE_MS
            && leg.getPath().length >= 6 && isSameStop(leg, course.getStops().get(course.getBoard())))
          return leg;
      }
    }
    return null;
  }

  private static boolean isSameStop(@NonNull GtiLeg leg, @NonNull GtiLeg.Stop stop)
  {
    if (stop.getId() != null && stop.getId().equals(leg.getToStopId()))
      return true;
    return stop.getName() != null && leg.getToName() != null
        && HvvDepartures.normalize(stop.getName()).equals(HvvDepartures.normalize(leg.getToName()));
  }

  @Nullable
  private static GtiPlace placeOf(@NonNull GtiLeg.Stop stop)
  {
    if (stop.getId() == null || stop.getName() == null || !stop.hasPosition())
      return null;
    try
    {
      return GtiPlace.fromStation(
          new GtiStation(stop.getId(), stop.getName(), null, null, stop.getLat(), stop.getLon(), 0));
    }
    catch (JSONException e)
    {
      return null;
    }
  }

  @Override
  public double getPlanningPace()
  {
    return mClient.isMock() ? HvvPace.USUAL : HvvPace.get();
  }

  /** The address that GTI knows at a point, or the bare point if it knows none. */
  @WorkerThread
  @NonNull
  private GtiPlace placeAt(double lat, double lon) throws GtiException, JSONException
  {
    // Planning a way with stops asks about the same places over and over. The mock makes its places up.
    final String key = mClient.isMock() ? null : HvvDepartures.stopKey(lat, lon);
    synchronized (sPlaces)
    {
      final GtiPlace known = sPlaces.get(key);
      if (known != null)
        return known;
    }
    final GtiPlace place = mClient.findPlaceAt(lat, lon);
    if (place == null)
      return GtiPlace.atCoordinate(lat, lon);
    if (key != null)
    {
      synchronized (sPlaces)
      {
        sPlaces.put(key, place);
      }
    }
    return place;
  }

  @Override
  public long getRefreshIntervalMs()
  {
    return REFRESH_INTERVAL_MS;
  }

  @NonNull
  @Override
  public String getCreditName()
  {
    return "HVV";
  }

  @NonNull
  @Override
  public String getCreditUrl()
  {
    return "https://www.hvv.de";
  }
}
