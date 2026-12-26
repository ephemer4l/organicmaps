package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Following a way that leads by bicycle to the bus, on the street of {@link HvvTourGuideTest}. */
@RunWith(RobolectricTestRunner.class)
public class BikeTripTest
{
  private static final double RIDE_MPS = 4.4;
  private static final long T = HvvTourGuideTest.T;
  private static final long MIN = 60_000;

  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static GtiRoute bike(double x, double y, TransitSource.Destination to, long leave)
  {
    final TransitSource.Destination from = HvvTourGuideTest.place("", x, y);
    final double meters = HvvDepartures.distanceMeters(from.mLat, from.mLon, to.mLat, to.mLon);
    final double[] path = {from.mLat, from.mLon, (from.mLat + to.mLat) / 2, (from.mLon + to.mLon) / 2,
                           to.mLat,   to.mLon};
    return BikeWays.asRoute(BikeWays.leg(new BikeWays.Way((int) Math.round(meters / RIDE_MPS), path), to.mName, leave));
  }

  private static HvvTour.Found found(GtiRoute route)
  {
    return new HvvTour.Found(route, "transitous");
  }

  /** From 2.5 km before the bus, which leaves every ten minutes, to a goal 400 m from one of its stops. */
  private static final TransitSource.Destination STATION = HvvTourGuideTest.place("Station", 0, 0);
  private static final TransitSource.Destination GOAL = HvvTourGuideTest.place("Goal", 8000, 400);

  private static HvvTourGuideTest.Host lockingHost()
  {
    final GtiRoute bus = HvvTourGuideTest.connect(0, 0, 8000, 400, "Goal", T + 12 * MIN);
    final long ready = bus.getStartMillis();
    final long begin = ready - 2 * MIN - bike(-2500, 0, STATION, 0).getEndMillis();
    final HvvTourGuideTest.Host host = new HvvTourGuideTest.Host(-2500, 0, GOAL, T);
    host.mTour = HvvTour.to(GOAL).after(
        new HvvTour.Stop(STATION, HvvTour.Kind.LOCK_BIKE, BikePlanner.LOCK_MIN).goingOn(found(bus), ready));
    host.mTrip = HvvTrip.along(host.mTour, bike(-2500, 0, STATION, begin), null, T, true);
    return host;
  }

  @Test
  public void aBicycleIsLockedAtTheStation()
  {
    final HvvTourGuideTest.Host host = lockingHost();
    check(host.mTrip.isByBike(), "the first part is a ride");
    check(host.mTrip.getPhase(T) == HvvTrip.Phase.BEFORE, "it begins just in time for the bus");
    while (!host.logged("LEAVE"))
      host.second();
    check(Math.abs(host.when("LEAVE") - 8.5 * MIN) < 3 * MIN, "told when to leave: " + host.mLog);
    host.stand(0.5);
    final long spare = host.mTrip.getSpareForTrain();
    check(spare > -MIN && spare <= 3 * MIN, "just in time for the bus: " + spare / 1000);
    host.goTo(-800, 0, RIDE_MPS);
    check(host.mTrip.getPhase(host.mNow) == HvvTrip.Phase.TO_DEST, "on the bicycle");
    check(host.mTrip.getWalkIndex(host.mNow) == 0, "whose way is watched");
    check(!host.logged("AT Station"), "not there yet");
    host.goTo(-20, 0, RIDE_MPS);
    host.stand(0.1);
    check(host.logged("AT Station"), "at the station: " + host.mLog);
    check(host.mTrip.getStay() != null && host.mTrip.getStay().getKind() == HvvTour.Kind.LOCK_BIKE, "to lock it");
    check(!host.mTour.hasStops() && !host.mTrip.isByBike(), "and to go on by bus");
    host.stand(1.5);
    host.walkTo(0, 0);
    host.ride(8000);
    host.walkTo(8000, 390);
    host.stand(1);
    check(host.logged("ARRIVED") && !host.logged("PROBLEM"), "gets to the goal: " + host.mLog);
  }

