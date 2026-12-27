package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Plans the rest of a followed connection again while the user is on a ride. Someone who knows the network would do
 * it the same way: the search starts at the next stop where they could still get off and at the time the vehicle gets
 * there. From there the source can keep them on the same vehicle for as long as it likes or get them off and onto
 * another line. The ride they are on is then joined to what it finds.
 */
final class HvvReplan
{
  /** A change from the ride to another vehicle takes at least this long. */
  static final long MIN_CHANGE_MS = 60_000;
  /** The same line leaving a stop this close to when the ride is there is the ride going on. */
  static final long SAME_VEHICLE_MS = 90_000;
  /** Two sources may put the same station this many meters apart. */
  private static final double SAME_STATION_M = 300;
  /** A walk shorter than this, in meters, is just standing at the stop. */
  private static final double NO_WALK_M = 30;
  /** A connection that should have set off longer ago than this can't be followed any more. */
  private static final long LEFT_SLACK_MS = 60_000;

  /** Where the search begins: a stop of the ride the user is on, and when the vehicle is there. */
  static final class Board
  {
    /** The ride, counted among the rides of the trip. */
    final int mRide;
    /** The stop's index among the ride's stops on the way, or their number for the stop where the ride is left. */
    final int mStop;
    @NonNull
    final GtiLeg.Stop mPlace;
    /** When the vehicle gets to the stop, and when it leaves it again or {@link GtiLeg#UNKNOWN_TIME}. */
    final long mArrivalMillis;
    final long mDepartureMillis;

    Board(int ride, int stop, @NonNull GtiLeg.Stop place, long arrivalMillis, long departureMillis)
    {
      mRide = ride;
      mStop = stop;
      mPlace = place;
      mArrivalMillis = arrivalMillis;
      mDepartureMillis = departureMillis;
    }
  }

  /** The connection to follow instead, and whether it keeps the user on the vehicle they are on. */
  static final class Choice
  {
    @NonNull
    final GtiRoute mRoute;
    final boolean mStayOn;

    Choice(@NonNull GtiRoute route, boolean stayOn)
    {
      mRoute = route;
      mStayOn = stayOn;
    }
  }

  private HvvReplan() {}

  /**
   * The next stop of a ride that its vehicle gets to at a time or later, or else the one where the ride ends.
   *
   * @param index the ride's index among the rides of its connection.
   */
  @NonNull
  static Board nextStop(@NonNull GtiLeg ride, int index, long time)
  {
    final List<GtiLeg.Stop> stops = ride.getStops();
    final int count = stops == null ? 0 : stops.size();
    for (int i = 0; i < count; i++)
    {
      final GtiLeg.Stop stop = stops.get(i);
      final long arrival =
          stop.getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stop.getArrivalMillis() : stop.getLeaveMillis();
      if (arrival != GtiLeg.UNKNOWN_TIME && arrival >= time)
        return new Board(index, i, stop, arrival, stop.getDepartureMillis());
    }
    return endOf(ride, index, time);
  }

  /** The stop where a ride ends, at its time or at another one if it has none. */
  @NonNull
  static Board endOf(@NonNull GtiLeg ride, int index, long time)
  {
    final double[] path = ride.getPath();
    final int n = path.length;
    final long arrival = ride.getArrivalMillis();
    final GtiLeg.Stop last = new GtiLeg.Stop(ride.getToName(), ride.getToStopId(), n >= 2 ? path[n - 2] : Double.NaN,
                                             n >= 2 ? path[n - 1] : Double.NaN, arrival, GtiLeg.UNKNOWN_TIME);
    return new Board(index, ride.getStops() == null ? 0 : ride.getStops().size(), last,
                     arrival == GtiLeg.UNKNOWN_TIME ? time : arrival, GtiLeg.UNKNOWN_TIME);
  }

