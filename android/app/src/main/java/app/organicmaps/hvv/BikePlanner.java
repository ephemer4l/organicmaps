package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.hvv.HvvBikes;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Plans ways on which the user rides their bicycle to a train. They leave it at the station, or they take it along and
 * ride on from where they get off. The timetable on the phone tells which stations are the best, since it can look at
 * all of them at once. The live sources then tell the connections from there. Where there is no timetable, Transitous
 * plans all of it.
 *
 * <p>Such a way is a {@link HvvTour} with a stop at each of these stations. So whoever is late for the train gets
 * another one from there, as at any other stop.
 */
@WorkerThread
final class BikePlanner
{
  private static final String TAG = BikePlanner.class.getSimpleName();

  /**
   * How many minutes it takes to lock the bicycle, to get it back, and to take it to the train or out of the station.
   */
  static final int LOCK_MIN = 2;
  static final int GET_MIN = 2;
  static final int BOARD_MIN = 2;
  static final int ALIGHT_MIN = 1;
  /** The way from the street down to the platform. The timetable only knows where the platform is. */
  private static final int TO_PLATFORM_S = 60;
  /** The stations up to this far away in a straight line count, and without any of them those up to that far. */
  private static final double NEAR_M = 5_000;
  private static final double FAR_M = 10_000;
  /** Riding for a minute is as good as sitting in a train for this many. */
  private static final double DISLIKE = 1.3;
  /** The connections are searched from the best few stations. */
  private static final int MAX_STATIONS = 2;
  private static final int JOURNEYS = 3;
  /** Racks this close to a station belong to it. */
  private static final double RACK_M = 150;
  /** Riding all the way is worth telling if it takes this much longer at most. */
  private static final long DIRECT_LATER_MS = 10 * 60_000;

  /** Finds racks for bicycles as {@link HvvBikes#nativeFindRacks} does. */
  interface Racks
  {
    @NonNull
    double[] find(double lat, double lon, double radius);
  }

  /** What the plans are made with. */
  static final class Tools
  {
    @NonNull
    final BikeWays mBikeWays;
    @NonNull
    final OfflineWalks.Finder mWalks;
    @NonNull
    final Racks mRacks;
    /** Searches the connections between two places, as for somebody on foot. */
    @NonNull
    final HvvPlanner.Finder mTransit;
    @NonNull
    final String mLanguage;
    final long mNow;

    Tools(@NonNull BikeWays bikeWays, @NonNull OfflineWalks.Finder walks, @NonNull Racks racks,
          @NonNull HvvPlanner.Finder transit, @NonNull String language, long now)
    {
      mBikeWays = bikeWays;
      mWalks = walks;
      mRacks = racks;
      mTransit = transit;
      mLanguage = language;
      mNow = now;
    }
  }

  /** A station that the user rides to, with the place where they get off the bicycle and the way there. */
  private static final class Station
  {
    @NonNull
    final TransitSource.Destination mPlace;
    @NonNull
    final BikeWays.Way mWay;

    Station(@NonNull TransitSource.Destination place, @NonNull BikeWays.Way way)
    {
      mPlace = place;
      mWay = way;
    }
  }

  private BikePlanner() {}

  /**
   * Plans the ways for a search.
   *
   * @param use {@link BikeUse#LOCK} or {@link BikeUse#TAKE}. A tour with stops can't be planned with the latter.
   * @param offline whether only the timetable on the phone counts.
   */
  @NonNull
  static HvvPlanner.Result plan(@NonNull Context context, @NonNull BikeUse use, boolean offline, double lat, double lon,
                                @NonNull HvvTour tour, @NonNull TransitSource.Options options,
                                @NonNull HvvPlanner.Finder transit, long now)
  {
    final Tools tools = new Tools(BikeWays.MAPS, OfflineWalks.MAPS, HvvBikes::nativeFindRacks, transit,
                                  HvvDepartures.gtiLanguage(), now);
    try
    {
      final long time = options.mTimeMillis != 0 ? options.mTimeMillis : now;
      final TransitSource.Destination next = tour.getNext();
      if (OfflineSource.canPlan(context, lat, lon, next.mLat, next.mLon, time))
      {
        final OfflineTimetable table = OfflineStore.get(context).timetable(time);
        if (table != null)
          return planOn(table, TransitSource.offline(context), tools, use, offline, lat, lon, tour, options);
      }
      return planWithTransitous(tools, use, lat, lon, tour, options);
    }
    catch (GtiException e)
    {
      return HvvPlanner.Result.failed(e);
    }
    catch (RuntimeException e)
    {
      Logger.e(TAG, "Could not plan the way with the bicycle", e);
      return HvvPlanner.Result.failed(new GtiException(GtiException.Kind.SERVER, String.valueOf(e.getMessage()), e));
    }
  }

