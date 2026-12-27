package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.Collections;
import java.util.List;

/**
 * Finds the way on for somebody who wants to get off the vehicle that they are on right now, whatever the plan was. It
 * leads them out at the next stop, and on from there without that line. Only where that would take far too long, it is
 * the next vehicle of the line.
 */
final class HvvGetOff
{
  private static final String TAG = HvvGetOff.class.getSimpleName();
  /** Somebody who wants to get off would rather be there this much later than take the same line again. */
  private static final long RATHER_LATER_MS = 30 * 60_000;

  /** What was followed before, for somebody who stays on after all. */
  static final class Before
  {
    /** It begins with the ride that they are on. */
    @NonNull
    final GtiRoute mRoute;
    @Nullable
    final TransitSource mSource;
    @NonNull
    final String mLine;

    Before(@NonNull GtiRoute route, @Nullable TransitSource source, @NonNull String line)
    {
      mRoute = route;
      mSource = source;
      mLine = line;
    }
  }

  private interface Finder
  {
    @Nullable
    List<GtiRoute> find(@NonNull TransitSource.Options options) throws GtiException;
  }

  private HvvGetOff() {}

  /** Whether the timetable on the phone knows the way on. It is there at once, and the live times come in later. */
  static boolean isInTimetable(@NonNull Context context, @NonNull TransitSource.Start start,
                               @NonNull TransitSource.Destination to)
  {
    return OfflineSource.canPlan(context, start.mLat, start.mLon, to.mLat, to.mLon, 0);
  }

  /**
   * Finds the best way on.
   *
   * @param ride the ride that the user gets off.
   * @param exit the stop where they get off, or null if they are off already.
   * @param start where the way on begins.
   * @param options when it begins, and the lines that the user doesn't want to take.
   * @return the way with the ride up to the exit, or null if there is none.
   */
  @WorkerThread
  @Nullable
  static HvvTour.Found find(@NonNull Context context, @NonNull GtiLeg ride, @Nullable HvvReplan.Board exit,
                            @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                            @NonNull TransitSource.Options options)
  {
    final List<GtiLeg> gone = Collections.singletonList(ride);
    if (isInTimetable(context, start, to))
    {
      final OfflineSource timetable = new OfflineSource(context, HvvDepartures.gtiLanguage());
      final GtiRoute route = pick(when
                                  -> HvvCurbs.apply(timetable.getRoutes(start, to, when, gone), start, to, timetable),
                                  ride, exit, options);
      if (route != null)
        return new HvvTour.Found(route, timetable.getId());
    }
    final TransitSource source = TransitSource.forTrip(context, start.mLat, start.mLon, to.mLat, to.mLon);
    final TransitSource.Start from = exit == null ? start : HvvTourPlanner.startAt(source, exit, start);
    final HvvConnections.Found live = HvvConnections.find(source, from, to, options);
    final GtiRoute route = pick(when -> {
      // The answer without the line is a part of the one with it, so a server is only asked twice if that isn't enough.
      final HvvConnections.Found found =
          when.mWithoutLines.isEmpty() ? HvvConnections.find(source, from, to, when) : live;
      return found.mRoutes == null ? null : HvvReplan.withoutRide(found.mRoutes, ride);
    }, ride, exit, options);
    return route == null ? null : new HvvTour.Found(route, live.mSource.getId());
  }

  /** The best way without the lines that the user doesn't want to take, unless one with them is there much earlier. */
  @Nullable
  private static GtiRoute pick(@NonNull Finder finder, @NonNull GtiLeg ride, @Nullable HvvReplan.Board exit,
                               @NonNull TransitSource.Options options)
  {
    try
    {
      final GtiRoute without = best(finder.find(options), ride, exit);
      final GtiRoute with = best(finder.find(options.withoutLines(Collections.emptySet())), ride, exit);
      return choose(without, with);
    }
    catch (GtiException | RuntimeException e)
    {
      Logger.w(TAG, "Found no way on after getting off", e);
      return null;
    }
  }

  @Nullable
  static GtiRoute choose(@Nullable GtiRoute without, @Nullable GtiRoute with)
  {
    if (without == null || with == null)
      return without != null ? without : with;
    return without.getWeighedEnd() <= with.getWeighedEnd() + RATHER_LATER_MS ? without : with;
  }

  /** The best one of the ways that begin where the user gets off, with the ride up to there. */
  @Nullable
  static GtiRoute best(@Nullable List<GtiRoute> routes, @NonNull GtiLeg ride, @Nullable HvvReplan.Board exit)
  {
    GtiRoute best = null;
    for (GtiRoute route : routes == null ? Collections.<GtiRoute>emptyList() : routes)
    {
      GtiRoute whole = route;
      if (exit != null)
      {
        final HvvReplan.Choice choice = HvvReplan.join(ride, exit, route);
        if (choice == null || choice.mStayOn)
          continue;
        whole = choice.mRoute;
      }
      if (!whole.isCancelled() && (best == null || whole.getWeighedEnd() < best.getWeighedEnd()))
        best = whole;
    }
    return best;
  }
}
