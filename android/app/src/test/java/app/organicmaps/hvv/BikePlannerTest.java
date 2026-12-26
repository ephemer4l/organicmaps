package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * Ways by bicycle and train on a small network. The U2 and the slower RB81 lead from Nord past Mitte to the harbor,
 * where a ferry goes to Werft. A bus passes next to where the user begins.
 */
@RunWith(RobolectricTestRunner.class)
public class BikePlannerTest
{
  private static final long MIN = 60_000;
  /** A kilometer and a half from the station in the north, and as far from the shipyard. */
  private static final double LAT = 53.6045, LON = 10.0205;
  private static final TransitSource.Destination GOAL =
      new TransitSource.Destination("goal", 53.5350, 9.9100, "Goal", false);
  private static final TransitSource.Destination HARBOR =
      new TransitSource.Destination("harbor", 53.5440, 10.0030, "Harbor", false);

  private OfflineTimetable mTable;
  /** Only its name counts here. */
  private final TransitSource mTimetable = new TransitousSource("1", "en");
  private boolean mHasNetwork = true;

  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  @Before
  public void read() throws Exception
  {
    try (InputStream in = TestFiles.open("bike.bin"))
    {
      mTable = OfflineTimetable.read(in);
    }
  }

  private BikePlanner.Tools tools(long now, double... racks)
  {
    // In a straight line, the user gets on at 3 meters per second.
    final BikeWays ways =
        new BikeWays((a, b, c, d) -> new double[] {HvvDepartures.distanceMeters(a, b, c, d) / 3, a, b, c, d});
    return new BikePlanner.Tools(ways, OfflineWalks.NONE,
                                 (lat, lon, radius) -> near(racks, lat, lon, radius), transit(now), "en", now);
  }

  private HvvPlanner.Finder transit(long now)
  {
    return (from, to, options) ->
    {
      if (!mHasNetwork)
        return new HvvConnections.Found(null, new GtiException(GtiException.Kind.NETWORK, "none"), mTimetable);
      try
      {
        return new HvvConnections.Found(
            OfflineSource.plan(mTable, OfflineWalks.NONE, from, to, 4, options, new ArrayList<>(), now, "en"), null,
            mTimetable);
      }
      catch (GtiException e)
      {
        return new HvvConnections.Found(null, e, mTimetable);
      }
    };
  }

  private static double[] near(double[] racks, double lat, double lon, double radius)
  {
    return racks.length == 2 && HvvDepartures.distanceMeters(lat, lon, racks[0], racks[1]) <= radius ? racks
                                                                                                     : new double[0];
  }

  private List<HvvPlan> plan(BikeUse use, String time, boolean arriveBy, TransitSource.Destination goal,
                             double... racks)
  {
    final long now = OfflineSourceTest.at(arriveBy ? time.substring(0, 11) + "05:30" : time);
    final TransitSource.Options options =
        arriveBy ? new TransitSource.Options(OfflineSourceTest.at(time), true, false) : TransitSource.Options.NOW;
    final HvvPlanner.Result result =
        BikePlanner.planOn(mTable, mTimetable, tools(now, racks), use, false, LAT, LON, HvvTour.to(goal), options);
    return result.mPlans == null ? Collections.emptyList() : result.mPlans;
  }

  private static String describe(List<HvvPlan> plans)
  {
    final StringBuilder text = new StringBuilder();
    for (HvvPlan plan : plans)
      text.append('\n').append(OfflineSourceTest.describe(plan.getWhole()));
    return text.toString();
  }

  private static String lines(HvvPlan plan)
  {
    final List<String> lines = new ArrayList<>();
    for (GtiLeg ride : plan.getWhole().getRides())
      lines.add(ride.getLine());
    return String.join(" ", lines);
  }

