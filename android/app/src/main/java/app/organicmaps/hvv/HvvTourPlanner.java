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
  /** How late a vehicle is according to the user's position counts for this long. */
  private static final long SEEN_FOR_MS = 3 * 60_000;
  /** How many stops ahead the live source is asked about it. */
  private static final int LIVE_STOPS = 3;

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
    final TransitSource.Start from = board == null ? start : startAt(source, board, start);
    final HvvConnections.Found live = HvvConnections.find(source, from, to, options);
    if (live.mError != null)
      Logger.w(TAG, "Found no connection: " + live.mError.getMessage());
    return isOffline(live) || isLeftOut(live, options)
      ? findOffline(context, live, start, to, options, ride, board, gone)
      : withWalks(context, live, start, to, options, ride, board, gone);
  }

  /**
   * Where a search from a stop of a ride begins: right at the platforms, if the source has the station. Another
   * source's ride only tells where the stop lies. A search from that point would begin with a walk, and the ride would
   * have left by the end of it.
   */
  @NonNull
  static TransitSource.Start startAt(@NonNull TransitSource source, @NonNull HvvReplan.Board board,
                                     @NonNull TransitSource.Start start)
  {
    final String name = board.mPlace.getName();
    if (start.mStopId != null || name == null || !board.mPlace.hasPosition())
      return start;
    try
    {
      final TransitSource.Start station = stationAt(source, start.mLat, start.mLon, name);
      return station == null ? start : station;
    }
    catch (GtiException | RuntimeException e)
    {
      Logger.w(TAG, "Could not find the station of a stop", e);
      return start;
    }
  }

  /** A source's station at a place. A search from there begins at its platforms. It is null if the source has none. */
  @Nullable
  static TransitSource.Start stationAt(@NonNull TransitSource source, double lat, double lon, @NonNull String name)
      throws GtiException
  {
    final GtiStation station = HvvDepartures.findStation(source, HvvDepartures.stopKey(lat, lon), lat, lon, name);
    return station == null ? null
                           : TransitSource.Start.atStop(new GtiLeg.Stop(station.getName(), station.getId(), lat, lon,
                                                                        GtiLeg.UNKNOWN_TIME, GtiLeg.UNKNOWN_TIME));
  }

  /**
   * Finds connections that begin with the vehicle that the user is on. The search starts at the next stop where they
   * can get off, and keeps them on board for as long as that helps.
   *
   * @param offline whether only the timetable on the phone counts.
   */
  @NonNull
  static HvvConnections.Found findOnBoard(@NonNull Context context, boolean offline,
                                          @NonNull OfflineVehicles.Vehicle vehicle,
                                          @NonNull TransitSource.Destination to, @NonNull TransitSource.Options options,
                                          long now)
  {
    final TransitSource timetable = TransitSource.offline(context);
    final HvvConnections.Found none = new HvvConnections.Found(
        null, new GtiException(GtiException.Kind.NO_ROUTE, "The vehicle leads nowhere"), timetable);
    final GtiLeg ride = getRide(context, offline, vehicle, now);
    if (ride == null)
      return none;
    final HvvReplan.Board board = HvvReplan.nextStop(ride, 0, now + HvvTrip.REACT_MS);
    final TransitSource.Start start = TransitSource.Start.atPoint(board.mPlace.getLat(), board.mPlace.getLon());
    final TransitSource.Options onward = options.leavingAt(board.mArrivalMillis);
    final List<GtiLeg> gone = Collections.emptyList();
    final HvvConnections.Found found =
        offline ? findOffline(context, none, start, to, onward, ride, board, gone)
                : find(context, TransitSource.forTrip(context, start.mLat, start.mLon, to.mLat, to.mLon), start, to,
                       onward, ride, board, gone);
    if (found.mRoutes == null)
      return found;
    final List<GtiRoute> routes = new ArrayList<>();
    for (GtiRoute route : found.mRoutes)
    {
      final HvvReplan.Choice choice = HvvReplan.join(ride, board, route);
      if (choice != null)
        routes.add(choice.mRoute);
    }
    final GtiRoute walk =
        routes.isEmpty() ? walk(start.mLat, start.mLon, board.mPlace.getName(), to, board.mArrivalMillis) : null;
    final HvvReplan.Choice onFoot = walk == null ? null : HvvReplan.join(ride, board, walk);
    if (onFoot != null)
      routes.add(onFoot.mRoute);
    return new HvvConnections.Found(GtiRoute.pickBest(routes, HvvConnections.MAX_CONNECTIONS, false), null,
                                    found.mSource);
  }

  /** The ride on a vehicle to the end of its line. Where no position tells how late it is, the live source may. */
  @Nullable
  private static GtiLeg getRide(@NonNull Context context, boolean offline, @NonNull OfflineVehicles.Vehicle vehicle,
                                long now)
  {
    final String language = HvvDepartures.gtiLanguage();
    final GtiLeg ride = vehicle.getRide(now, language);
    if (ride == null || offline || now - vehicle.mSeenAt <= SEEN_FOR_MS)
      return ride;
    try
    {
      // All the way to the end of the line, another connection may be faster.
      final GtiLeg live = HvvLiveRides.latest(context, TransitSource.offline(context), ride.endingAt(LIVE_STOPS));
      if (live == null)
        return ride;
      final long late = live.getArrivalMillis() - live.getPlannedArrivalMillis();
      final GtiLeg later = vehicle.runningLate((int) (late / 1000), now).getRide(now, language);
      return later == null ? ride : later;
    }
    catch (GtiException | RuntimeException e)
    {
      Logger.w(TAG, "Could not find out how late a vehicle is", e);
      return ride;
    }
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
        -> offline.getRoutesOn(ride, board, start, to, options, gone)
        : () -> offline.getRoutes(point, to, HvvConnections.MAX_CONNECTIONS, options);
    final List<GtiRoute> walked = LiveWalks.find(timetable, isOnBoard, live.mRoutes, source, start, to, options);
    if (walked.isEmpty())
      return live;
    final List<GtiRoute> all = new ArrayList<>(live.mRoutes);
    all.addAll(HvvCurbs.apply(walked, start, to, source));
    return new HvvConnections.Found(GtiRoute.pickBest(all, HvvConnections.MAX_CONNECTIONS, options.mArriveBy), null,
                                    source);
  }

  /**
   * What a search for leaving now has found, as far as the user gets there in time, and a connection that they have to
   * hurry for if that is worth it.
   */
  @NonNull
  static HvvConnections.Found withHurry(@NonNull Context context, @NonNull HvvConnections.Found found,
                                        @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                                        @NonNull TransitSource.Options options, long now)
  {
    final TransitSource source = found.mSource;
    if (found.mRoutes == null || source.isMadeUp())
      return found;
    final OfflineSource offline = new OfflineSource(context, HvvDepartures.gtiLanguage());
    final HvvHurry.Finder timetable =
        !OfflineSource.canPlan(context, start.mLat, start.mLon, to.mLat, to.mLon, 0) ? null : when
        -> HvvCurbs.apply(offline.getRoutes(start, to, HvvConnections.MAX_CONNECTIONS, when), start, to, offline);
    final HvvHurry.Finder live = source.getId().equals(OfflineSource.ID) ? null : when
        -> HvvCurbs.apply(when.leaveOut(source.getRoutes(start, to, HvvConnections.MAX_CONNECTIONS, when)), start, to,
                          source);
    return new HvvConnections.Found(HvvHurry.sort(found.mRoutes, timetable, live, options, now), null, source);
  }

  /** Whether a server may only know ways that take a line which the user doesn't want to take. */
  static boolean isLeftOut(@NonNull HvvConnections.Found found, @NonNull TransitSource.Options options)
  {
    return !options.mWithoutLines.isEmpty() && (found.mRoutes == null || found.mRoutes.isEmpty());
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
                                            : offline.getRoutesOn(ride, board, start, to, options, gone);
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
    return walk(lat, lon, name, to, leaveMillis, 0);
  }

  /** @param slackMeters how much longer than usual the walk may be. */
  @Nullable
  static GtiRoute walk(double lat, double lon, @Nullable String name, @NonNull TransitSource.Destination to,
                       long leaveMillis, double slackMeters)
  {
    final double line = HvvDepartures.distanceMeters(lat, lon, to.mLat, to.mLon);
    if (line > MAX_WALK_M + slackMeters)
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
