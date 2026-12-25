package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.hvv.HvvWalks;
import java.util.ArrayList;
import java.util.List;

/**
 * Lets the walks of a connection begin and end on the side of the street where its buses stop. The sources take a stop
 * to be in the middle of its street, or even on the other side. So some of their walks go to the next crossing and
 * back, although the destination is right behind the stop.
 */
@WorkerThread
final class HvvCurbs
{
  /** Tells on which side of the street a place drives. */
  interface Traffic
  {
    boolean isOnLeft(double lat, double lon);
  }

  private static final Traffic MAPS = HvvWalks::nativeIsDrivingOnLeft;

  private static final double M_PER_DEGREE = 111_320;
  /**
   * How far from the middle of the bus's lanes the way on foot is looked for: right next to them, then behind a bay or
   * a cycle track, and then behind more than that.
   */
  private static final double[] CURBS_M = {5, 10, 15};
  /** The way on foot begins within this distance from the lanes. One further away can be behind a house. */
  private static final double MAX_FROM_LANES_M = 20;
  /** A stop this far from the line of its bus isn't next to the street but at a station of its own. */
  private static final double MAX_FROM_STREET_M = 30;
  /** A stop this far on the wrong side of the line isn't just imprecise either. */
  private static final double MAX_WRONG_SIDE_M = 15;
  /** The direction of a bus at a stop is that of its line over this distance. */
  private static final double DIRECTION_M = 20;
  /** A walk is only replaced by one that is at least this much shorter. */
  private static final double MIN_GAIN_M = 10;
  /** A walk takes no detour if it is at most this many times as long as the straight line, and that much on top. */
  private static final double NO_DETOUR = 1.3;
  private static final double NO_DETOUR_M = 30;

  private HvvCurbs() {}

  /** The connections that a source found, with shorter walks where the downloaded maps have them. */
  @NonNull
  static List<GtiRoute> apply(@NonNull List<GtiRoute> routes, @NonNull TransitSource.Start from,
                              @NonNull TransitSource.Destination to, @NonNull TransitSource source)
  {
    // The mock's connections lie nowhere near the user.
    return source.isMadeUp() ? routes
                             : apply(routes, from, to, source.getPlanningPace(), OfflineWalks.MAPS, MAPS);
  }

  /**
   * @param from where the connections begin.
   * @param to where they lead.
   * @param pace how fast the source of the connections takes the user to walk, in meters per second.
   * @return the connections with shorter walks where there are any.
   */
  @VisibleForTesting
  @NonNull
  static List<GtiRoute> apply(@NonNull List<GtiRoute> routes, @NonNull TransitSource.Start from,
                              @NonNull TransitSource.Destination to, double pace, @NonNull OfflineWalks.Finder finder,
                              @NonNull Traffic traffic)
  {
    final List<GtiRoute> result = new ArrayList<>();
    for (GtiRoute route : routes)
    {
      final List<GtiLeg> legs = new ArrayList<>(route.getLegs());
      for (int i = 0; i < legs.size(); i++)
      {
        final GtiLeg before = i == 0 ? null : legs.get(i - 1);
        final GtiLeg after = i + 1 == legs.size() ? null : legs.get(i + 1);
        final boolean isBesideRide = before != null || after != null;
        // A search from a stop begins at its platforms, and only the source knows those.
        if (isBesideRide && isOnStreet(legs.get(i)) && (before != null || from.mStopId == null))
          legs.set(i, shorterWalk(legs.get(i), before, after, from, to, pace, finder, traffic));
      }
      result.add(route.withLegs(legs));
    }
    return result;
  }

  /** Whether a leg is a walk on the street, as far as the source knows, and not just the way along a platform. */
  private static boolean isOnStreet(@NonNull GtiLeg leg)
  {
    return !leg.isRide() && !"CHANGE_SAME_PLATFORM".equals(leg.getType()) && !leg.knowsLevels()
        && leg.getPath().length >= 4;
  }