  /**
   * Picks the best one of the connections that the search from the board found and that the user can still catch. One
   * that is the rest of the planned connection again is no other.
   *
   * @param ride the ride the user is on.
   * @param planned the rides of the planned connection from the one the user is on.
   * @return the choice, or null if there is no other connection.
   */
  @Nullable
  static Choice pick(@NonNull GtiLeg ride, @NonNull Board board, @NonNull List<GtiRoute> found,
                     @NonNull List<GtiLeg> planned)
  {
    Choice best = null;
    for (GtiRoute route : found)
    {
      final Choice choice = join(ride, board, route);
      if (choice == null || choice.mRoute.isCancelled() || isSameRides(choice.mRoute.getRides(), planned))
        continue;
      if (best == null || isBetter(choice.mRoute, best.mRoute))
        best = choice;
    }
    return best;
  }

  /**
   * The ride up to the board, followed by a connection found from there. A connection that begins with the same
   * vehicle carries the ride on.
   *
   * @return the joined connection, or null if its first vehicle leaves before the user can get to it.
   */
  @Nullable
  static Choice join(@NonNull GtiLeg ride, @NonNull Board board, @NonNull GtiRoute found)
  {
    final List<GtiLeg> legs = found.getLegs();
    int first = 0;
    while (first < legs.size() && !legs.get(first).isRide() && isNoWalk(legs.get(first)))
      first++;
    final List<GtiLeg> rest = new ArrayList<>(legs.subList(first, legs.size()));
    final GtiLeg upToBoard = ride.endingAt(stopIndex(ride, board));
    final List<GtiLeg> joined = new ArrayList<>();
    final boolean stayOn = !rest.isEmpty() && rest.get(0).isRide() && isSameVehicle(ride, board, rest.get(0));
    if (stayOn)
    {
      joined.add(upToBoard.joinedWith(rest.get(0)));
      joined.addAll(rest.subList(1, rest.size()));
    }
    else
    {
      if (!canCatch(board, rest))
        return null;
      joined.add(upToBoard);
      joined.addAll(rest);
    }
    return new Choice(new GtiRoute(joined, -1), stayOn);
  }

  /**
   * Picks the best one of the connections that a search from where the user is found and that don't set off before now.
   * The source thinks the ride the user is heading for can still be caught if it offers that ride at its time again,
   * so such a connection is no other.
   *
   * @param ridesLeft the rides of the planned connection from the one the user is on or heading for.
   * @return the connection, or null if there is no other.
   */
  @Nullable
  static GtiRoute pickFromHere(@NonNull List<GtiRoute> found, @NonNull List<GtiLeg> ridesLeft, long now)
  {
    GtiRoute best = null;
    for (GtiRoute route : found)
    {
      final long start = route.getStartMillis();
      if (route.isCancelled() || (start != GtiLeg.UNKNOWN_TIME && start < now - LEFT_SLACK_MS))
        continue;
      if (best == null || isBetter(route, best))
        best = route;
    }
    if (best == null || ridesLeft.isEmpty() || best.getRides().isEmpty())
      return best;
    final GtiLeg heading = ridesLeft.get(0);
    final GtiLeg first = best.getRides().get(0);
    final boolean same =
        isSameLine(heading, first) && isClose(heading.getDepartureMillis(), first.getDepartureMillis());
    return same ? null : best;
  }

  /** The connections that don't begin with a ride that has left already, which a source can still offer for a while. */
  @NonNull
  static List<GtiRoute> withoutRide(@NonNull List<GtiRoute> found, @NonNull GtiLeg left)
  {
    final List<GtiRoute> others = new ArrayList<>();
    for (GtiRoute route : found)
    {
      final GtiLeg first = route.getRides().isEmpty() ? null : route.getRides().get(0);
      if (first == null || !isSameLine(left, first) || !isClose(left.getDepartureMillis(), first.getDepartureMillis()))
        others.add(route);
    }
    return others;
  }

