package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.List;

/**
 * Connections with a walk from one station to another, with live times. The servers know no such walks, so the
 * timetable in the app finds them, and the server is asked for the ways before and after the walk.
 */
final class LiveWalks
{
  private static final String TAG = LiveWalks.class.getSimpleName();
  /** Nobody can be sure to catch a ride with less time to spare than this after such a walk. */
  private static final long SPARE_MS = 60_000;

  /** Finds connections by the timetable in the app. */
  interface Timetable
  {
    @WorkerThread
    @NonNull
    List<GtiRoute> find() throws GtiException;
  }

  private LiveWalks() {}

  /**
   * Finds connections with such a walk if one of them beats all the ones that a source has found.
   *
   * @param timetable finds the connections that the timetable has.
   * @param isOnBoard whether the user is on a vehicle that gets to where the connections begin.
   * @param found what the source has found.
   */
  @WorkerThread
  @NonNull
  static List<GtiRoute> find(@NonNull Timetable timetable, boolean isOnBoard, @NonNull List<GtiRoute> found,
                             @NonNull TransitSource source, @NonNull TransitSource.Start from,
                             @NonNull TransitSource.Destination to, @NonNull TransitSource.Options options)
  {
    try
    {
      final GtiRoute own = bestOf(timetable.find(), options.mArriveBy);
      final int walk = own == null ? -1 : walkIn(own, isOnBoard);
      final GtiRoute rival = bestOf(found, options.mArriveBy);
      if (walk >= 0 && (rival == null || GtiRoute.compare(own, rival, options.mArriveBy) < 0))
        return ask(source, own.getLegs().get(walk), walk == 0, from, to, options);
    }
    catch (GtiException | RuntimeException e)
    {
      // What the source has found is good enough then.
      Logger.w(TAG, "Could not find connections with a walk between two stations", e);
    }
    return new ArrayList<>();
  }

  @Nullable
  private static GtiRoute bestOf(@NonNull List<GtiRoute> routes, boolean arriveBy)
  {
    GtiRoute best = null;
    for (GtiRoute route : routes)
    {
      if (best == null || GtiRoute.compare(route, best, arriveBy) < 0)
        best = route;
    }
    return best;
  }

  /**
   * The index of the walk from one station to another in a connection from the timetable, or -1 if it has none. The
   * first leg is one if the user gets off a vehicle for it. With several of them, asking would take too long.
   */
  private static int walkIn(@NonNull GtiRoute route, boolean isOnBoard)
  {
    final List<GtiLeg> legs = route.getLegs();
    int found = -1;
    for (int i = 0; i + 1 < legs.size(); i++)
    {
      final boolean isAfterRide = i == 0 ? isOnBoard : legs.get(i - 1).isRide();
      if (!isAfterRide || !"FOOTPATH".equals(legs.get(i).getType()) || !legs.get(i + 1).isRide())
        continue;
      if (found >= 0)
        return -1;
      found = i;
    }
    return found;
  }

  /** Asks for the ways before and after a walk, and joins those that fit. */
  @WorkerThread
  @NonNull
  private static List<GtiRoute> ask(@NonNull TransitSource source, @NonNull GtiLeg walk, boolean isFirst,
                                    @NonNull TransitSource.Start from, @NonNull TransitSource.Destination to,
                                    @NonNull TransitSource.Options options) throws GtiException
  {
    final int count = HvvConnections.MAX_CONNECTIONS;
    final double[] path = walk.getPath();
    final int n = path.length;
    final long millis = walk.getArrivalMillis() - walk.getDepartureMillis() + SPARE_MS;
    final TransitSource.Start next = stationAt(source, path[n - 2], path[n - 1], String.valueOf(walk.getToName()));
    final TransitSource.Destination stop = new TransitSource.Destination(
        HvvDepartures.stopKey(path[0], path[1]), path[0], path[1], String.valueOf(walk.getFromName()), true);
    final List<GtiRoute> joined = new ArrayList<>();
    if (next == null)
      return joined;
    if (isFirst)
    {
      final long start = walk.getDepartureMillis();
      for (GtiRoute after : source.getRoutes(next, to, count, options.leavingAt(start + millis)))
        addJoined(joined, null, walk, after, millis);
      return joined;
    }
    if (options.mArriveBy)
    {
      final List<GtiRoute> afters = source.getRoutes(next, to, count, options);
      final GtiRoute last = bestOf(afters, true);
      if (last == null || last.getStartMillis() == GtiLeg.UNKNOWN_TIME)
        return joined;
      final TransitSource.Options before =
          new TransitSource.Options(last.getStartMillis() - millis, true, options.mRegionalOnly);
      final List<GtiRoute> befores = source.getRoutes(from, stop, count, before);
      for (GtiRoute after : afters)
        addJoined(joined, lastBefore(befores, after, millis), walk, after, millis);
      return joined;
    }
    final List<GtiRoute> befores = source.getRoutes(from, stop, count, options);
    long first = Long.MAX_VALUE;
    for (GtiRoute before : befores)
    {
      if (!before.isCancelled() && before.getEndMillis() != GtiLeg.UNKNOWN_TIME)
        first = Math.min(first, before.getEndMillis());
    }
    if (first == Long.MAX_VALUE)
      return joined;
    final List<GtiRoute> afters = source.getRoutes(next, to, count, options.leavingAt(first + millis));
    for (GtiRoute before : befores)
      addJoined(joined, before, walk, firstAfter(before, afters, millis), millis);
    return joined;
  }