  @VisibleForTesting
  @NonNull
  static HvvPlanner.Result planOn(@NonNull OfflineTimetable table, @NonNull TransitSource timetable,
                                  @NonNull Tools tools, @NonNull BikeUse use, boolean offline, double lat, double lon,
                                  @NonNull HvvTour tour, @NonNull TransitSource.Options options)
  {
    final long time = options.mTimeMillis != 0 ? options.mTimeMillis : tools.mNow;
    final TransitSource.Destination next = tour.getNext();
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(time));
    final boolean takes = use == BikeUse.TAKE;
    final int before = (takes ? BOARD_MIN : LOCK_MIN) * 60 + TO_PLATFORM_S;
    final int after = ALIGHT_MIN * 60 + TO_PLATFORM_S;
    final OfflineWalks access = new OfflineWalks(table, tools.mBikeWays.asFinder(before, DISLIKE), lat, lon,
                                                 stationsNear(table, lat, lon, takes, before), true);
    final OfflineWalks egress =
        takes ? new OfflineWalks(table, tools.mBikeWays.asFinder(after, DISLIKE), next.mLat, next.mLon,
                                 stationsNear(table, next.mLat, next.mLon, true, after), false)
              : new OfflineWalks(table, tools.mWalks, next.mLat, next.mLon,
                                 OfflineSource.destinationEnds(table, next.mLat, next.mLon, OfflineSource.REACH_M),
                                 false);
    final OfflineRouter router = new OfflineRouter(table, view);
    // Whoever has locked their bicycle walks from one station to another as everybody does.
    final StationWalks walks = takes ? null : new StationWalks(table, tools.mWalks);
    if (walks == null)
      router.takeBike();
    else
      router.walkBetweenStations(walks);
    final List<OfflineRouter.Journey> journeys =
        OfflineSource.search(router, access, egress, walks, OfflineSource.seconds(view, time), JOURNEYS,
                             Integer.MAX_VALUE, options.mArriveBy);