  @Test
  public void theBicycleStaysAtTheNearestStation()
  {
    final List<HvvPlan> plans = plan(BikeUse.LOCK, "2027-01-11T14:02", false, HARBOR);
    check(plans.size() >= 3, "several trains: " + describe(plans));
    final HvvPlan first = plans.get(0);
    final HvvTour.Stop station = first.mTour.getStops().get(0);
    check(station.mKind == HvvTour.Kind.LOCK_BIKE && station.mPlace.mName.equals("Nord"),
          "the station in the north: " + describe(plans));
    check(lines(first).equals("RB81") && lines(plans.get(1)).equals("U2"),
          "the next trains, and not the bus next door: " + describe(plans));
    check(BikeWays.isRide(first.mFirst.getLegs().get(0)) && first.mFirst.getLegs().size() == 1, "by bicycle to it");
    check(first.mFirst.getStartMillis() >= OfflineSourceTest.at("2027-01-11T14:02"), "not before now");
    check(first.mFirst.getEndMillis() + BikePlanner.LOCK_MIN * MIN == station.mOnward.getStartMillis(),
          "just in time to lock it: " + describe(plans));
    check(first.mTour.isPlanned() && first.mTour.getGoal() == HARBOR, "all the way");
    check(first.getChanges() == 0, "locking a bicycle is no change");
    final HvvConnections.Drawing drawing = new HvvConnections.Drawing(first.getWhole());
    check(HvvRouteLayer.BICYCLE.equals(drawing.mColors[0]) && drawing.mColors[1].startsWith("#"),
          "the ride and the train look different on the map: " + Arrays.toString(drawing.mColors));
  }

  @Test
  public void theBicycleIsLockedAtTheRacks()
  {
    final double[] racks = {53.6004, 10.0009};
    final HvvTour.Stop station =
        plan(BikeUse.LOCK, "2027-01-11T14:02", false, HARBOR, racks).get(0).mTour.getStops().get(0);
    check(station.mPlace.mLat == racks[0] && station.mPlace.mLon == racks[1] && station.mPlace.mName.equals("Nord"),
          "next to the station");
    check(HvvDepartures.distanceMeters(racks[0], racks[1], station.mOnward.getLegs().get(0).getPath()[0],
                                       station.mOnward.getLegs().get(0).getPath()[1])
              < 1,
          "and the way on begins there");
  }

  @Test
  public void inTimeForAnAppointment()
  {
    final List<HvvPlan> plans = plan(BikeUse.LOCK, "2027-01-11T14:30", true, HARBOR);
    check(!plans.isEmpty(), "there is a way");
    for (HvvPlan plan : plans)
      check(plan.getWhole().getEndMillis() <= OfflineSourceTest.at("2027-01-11T14:30"), "in time: " + describe(plans));
    long last = 0;
    for (HvvPlan plan : plans)
      last = Math.max(last, plan.getWhole().getStartMillis());
    check(last > OfflineSourceTest.at("2027-01-11T13:55"), "and not much too early: " + describe(plans));
  }

  @Test
  public void atRushHourTheBicycleGoesOnTheRegionalTrain()
  {
    final List<HvvPlan> monday = plan(BikeUse.TAKE, "2027-01-11T07:40", false, GOAL);
    check(!monday.isEmpty(), "there is a way");
    for (HvvPlan plan : monday)
      check(!plan.mTour.hasStops() || BikeRules.allows(plan.mTour.getStops().get(0).mOnward),
            "only what takes the bicycle: " + describe(monday));
    final HvvPlan first = withTrains(monday);
    check(lines(first).equals("RB81 62"), "by the regional train and the ferry: " + describe(monday));
    final List<HvvTour.Stop> stops = first.mTour.getStops();
    check(stops.size() == 2 && stops.get(0).mKind == HvvTour.Kind.BOARD_WITH_BIKE
              && stops.get(1).mKind == HvvTour.Kind.ALIGHT_WITH_BIKE,
          "onto the train and off the ferry");
    check(stops.get(1).mPlace.mName.equals("Werft") && BikeWays.isRide(stops.get(1).mOnward.getLegs().get(0)),
          "and on by bicycle: " + describe(monday));
    check(stops.get(1).mOnward.getStartMillis() >= stops.get(0).mOnward.getEndMillis() + BikePlanner.ALIGHT_MIN * MIN,
          "with time to get off");

    final List<HvvPlan> saturday = plan(BikeUse.TAKE, "2027-01-16T07:40", false, GOAL);
    check(lines(withTrains(saturday)).equals("U2 62"), "on a Saturday the U2 does: " + describe(saturday));
    final List<HvvPlan> later = plan(BikeUse.TAKE, "2027-01-11T09:01", false, GOAL);
    check(lines(withTrains(later)).equals("U2 62"), "and after nine: " + describe(later));
  }

