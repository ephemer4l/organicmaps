package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Plans whole ways through the stops of route planning. Each connection to the first stop is carried on with the ones
 * that fit after it. To arrive by a time, it goes the other way around, from the connections to the goal back to the
 * start.
 */
@WorkerThread
final class HvvPlanner
{
  private static final String TAG = HvvPlanner.class.getSimpleName();
  /** One search finds several connections, so a part of the way takes few of them for all the ways that use it. */
  private static final int MAX_SEARCHES = 4;

  interface Finder
  {
    @NonNull
    HvvConnections.Found find(@NonNull TransitSource.Start from, @NonNull TransitSource.Destination to,
                              @NonNull TransitSource.Options options);
  }

  static final class Result
  {
    /** The ways found, or null if a search failed. */
    @Nullable
    final List<HvvPlan> mPlans;
    @Nullable
    final GtiException mError;
    /** The place that no connection was found to, if that is why there are no ways. */
    @Nullable
    final TransitSource.Destination mMissing;
    /** Whether there are no ways because they all would have had to begin before now to get to the goal in time. */
    final boolean mIsTooLate;
    /** The sources that answered. */
    @NonNull
    final List<TransitSource> mSources;

    @NonNull
    static Result failed(@Nullable GtiException error)
    {
      return new Result(null, error, null, false, new ArrayList<>());
    }

    @NonNull
    static Result found(@NonNull List<HvvPlan> plans, @Nullable TransitSource.Destination missing,
                        @NonNull List<TransitSource> sources)
    {
      return new Result(plans, null, missing, false, sources);
    }

    private Result(@Nullable List<HvvPlan> plans, @Nullable GtiException error,
                   @Nullable TransitSource.Destination missing, boolean isTooLate, @NonNull List<TransitSource> sources)
    {
      mPlans = plans;
      mError = error;
      mMissing = missing;
      mIsTooLate = isTooLate;
      mSources = sources;
    }
  }

  /** A connection and the source that found it. */
  private static final class Option
  {
    @NonNull
    final GtiRoute mRoute;
    @NonNull
    final TransitSource mSource;

    Option(@NonNull GtiRoute route, @NonNull TransitSource source)
    {
      mRoute = route;
      mSource = source;
    }

    @NonNull
    HvvTour.Found asFound()
    {
      return new HvvTour.Found(mRoute, mSource.getId());
    }
  }

  /** The way from one place to the next, with the connections that have been found for it so far. */
  private final class Section
  {
    @NonNull
    final TransitSource.Start mFrom;
    @NonNull
    final TransitSource.Destination mTo;
    @NonNull
    private final Finder mFinder;
    final List<Option> mFound = new ArrayList<>();
    /** The times to leave at, or to arrive by, for which the connections found are all there are. */
    private final List<long[]> mCovered = new ArrayList<>();
    private int mSearches;

    Section(double lat, double lon, @NonNull TransitSource.Destination to, @NonNull Finder finder)
    {
      mFrom = TransitSource.Start.atPoint(lat, lon);
      mTo = to;
      mFinder = finder;
    }

    /** The connection that is best if the user leaves at a time or later, or null. */
    @Nullable
    Option leavingAt(long millis)
    {
      if (!isCovered(millis))
        search(new TransitSource.Options(millis, false, mOptions.mRegionalOnly));
      return firstAfter(millis);
    }

    /** The connection that is best among those that get there by a time, or null. */
    @Nullable
    Option arrivingBy(long millis)
    {
      if (!isCovered(millis))
        search(new TransitSource.Options(millis, true, mOptions.mRegionalOnly));
      return lastBefore(millis);
    }

    private boolean isCovered(long millis)
    {
      for (long[] times : mCovered)
      {
        if (millis >= times[0] && millis <= times[1])
          return true;
      }
      return false;
    }

    @Nullable
    private Option firstAfter(long millis)
    {
      Option best = null;
      for (Option option : mFound)
      {
        final GtiRoute route = option.mRoute;
        if (route.getEndMillis() != GtiLeg.UNKNOWN_TIME && HvvTour.leavesAfter(route, millis)
            && (best == null || route.getWeighedEnd() < best.mRoute.getWeighedEnd()))
          best = option;
      }
      return best;
    }

