package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds the last good connection of the night: the one after which the next only leaves much later, or takes much
 * longer, as the night buses do. Asking for all connections of a night would take many searches, so it narrows down
 * the time at which they get worse.
 */
@WorkerThread
final class HvvNight
{
  private static final long MINUTE = 60_000;
  /** It only matters from this hour on. */
  private static final int EVENING_HOUR = 19;
  /** If connections are still good at this time, they are all night. */
  private static final LocalTime DEEP_NIGHT = LocalTime.of(2, 30);
  /** One search finds the connections of about this long. */
  private static final long ONE_SEARCH_MS = 45 * MINUTE;
  private static final int MAX_SEARCHES = 10;
  /** The next connection comes much later if it leaves this long after the one before. */
  private static final long MIN_GAP_MS = 45 * MINUTE;
  /** In the country, connections come seldom in the evening already. */
  private static final double GAP_FACTOR = 1.6;
  /** A connection that takes longer than the ones of the evening by more than this is a bad one. */
  private static final double SLOW_FACTOR = 1.35;
  private static final long SLOW_MS = 10 * MINUTE;
  /** Whoever gets there this much later at most hasn't missed much. */
  private static final long MIN_LOSS_MS = 30 * MINUTE;

  interface Finder
  {
    /** Some connections in the order that they leave in, beginning with the first one after a time. */
    @NonNull
    List<GtiRoute> leavingAt(long millis) throws GtiException;
  }

  static final class Last
  {
    @NonNull
    final GtiRoute mRoute;
    /** The connection after it, or null if there is none before the morning. */
    @Nullable
    final GtiRoute mNext;

    Last(@NonNull GtiRoute route, @Nullable GtiRoute next)
    {
      mRoute = route;
      mNext = next;
    }
  }

  @NonNull
  private final Finder mFinder;
  /** How long a connection may take, and how long it may take until the next one leaves, to be a good one. */
  private final long mMaxDuration;
  private final long mMaxGap;

  private HvvNight(@NonNull Finder finder, @NonNull List<GtiRoute> evening)
  {
    mFinder = finder;
    long fastest = Long.MAX_VALUE;
    // The night can begin within these already, so their longest gap says nothing.
    long gap = Long.MAX_VALUE;
    for (int i = 0; i < evening.size(); i++)
    {
      fastest = Math.min(fastest, durationOf(evening.get(i)));
      if (i > 0)
        gap = Math.min(gap, evening.get(i).getStartMillis() - evening.get(i - 1).getStartMillis());
    }
    mMaxDuration = Math.round(fastest * SLOW_FACTOR) + SLOW_MS;
    mMaxGap = gap == Long.MAX_VALUE ? MIN_GAP_MS : Math.max(MIN_GAP_MS, Math.round(gap * GAP_FACTOR));
  }

  /** Whether the last connection of the night matters to somebody who leaves at a time. */
  static boolean isEvening(long millis, @NonNull ZoneId zone)
  {
    final LocalTime time = Instant.ofEpochMilli(millis).atZone(zone).toLocalTime();
    return time.getHour() >= EVENING_HOUR || time.isBefore(DEEP_NIGHT);
  }

  /**
   * Finds the last good connection of the night.
   *
   * @param from when the user leaves at the earliest.
   * @return the connection, or null if they are as good all night, or if there is none.
   */
  @Nullable
  static Last find(@NonNull Finder finder, long from, @NonNull ZoneId zone) throws GtiException
  {
    final List<GtiRoute> evening = clean(finder.leavingAt(from), from);
    if (!isEvening(from, zone) || evening.isEmpty())
      return null;
    final Last last = new HvvNight(finder, evening).narrowDown(evening, deepNightAfter(from, zone));
    if (last == null || last.mNext == null)
      return last;
    return last.mNext.getEndMillis() - last.mRoute.getEndMillis() < MIN_LOSS_MS ? null : last;
  }

