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
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** What somebody catches who walks 5 km/h, and 6.5 km/h if they have to. */
@RunWith(RobolectricTestRunner.class)
public class HvvHurryTest
{
  private static final double KMH = 1 / 3.6;
  private static final double M = 1 / 111_320.0;
  private static final long NOW = OfflineSourceTest.at("2027-01-12T08:00");
  private static final long MIN = 60_000;
  private static final TransitSource.Destination GARDEN =
      new TransitSource.Destination("garden", 53.5600, 10.1200, "Garden", false);
  private static final TransitSource.Options LEAVE_NOW = new TransitSource.Options(0, false, false);

  @Before
  public void setPace()
  {
    HvvPace.set(5 * KMH, 6.5 * KMH);
  }

  @After
  public void resetPace()
  {
    HvvPace.set(HvvPace.USUAL, HvvPace.USUAL * 1.3);
  }

  /** A walk at their usual pace, and a ride that leaves at the end of it. */
  @NonNull
  private static GtiRoute route(@NonNull String line, double meters, long departure, long arrival)
  {
    final long walk = Math.round(meters / (5 * KMH)) * 1000;
    return new GtiRoute(List.of(new GtiLeg("FOOTPATH", null, null, null, "Station", null, departure - walk, departure,
                                           0, 0, false, new double[] {53.55, 10.0, 53.55 + meters * M, 10.0}, 0),
                                new GtiLeg("TRAIN", line, "End", "Station", "There", null, departure, arrival, 0, 0,
                                           false, new double[] {53.55 + meters * M, 10.0, 53.6, 10.1}, 0)),
                        -1);
  }

  @Test
  public void theyWalkAsFastAsTheyHaveTo()
  {
    // 900 meters take them almost eleven minutes, and the train leaves in nine.
    final GtiRoute planned = route("S1", 900, NOW + 9 * MIN, NOW + 20 * MIN);
    assertFalse(HvvHurry.isInTime(planned, NOW));
    final GtiRoute hurried = HvvHurry.hurry(planned, NOW);
    assertNotNull(hurried);
    assertTrue(hurried.needsHurry());
    assertFalse(planned.needsHurry());
    assertEquals(NOW, hurried.getStartMillis());
    assertEquals(NOW + 9 * MIN, hurried.getLegs().get(0).getArrivalMillis());
    assertEquals(planned.getEndMillis(), hurried.getEndMillis());
    // It would take them 498 seconds in a hurry, and some more until they are on their way.
    assertNull(HvvHurry.hurry(route("S1", 900, NOW + 520_000, NOW + 20 * MIN), NOW));
    assertNotNull(HvvHurry.hurry(route("S1", 900, NOW + 535_000, NOW + 20 * MIN), NOW));
    // In seven minutes, nobody gets there on foot.
    assertNull(HvvHurry.hurry(route("S1", 900, NOW + 7 * MIN, NOW + 20 * MIN), NOW));
    // A few seconds are no hurry.
    assertTrue(HvvHurry.isInTime(route("S1", 900, NOW + 10 * MIN + 35_000, NOW + 20 * MIN), NOW));
  }

  @NonNull
  private static String describe(@NonNull List<GtiRoute> routes)
  {
    final List<String> names = new ArrayList<>();
    for (GtiRoute route : routes)
      names.add(route.getRides().get(0).getLine() + (route.needsHurry() ? "!" : ""));
    return String.join(" ", names);
  }

  @NonNull
  private static String sort(@NonNull GtiRoute... found) throws GtiException
  {
    return describe(HvvHurry.sort(List.of(found), null, null, LEAVE_NOW, NOW));
  }

