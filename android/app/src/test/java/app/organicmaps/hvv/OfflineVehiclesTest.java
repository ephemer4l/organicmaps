package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * Which vehicle of the timetable the user is on. The S1 runs both ways between Anfang, Bahnhof, Chaussee and Kirche.
 */
@RunWith(RobolectricTestRunner.class)
public class OfflineVehiclesTest
{
  private static final double[] BAHNHOF = {53.5500, 10.0000};
  private static final double[] CHAUSSEE = {53.5600, 10.0500};
  /** The S1 of eight o'clock has left Bahnhof at 8:10:30 and gets to Chaussee at 8:18. */
  private static final long LEFT = OfflineSourceTest.at("2027-01-12T08:10") + 30_000;
  private static final long RUN_MS = 450_000;

  private OfflineTimetable mTable;

  @Before
  public void readTimetable() throws Exception
  {
    try (InputStream in = TestFiles.open("walk.bin"))
    {
      mTable = OfflineTimetable.read(in);
    }
  }

  /**
   * The positions of somebody who moves between two places.
   *
   * @param leave when they left the first one, and in how many milliseconds they get to the other one.
   * @param since for how many seconds before the time the app has had positions.
   */
  @NonNull
  private static List<RecentTrack.Fix> ride(@NonNull double[] from, @NonNull double[] to, long leave, long millis,
                                            long until, int since)
  {
    final List<RecentTrack.Fix> track = new ArrayList<>();
    final double speed = HvvDepartures.distanceMeters(from[0], from[1], to[0], to[1]) / millis * 1000;
    for (long time = until - since * 1000L; time <= until; time += 1000)
    {
      final double part = Math.max(0, Math.min(1, (double) (time - leave) / millis));
      // The track runs a hundred meters off the straight line.
      final double aside = 0.0009 * Math.sin(part * Math.PI);
      RecentTrack.add(
          track, new RecentTrack.Fix(from[0] + part * (to[0] - from[0]) + aside, from[1] + part * (to[1] - from[1]), 15,
                                     part > 0 && part < 1 ? (float) speed : 0, Float.NaN, time));
    }
    return track;
  }

  @NonNull
  private static String describe(@NonNull OfflineVehicles.Vehicle vehicle, long now)
  {
    final GtiLeg ride = vehicle.getRide(now, "en");
    assertNotNull(ride);
    return ride.getLine() + " toward " + ride.getDirection() + " from " + ride.getFromName() + " to "
  + ride.getToName();
  }

  @Test
  public void theUserMovesAlongWithTheTrain()
  {
    // It runs two minutes late.
    final long now = LEFT + 120_000 + 180_000;
    final List<RecentTrack.Fix> track = ride(BAHNHOF, CHAUSSEE, LEFT + 120_000, RUN_MS, now, 60);
    final List<OfflineVehicles.Vehicle> vehicles = OfflineVehicles.findLikely(mTable, track, now);
    assertEquals(1, vehicles.size());
    final OfflineVehicles.Vehicle train = vehicles.get(0);
    assertEquals("S1 toward Kirche from Bahnhof to Kirche", describe(train, now));
    assertEquals(120, train.mLate, 5);
    assertNull(train.getBoardedAt());
    // Its next stops are as late as it is, and it is on its way since it has left the last one.
    final GtiLeg ride = train.getRide(now, "en");
    assertEquals("Chaussee", ride.getStops().get(0).getName());
    assertEquals(LEFT + RUN_MS + 120_000, ride.getStops().get(0).getArrivalMillis(), 5_000);
    assertTrue(ride.getDepartureMillis() < now);
    // Twenty minutes later, it has got to the end of its line.
    assertNull(train.getRide(now + 20 * 60_000, "en"));
  }

  @Test
  public void theTrainGoesWhereTheUserMoves()
  {
    // The other way, one leaves Chaussee at 8:10:30 as well. After it, they come every ten minutes.
    final long now = LEFT + 180_000;
    final List<RecentTrack.Fix> track = ride(CHAUSSEE, BAHNHOF, LEFT, RUN_MS, now, 60);
    final List<OfflineVehicles.Vehicle> vehicles = OfflineVehicles.findLikely(mTable, track, now);
    assertEquals(1, vehicles.size());
    assertEquals("S1 toward Anfang from Chaussee to Anfang", describe(vehicles.get(0), now));
    assertEquals(0, vehicles.get(0).mLate, 5);
  }