  @Test
  public void theTimetableStandsInForTheNetwork()
  {
    mHasNetwork = false;
    final List<HvvPlan> plans = plan(BikeUse.TAKE, "2027-01-11T07:40", false, GOAL);
    check(lines(withTrains(plans)).equals("RB81 62"), "the same trains: " + describe(plans));
  }

  @Test
  public void aBicycleGetsOffBeforeTheClosedHours()
  {
    final OfflineTimetable.DayView view =
        mTable.dayView(OfflineTimetable.dayOf(OfflineSourceTest.at("2027-01-11T12:00")));
    for (String[] trip : new String[][] {// The U2 at 15:50 is in the harbor at 16:01.
                                         {"2027-01-11T15:49", "15:50:00", "16:01:00"},
                                         // The one at 16:00 may not take it, and the regional train leaves at 16:15.
                                         {"2027-01-11T15:51", "16:15:00", "16:28:00"},
                                         {"2027-01-11T08:46", "09:00:00", "09:11:00"}})
    {
      final int time = OfflineSource.seconds(view, OfflineSourceTest.at(trip[0]));
      final OfflineRouter router = new OfflineRouter(mTable, view);
      router.takeBike();
      final OfflineRouter.Ends from = new OfflineRouter.Ends(new int[] {stop("Nord")}, new int[] {0});
      final OfflineRouter.Ends to = new OfflineRouter.Ends(new int[] {stop("Hafen")}, new int[] {0});
      final OfflineRouter.Journey forward = router.forward(from, to, time, time + 3600);
      check(forward != null, "a train after " + trip[0]);
      check(OfflineSourceTest.clock(OfflineSource.millis(view, forward.mDeparture)).equals(trip[1])
                && OfflineSourceTest.clock(OfflineSource.millis(view, forward.mArrival)).equals(trip[2]),
            "after " + trip[0] + ": " + OfflineSourceTest.clock(OfflineSource.millis(view, forward.mDeparture)));
      final OfflineRouter.Journey backward = router.backward(from, to, forward.mArrival, time - 60);
      check(backward != null && backward.mDeparture == forward.mDeparture, "the same one looking back");
    }
  }

  @Test
  public void ridingAllTheWayIsToldWhenItIsAsFast()
  {
    final TransitSource.Destination close = new TransitSource.Destination("close", 53.5950, 9.9950, "Close", false);
    final List<HvvPlan> plans = plan(BikeUse.LOCK, "2027-01-11T14:02", false, close);
    check(!plans.isEmpty() && !plans.get(0).mTour.hasStops() && BikeWays.isRide(plans.get(0).mFirst.getLegs().get(0)),
          "it comes first where nothing is sooner: " + describe(plans));
    final List<HvvPlan> far = plan(BikeUse.TAKE, "2027-01-16T07:40", false, GOAL);
    check(far.get(0).mTour.hasStops() && !far.get(far.size() - 1).mTour.hasStops(),
          "and last where the train is about as fast, since it's an hour's ride: " + describe(far));
  }

  @Test
  public void aLockedBicycleIsPickedUpOnTheWay()
  {
    final long now = OfflineSourceTest.at("2027-01-11T14:02");
    final TransitSource.Destination bike = new TransitSource.Destination("bike", 53.5452, 9.9990, "your bike", false);
    final BikeWays ways = tools(now).mBikeWays;
    final HvvPlanner.Result result = HvvPlanner.plan(
        transit(now),
        (from, to, when)
            -> new HvvConnections.Found(ways.find(from, to, when, now), null, mTimetable),
        LAT, LON, HvvTour.to(GOAL).withBike(bike, BikePlanner.GET_MIN, LAT, LON), TransitSource.Options.NOW, now);
    check(result.mPlans != null && result.mPlans.size() >= 2, "several trains lead there");
    for (HvvPlan plan : result.mPlans)
    {
      final HvvTour.Stop stop = plan.mTour.getStops().get(0);
      check(stop.mKind == HvvTour.Kind.GET_BIKE && plan.mFirst.getRides().size() > 0, "by train to the bicycle");
      final GtiLeg ride = stop.mOnward.getLegs().get(0);
      check(
          BikeWays.isRide(ride) && ride.getDepartureMillis() == plan.mFirst.getEndMillis() + BikePlanner.GET_MIN * MIN,
          "and then on it: " + describe(result.mPlans));
    }
  }