  private static long deepNightAfter(long from, @NonNull ZoneId zone)
  {
    final ZonedDateTime start = Instant.ofEpochMilli(from).atZone(zone);
    final ZonedDateTime sameDay = start.toLocalDate().atTime(DEEP_NIGHT).atZone(zone);
    return (sameDay.isAfter(start) ? sameDay : start.toLocalDate().plusDays(1).atTime(DEEP_NIGHT).atZone(zone))
        .toInstant()
        .toEpochMilli();
  }

  /** @param evening the first connections. The very first of them is a good one, whatever comes after it. */
  @Nullable
  private Last narrowDown(@NonNull List<GtiRoute> evening, long deepNight) throws GtiException
  {
    final int first = lastBeforeWorse(evening);
    if (first + 1 < evening.size())
      return new Last(evening.get(first), evening.get(first + 1));
    List<GtiRoute> found = clean(mFinder.leavingAt(deepNight), deepNight);
    if (isGoodAt(found, deepNight))
      return null;

    // Connections are good up to this one.
    GtiRoute last = evening.get(first);
    // What comes from this time on is known: either they are bad, or they are good up to the candidate.
    long known = deepNight;
    Last candidate = null;
    GtiRoute next = found.isEmpty() ? null : found.get(0);
    for (int i = 2; i < MAX_SEARCHES; i++)
    {
      final long after = last.getStartMillis() + MINUTE;
      if (after >= known)
        break;
      final boolean isNext = known - after <= ONE_SEARCH_MS;
      final long time = isNext ? after : after + (known - after) / 2;
      found = clean(mFinder.leavingAt(time), time);
      if (!isGoodAt(found, time))
      {
        candidate = null;
        next = found.isEmpty() ? null : found.get(0);
        if (isNext)
          break;
        known = time;
        continue;
      }
      final int k = lastBeforeWorse(found);
      if (k + 1 == found.size())
      {
        last = found.get(k);
        continue;
      }
      candidate = new Last(found.get(k), found.get(k + 1));
      if (isNext)
        break;
      known = time;
    }
    return candidate != null ? candidate : new Last(last, next);
  }

  /** Whether there is a good connection soon after a time. */
  private boolean isGoodAt(@NonNull List<GtiRoute> found, long time)
  {
    return !found.isEmpty() && durationOf(found.get(0)) <= mMaxDuration
        && found.get(0).getStartMillis() - time < mMaxGap;
  }

  /** The place in the list of the last connection before they get worse, or of the last one of all. */
  private int lastBeforeWorse(@NonNull List<GtiRoute> routes)
  {
    int i = 0;
    while (i + 1 < routes.size() && durationOf(routes.get(i + 1)) <= mMaxDuration
           && routes.get(i + 1).getStartMillis() - routes.get(i).getStartMillis() < mMaxGap)
      i++;
    return i;
  }

  private static long durationOf(@NonNull GtiRoute route)
  {
    return route.getEndMillis() - route.getStartMillis();
  }

  /** The connections that run, in the order that they leave in, without those that a later one overtakes. */
  @NonNull
  private static List<GtiRoute> clean(@NonNull List<GtiRoute> routes, long from)
  {
    final List<GtiRoute> running = new ArrayList<>();
    for (GtiRoute route : routes)
    {
      if (route.getStartMillis() != GtiLeg.UNKNOWN_TIME && route.getEndMillis() != GtiLeg.UNKNOWN_TIME
          && !route.isCancelled() && route.getStartMillis() >= from - MINUTE)
        running.add(route);
    }
    Collections.sort(running, (a, b) -> Long.compare(a.getStartMillis(), b.getStartMillis()));
    final List<GtiRoute> result = new ArrayList<>();
    long first = Long.MAX_VALUE;
    for (int i = running.size() - 1; i >= 0; i--)
    {
      if (running.get(i).getEndMillis() >= first)
        continue;
      first = running.get(i).getEndMillis();
      result.add(0, running.get(i));
    }
    return result;
  }
}