  @Test
  public void withoutAWayBehindThemEitherOneCanBeIt()
  {
    final long now = LEFT + 180_000;
    final List<RecentTrack.Fix> track = ride(BAHNHOF, CHAUSSEE, LEFT, RUN_MS, now, 0);
    final List<String> found = new ArrayList<>();
    for (OfflineVehicles.Vehicle vehicle : OfflineVehicles.findAll(mTable, track, now))
      found.add(describe(vehicle, now));
    assertTrue(found.toString(), found.contains("S1 toward Kirche from Bahnhof to Kirche"));
    assertTrue(found.toString(), found.contains("S1 toward Anfang from Chaussee to Anfang"));
    // Nobody is asked about that.
    assertTrue(OfflineVehicles.findLikely(mTable, track, now).isEmpty());
  }

  @Test
  public void nobodyIsAskedOnFootOrOnABicycle()
  {
    final long now = LEFT + 180_000;
    for (double speed : new double[] {1.4, 5.5})
    {
      final long millis =
          Math.round(HvvDepartures.distanceMeters(BAHNHOF[0], BAHNHOF[1], CHAUSSEE[0], CHAUSSEE[1]) / speed * 1000);
      final List<RecentTrack.Fix> track = ride(BAHNHOF, CHAUSSEE, now - 170_000, millis, now, 150);
      assertFalse(RecentTrack.isRiding(track));
      assertTrue(OfflineVehicles.findLikely(mTable, track, now).isEmpty());
    }
  }

  @Test
  public void aCarElsewhereIsNoTrain()
  {
    final long now = LEFT + 180_000;
    final List<RecentTrack.Fix> track =
        ride(new double[] {53.6200, 10.0000}, new double[] {53.6200, 10.0800}, LEFT, RUN_MS, now, 90);
    assertTrue(RecentTrack.isRiding(track));
    assertTrue(OfflineVehicles.findAll(mTable, track, now).isEmpty());
  }

  @Test
  public void belowTheGroundItIsOneThatHasLeftSince()
  {
    // They were at the station at 8:07 and have had no position for eight minutes.
    final long there = OfflineSourceTest.at("2027-01-12T08:07");
    final long now = there + 8 * 60_000;
    final List<RecentTrack.Fix> track = new ArrayList<>();
    RecentTrack.add(track, new RecentTrack.Fix(53.5503, 10.0004, 20, 1, Float.NaN, there));
    final List<String> found = new ArrayList<>();
    for (OfflineVehicles.Vehicle vehicle : OfflineVehicles.findAll(mTable, track, now))
      found.add(describe(vehicle, now) + ", boarded at " + vehicle.getBoardedAt() + " "
                + OfflineSourceTest.clock(vehicle.getBoardedMillis()));
    // Only the first one of each counts, and no bus: it would have had a position.
    assertEquals(List.of("S1 toward Anfang from Bahnhof to Anfang, boarded at Bahnhof 08:08:30",
                         "S1 toward Kirche from Bahnhof to Kirche, boarded at Bahnhof 08:10:30",
                         "U1 toward Markt from Bahnhof to Markt, boarded at Bahnhof 08:14:00"),
                 found);
    assertTrue(OfflineVehicles.findLikely(mTable, track, now).isEmpty());
  }

  @Test
  public void aTunnelDoesNotHideWhatTheyWereOnBefore()
  {
    final long lost = LEFT + 180_000;
    final long now = lost + 150_000;
    final List<RecentTrack.Fix> track = ride(BAHNHOF, CHAUSSEE, LEFT, RUN_MS, lost, 90);
    assertEquals("S1 toward Kirche from Bahnhof to Kirche",
                 describe(OfflineVehicles.findLikely(mTable, track, now).get(0), now));
    assertEquals("S1 toward Kirche from Bahnhof to Kirche",
                 describe(OfflineVehicles.findAll(mTable, track, now).get(0), now));
  }