  @Test
  public void aConnectionThatNeedsAHurryHasToBeWorthIt() throws Exception
  {
    final GtiRoute early = route("S1", 900, NOW + 9 * MIN, NOW + 20 * MIN);
    // The server thinks that everybody gets there in time.
    assertEquals("S3 S1!", sort(early, route("S3", 900, NOW + 14 * MIN, NOW + 25 * MIN)));
    assertEquals("S3", sort(early, route("S3", 900, NOW + 12 * MIN, NOW + 23 * MIN)));
    // One that is out of reach is left out, as long as there is another one.
    final GtiRoute gone = route("S2", 900, NOW + 5 * MIN, NOW + 16 * MIN);
    assertEquals("S3", sort(gone, route("S3", 900, NOW + 14 * MIN, NOW + 25 * MIN)));
    assertEquals("S2", sort(gone));
    assertEquals("S1!", sort(gone, early));
  }

  @Test
  public void theOneInAHurryComesFirstOnlyIfItSavesALot() throws Exception
  {
    for (int later : new int[] {5, 9, 11, 30})
    {
      final List<HvvPlan> plans = new ArrayList<>();
      for (GtiRoute route : HvvHurry.sort(List.of(route("S1", 900, NOW + 9 * MIN, NOW + 20 * MIN),
                                                  route("S3", 900, NOW + 14 * MIN, NOW + (20 + later) * MIN)),
                                          null, null, LEAVE_NOW, NOW))
        plans.add(new HvvPlan(route, HvvTour.to(GARDEN), TransitSource.transitous()));
      final HvvPlan first = HvvConnections.bestFirst(plans, false, NOW).get(0);
      assertEquals(later > 10, first.mNeedsHurry);
    }
  }

  /** The S1 leaves Anfang at eight, and they are 600 meters away six minutes before. */
  @Test
  public void theTimetableKnowsWhatTheServerLeavesOut() throws Exception
  {
    final OfflineTimetable table;
    try (InputStream in = TestFiles.open("walk.bin"))
    {
      table = OfflineTimetable.read(in);
    }
    final long now = NOW - 6 * MIN;
    // The app reckons with a way that is a fifth longer than the straight line.
    final TransitSource.Start start = TransitSource.Start.atPoint(53.5500 + 450 * M, 9.9600);
    final HvvHurry.Finder timetable = options
        -> OfflineSource.plan(table, OfflineWalks.NONE, start, GARDEN, 4, options, new ArrayList<>(), now, "en");
    final List<GtiRoute> found = timetable.find(LEAVE_NOW.leavingAt(now));
    final GtiRoute best = found.get(0);
    assertEquals("08:10:00", OfflineSourceTest.clock(best.getRides().get(0).getDepartureMillis()));

    final List<GtiRoute> offline = HvvHurry.sort(found, timetable, null, LEAVE_NOW, now);
    assertEquals(found.size() + 1, offline.size());
    final GtiRoute hurried = offline.get(found.size());
    assertTrue(hurried.needsHurry());
    assertEquals("08:00:00", OfflineSourceTest.clock(hurried.getRides().get(0).getDepartureMillis()));

    // The server is asked for it, and tells how late its train is. Then there is no need to hurry.
    final long[] asked = new long[1];
    final long[] late = new long[1];
    final HvvHurry.Finder live = options ->
    {
      asked[0] = options.mTimeMillis;
      final List<GtiRoute> routes = new ArrayList<>();
      for (GtiRoute route : timetable.find(options))
      {
        final List<GtiLeg> legs = new ArrayList<>();
        for (GtiLeg leg : route.getLegs())
          legs.add(leg.isRide() ? new GtiLeg(leg.getType(), leg.getLine(), leg.getDirection(), leg.getFromName(),
                                             leg.getToName(), null, leg.getPlannedDepartureMillis(),
                                             leg.getPlannedArrivalMillis(), (int) late[0], (int) late[0], false,
                                             leg.getPath(), 0)
                                : leg.shiftedBy(late[0] * 1000));
        routes.add(route.withLegs(legs));
      }
      return routes;
    };
    assertEquals(describe(offline), describe(HvvHurry.sort(found, timetable, live, LEAVE_NOW, now)));
    assertTrue(asked[0] < now - MIN);
    late[0] = 90;
    final List<GtiRoute> relaxed = HvvHurry.sort(found, timetable, live, LEAVE_NOW, now);
    assertEquals(found.size() + 1, relaxed.size());
    assertFalse(relaxed.get(found.size()).needsHurry());
  }