  /**
   * The index of the board's stop among the ride's stops on the way, or their number for the stop where the ride is
   * left. The latest times may have come with a different list of stops since the board was found, so the stop is
   * looked up by its id or its name.
   */
  static int stopIndex(@NonNull GtiLeg ride, @NonNull Board board)
  {
    final List<GtiLeg.Stop> stops = ride.getStops();
    final int count = stops == null ? 0 : stops.size();
    final GtiLeg.Stop place = board.mPlace;
    // Where it was, unless that is another stop now.
    if (board.mStop < count && isSameStop(place, stops.get(board.mStop).getId(), stops.get(board.mStop).getName()))
      return board.mStop;
    if (board.mStop >= count && isSameStop(place, ride.getToStopId(), ride.getToName()))
      return count;
    // Otherwise the stop of that id or name nearest to where it was.
    int found = -1;
    for (int i = 0; i < count; i++)
    {
      final GtiLeg.Stop stop = stops.get(i);
      if (isSameStop(place, stop.getId(), stop.getName())
          && (found < 0 || Math.abs(i - board.mStop) < Math.abs(found - board.mStop)))
        found = i;
    }
    if (found >= 0)
      return found;
    return isSameStop(place, ride.getToStopId(), ride.getToName()) ? count : Math.min(board.mStop, count);
  }

  /** Compares two stops by their ids, or by their names if the timetable in the app gave the id of only one of them. */
  private static boolean isSameStop(@NonNull GtiLeg.Stop place, @Nullable String id, @Nullable String name)
  {
    if (place.getId() != null && id != null && OfflineSource.isStopId(place.getId()) == OfflineSource.isStopId(id))
      return place.getId().equals(id);
    return place.getName() != null && name != null
        && HvvDepartures.normalize(place.getName()).equals(HvvDepartures.normalize(name));
  }

  /**
   * Whether a ride found from the board is the vehicle the user is on. Transitous and the timetable in the app name
   * each trip, so two names from the same one of them decide. GTI's keys also name where a ride is boarded, and that
   * differs between the two searches. For GTI it is therefore its number for the trip, or else the same line in the
   * same direction leaving when the ride is at the stop, or when it should be there. Names from two different sources
   * are compared that way too.
   */
  static boolean isSameVehicle(@NonNull GtiLeg ride, @NonNull Board board, @NonNull GtiLeg next)
  {
    final String rideTrip = ride.getTripId();
    final String nextTrip = next.getTripId();
    if (rideTrip != null && rideTrip.equals(nextTrip))
      return true;
    if (rideTrip != null && nextTrip != null && !isGtiKey(rideTrip) && !isGtiKey(nextTrip)
        && HvvLiveRides.isFromTimetable(ride) == HvvLiveRides.isFromTimetable(next))
      return false;
    final String rideCourse = gtiTrip(rideTrip);
    if (rideCourse != null && rideCourse.equals(gtiTrip(nextTrip)))
      return true;

    if (!isSameLine(ride, next)
        || (!isSameDirection(ride.getDirection(), next.getDirection()) && !goesWhereRideGoes(ride, board, next)))
      return false;
    final long departure = next.getDepartureMillis();
    if (departure == GtiLeg.UNKNOWN_TIME)
      return false;
    return isClose(departure, board.mArrivalMillis) || isClose(departure, board.mDepartureMillis)
 || isClose(next.getPlannedDepartureMillis(), plannedAt(ride, board));
  }

  /** When the ride should leave the board by the timetable, or {@link GtiLeg#UNKNOWN_TIME}. */
  private static long plannedAt(@NonNull GtiLeg ride, @NonNull Board board)
  {
    final long time = board.mDepartureMillis != GtiLeg.UNKNOWN_TIME ? board.mDepartureMillis : board.mArrivalMillis;
    if (time == GtiLeg.UNKNOWN_TIME || ride.getArrivalMillis() == GtiLeg.UNKNOWN_TIME)
      return GtiLeg.UNKNOWN_TIME;
    return time - (ride.getArrivalMillis() - ride.getPlannedArrivalMillis());
  }

