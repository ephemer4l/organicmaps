package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** A way that route planning has found: the connection to the first place, and the ways on from the stops. */
final class HvvPlan
{
  /** The connection to the first stop, or to the goal if there is none. */
  @NonNull
  final GtiRoute mFirst;
  @NonNull
  final HvvTour mTour;
  /** The source that found the first connection. */
  @NonNull
  final TransitSource mSource;
  /** Whether it begins with the vehicle that the user is on. */
  final boolean mIsOnBoard;
  /** Whether the user only catches it in a hurry. */
  final boolean mNeedsHurry;
  /** All legs as far as the way is known. After a stop that the user stays at for an unknown time, it isn't. */
  @NonNull
  private final GtiRoute mWhole;
  private final long mCost;

  HvvPlan(@NonNull GtiRoute first, @NonNull HvvTour tour, @NonNull TransitSource source)
  {
    this(first, tour, source, false);
  }

  HvvPlan(@NonNull GtiRoute first, @NonNull HvvTour tour, @NonNull TransitSource source, boolean isOnBoard)
  {
    mFirst = first;
    mTour = tour;
    mSource = source;
    mIsOnBoard = isOnBoard && !first.getRides().isEmpty();
    mNeedsHurry = !mIsOnBoard && first.needsHurry();
    final List<GtiLeg> legs = new ArrayList<>(first.getLegs());
    long cost = first.getCost() + (mNeedsHurry ? GtiRoute.HURRY_COST_MS : 0);
    for (HvvTour.Stop stop : tour.getStops())
    {
      if (stop.mOnward == null)
        break;
      legs.addAll(stop.mOnward.getLegs());
      cost += stop.mOnward.getCost();
    }
    mWhole = tour.hasStops() ? new GtiRoute(legs, -1) : first;
    mCost = cost;
  }

  @NonNull
  GtiRoute getWhole()
  {
    return mWhole;
  }

  /**
   * Until when the user can still take it: until it leaves, or until the stop where they get off the vehicle that they
   * are on. It is {@link GtiLeg#UNKNOWN_TIME} if it doesn't say.
   */
  long getLastChanceMillis()
  {
    return mIsOnBoard ? mFirst.getRides().get(0).getArrivalMillis() : mWhole.getStartMillis();
  }

  /** See {@link GtiRoute#getCost}. Going on from a stop is no change. */
  long getCost()
  {
    return mCost;
  }

  /** See {@link GtiRoute#getWeighedEnd}. */
  long getWeighedEnd()
  {
    return GtiRoute.weighedEnd(mWhole, mCost);
  }

  /** See {@link GtiRoute#getWeighedStart}. */
  long getWeighedStart()
  {
    return GtiRoute.weighedStart(mWhole, mCost);
  }

  /** The stop that the known way ends at, or null if it leads to the goal. */
  @Nullable
  TransitSource.Destination getOpenEnd()
  {
    for (HvvTour.Stop stop : mTour.getStops())
    {
      if (stop.mOnward == null)
        return stop.mPlace;
    }
    return null;
  }
}