  @Test
  public void transitousPutsTheUserOnTheBicycle() throws Exception
  {
    check(TransitousSource.bikeQuery(false, 1).equals(
              "&preTransitModes=BIKE&maxPreTransitTime=1500&cyclingSpeed=4.2&maxPostTransitTime=1250"),
          TransitousSource.bikeQuery(false, 1));
    check(TransitousSource.bikeQuery(true, 1.2).equals(
              "&preTransitModes=BIKE&maxPreTransitTime=1500&cyclingSpeed=5.0&postTransitModes=BIKE"
              + "&maxPostTransitTime=1500&requireBikeTransport=true"),
          TransitousSource.bikeQuery(true, 1.2));
    final JSONObject answer = new JSONObject(
        "{\"itineraries\":[{\"duration\":3000,\"legs\":[" + leg("BIKE", "START", "Nord", "12:00", "12:10", "") + ","
        + leg("SUBWAY", "Nord", "Hafen", "12:15", "12:26", ",\"routeShortName\":\"U2\",\"tripId\":\"t1\"") + ","
        + leg("BIKE", "Hafen", "END", "12:26", "12:40", "") + "]}]}");
    final List<GtiRoute> routes = TransitousSource.parseRoutes(answer, 4, false, "Goal", "en");
    check(routes.size() == 1 && BikeWays.isRide(routes.get(0).getLegs().get(0)) && routes.get(0).getRides().size() == 1,
          "two rides on the bicycle and one on the train");
    final HvvPlan takes = BikePlanner.split(routes.get(0), BikeUse.TAKE, HvvTour.to(GOAL), mTimetable, 0);
    check(takes != null, "a way");
    final List<HvvTour.Stop> stops = takes.mTour.getStops();
    check(stops.size() == 2 && stops.get(0).mPlace.mName.equals("Nord") && stops.get(1).mPlace.mName.equals("Hafen"),
          "with both stations as stops");
    check(takes.mFirst.getEndMillis() + BikePlanner.BOARD_MIN * MIN == stops.get(0).mOnward.getStartMillis(),
          "just in time for the train");
    check(stops.get(1).mOnward.getStartMillis() == stops.get(0).mOnward.getEndMillis() + BikePlanner.ALIGHT_MIN * MIN,
          "and with time to get off it");
    final HvvPlan locks = BikePlanner.split(routes.get(0), BikeUse.LOCK, HvvTour.to(GOAL), mTimetable, 0);
    check(locks != null && locks.mTour.getStops().size() == 1
              && locks.mTour.getStops().get(0).mKind == HvvTour.Kind.LOCK_BIKE,
          "or with the first one only");
  }

  private static String leg(String mode, String from, String to, String start, String end, String more)
  {
    final String form = "{\"mode\":\"%s\",\"from\":{\"name\":\"%s\",\"lat\":53.6,\"lon\":10.0},"
                      + "\"to\":{\"name\":\"%s\",\"lat\":53.55,\"lon\":10.0},"
                      + "\"startTime\":\"2027-01-11T%s:00Z\",\"endTime\":\"2027-01-11T%s:00Z\"%s}";
    return String.format(form, mode, from, to, start, end, more);
  }

  private static HvvPlan withTrains(List<HvvPlan> plans)
  {
    for (HvvPlan plan : plans)
    {
      if (plan.mTour.hasStops())
        return plan;
    }
    throw new AssertionError("no train at all: " + describe(plans));
  }

  private int stop(String name)
  {
    for (int s = 0; s < mTable.stopCount(); s++)
    {
      if (name.equals(mTable.string(mTable.mStopName[s])) && isTrain(s))
        return s;
    }
    throw new IllegalArgumentException(name + " in " + Arrays.toString(mTable.mStopName));
  }

  private boolean isTrain(int stop)
  {
    final int route = mTable.mPatternRoute[mTable.mStopPatterns[mTable.mStopPatternStart[stop]]];
    return "TRAIN".equals(OfflineSource.simpleType(mTable.mRouteType[route]));
  }
}