  /** Whether another ride from the board gets to one of the stops next that the ride comes to after it. */
  private static boolean goesWhereRideGoes(@NonNull GtiLeg ride, @NonNull Board board, @NonNull GtiLeg next)
  {
    final double[] path = next.getPath();
    final int n = path.length;
    final GtiLeg.Stop first = next.getStops() == null || next.getStops().isEmpty() ? null : next.getStops().get(0);
    final boolean hasFirst = first != null && first.hasPosition();
    if (!hasFirst && n < 2)
      return false;
    final double lat = hasFirst ? first.getLat() : path[n - 2];
    final double lon = hasFirst ? first.getLon() : path[n - 1];
    final List<GtiLeg.Stop> stops = ride.getStops();
    final int count = stops == null ? 0 : stops.size();
    final int at = stopIndex(ride, board);
    for (int i = at + 1; i < count; i++)
    {
      final GtiLeg.Stop stop = stops.get(i);
      if (stop.hasPosition() && HvvDepartures.distanceMeters(lat, lon, stop.getLat(), stop.getLon()) <= SAME_STATION_M)
        return true;
    }
    final double[] way = ride.getPath();
    final int m = way.length;
    return at < count && m >= 2 && HvvDepartures.distanceMeters(lat, lon, way[m - 2], way[m - 1]) <= SAME_STATION_M;
  }

  /** Whether the user gets from the board to the first vehicle of the rest in time, changing included. */
  static boolean canCatch(@NonNull Board board, @NonNull List<GtiLeg> rest)
  {
    long walk = 0;
    for (GtiLeg leg : rest)
    {
      if (leg.isRide())
      {
        final long departure = leg.getDepartureMillis();
        return departure == GtiLeg.UNKNOWN_TIME || board.mArrivalMillis == GtiLeg.UNKNOWN_TIME
            || departure >= board.mArrivalMillis + walk + MIN_CHANGE_MS;
      }
      walk += (long) (new HvvGeo.Path(leg.getPath()).length() / HvvPace.get() * 1000);
    }
    return true;
  }

  /** Whether two lists of rides take the same lines at the same times to the same stops. */
  static boolean isSameRides(@NonNull List<GtiLeg> rides, @NonNull List<GtiLeg> others)
  {
    if (rides.size() != others.size())
      return false;
    for (int i = 0; i < rides.size(); i++)
    {
      final GtiLeg a = rides.get(i);
      final GtiLeg b = others.get(i);
      final String aTo = HvvDepartures.normalize(String.valueOf(a.getToName()));
      final String bTo = HvvDepartures.normalize(String.valueOf(b.getToName()));
      if (!isSameLine(a, b) || !isClose(a.getDepartureMillis(), b.getDepartureMillis()) || !aTo.equals(bTo))
        return false;
    }
    return true;
  }

  private static boolean isSameLine(@NonNull GtiLeg a, @NonNull GtiLeg b)
  {
    return a.getLine() != null && b.getLine() != null && OfflineRide.isSameLine(a.getLine(), b.getLine());
  }

  /** An earlier arrival wins, but each change has to save some time. */
  private static boolean isBetter(@NonNull GtiRoute route, @NonNull GtiRoute than)
  {
    final int byEnd = Long.compare(route.getWeighedEnd(), than.getWeighedEnd());
    return byEnd != 0 ? byEnd < 0 : route.getChanges() < than.getChanges();
  }

  private static boolean isClose(long a, long b)
  {
    return a != GtiLeg.UNKNOWN_TIME && b != GtiLeg.UNKNOWN_TIME && Math.abs(a - b) <= SAME_VEHICLE_MS;
  }

  private static boolean isSameDirection(@Nullable String a, @Nullable String b)
  {
    return a == null || b == null || HvvDepartures.normalize(a).equals(HvvDepartures.normalize(b));
  }

  private static boolean isNoWalk(@NonNull GtiLeg leg)
  {
    return new HvvGeo.Path(leg.getPath()).length() < NO_WALK_M;
  }

  /** Whether a trip name is the key that GTI's rides keep. The key is JSON. */
  private static boolean isGtiKey(@NonNull String tripId)
  {
    return tripId.startsWith("{");
  }

  /** GTI's line and number for a trip, from the key that its rides keep, or null for another source's trip. */
  @Nullable
  private static String gtiTrip(@Nullable String tripId)
  {
    if (tripId == null || !isGtiKey(tripId))
      return null;
    try
    {
      final JSONObject key = new JSONObject(tripId);
      if (!key.has("serviceId") || !key.has("lineKey"))
        return null;
      return String.format(Locale.ROOT, "%s#%d", key.getString("lineKey"), key.getInt("serviceId"));
    }
    catch (JSONException e)
    {
      return null;
    }
  }
}