  @Test
  public void whoeverRidesSlowlyGetsTheNextBus()
  {
    final HvvTourGuideTest.Host host = lockingHost();
    final long planned = host.mTour.getStops().get(0).mOnward.getStartMillis();
    while (!host.logged("LEAVE"))
      host.second();
    host.goTo(-1000, 0, 2.6);
    check(host.mTour.getStops().get(0).mOnward.getStartMillis() == planned + 10 * MIN,
          "the way on is searched again while they ride: " + host.mLog);
    check(host.mTrip.getEndMillis() > planned - MIN, "since they get there late");
    host.goTo(-20, 0, 2.6);
    host.stand(2);
    host.walkTo(0, 0);
    host.ride(8000);
    host.walkTo(8000, 390);
    host.stand(1);
    check(host.logged("ARRIVED") && !host.logged("PROBLEM"), "gets to the goal: " + host.mLog);
  }

  @Test
  public void aRedLightDoesNotMakeTheUserLateAtOnce()
  {
    final HvvTourGuideTest.Host host = lockingHost();
    while (!host.logged("LEAVE"))
      host.second();
    host.goTo(-1200, 0, RIDE_MPS);
    final long before = host.mTrip.getEndMillis();
    host.stand(1);
    check(Math.abs(host.mTrip.getEndMillis() - before) < 10_000, "standing still doesn't put off the end");
    host.goTo(-1100, 0, RIDE_MPS);
    final long later = host.mTrip.getEndMillis() - before;
    check(later > 40_000 && later < 80_000, "but it counts once they ride on: " + later / 1000);
  }

  @Test
  public void theBicycleComesAlong()
  {
    final TransitSource.Destination end = HvvTourGuideTest.place("End", 8000, 0);
    final TransitSource.Destination goal = HvvTourGuideTest.place("Goal", 8000, 2500);
    final GtiRoute bus = HvvTourGuideTest.connect(0, 0, 8000, 0, "End", T + 12 * MIN);
    final long ready = bus.getStartMillis();
    final long off = bus.getEndMillis() + MIN;
    final HvvTourGuideTest.Host host = new HvvTourGuideTest.Host(-2500, 0, goal, T);
    host.mTour =
        HvvTour.to(goal)
            .after(
                new HvvTour.Stop(end, HvvTour.Kind.ALIGHT_WITH_BIKE, 1).goingOn(found(bike(8000, 0, goal, off)), off))
            .after(new HvvTour.Stop(STATION, HvvTour.Kind.BOARD_WITH_BIKE, 2).goingOn(found(bus), ready));
    host.mTrip = HvvTrip.along(host.mTour, bike(-2500, 0, STATION, T + 8 * MIN), null, T, true);
    while (!host.logged("LEAVE"))
      host.second();
    host.goTo(-5, 0, RIDE_MPS);
    host.stand(0.2);
    check(host.logged("AT Station"), "at the first station: " + host.mLog);
    check(HvvTourGuide.wayTo(host.mTour, host.mTrip, null) == HvvTour.Way.TRANSIT_WITH_BIKE,
          "only what takes bicycles counts now");
    host.ride(8000);
    host.stand(0.5);
    check(host.logged("AT End") && host.mTrip.isByBike(), "off the bus and on by bicycle: " + host.mLog);
    host.goTo(8000, 2490, RIDE_MPS);
    host.stand(1);
    check(host.logged("ARRIVED") && !host.logged("PROBLEM"), "gets to the goal: " + host.mLog);
  }