    final List<HvvPlan> plans = new ArrayList<>();
    final List<TransitSource> sources = new ArrayList<>();
    GtiException error = null;
    // Whether a live source has told trains for the stations of a journey.
    final Map<String, Boolean> asked = new HashMap<>();
    for (OfflineRouter.Journey journey : journeys)
    {
      final int from = journey.mParts.get(0).mTo;
      final int to = journey.mParts.get(journey.mParts.size() - 1).mFrom;
      final String stations = table.mStopStation[from] + (takes ? ">" + table.mStopStation[to] : "");
      final boolean isNew = !asked.containsKey(stations);
      if (!takes && (!isNew || asked.size() == MAX_STATIONS))
        continue;
      final Station station = stationAt(table, from, access.way(from), tools, !takes, lat, lon);
      final HvvPlan own =
          station == null || !takes ? null : withTrain(station, journey, table, view, timetable, tools, tour, to);
      HvvPlanner.Result found = null;
      if (station != null && !takes)
        found = fromStation(station, tools, tour, options, time);
      else if (own != null && isNew && !offline)
        found = askForTrains(station, own, tools, tour, options, time);
      if (found != null && found.mPlans != null)
        plans.addAll(found.mPlans);
      else if (found != null && found.mError != null)
        error = found.mError;
      if (found != null)
        addSources(sources, found.mSources);
      if (isNew)
        asked.put(stations, found != null && found.mPlans != null && !found.mPlans.isEmpty());
      // The timetable's own journeys do where no live source knows a train that takes the bicycle.
      if (own != null && !Boolean.TRUE.equals(asked.get(stations)))
      {
        plans.add(own);
        addSources(sources, Collections.singletonList(timetable));
      }
    }
    final List<HvvPlan> best = pick(plans, options);
    addDirectRide(best, tools, lat, lon, tour, options, time, timetable);
    if (best.isEmpty() && error != null)
      return HvvPlanner.Result.failed(error);
    return HvvPlanner.Result.found(best, best.isEmpty() ? next : null, sources);
  }

  /** The platforms around a point where trains stop, with about how long it takes to ride there. */
  @NonNull
  private static OfflineRouter.Ends stationsNear(@NonNull OfflineTimetable table, double lat, double lon,
                                                 boolean withBike, int extra)
  {
    final OfflineRouter.Ends near = stationsWithin(NEAR_M, table, lat, lon, withBike, extra);
    return near.mStops.length > 0 ? near : stationsWithin(FAR_M, table, lat, lon, withBike, extra);
  }

  @NonNull
  private static OfflineRouter.Ends stationsWithin(double radius, @NonNull OfflineTimetable table, double lat,
                                                   double lon, boolean withBike, int extra)
  {
    final List<int[]> near = new ArrayList<>();
    for (int s = 0; s < table.stopCount(); s++)
    {
      final double meters = HvvDepartures.distanceMeters(lat, lon, table.stopLat(s), table.stopLon(s));
      if (meters <= radius && isStation(table, s, withBike))
        near.add(new int[] {s, (int) (BikeWays.estimate(meters) * DISLIKE) + extra});
    }
    final int[] stops = new int[near.size()];
    final int[] seconds = new int[near.size()];
    for (int i = 0; i < stops.length; i++)
    {
      stops[i] = near.get(i)[0];
      seconds[i] = near.get(i)[1];
    }
    return new OfflineRouter.Ends(stops, seconds);
  }

  /** Whether trains stop there, or ferries that take the bicycle. */
  private static boolean isStation(@NonNull OfflineTimetable table, int stop, boolean withBike)
  {
    for (int at = table.mStopPatternStart[stop]; at < table.mStopPatternStart[stop + 1]; at++)
    {
      final int route = table.mPatternRoute[table.mStopPatterns[at]];
      final String type = OfflineSource.simpleType(table.mRouteType[route]);
      if (withBike ? BikeRules.takesBikes(type, OfflineSource.lineName(table, route)) : "TRAIN".equals(type))
        return true;
    }
    return false;
  }

  /** Where the user gets off the bicycle at a station: at its racks if they lock it, and at the station otherwise. */
  @Nullable
  private static Station stationAt(@NonNull OfflineTimetable table, int stop, @NonNull double[] way,
                                   @NonNull Tools tools, boolean locks, double lat, double lon)
  {
    final String name = table.string(table.mStationName[table.mStopStation[stop]]);
    return stationAt(table.stopLat(stop), table.stopLon(stop), name == null ? "" : name, way, tools, locks, lat, lon);
  }

  @Nullable
  private static Station stationAt(double stopLat, double stopLon, @NonNull String name, @NonNull double[] way,
                                   @NonNull Tools tools, boolean locks, double lat, double lon)
  {
    final double[] rack = locks ? nearestRack(tools.mRacks, stopLat, stopLon) : null;
    if (rack != null)
    {
      final BikeWays.Way toRack = tools.mBikeWays.get(lat, lon, rack[0], rack[1]);
      if (toRack != null && toRack.exists())
        return new Station(place(rack[0], rack[1], name, false), toRack);
    }
    final BikeWays.Way toStop = tools.mBikeWays.get(lat, lon, stopLat, stopLon);
    if (toStop != null)
      return toStop.exists() ? new Station(place(stopLat, stopLon, name, true), toStop) : null;
    // Without the map, the straight line has to do.
    final double meters = HvvDepartures.distanceMeters(lat, lon, stopLat, stopLon);
    return new Station(place(stopLat, stopLon, name, true), new BikeWays.Way(BikeWays.estimate(meters), way));
  }

  @Nullable
  private static double[] nearestRack(@NonNull Racks racks, double lat, double lon)
  {
    final double[] found = racks.find(lat, lon, RACK_M);
    double[] best = null;
    double least = Double.MAX_VALUE;
    for (int i = 0; i + 1 < found.length; i += 2)
    {
      final double meters = HvvDepartures.distanceMeters(lat, lon, found[i], found[i + 1]);
      if (meters < least)
      {
        least = meters;
        best = new double[] {found[i], found[i + 1]};
      }
    }
    return best;
  }

  @NonNull
  private static TransitSource.Destination place(double lat, double lon, @NonNull String name, boolean isStop)
  {
    return new TransitSource.Destination(HvvDepartures.stopKey(lat, lon), lat, lon, name, isStop);
  }

  /** Searches the ways from a station where the user has locked their bicycle, through all stops of the tour. */
  @NonNull
  private static HvvPlanner.Result fromStation(@NonNull Station station, @NonNull Tools tools, @NonNull HvvTour tour,
                                               @NonNull TransitSource.Options options, long time)
  {
    final TransitSource.Destination place = station.mPlace;
    final HvvPlanner.Result found = HvvPlanner.plan(tools.mTransit, null, place.mLat, place.mLon, tour,
                                                    onward(station, LOCK_MIN, options, time), tools.mNow);
    if (found.mPlans == null)
      return found;
    final List<HvvPlan> plans = new ArrayList<>();
    for (HvvPlan plan : found.mPlans)
    {
      final HvvTour.Stop stop = new HvvTour.Stop(place, HvvTour.Kind.LOCK_BIKE, LOCK_MIN);
      final HvvPlan whole = withRide(station, stop, plan.mFirst, plan.mTour, plan.mSource, time, tools.mNow);
      if (whole != null)
        plans.add(whole);
    }
    return HvvPlanner.Result.found(plans, plans.isEmpty() ? tour.getNext() : null, found.mSources);
  }

  /** The options for a search from a station that the user rides to first. */
  @NonNull
  private static TransitSource.Options onward(@NonNull Station station, int minutes,
                                              @NonNull TransitSource.Options options, long time)
  {
    return options.mArriveBy ? options : options.leavingAt(time + station.mWay.mSeconds * 1000L + minutes * 60_000L);
  }

  /**
   * A way with the ride to its first stop in front. It begins just in time for the connection from there.
   *
   * @return the way, or null if the user would have had to set off before now.
   */
  @Nullable
  private static HvvPlan withRide(@NonNull Station station, @NonNull HvvTour.Stop stop, @NonNull GtiRoute route,
                                  @NonNull HvvTour rest, @NonNull TransitSource source, long time, long now)
  {
    final long leave = route.getStartMillis();
    final long ready =
        leave == GtiLeg.UNKNOWN_TIME ? time + station.mWay.mSeconds * 1000L + stop.mMinutes * 60_000L : leave;
    final long begin = ready - stop.mMinutes * 60_000L - station.mWay.mSeconds * 1000L;
    if (route.isCancelled() || begin < now - HvvTour.EARLY_MS)
      return null;
    final GtiRoute ride = BikeWays.asRoute(BikeWays.leg(station.mWay, station.mPlace.mName, begin));
    return new HvvPlan(ride, rest.after(stop.goingOn(new HvvTour.Found(route, source.getId()), ready)), source);
  }

  /** The timetable's own journey on trains that take the bicycle, with the rides at both of its ends. */
  @Nullable
  private static HvvPlan withTrain(@NonNull Station station, @NonNull OfflineRouter.Journey journey,
                                   @NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view,
                                   @NonNull TransitSource timetable, @NonNull Tools tools, @NonNull HvvTour tour,
                                   int lastStop)
  {
    final List<GtiLeg> legs = new ArrayList<>();
    final List<OfflineRouter.Part> parts = journey.mParts.subList(1, journey.mParts.size() - 1);
    final String name = table.string(table.mStationName[table.mStopStation[lastStop]]);
    final TransitSource.Destination end =
        place(table.stopLat(lastStop), table.stopLon(lastStop), name == null ? "" : name, true);
    OfflineSource.addLegs(legs, table, view, parts, 0, -1,
                          new OfflineWalks(table, OfflineWalks.NONE, end.mLat, end.mLon,
                                           new OfflineRouter.Ends(new int[0], new int[0]), false),
                          null, end, tools.mLanguage);
    return legs.isEmpty() ? null : withRides(station, new GtiRoute(legs, -1), end, timetable, tools, tour);
  }

  /** A connection between two stations with the ride to the first one and the ride on from the last one. */
  @Nullable
  private static HvvPlan withRides(@NonNull Station station, @NonNull GtiRoute train,
                                   @NonNull TransitSource.Destination end, @NonNull TransitSource source,
                                   @NonNull Tools tools, @NonNull HvvTour tour)
  {
    final long arrival = train.getEndMillis();
    if (arrival == GtiLeg.UNKNOWN_TIME || train.getStartMillis() == GtiLeg.UNKNOWN_TIME)
      return null;
    final long ready = arrival + ALIGHT_MIN * 60_000L;
    final GtiLeg ride = tools.mBikeWays.ride(end.mLat, end.mLon, tour.getGoal(), ready);
    if (ride == null)
      return null;
    final HvvTour.Stop off = new HvvTour.Stop(end, HvvTour.Kind.ALIGHT_WITH_BIKE, ALIGHT_MIN)
                                 .goingOn(new HvvTour.Found(BikeWays.asRoute(ride), source.getId()), ready);
    final HvvTour.Stop on = new HvvTour.Stop(station.mPlace, HvvTour.Kind.BOARD_WITH_BIKE, BOARD_MIN);
    return withRide(station, on, train, HvvTour.to(tour.getGoal()).after(off), source, 0, tools.mNow);
  }

  /** Asks the live source for trains between the two stations of a journey, and keeps those that take the bicycle. */
  @NonNull
  private static HvvPlanner.Result askForTrains(@NonNull Station station, @NonNull HvvPlan own, @NonNull Tools tools,
                                                @NonNull HvvTour tour, @NonNull TransitSource.Options options,
                                                long time)
  {
    final TransitSource.Destination end = own.mTour.getStops().get(1).mPlace;
    final TransitSource.Start start = TransitSource.Start.atPoint(station.mPlace.mLat, station.mPlace.mLon);
    // To be there by a time, the last ride has to begin in time.
    final long last = own.getWhole().getEndMillis() - own.mTour.getStops().get(0).mOnward.getEndMillis();
    final TransitSource.Options when = options.mArriveBy
                                         ? new TransitSource.Options(time - last, true, options.mRegionalOnly)
                                         : onward(station, BOARD_MIN, options, time);
    final HvvConnections.Found found = tools.mTransit.find(start, end, when);
    if (found.mRoutes == null)
      return HvvPlanner.Result.failed(found.mError);
    final List<HvvPlan> plans = new ArrayList<>();
    for (GtiRoute route : found.mRoutes)
    {
      final HvvPlan plan = route.getRides().isEmpty() || !BikeRules.allows(route)
                             ? null
                             : withRides(station, route, end, found.mSource, tools, tour);
      if (plan != null)
        plans.add(plan);
    }
    return HvvPlanner.Result.found(plans, null, Collections.singletonList(found.mSource));
  }

  /** The ways that no other one beats, as many as other searches show. The best ones stay. */
  @NonNull
  private static List<HvvPlan> pick(@NonNull List<HvvPlan> plans, @NonNull TransitSource.Options options)
  {
    final List<HvvPlan> best = HvvPlanner.worthTaking(plans);
    while (best.size() > HvvConnections.MAX_CONNECTIONS)
    {
      HvvPlan worst = best.get(0);
      for (HvvPlan plan : best)
      {
        if (options.mArriveBy ? plan.getWeighedStart() < worst.getWeighedStart()
                              : plan.getWeighedEnd() > worst.getWeighedEnd())
          worst = plan;
      }
      best.remove(worst);
    }
    return best;
  }

  /**
   * Adds the ride all the way if it is about as fast. It comes first if nothing else is there much later, and last
   * otherwise, since the user has asked for a train.
   */
  private static void addDirectRide(@NonNull List<HvvPlan> plans, @NonNull Tools tools, double lat, double lon,
                                    @NonNull HvvTour tour, @NonNull TransitSource.Options options, long time,
                                    @NonNull TransitSource source)
  {
    if (tour.hasStops())
      return;
    final List<GtiRoute> rides =
        tools.mBikeWays.find(TransitSource.Start.atPoint(lat, lon), tour.getGoal(), options, time);
    if (rides.isEmpty())
      return;
    final GtiRoute ride = rides.get(0);
    final long takes = ride.getEndMillis() - ride.getStartMillis();
    // How much longer than the ride the best of the others takes, from the time to leave at or to the one to be there.
    long longer = Long.MAX_VALUE;
    for (HvvPlan plan : plans)
    {
      final GtiRoute whole = plan.getWhole();
      longer = Math.min(longer, options.mArriveBy ? ride.getStartMillis() - whole.getStartMillis()
                                                  : whole.getEndMillis() - ride.getEndMillis());
    }
    if (longer >= takes * (DISLIKE - 1))
      plans.add(0, new HvvPlan(ride, tour, source));
    else if (longer >= -DIRECT_LATER_MS)
      plans.add(new HvvPlan(ride, tour, source));
  }

  /** Has Transitous plan all of it, for wherever the timetable on the phone doesn't know the trains. */
  @NonNull
  private static HvvPlanner.Result planWithTransitous(@NonNull Tools tools, @NonNull BikeUse use, double lat,
                                                      double lon, @NonNull HvvTour tour,
                                                      @NonNull TransitSource.Options options) throws GtiException
  {
    final TransitousSource source = (TransitousSource) TransitSource.transitous();
    final long time = options.mTimeMillis != 0 ? options.mTimeMillis : tools.mNow;
    final List<GtiRoute> routes =
        source.getRoutesWithBike(TransitSource.Start.atPoint(lat, lon), tour.getNext(), HvvConnections.MAX_CONNECTIONS,
                                 options, use == BikeUse.TAKE);
    final List<HvvPlan> plans = new ArrayList<>();
    for (GtiRoute route : routes)
    {
      final HvvPlan plan = split(route, use, tour, source, tools.mNow);
      if (plan != null)
        plans.add(plan);
    }
    final List<HvvPlan> best = pick(plans, options);
    addDirectRide(best, tools, lat, lon, tour, options, time, source);
    return HvvPlanner.Result.found(best, best.isEmpty() ? tour.getNext() : null, Collections.singletonList(source));
  }

  /**
   * A connection that begins with a ride, and ends with one if the bicycle comes along, as a tour with its stations.
   */
  @VisibleForTesting
  @Nullable
  static HvvPlan split(@NonNull GtiRoute route, @NonNull BikeUse use, @NonNull HvvTour tour,
                       @NonNull TransitSource source, long now)
  {
    final List<GtiLeg> legs = route.getLegs();
    if (route.getRides().isEmpty() || !BikeWays.isRide(legs.get(0)))
      return null;
    final GtiLeg first = legs.get(0);
    final GtiLeg last = legs.get(legs.size() - 1);
    final boolean ridesOn = use == BikeUse.TAKE && BikeWays.isRide(last);
    final GtiRoute middle = new GtiRoute(new ArrayList<>(legs.subList(1, legs.size() - (ridesOn ? 1 : 0))), -1);
    HvvTour rest = tour;
    if (ridesOn)
    {
      final TransitSource.Destination end = placeAt(last, true);
      if (end == null)
        return null;
      final long ready = middle.getEndMillis() + ALIGHT_MIN * 60_000L;
      final GtiLeg later = last.shiftedBy(Math.max(0, ready - last.getDepartureMillis()));
      rest = tour.after(new HvvTour.Stop(end, HvvTour.Kind.ALIGHT_WITH_BIKE, ALIGHT_MIN)
                            .goingOn(new HvvTour.Found(BikeWays.asRoute(later), source.getId()), ready));
    }
    final TransitSource.Destination begin = placeAt(first, false);
    if (begin == null)
      return null;
    final boolean takes = use == BikeUse.TAKE;
    final HvvTour.Stop stop = new HvvTour.Stop(begin, takes ? HvvTour.Kind.BOARD_WITH_BIKE : HvvTour.Kind.LOCK_BIKE,
                                               takes ? BOARD_MIN : LOCK_MIN);
    final long seconds = (first.getArrivalMillis() - first.getDepartureMillis()) / 1000;
    return withRide(new Station(begin, new BikeWays.Way((int) seconds, first.getPath())), stop, middle, rest, source,
                    first.getDepartureMillis(), now);
  }

  /** Where a ride begins or ends, by the name that the source gives the station. */
  @Nullable
  private static TransitSource.Destination placeAt(@NonNull GtiLeg ride, boolean atBegin)
  {
    final double[] path = ride.getPath();
    final String name = atBegin ? ride.getFromName() : ride.getToName();
    if (path.length < 4)
      return null;
    final int at = atBegin ? 0 : path.length - 2;
    return place(path[at], path[at + 1], name == null ? "" : name, true);
  }

  /**
   * Finds the next trains from one station to another that take the bicycle, for a way that is followed already.
   *
   * @param live searches with the source for the trip.
   */
  @NonNull
  static HvvConnections.Found findTrains(@NonNull Context context, @NonNull HvvConnections.Found live,
                                         @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                                         @NonNull TransitSource.Options options)
  {
    final List<GtiRoute> allowed = new ArrayList<>();
    for (GtiRoute route : live.mRoutes == null ? Collections.<GtiRoute>emptyList() : live.mRoutes)
    {
      if (BikeRules.allows(route))
        allowed.add(route);
    }
    if (!allowed.isEmpty())
      return new HvvConnections.Found(allowed, null, live.mSource);
    final long time = options.mTimeMillis != 0 ? options.mTimeMillis : System.currentTimeMillis();
    if (!OfflineSource.canPlan(context, start.mLat, start.mLon, to.mLat, to.mLon, time))
      return new HvvConnections.Found(live.mRoutes == null ? null : allowed, live.mError, live.mSource);
    final OfflineTimetable table = OfflineStore.get(context).timetable(time);
    final List<GtiRoute> routes =
        table == null ? allowed
                      : trainsOn(table, OfflineWalks.MAPS, start, to, options, time, HvvDepartures.gtiLanguage());
    return new HvvConnections.Found(routes, null, TransitSource.offline(context));
  }

  @VisibleForTesting
  @NonNull
  static List<GtiRoute> trainsOn(@NonNull OfflineTimetable table, @NonNull OfflineWalks.Finder walks,
                                 @NonNull TransitSource.Start start, @NonNull TransitSource.Destination to,
                                 @NonNull TransitSource.Options options, long time, @NonNull String language)
  {
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(time));
    final OfflineWalks access = new OfflineWalks(table, walks, start.mLat, start.mLon,
                                                 OfflineSource.startEnds(table, start, OfflineSource.REACH_M), true);
    final OfflineWalks egress =
        new OfflineWalks(table, walks, to.mLat, to.mLon,
                         OfflineSource.destinationEnds(table, to.mLat, to.mLon, OfflineSource.REACH_M), false);
    final OfflineRouter router = new OfflineRouter(table, view);
    router.takeBike();
    final List<GtiRoute> routes = new ArrayList<>();
    for (OfflineRouter.Journey journey :
         OfflineSource.search(router, access, egress, null, OfflineSource.seconds(view, time), JOURNEYS,
                              Integer.MAX_VALUE, options.mArriveBy))
      routes.add(OfflineSource.toRoute(table, view, journey, access, egress, null, start, to, language));
    return routes;
  }

  private static void addSources(@NonNull List<TransitSource> sources, @NonNull List<TransitSource> more)
  {
    for (TransitSource source : more)
    {
      boolean isKnown = false;
      for (TransitSource known : sources)
        isKnown |= known.getId().equals(source.getId());
      if (!isKnown)
        sources.add(source);
    }
  }
}
