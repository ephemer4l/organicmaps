package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.List;

/**
 * Looks which connections the user gets to in time at their own pace, whatever pace their source has reckoned with. One
 * that they only catch in a hurry is offered as well if it gets them there a good deal earlier. No server knows how
 * fast the user can walk, so it has to be asked for such a one as if they had set off a few minutes ago.
 */
final class HvvHurry
{
  private static final String TAG = HvvHurry.class.getSimpleName();
  /** Nobody hurries to be there a minute earlier. */
  private static final long WORTH_MS = 4 * 60_000;
  /** Somebody in a hurry makes up for this much on the longest walk to a stop. */
  private static final long EARLIER_MS = 5 * 60_000;
  /** Nobody is out of the door at once, and the doors of a bus close before it leaves. */
  private static final long READY_MS = 30_000;
  /** A server may reckon with a slower walk than the timetable, so it is asked for this much earlier. */
  private static final long SERVER_EARLY_MS = 2 * 60_000;

  /** Finds connections for a time. */
  interface Finder
  {
    @WorkerThread
    @NonNull
    List<GtiRoute> find(@NonNull TransitSource.Options options) throws GtiException;
  }

  private HvvHurry() {}

  /**
   * The connections that the user can still catch, and the best one that they have to hurry for if that is worth it.
   *
   * @param found what a search for leaving now has found.
   * @param timetable the timetable on the phone, or null if it can't plan the way.
   * @param live the source that has found them, or null if that is the timetable.
   */
  @WorkerThread
  @NonNull
  static List<GtiRoute> sort(@NonNull List<GtiRoute> found, @Nullable Finder timetable, @Nullable Finder live,
                             @NonNull TransitSource.Options options, long now)
  {
    final List<GtiRoute> inTime = new ArrayList<>();
    GtiRoute best = null;
    GtiRoute hurried = null;
    for (GtiRoute route : found)
    {
      if (isInTime(route, now))
      {
        inTime.add(route);
        best = better(best, route);
      }
      else
        hurried = better(hurried, hurry(route, now));
    }
    try
    {
      if (timetable != null)
        hurried = better(hurried, search(timetable, live, best, options, now));
    }
    catch (GtiException | RuntimeException e)
    {
      // Nobody has to hurry.
      Logger.w(TAG, "Could not search a connection for somebody in a hurry", e);
    }
    if (isWorthIt(hurried, best))
      inTime.add(hurried);
    return inTime.isEmpty() ? found : inTime;
  }

  @WorkerThread
  @Nullable
  private static GtiRoute search(@NonNull Finder timetable, @Nullable Finder live, @Nullable GtiRoute best,
                                 @NonNull TransitSource.Options options, long now) throws GtiException
  {
    GtiRoute planned = null;
    GtiRoute hurried = null;
    for (GtiRoute route : timetable.find(options.leavingAt(now - EARLIER_MS)))
    {
      final GtiRoute faster = isInTime(route, now) ? null : hurry(route, now);
      if (faster == null || better(hurried, faster) == hurried)
        continue;
      planned = route;
      hurried = faster;
    }
    if (live == null || !isWorthIt(hurried, best))
      return hurried;
    // Only the server knows whether its rides are in time.
    final List<GtiRoute> routes = live.find(options.leavingAt(planned.getStartMillis() - SERVER_EARLY_MS));
    final int same = HvvConnections.indexOfSame(routes, planned);
    return same < 0 ? null : hurry(routes.get(same), now);
  }

  private static boolean isWorthIt(@Nullable GtiRoute hurried, @Nullable GtiRoute best)
  {
    return hurried != null && (best == null || hurried.getWeighedEnd() + WORTH_MS <= best.getWeighedEnd());
  }

  @Nullable
  private static GtiRoute better(@Nullable GtiRoute a, @Nullable GtiRoute b)
  {
    if (a == null || b == null)
      return a != null ? a : b;
    return GtiRoute.compare(b, a, false) < 0 ? b : a;
  }

  /** Whether the user can set off now and catch the first ride at their usual pace. */
  static boolean isInTime(@NonNull GtiRoute route, long now)
  {
    final long start = route.getStartMillis();
    return start == GtiLeg.UNKNOWN_TIME || start >= now - GtiRoute.NO_HURRY_MS || route.getRides().isEmpty();
  }

  /**
   * The same connection for somebody who sets off now and walks to the first ride as fast as they have to.
   *
   * @return the connection, or null if nobody is that fast.
   */
  @Nullable
  static GtiRoute hurry(@NonNull GtiRoute route, long now)
  {
    final List<GtiLeg> legs = new ArrayList<>(route.getLegs());
    int first = 0;
    double meters = 0;
    long walk = 0;
    for (; first < legs.size() && !legs.get(first).isRide(); first++)
    {
      final GtiLeg leg = legs.get(first);
      if (leg.getDepartureMillis() == GtiLeg.UNKNOWN_TIME || leg.getArrivalMillis() == GtiLeg.UNKNOWN_TIME)
        return null;
      meters += new HvvGeo.Path(leg.getPath()).length();
      walk += leg.getArrivalMillis() - leg.getDepartureMillis();
    }
    if (first == 0 || first == legs.size() || walk <= 0)
      return null;
    // Only the walk gets faster, and not the way down to the platform.
    final long gain = (long) (meters * (1 / HvvPace.get() - 1 / HvvPace.getHurried()) * 1000);
    final long left = legs.get(first).getDepartureMillis() - now;
    if (route.isCancelled() || left < walk - gain + READY_MS)
      return null;
    final double part = Math.min(1, (double) left / walk);
    long time = now;
    for (int i = 0; i < first; i++)
    {
      final GtiLeg leg = legs.get(i);
      final long seconds = Math.round((leg.getArrivalMillis() - leg.getDepartureMillis()) * part / 1000);
      legs.set(i, leg.withWay(leg.getPath(), seconds, true).shiftedBy(time - leg.getDepartureMillis()));
      time += seconds * 1000;
    }
    return walk - left > GtiRoute.NO_HURRY_MS ? route.inHurry(legs) : route.withLegs(legs);
  }
}
