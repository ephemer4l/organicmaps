package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Searches the connections for a followed tour: live ones first, then with the timetable in the app if there is no
 * network, and between two places close to each other the way on foot.
 */
@WorkerThread
final class HvvTourPlanner
{
  private static final String TAG = HvvTourPlanner.class.getSimpleName();
  /** Nobody is sent on foot further than this, in a straight line. */
  private static final double MAX_WALK_M = 3_000;
  /** Without the streets from the map, only a walk as short as this is worth telling. */
  private static final double SHORT_WALK_M = 300;

  private HvvTourPlanner() {}

  /**
   * Searches with the source, and with the timetable in the app if the source can't be reached.
   *
   * @param ride the ride the user is on, with the stop of it where the search begins in {@code board}, or null.
   * @param gone rides that can't be taken any more. The timetable doesn't know about them.
   */
  @NonNull
  static HvvConnections.Found find(@NonNull Context context, @NonNull TransitSource source,
                                   @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                                   @NonNull TransitSource.Options options, @Nullable GtiLeg ride,
                                   @Nullable HvvReplan.Board board, @NonNull List<GtiLeg> gone)
  {
    final HvvConnections.Found live = HvvConnections.find(source, start, to, options);
    if (live.mError != null)
      Logger.w(TAG, "Found no connection: " + live.mError.getMessage());
    return isOffline(live) ? findOffline(context, live, start, to, options, ride, board, gone)
                           : withWalks(context, live, start, to, options, ride, board, gone);
  }

  /**
   * What a live search has found, with connections on which the user walks from one station to another where those are
   * better. The parameters are the ones of {@link #find}.
   */
  @NonNull
  static HvvConnections.Found withWalks(@NonNull Context context, @NonNull HvvConnections.Found live,
                                        @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                                        @NonNull TransitSource.Options options, @Nullable GtiLeg ride,
                                        @Nullable HvvReplan.Board board, @NonNull List<GtiLeg> gone)
  {
    final TransitSource source = live.mSource;
    if (live.mRoutes == null || source.isMadeUp() || source.getId().equals(OfflineSource.ID)
        || !OfflineSource.canPlan(context, start.mLat, start.mLon, to.mLat, to.mLon, options.mTimeMillis))
      return live;
    final OfflineSource offline = new OfflineSource(context, HvvDepartures.gtiLanguage());
    final boolean isOnBoard = ride != null && board != null;
    // The timetable has other ids for the stops than a live source.
    final TransitSource.Start point = TransitSource.Start.atPoint(start.mLat, start.mLon);
    final LiveWalks.Timetable timetable = isOnBoard ? ()
        -> offline.getRoutesOn(ride, board, start, to, gone)
        : () -> offline.getRoutes(point, to, HvvConnections.MAX_CONNECTIONS, options);
    final List<GtiRoute> walked = LiveWalks.find(timetable, isOnBoard, live.mRoutes, source, start, to, options);
    if (walked.isEmpty())
      return live;
    final List<GtiRoute> all = new ArrayList<>(live.mRoutes);
    all.addAll(HvvCurbs.apply(walked, start, to, source));
    return new HvvConnections.Found(GtiRoute.pickBest(all, HvvConnections.MAX_CONNECTIONS, options.mArriveBy), null,
                                    source);
  }

  /** Whether a search found no network. */
  static boolean isOffline(@NonNull HvvConnections.Found found)
  {
    return found.mError != null && found.mError.getKind() == GtiException.Kind.NETWORK;
  }