  @Test
  public void theWayPicksUpALockedBicycle() throws Exception
  {
    final TransitSource.Destination bicycle = HvvTourGuideTest.place("your bike", 5000, 60);
    final TransitSource.Destination goal = HvvTourGuideTest.place("Goal", 5000, 3000);
    final TransitSource.Destination shop = HvvTourGuideTest.place("Shop", 5000, 1500);
    final HvvTour tour = HvvTour.to(goal).withBike(bicycle, BikePlanner.GET_MIN, goal.mLat, STATION.mLon);
    check(tour.getStops().get(0).mKind == HvvTour.Kind.GET_BIKE, "the bicycle comes first");
    final HvvTour longer = tour.withStop(shop, 10, STATION.mLat, STATION.mLon, HvvTour.Way.TRANSIT);
    check(longer.getStops().get(1).mKind == HvvTour.Kind.VISIT_BY_BIKE, "a shop after it is visited with it");
    final HvvTour before =
        tour.withStop(HvvTourGuideTest.place("Near", 1000, 0), 10, STATION.mLat, STATION.mLon, HvvTour.Way.TRANSIT);
    check(before.getStops().get(0).mKind == HvvTour.Kind.USUAL, "and one before it without");
    check(longer.withoutUnwanted(0).getStops().get(0).mKind == HvvTour.Kind.USUAL,
          "without the bicycle, nobody rides to the shop");
    final HvvTour saved = HvvTour.fromJson(new JSONObject(longer.toJson().toString()));
    check(saved.getStops().get(0).mKind == HvvTour.Kind.GET_BIKE
              && saved.getStops().get(1).mKind == HvvTour.Kind.VISIT_BY_BIKE,
          "the file keeps all of that");

    final HvvTourGuideTest.Host host = new HvvTourGuideTest.Host(0, 0, goal, T);
    final GtiRoute bus = HvvTourGuideTest.connect(0, 0, 5000, 60, "your bike", T + MIN);
    host.mTour = tour.planOnward((a, b, at) -> found(bike(5000, 60, b, at)), bus.getEndMillis());
    host.mTrip = HvvTrip.along(host.mTour, bus, null, T, true);
    host.ride(5000);
    host.walkTo(5000, 55);
    host.stand(0.1);
    check(host.logged("AT your bike") && host.mTrip.isByBike(), "at the bicycle: " + host.mLog);
    host.stand(2);
    host.goTo(5000, 2990, RIDE_MPS);
    host.stand(1);
    check(host.logged("ARRIVED") && !host.logged("PROBLEM"), "rides home: " + host.mLog);
  }

  @Test
  public void theBicycleIsWhereTheUserFirstStandsStillAfterRiding()
  {
    final double lat = STATION.mLat;
    final double lon = STATION.mLon;
    for (boolean hasSpeed : new boolean[] {true, false})
    {
      final BikeSpot spot = new BikeSpot(lat, lon);
      final java.util.Random random = new java.util.Random(3);
      double x = -200;
      long time = T;
      // They ride there, wait at a red light, ride on, lock the bicycle and walk to the platform, where they wait.
      final double[][] parts = {{-90, 4.4, 0}, {-90, 0, 40}, {-30, 4.4, 0}, {-30, 0, 45}, {60, 1.3, 0}, {60, 0, 400}};
      for (double[] part : parts)
      {
        double left = part[1] == 0 ? part[2] : Math.abs(part[0] - x) / part[1];
        for (; left > 0; left--)
        {
          x = part[1] == 0 ? x : Math.min(part[0], x + part[1]);
          time += 1000;
          final TransitSource.Destination at =
              HvvTourGuideTest.place("", x + random.nextGaussian() * 2, random.nextGaussian() * 2);
          spot.onLocation(at.mLat, at.mLon, 6, hasSpeed ? part[1] : Double.NaN, time);
        }
      }
      final double[] found = spot.get();
      check(found != null, "the place is known");
      final TransitSource.Destination rack = HvvTourGuideTest.place("", -30, 0);
      final double off = HvvDepartures.distanceMeters(found[0], found[1], rack.mLat, rack.mLon);
      check(off < 8, "and right, with a speed from the phone " + hasSpeed + ": " + off);
    }
    final BikeSpot away = new BikeSpot(lat, lon);
    final TransitSource.Destination far = HvvTourGuideTest.place("", 900, 0);
    for (int i = 0; i < 60; i++)
      check(!away.onLocation(far.mLat, far.mLon, 5, 0, T + i * 1000), "nobody leaves it far from the station");
  }

  @Test
  public void aSavedStayKeepsWhatItIsFor() throws Exception
  {
    final HvvStay stay = new HvvStay(STATION, HvvTour.Kind.BOARD_WITH_BIKE, T + MIN, T);
    check(HvvStay.fromJson(new JSONObject(stay.toJson().toString())).getKind() == HvvTour.Kind.BOARD_WITH_BIKE,
          "for the bicycle");
    check(stay.until(T + 5 * MIN).getKind() == HvvTour.Kind.BOARD_WITH_BIKE, "also if it is longer");
    final JSONObject old = stay.toJson();
    old.remove("kind");
    check(HvvStay.fromJson(old).getKind() == HvvTour.Kind.USUAL, "one from before is a usual one");
    for (HvvTour.Kind kind : HvvTour.Kind.values())
      check(HvvTour.Kind.of(kind.mKey) == kind, "every kind is found again: " + Arrays.toString(HvvTour.Kind.values()));
  }
}
