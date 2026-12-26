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
  /** All legs as far as the way is known. After a stop that the user stays at for an unknown time, it isn't. */
  @NonNull
  private final GtiRoute mWhole;
  private final int mChanges;

  HvvPlan(@NonNull GtiRoute first, @NonNull HvvTour tour, @NonNull TransitSource source)
  {
    mFirst = first;
    mTour = tour;
    mSource = source;
    final List<GtiLeg> legs = new ArrayList<>(first.getLegs());
    int changes = first.getChanges();
    for (HvvTour.Stop stop : tour.getStops())
    {
      if (stop.mOnward == null)
        break;
      legs.addAll(stop.mOnward.getLegs());
      changes += stop.mOnward.getChanges();
    }
    mWhole = tour.hasStops() ? new GtiRoute(legs, -1) : first;
    mChanges = changes;
  }

  @NonNull
  GtiRoute getWhole()
  {
    return mWhole;
  }

  /** How often the user changes on the way. Going on from a stop is no change. */
  int getChanges()
  {
    return mChanges;
  }

  /** See {@link GtiRoute#getWeighedEnd}. */
  long getWeighedEnd()
  {
    return GtiRoute.weighedEnd(mWhole, mChanges);
  }

  /** See {@link GtiRoute#getWeighedStart}. */
  long getWeighedStart()
  {
    return GtiRoute.weighedStart(mWhole, mChanges);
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
