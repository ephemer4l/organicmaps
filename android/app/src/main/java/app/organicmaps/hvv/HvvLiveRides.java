package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tells the latest times of the rides of a followed connection. A connection can mix rides from several sources once
 * it has been planned again, so each ride is asked for at the source that found it. A ride from the timetable in the
 * app has no such source and is looked up in a live one.
 */
final class HvvLiveRides
{
  /** A live ride is the one looked for if the timetables of both have it leave within this time of each other. */
  private static final long SAME_RIDE_MS = 90_000;
  /** Two sources may put the same station this many meters apart. */
  private static final double SAME_STATION_M = 300;
  /** The search for a live ride starts this long before the ride leaves. */
  private static final long SEARCH_EARLY_MS = 60_000;

  /**
   * While the map shows where a vehicle is, its live times are asked for this often. GTI allows one request a second on
   * average, and Transitous gets new times about twice a minute at best.
   */
  private static final long GTI_WATCHED_MS = 10_000;
  private static final long WATCHED_MS = 30_000;
  /**
   * The countdown shows with the app closed too. It has to be right around the time that the ride leaves, and a bus can
   * lose minutes in a minute.
   */
  private static final long GTI_SOON_MS = 20_000;
  private static final long SOON_MS = 10 * 60_000;
  private static final long REFRESH_MS = 60_000;

  /** The live times have a thread of their own. On a bad network they would hold up what the user asks for. */
  private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

  private HvvLiveRides() {}

  static void execute(@NonNull Runnable task)
  {
    sExecutor.execute(task);
  }

  /**
   * How often to ask for the latest times of a ride.
   *
   * @param watched whether the user is looking at the map with the ride's vehicle on it.
   */
  static long refreshInterval(@NonNull GtiLeg ride, boolean watched, long now)
  {
    final String source = TransitSource.idOfRide(ride);
    final long departure = ride.getDepartureMillis();
    final boolean isSoon = departure != GtiLeg.UNKNOWN_TIME && Math.abs(departure - now) <= SOON_MS;
    if (!(watched || isSoon) || source == null || source.equals(OfflineSource.ID))
      return REFRESH_MS;
    if (!source.equals(GtiSource.ID))
      return WATCHED_MS;
    return watched ? GTI_WATCHED_MS : GTI_SOON_MS;
  }

  /**
   * Asks for the latest times of a ride.
   *
   * @param planned the source of the connection.
   * @return the ride with its latest times, or null if they can't be told.
   */
  @WorkerThread
  @Nullable
  static GtiLeg latest(@NonNull Context context, @NonNull TransitSource planned, @NonNull GtiLeg ride)
      throws GtiException
  {
    if (planned.isMadeUp())
      return planned.refreshRide(ride);
    if (isFromTimetable(ride))
      return find(context, ride);
    final TransitSource source = TransitSource.ofRide(context, ride, planned);
    return source == null ? null : source.refreshRide(ride);
  }

  /** Whether a ride comes from the timetable in the app and has no live times yet. */
  static boolean isFromTimetable(@NonNull GtiLeg ride)
  {
    return ride.getTripId() != null && ride.getTripId().startsWith(OfflineSource.TRIP_PREFIX);
  }

  /** Looks a ride from the timetable up in the live source for its area. */
  @WorkerThread
  @Nullable
  private static GtiLeg find(@NonNull Context context, @NonNull GtiLeg ride) throws GtiException
  {
    final double[] path = ride.getPath();
    final int n = path.length;
    if (n < 4 || ride.getFromName() == null || ride.getToName() == null
        || ride.getPlannedDepartureMillis() == GtiLeg.UNKNOWN_TIME)
      return null;
    final TransitSource live = TransitSource.forTrip(context, path[0], path[1], path[n - 2], path[n - 1]);
    if (live.isMadeUp())
      return null;
    final GtiStation from =
        HvvDepartures.findStation(live, HvvDepartures.stopKey(path[0], path[1]), path[0], path[1], ride.getFromName());
    if (from == null)
      return null;
    final TransitSource.Start start = TransitSource.Start.atStop(
        new GtiLeg.Stop(from.getName(), from.getId(), path[0], path[1], GtiLeg.UNKNOWN_TIME, GtiLeg.UNKNOWN_TIME));
    final TransitSource.Destination to = new TransitSource.Destination(
        HvvDepartures.stopKey(path[n - 2], path[n - 1]), path[n - 2], path[n - 1], ride.getToName(), true);
    final TransitSource.Options options =
        TransitSource.Options.NOW.leavingAt(ride.getPlannedDepartureMillis() - SEARCH_EARLY_MS);
    return pick(live.getRoutes(start, to, HvvConnections.MAX_CONNECTIONS, options), ride);
  }

  /** The ride among the connections found that takes the same line at the same time to the same stop, or null. */
  @Nullable
  static GtiLeg pick(@NonNull List<GtiRoute> found, @NonNull GtiLeg ride)
  {
    for (GtiRoute route : found)
    {
      for (GtiLeg leg : route.getRides())
      {
        if (isSameRide(leg, ride))
          return leg;
      }
    }
    return null;
  }

  /** Whether two sources mean the same ride: the same line at the same time from the same station to another. */
  static boolean isSameRide(@NonNull GtiLeg live, @NonNull GtiLeg ride)
  {
    if (live.getLine() == null || ride.getLine() == null || !OfflineRide.isSameLine(live.getLine(), ride.getLine())
        || live.getPlannedDepartureMillis() == GtiLeg.UNKNOWN_TIME
        || Math.abs(live.getPlannedDepartureMillis() - ride.getPlannedDepartureMillis()) > SAME_RIDE_MS)
      return false;
    if (live.getToName() != null && ride.getToName() != null
        && HvvDepartures.normalize(live.getToName()).equals(HvvDepartures.normalize(ride.getToName())))
      return true;
    final double[] a = live.getPath();
    final double[] b = ride.getPath();
    if (a.length < 2 || b.length < 2)
      return false;
    final double apart =
        HvvDepartures.distanceMeters(a[a.length - 2], a[a.length - 1], b[b.length - 2], b[b.length - 1]);
    return apart <= SAME_STATION_M;
  }
}