  @Test
  public void theirPositionTellsHowLateItIsLater()
  {
    final long then = LEFT + 180_000;
    final OfflineVehicles.Vehicle train =
        OfflineVehicles.find(mTable, ride(BAHNHOF, CHAUSSEE, LEFT, RUN_MS, then, 60), then).get(0);
    assertEquals(0, train.mLate, 5);
    // It has had to stop for three minutes, and is halfway to the next station.
    final long now = LEFT + RUN_MS / 2 + 180_000;
    final OfflineVehicles.Vehicle later = train.seenAt(ride(BAHNHOF, CHAUSSEE, LEFT + 180_000, RUN_MS, now, 20));
    assertEquals(180, later.mLate, 5);
    assertTrue(later.isSame(train));
    // A position from somewhere else doesn't change that, and neither does an old one.
    final double[] elsewhere = {53.6200, 10.0000};
    assertEquals(later.mLate, later.seenAt(ride(elsewhere, elsewhere, now, 1, now + 60_000, 5)).mLate);
    assertEquals(later.mLate, later.seenAt(ride(BAHNHOF, CHAUSSEE, LEFT, RUN_MS, then, 60)).mLate);
  }

  @Test
  public void theWayGoesOnFromTheTrain() throws Exception
  {
    final long now = LEFT + 180_000;
    final OfflineVehicles.Vehicle train =
        OfflineVehicles.find(mTable, ride(BAHNHOF, CHAUSSEE, LEFT, RUN_MS, now, 60), now).get(0);
    final GtiLeg ride = train.getRide(now, "en");
    final HvvReplan.Board board = HvvReplan.nextStop(ride, 0, now + HvvTrip.REACT_MS);
    assertEquals("Chaussee", board.mPlace.getName());
    final TransitSource.Destination garden = new TransitSource.Destination("garden", 53.5600, 10.1200, "Garden", false);
    final List<GtiRoute> routes = new ArrayList<>();
    for (GtiRoute route : OfflineRide.plan(mTable, OfflineWalks.NONE, ride, board, garden, new ArrayList<>(), "en"))
      routes.add(HvvReplan.join(ride, board, route).mRoute);
    final GtiRoute best = GtiRoute.pickBest(routes, 4, false).get(0);
    assertEquals(2, best.getRides().size());
    assertEquals("S1", best.getRides().get(0).getLine());
    assertEquals("Bahnhof", best.getRides().get(0).getFromName());
    assertEquals("Chaussee", best.getRides().get(0).getToName());
    assertEquals("10", best.getRides().get(1).getLine());

    // It has left already, but the user is on it. So it is as good as one that leaves later.
    final HvvPlan plan = new HvvPlan(best, HvvTour.to(garden), TransitSource.transitous(), true);
    assertEquals(best.getRides().get(0).getArrivalMillis(), plan.getLastChanceMillis());
    assertEquals(0, HvvConnections.pickFirst(List.of(plan), now));
    final HvvTrip trip = new HvvTrip(best, garden.mLat, garden.mLon, garden.mName, now, true);
    trip.sayOnBoard();
    trip.update(now);
    assertTrue(trip.isOnBoard());
    assertFalse(trip.canMissRide(now));
  }

  @Test
  public void aHeldTrainDoesNotLeaveSomebodyBehindWhoIsOnIt()
  {
    // They get on at Bahnhof, where the train has to wait for ten minutes.
    final long now = LEFT + 30_000;
    final OfflineVehicles.Vehicle train =
        OfflineVehicles.find(mTable, ride(BAHNHOF, BAHNHOF, LEFT, 1, now, 60), now).get(0);
    final GtiRoute route = new GtiRoute(List.of(train.getRide(now, "en")), -1);
    for (boolean isSaid : new boolean[] {false, true})
    {
      final HvvTrip trip = new HvvTrip(route, 53.5700, 10.0800, "Kirche", now, true);
      if (isSaid)
        trip.sayOnBoard();
      for (long time = now; time < now + 10 * 60_000; time += 1000)
      {
        // A real position always jitters.
        trip.onLocation(BAHNHOF[0] + (time / 1000 % 3) * 0.00002, BAHNHOF[1], 10, time);
        trip.update(time);
      }
      assertEquals(!isSaid, trip.isLeftBehind());
    }
  }
}