  /** Plans with the timetable in the app, or returns what the live search ended with if it can't. */
  @NonNull
  static HvvConnections.Found findOffline(@NonNull Context context, @NonNull HvvConnections.Found live,
                                          @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                                          @NonNull TransitSource.Options options, @Nullable GtiLeg ride,
                                          @Nullable HvvReplan.Board board, @NonNull List<GtiLeg> gone)
  {
    final boolean isLater = ride == null && options.mTimeMillis != 0;
    if (!OfflineSource.canPlan(context, start.mLat, start.mLon, to.mLat, to.mLon, isLater ? options.mTimeMillis : 0))
      return live;
    final OfflineSource offline = new OfflineSource(context, HvvDepartures.gtiLanguage());
    try
    {
      final List<GtiRoute> routes = isLater ? offline.getRoutes(start, to, HvvConnections.MAX_CONNECTIONS, options)
                                            : offline.getRoutesOn(ride, board, start, to, gone);
      return new HvvConnections.Found(HvvCurbs.apply(routes, start, to, offline), null, offline);
    }
    catch (GtiException | RuntimeException e)
    {
      Logger.e(TAG, "The timetable in the app found no connection", e);
      return live;
    }
  }

  /**
   * Searches as {@link #find} does, or for a way by bicycle or on trains that take it along.
   *
   * @param way how the user gets there.
   */
  @NonNull
  static HvvConnections.Found findBy(@NonNull HvvTour.Way way, @NonNull Context context, @NonNull TransitSource source,
                                     @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                                     @NonNull TransitSource.Options options, @Nullable GtiLeg ride,
                                     @Nullable HvvReplan.Board board, @NonNull List<GtiLeg> gone)
  {
    if (way == HvvTour.Way.BY_BIKE)
      return new HvvConnections.Found(BikeWays.MAPS.find(start, to, options, System.currentTimeMillis()), null, source);
    if (way == HvvTour.Way.TRANSIT_WITH_BIKE)
      return BikePlanner.findTrains(context, HvvConnections.find(source, start, to, options), start, to, options);
    return find(context, source, start, to, options, ride, board, gone);
  }

  /** The way that gets from a stop to the next place first if the user leaves at a time or later, or null. */
  @Nullable
  static HvvTour.Found findOnward(@NonNull Context context, @NonNull HvvTour.Stop stop,
                                  @NonNull TransitSource.Destination to, long leaveMillis, boolean regionalOnly)
  {
    final TransitSource.Destination from = stop.mPlace;
    final long leaveAt = Math.max(leaveMillis, System.currentTimeMillis());
    final TransitSource source = TransitSource.forTrip(context, from.mLat, from.mLon, to.mLat, to.mLon);
    final HvvConnections.Found found =
        findBy(stop.mKind.mOnward, context, source, TransitSource.Start.atPoint(from.mLat, from.mLon), to,
               new TransitSource.Options(leaveAt, false, regionalOnly), null, null, Collections.emptyList());
    final GtiRoute route =
        found.mRoutes == null ? null : HvvReplan.pickFromHere(found.mRoutes, Collections.emptyList(), leaveAt);
    if (route != null)
      return new HvvTour.Found(route, found.mSource.getId());
    if (stop.mKind.mOnward != HvvTour.Way.TRANSIT)
      return null;
    final GtiRoute walk = walk(from.mLat, from.mLon, from.mName, to, leaveAt);
    return walk == null ? null : new HvvTour.Found(walk, source.getId());
  }

  /** The way on foot between two places that are close enough for it, or null. */
  @Nullable
  static GtiRoute walk(double lat, double lon, @Nullable String name, @NonNull TransitSource.Destination to,
                       long leaveMillis)
  {
    final double line = HvvDepartures.distanceMeters(lat, lon, to.mLat, to.mLon);
    if (line > MAX_WALK_M)
      return null;
    final double[] streets = OfflineWalks.MAPS.find(lat, lon, to.mLat, to.mLon);
    if ((streets == null || streets.length < 4) && line > SHORT_WALK_M)
      return null;
    final double[] way = streets == null || streets.length < 4 ? new double[] {lat, lon, to.mLat, to.mLon} : streets;
    final GtiLeg leg = new GtiLeg("FOOTPATH", null, null, name, to.mName, null, leaveMillis,
                                  leaveMillis + OfflineWalks.secondsOf(way) * 1000L, 0, 0, false, way, 0);
    return new GtiRoute(Collections.singletonList(leg), -1);
  }
}