  /** The source's station where a walk ends. A search from there begins at its platforms. */
  @WorkerThread
  @Nullable
  private static TransitSource.Start stationAt(@NonNull TransitSource source, double lat, double lon,
                                               @NonNull String name) throws GtiException
  {
    final GtiStation station = HvvDepartures.findStation(source, HvvDepartures.stopKey(lat, lon), lat, lon, name);
    return station == null ? null
                           : TransitSource.Start.atStop(new GtiLeg.Stop(station.getName(), station.getId(), lat, lon,
                                                                        GtiLeg.UNKNOWN_TIME, GtiLeg.UNKNOWN_TIME));
  }

  /** The best way on that the user can still catch after a walk. */
  @Nullable
  private static GtiRoute firstAfter(@NonNull GtiRoute before, @NonNull List<GtiRoute> afters, long millis)
  {
    final List<GtiRoute> caught = new ArrayList<>();
    for (GtiRoute after : afters)
    {
      if (canCatch(before, after, millis))
        caught.add(after);
    }
    return bestOf(caught, false);
  }

  /** The way that leaves last among those that are there in time for the walk. */
  @Nullable
  private static GtiRoute lastBefore(@NonNull List<GtiRoute> befores, @NonNull GtiRoute after, long millis)
  {
    final List<GtiRoute> inTime = new ArrayList<>();
    for (GtiRoute before : befores)
    {
      if (canCatch(before, after, millis))
        inTime.add(before);
    }
    return bestOf(inTime, true);
  }

  private static boolean canCatch(@NonNull GtiRoute before, @NonNull GtiRoute after, long millis)
  {
    final long end = before.getEndMillis();
    final long start = after.getStartMillis();
    return end != GtiLeg.UNKNOWN_TIME && start != GtiLeg.UNKNOWN_TIME && end + millis <= start;
  }

  /** @param before the way to where the walk begins, or null if the user is there already. */
  private static void addJoined(@NonNull List<GtiRoute> joined, @Nullable GtiRoute before, @NonNull GtiLeg walk,
                                @Nullable GtiRoute after, long millis)
  {
    if (after == null || after.isCancelled() || after.getRides().isEmpty()
        || (before != null && (before.isCancelled() || before.getRides().isEmpty())))
      return;
    final long begin = before == null ? walk.getDepartureMillis() : before.getEndMillis();
    if (after.getStartMillis() == GtiLeg.UNKNOWN_TIME || after.getStartMillis() < begin + millis)
      return;
    final List<GtiLeg> legs = new ArrayList<>(before == null ? new ArrayList<>() : before.getLegs());
    GtiLeg way = walk.shiftedBy(begin - walk.getDepartureMillis());
    final List<GtiLeg> onward = after.getLegs();
    final boolean goesOn = !onward.get(0).isRide();
    if (goesOn)
      way = onFoot(way, onward.get(0));
    legs.add(way);
    legs.addAll(onward.subList(goesOn ? 1 : 0, onward.size()));
    joined.add(new GtiRoute(legs, -1));
  }

  /** A walk that goes on with another one, such as the way through the station to the platform. */
  @NonNull
  private static GtiLeg onFoot(@NonNull GtiLeg walk, @NonNull GtiLeg more)
  {
    final boolean hasTimes =
        more.getDepartureMillis() != GtiLeg.UNKNOWN_TIME && more.getArrivalMillis() != GtiLeg.UNKNOWN_TIME;
    final long longer = hasTimes ? Math.max(0, more.getArrivalMillis() - more.getDepartureMillis()) : 0;
    return new GtiLeg(walk.getType(), null, null, walk.getFromName(), walk.getToName(), null, walk.getDepartureMillis(),
                      walk.getArrivalMillis() + longer, 0, 0, false, HvvGeo.join(walk.getPath(), more.getPath()), 0);
  }
}