  /**
   * The walk between the curbs at its ends, or the given one if that isn't longer.
   *
   * @param before the ride that ends where the walk begins, or null if it begins where the user is.
   * @param after the ride that begins where the walk ends, or null if it ends at the destination.
   */
  @NonNull
  private static GtiLeg shorterWalk(@NonNull GtiLeg walk, @Nullable GtiLeg before, @Nullable GtiLeg after,
                                    @NonNull TransitSource.Start from, @NonNull TransitSource.Destination to,
                                    double pace, @NonNull OfflineWalks.Finder finder, @NonNull Traffic traffic)
  {
    final double known = new HvvGeo.Path(walk.getPath()).length();
    double[] best = null;
    double length = known - MIN_GAIN_M;
    for (double curb : CURBS_M)
    {
      // Next to a train, only the source knows the way through the station.
      final double[] begin =
          before == null ? new double[] {from.mLat, from.mLon} : curbOf(before, false, curb, traffic);
      final double[] end = after == null ? new double[] {to.mLat, to.mLon} : curbOf(after, true, curb, traffic);
      if (begin == null || end == null)
        return walk;
      final double straight = HvvDepartures.distanceMeters(begin[0], begin[1], end[0], end[1]);
      if (straight >= length)
        continue;
      final double[] way = finder.find(begin[0], begin[1], end[0], end[1]);
      final double reach = MAX_FROM_LANES_M - curb;
      if (way == null || way.length < 4 || (before != null && step(way, 0) > reach)
          || (after != null && step(way, way.length - 4) > reach))
        continue;
      // The rides end and begin at the stops themselves.
      final double[] path = betweenRides(before, way, after);
      final double found = new HvvGeo.Path(path).length();
      if (found < length)
      {
        best = path;
        length = found;
      }
      if (found <= straight * NO_DETOUR + NO_DETOUR_M)
        break;
    }
    if (best == null)
      return walk;
    // A change takes the time that the source gives it. Who gets there sooner has some more of it to spare.
    if (before != null && after != null)
      return walk.withPath(best);
    return walk.withWay(best, Math.round(length / pace), before != null);
  }

  /** The length of the step at an index of a way. */
  private static double step(@NonNull double[] way, int at)
  {
    return HvvDepartures.distanceMeters(way[at], way[at + 1], way[at + 2], way[at + 3]);
  }

  @NonNull
  private static double[] betweenRides(@Nullable GtiLeg before, @NonNull double[] way, @Nullable GtiLeg after)
  {
    double[] path = way;
    if (before != null)
    {
      final double[] line = before.getPath();
      path = HvvGeo.join(new double[] {line[line.length - 2], line[line.length - 1]}, path);
    }
    if (after != null)
      path = HvvGeo.join(path, new double[] {after.getPath()[0], after.getPath()[1]});
    return path;
  }

  /**
   * The place next to the street where a bus stops at the beginning or at the end of a ride.
   *
   * @param curb how far that is from the line of the bus.
   * @return latitude and longitude, or null for other vehicles.
   */
  @VisibleForTesting
  @Nullable
  static double[] curbOf(@NonNull GtiLeg ride, boolean atBegin, double curb, @NonNull Traffic traffic)
  {
    final double[] line = ride.getPath();
    final int n = line.length / 2;
    if (!ride.isRide() || !"BUS".equals(ride.getType()) || n < 2)
      return null;
    final HvvGeo.Path path = new HvvGeo.Path(line);
    final int first = atBegin ? 0 : n - 1;
    final int next = atBegin ? 1 : n - 2;
    final double lat = line[2 * first];
    final double lon = line[2 * first + 1];
    // The line of a ride can lead from the stop to the street and back.
    final boolean isStep = n > 2 && Math.abs(path.alongAt(first) - path.alongAt(next)) <= MAX_FROM_STREET_M;
    final double at = path.alongAt(isStep ? next : first);
    final double[] a = path.pointAt(atBegin ? at : Math.max(0, at - DIRECTION_M));
    final double[] b = path.pointAt(atBegin ? Math.min(path.length(), at + DIRECTION_M) : at);
    final double cos = Math.cos(Math.toRadians(lat));
    double east = (b[1] - a[1]) * cos;
    double north = b[0] - a[0];
    final double length = Math.hypot(east, north);
    if (length == 0)
      return null;
    east /= length;
    north /= length;

    // Where the stop is from the point on the street: how far ahead, and how far to the side of the doors.
    final double[] street = atBegin ? a : b;
    final double x = (lon - street[1]) * cos * M_PER_DEGREE;
    final double y = (lat - street[0]) * M_PER_DEGREE;
    final int side = traffic.isOnLeft(lat, lon) ? -1 : 1;
    final double ahead = x * east + y * north;
    final double aside = (x * north - y * east) * side;
    if (aside < -MAX_WRONG_SIDE_M || aside > MAX_FROM_STREET_M)
      return new double[] {lat, lon};
    final double out = Math.max(aside, curb) * side;
    return new double[] {street[0] + (ahead * north - out * east) / M_PER_DEGREE,
                         street[1] + (ahead * east + out * north) / (cos * M_PER_DEGREE)};
  }
}