    @Nullable
    private Option lastBefore(long millis)
    {
      Option best = null;
      for (Option option : mFound)
      {
        final GtiRoute route = option.mRoute;
        if (route.getEndMillis() != GtiLeg.UNKNOWN_TIME && route.getEndMillis() <= millis && !route.isCancelled()
            && (best == null || route.getWeighedStart() > best.mRoute.getWeighedStart()))
          best = option;
      }
      return best;
    }

    /** Asks for more connections. */
    void search(@NonNull TransitSource.Options options)
    {
      if (mError != null || mSearches >= MAX_SEARCHES)
        return;
      mSearches++;
      final HvvConnections.Found found = mFinder.find(mFrom, mTo, options);
      if (found.mError != null && found.mError.getKind() != GtiException.Kind.NO_ROUTE)
        mError = found.mError;
      if (found.mRoutes == null)
        return;
      mSources.putIfAbsent(found.mSource.getId(), found.mSource);
      final long[] covered = {options.mTimeMillis, options.mTimeMillis};
      for (GtiRoute route : found.mRoutes)
      {
        mFound.add(new Option(route, found.mSource));
        final long time = options.mArriveBy ? route.getEndMillis() : route.getStartMillis();
        if (time == GtiLeg.UNKNOWN_TIME)
          continue;
        covered[0] = Math.min(covered[0], time);
        covered[1] = Math.max(covered[1], time);
      }
      mCovered.add(covered);
    }
  }

  /** Finds the connections that begin with the vehicle that the user is on, or null if they are on none. */
  @Nullable
  private final Finder mOnBoard;
  @NonNull
  private final Finder mTransit;
  /** Finds the ways by bicycle, for a tour on which the user gets theirs. */
  @Nullable
  private final Finder mByBike;
  private final double mLat;
  private final double mLon;
  @NonNull
  private final HvvTour mTour;
  @NonNull
  private final TransitSource.Options mOptions;
  private final Map<Integer, Section> mSections = new HashMap<>();
  private final Map<String, TransitSource> mSources = new LinkedHashMap<>();
  @Nullable
  private GtiException mError;
  @Nullable
  private TransitSource.Destination mMissing;
  private boolean mIsTooLate;
  private final long mNow;

  private HvvPlanner(@Nullable Finder onBoard, @NonNull Finder transit, @Nullable Finder byBike, double lat, double lon,
                     @NonNull HvvTour tour, @NonNull TransitSource.Options options, long now)
  {
    mOnBoard = onBoard;
    mTransit = transit;
    mByBike = byBike;
    mLat = lat;
    mLon = lon;
    mTour = tour;
    mOptions = options;
    mNow = now;
  }

  /**
   * Finds ways from a point through the stops of a tour to its goal.
   *
   * @param byBike finds the ways by bicycle, or null for a tour without any.
   * @param options when to leave, or when to be at the goal. For the latter, every stay needs a length.
   */
  @NonNull
  static Result plan(@NonNull Finder transit, @Nullable Finder byBike, double lat, double lon, @NonNull HvvTour tour,
                     @NonNull TransitSource.Options options, long now)
  {
    return plan(null, transit, byBike, lat, lon, tour, options, now);
  }

  /**
   * @param onBoard finds the connections that begin with the vehicle that the user is on, or null if they are on none.
   */
  @NonNull
  static Result plan(@Nullable Finder onBoard, @NonNull Finder transit, @Nullable Finder byBike, double lat, double lon,
                     @NonNull HvvTour tour, @NonNull TransitSource.Options options, long now)
  {
    final HvvPlanner planner = new HvvPlanner(onBoard, transit, byBike, lat, lon, tour, options, now);
    try
    {
      return planner.plan();
    }
    catch (RuntimeException e)
    {
      // Connections that nobody expected must not take the app down.
      Logger.e(TAG, "Could not plan the way", e);
      return Result.failed(new GtiException(GtiException.Kind.SERVER, String.valueOf(e.getMessage()), e));
    }
  }

  @NonNull
  private Result plan()
  {
    final List<HvvPlan> plans = !mTour.hasStops()  ? planDirectly()
                              : mOptions.mArriveBy ? worthTaking(planBackward())
                                                   : worthTaking(planForward());
    final List<TransitSource> sources = new ArrayList<>(mSources.values());
    if (mError != null)
      return new Result(null, mError, null, false, sources);
    return new Result(plans, null, plans.isEmpty() ? mMissing : null, plans.isEmpty() && mIsTooLate, sources);
  }