  @Test
  public void aServersPaceDoesNotCount()
  {
    // GTI reckons with 1.5 m/s: 900 meters in ten minutes, and a change of 300 meters in 200 seconds.
    final GtiLeg to = new GtiLeg("FOOTPATH", null, null, null, "Station", null, NOW, NOW + 10 * MIN, 0, 0, false,
                                 new double[] {53.55, 10.0, 53.55 + 900 * M, 10.0}, 0);
    final GtiLeg first = new GtiLeg("TRAIN", "S1", "End", "Station", "There", null, NOW + 10 * MIN, NOW + 20 * MIN, 0,
                                    0, false, new double[] {53.56, 10.0, 53.6, 10.1}, 0);
    final GtiLeg change =
        new GtiLeg("CHANGE", null, null, "There", "Square", null, NOW + 20 * MIN, NOW + 20 * MIN + 200_000, 0, 0, false,
                   new double[] {53.6, 10.1, 53.6 + 300 * M, 10.1}, 0);
    final GtiLeg second = new GtiLeg("BUS", "10", "End", "Square", "Garden", null, NOW + 24 * MIN, NOW + 30 * MIN, 0, 0,
                                     false, new double[] {53.61, 10.1, 53.62, 10.1}, 0);
    final GtiLeg from = new GtiLeg("FOOTPATH", null, null, "Garden", "Goal", null, NOW + 30 * MIN, NOW + 35 * MIN, 0, 0,
                                   false, new double[] {53.62, 10.1, 53.62 + 450 * M, 10.1}, 0);
    final GtiRoute route = new GtiRoute(List.of(to, first, change, second, from), -1);
    final GtiRoute own = route.atPace(1.5, 5 * KMH);
    assertNotNull(own);
    // 648 seconds instead of 600, and 324 instead of 300 at the end.
    assertEquals(NOW - 48_000, own.getStartMillis());
    assertEquals(NOW + 10 * MIN, own.getLegs().get(0).getArrivalMillis());
    assertEquals(NOW + 20 * MIN + 216_000, own.getLegs().get(2).getArrivalMillis());
    assertEquals(NOW + 35 * MIN + 24_000, own.getEndMillis());
    // Somebody much slower misses the change.
    assertNull(route.atPace(1.5, 0.9));
    // The faster ones set off later.
    assertEquals(NOW + 60_000, route.atPace(1.5, 900 / 540.0).getStartMillis());
    // A walk all the way begins now.
    final GtiRoute walk = new GtiRoute(List.of(to), -1).atPace(1.5, 5 * KMH);
    assertEquals(NOW, walk.getStartMillis());
    assertEquals(NOW + 648_000, walk.getEndMillis());
  }

  @Test
  public void changesTakeThemLessTime()
  {
    assertEquals(259, HvvPace.ofChange(300));
    assertEquals(60, HvvPace.ofChange(65));
    assertEquals(30, HvvPace.ofChange(30));
    HvvPace.set(0.9, 1.2);
    assertEquals(400, HvvPace.ofChange(300));
    resetPace();
    assertEquals(300, HvvPace.ofChange(300));
  }

  @Test
  public void theServerHearsThatTheyAreGoodOnFoot()
  {
    assertEquals(-1, HvvPace.toGti(5 * KMH));
    assertEquals(-1, HvvPace.toGti(1.3));
    assertEquals(0, HvvPace.toGti(HvvPace.USUAL));
    assertEquals(5 * KMH, HvvPace.get(), 1e-6);
  }
}