  /** Without stops, the connections are shown as the source gives them, canceled ones included. */
  @NonNull
  private List<HvvPlan> planDirectly()
  {
    final List<HvvPlan> plans = new ArrayList<>();
    final Section only = sectionTo(0);
    only.search(mOptions);
    for (Option option : only.mFound)
      plans.add(new HvvPlan(option.mRoute, mTour, option.mSource, mOnBoard != null));
    return plans;
  }

  /** The way that leads to the place with this index, where the goal comes after the last stop. */
  @NonNull
  private Section sectionTo(int place)
  {
    Section section = mSections.get(place);
    if (section == null)
    {
      final List<HvvTour.Stop> stops = mTour.getStops();
      final TransitSource.Destination to = place < stops.size() ? stops.get(place).mPlace : mTour.getGoal();
      final TransitSource.Destination from = place == 0 ? null : stops.get(place - 1).mPlace;
      final boolean isByBike = place > 0 && stops.get(place - 1).mKind.mOnward == HvvTour.Way.BY_BIKE;
      final Finder finder = isByBike && mByBike != null ? mByBike : mTransit;
      section = new Section(from == null ? mLat : from.mLat, from == null ? mLon : from.mLon, to,
                            place == 0 && mOnBoard != null ? mOnBoard : finder);
      mSections.put(place, section);
    }
    return section;
  }

  @NonNull
  private List<HvvPlan> planForward()
  {
    final List<HvvPlan> plans = new ArrayList<>();
    final Section first = sectionTo(0);
    first.search(mOptions);
    if (first.mFound.isEmpty())
      mMissing = first.mTo;
    for (Option option : first.mFound)
    {
      if (option.mRoute.isCancelled())
        continue;
      final HvvTour tour = mTour.planOnward((stop, leaveMillis) -> {
        final Section onward = sectionTo(stop + 1);
        final Option next = onward.leavingAt(leaveMillis);
        if (next == null)
          mMissing = onward.mTo;
        return next == null ? null : next.asFound();
      }, option.mRoute.getEndMillis());
      if (mError != null)
        return Collections.emptyList();
      if (tour.isPlanned())
        plans.add(new HvvPlan(option.mRoute, tour, option.mSource, mOnBoard != null));
    }
    return plans;
  }

  @NonNull
  private List<HvvPlan> planBackward()
  {
    final List<HvvPlan> plans = new ArrayList<>();
    final List<HvvTour.Stop> stops = mTour.getStops();
    final Section last = sectionTo(stops.size());
    last.search(mOptions);
    if (last.mFound.isEmpty())
      mMissing = last.mTo;
    for (Option option : last.mFound)
    {
      if (option.mRoute.isCancelled() || option.mRoute.getStartMillis() == GtiLeg.UNKNOWN_TIME)
        continue;
      final List<HvvTour.Found> onward = new ArrayList<>();
      Option next = option;
      for (int i = stops.size() - 1; i >= 0 && next != null; i--)
      {
        onward.add(0, next.asFound());
        final Section before = sectionTo(i);
        next = before.arrivingBy(next.mRoute.getStartMillis() - stops.get(i).mMinutes * 60_000L);
        if (next == null)
          mMissing = before.mTo;
      }
      if (mError != null)
        return Collections.emptyList();
      if (next != null && next.mRoute.getStartMillis() < mNow - HvvTour.EARLY_MS)
        mIsTooLate = true;
      else if (next != null)
        plans.add(new HvvPlan(next.mRoute, mTour.withOnward(onward, next.mRoute.getEndMillis()), next.mSource));
    }
    return plans;
  }

  /**
   * Sorts the ways by when they leave, and leaves out those that another one beats. Several connections to a stop
   * often lead to the same one after it, and then only the last of them is worth taking.
   */
  @NonNull
  static List<HvvPlan> worthTaking(@NonNull List<HvvPlan> plans)
  {
    final List<HvvPlan> sorted = new ArrayList<>(plans);
    Collections.sort(sorted, (a, b) -> Long.compare(a.getWhole().getStartMillis(), b.getWhole().getStartMillis()));
    return GtiRoute.withoutBeaten(sorted,
                                  (a, b) -> GtiRoute.isBeaten(a.getWhole(), a.getCost(), b.getWhole(), b.getCost()));
  }
}
