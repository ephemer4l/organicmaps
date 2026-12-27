package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Somebody on the U9 has had enough of it. It goes west from Anton to Friedrich and stops every two minutes. */
@RunWith(RobolectricTestRunner.class)
public class HvvGetOffTest
{
  private static final double LAT = 53.55;
  private static final TransitSource.Destination HOME =
      new TransitSource.Destination("home", 53.6000, 9.94, "Home", false);
  private static final long LEFT = OfflineSourceTest.at("2027-01-12T08:00");

  private OfflineTimetable mTable;

  @Before
  public void readTimetable() throws Exception
  {
    try (InputStream in = TestFiles.open("ride.bin"))
    {
      mTable = OfflineTimetable.read(in);
    }
  }

  private static long at(int minute, int second)
  {
    return LEFT + (minute * 60 + second) * 1000L;
  }

  /** The U9 of eight o'clock to Emil, and bus 7 from there. */
  @NonNull
  private GtiRoute planned() throws GtiException
  {
    final List<GtiRoute> routes =
        OfflineSource.plan(mTable, OfflineWalks.NONE, TransitSource.Start.atPoint(LAT, 10.00), HOME, 4,
                           new TransitSource.Options(LEFT, false, false), List.of(), 0, "en");
    for (GtiRoute route : routes)
    {
      if (route.getRides().size() == 2 && "Emil".equals(route.getRides().get(0).getToName()))
        return route;
    }
    // The timetable rather changes to bus 5 at Caesar, and this one is about somebody who doesn't.
    final OfflineTimetable.DayView view = mTable.dayView(OfflineTimetable.dayOf(LEFT));
    final OfflineRide.Match train = OfflineRide.find(mTable, view, routes.get(0).getRides().get(0));
    final GtiLeg ride = OfflineSource.rideOf(mTable, view, train.mPattern, train.mInstance, 0, 4, "en");
    return new GtiRoute(List.of(ride), -1);
  }

  @NonNull
  private HvvTrip board(long now) throws GtiException
  {
    final HvvTrip trip = new HvvTrip(planned(), HOME.mLat, HOME.mLon, HOME.mName, LEFT - 60_000, true);
    trip.update(LEFT + 1000);
    trip.update(now);
    assertTrue(trip.isOnBoard());
    return trip;
  }

  @NonNull
  private List<GtiRoute> plan(@NonNull HvvReplan.Board exit, @NonNull GtiLeg ride, @NonNull Set<String> lines)
      throws GtiException
  {
    final TransitSource.Start start = TransitSource.Start.atPoint(exit.mPlace.getLat(), exit.mPlace.getLon());
    return OfflineSource.plan(mTable, OfflineWalks.NONE, start, HOME, 4,
                              new TransitSource.Options(exit.mArrivalMillis, false, false).withoutLines(lines),
                              List.of(ride), 0, "en");
  }

  @Test
  public void theyGetOffAtTheNextStop() throws Exception
  {
    // Berta comes at 8:02 and Caesar at 8:04.
    final HvvTrip trip = board(at(1, 0));
    assertTrue(trip.canGetOff(at(1, 0)));
    assertEquals("Berta", trip.findExit(at(1, 0)).mPlace.getName());
    assertEquals(at(2, 0), trip.findExit(at(1, 0)).mArrivalMillis);
    assertEquals("Berta", trip.findExit(at(1, 40)).mPlace.getName());
    // The doors are about to close there, as far as the times tell.
    assertEquals("Caesar", trip.findExit(at(1, 50)).mPlace.getName());
    assertEquals("Caesar", trip.findExit(at(2, 30)).mPlace.getName());
  }

  @Test
  public void theirPositionTellsWhichStopIsTheNextOne() throws Exception
  {
    // By its times it has left Berta, but it is still on the way there.
    final HvvTrip trip = board(at(1, 0));
    final long now = at(2, 40);
    trip.onLocation(LAT, 9.9850, 10, now);
    trip.update(now);
    final HvvReplan.Board exit = trip.findExit(now);
    assertEquals("Berta", exit.mPlace.getName());
    // It isn't there before they have seen where they get off.
    final GtiLeg ride = trip.rideTo(exit, now);
    assertEquals("Berta", ride.getToName());
    assertTrue(ride.getArrivalMillis() >= now + HvvTrip.EXIT_MS - 1000);
    // Past it, the next one is Caesar, although the times would still let them get off at Berta.
    final HvvTrip early = board(at(1, 0));
    early.onLocation(LAT, 9.9770, 10, at(1, 30));
    early.update(at(1, 30));
    assertEquals("Caesar", early.findExit(at(1, 30)).mPlace.getName());
  }

  @Test
  public void nobodyIsOffBeforeTheyHaveReadWhere() throws Exception
  {
    // The train is 130 meters away from Berta, and it would count as there from 150 meters on.
    final HvvTrip trip = board(at(1, 0));
    final long now = at(1, 50);
    trip.onLocation(LAT, 9.98 + 130 / 66_150.0, 10, now);
    trip.update(now);
    final HvvReplan.Board exit = trip.findExit(now);
    assertEquals("Berta", exit.mPlace.getName());
    final GtiLeg ride = trip.rideTo(exit, now);
    trip.sayGettingOff(now);
    final HvvTrip open = new HvvTrip(new GtiRoute(List.of(ride), -1), HOME.mLat, HOME.mLon, HOME.mName, now, true);
    open.setOpen();
    open.copyPositionFrom(trip);
    open.update(now);
    open.update(now + 10_000);
    assertTrue(open.isOnBoard());
    assertEquals(HvvTrip.Phase.GET_OFF, open.getPhase(now + 10_000));
    // The same goes for the trip that takes its place once the way on is found.
    final HvvTrip next = new HvvTrip(new GtiRoute(List.of(ride), -1), HOME.mLat, HOME.mLon, HOME.mName, now, true);
    next.copyPositionFrom(open);
    next.update(now + 12_000);
    assertTrue(next.isOnBoard());
    next.onLocation(LAT, 9.98, 10, now + 16_000);
    next.update(now + 16_000);
    assertFalse(next.isOnBoard());
    // Closer than that, it is the next stop.
    trip.onLocation(LAT, 9.98 + 80 / 66_150.0, 10, now + 2_000);
    trip.update(now + 2_000);
    assertEquals("Caesar", trip.findExit(now + 2_000).mPlace.getName());
  }

  @Test
  public void whoeverSaysThatTheyAreOnItIsOnIt() throws Exception
  {
    final GtiLeg train = planned().getRides().get(0);
    final HvvTrip trip =
        new HvvTrip(new GtiRoute(List.of(train), -1), HOME.mLat, HOME.mLon, HOME.mName, LEFT - 60_000, true);
    trip.sayOnBoard();
    assertTrue(trip.update(LEFT - 60_000).isEmpty());
    assertTrue(trip.isOnBoard());
    // The server only finds out now that the train leaves ten minutes later, and there is no position in the tunnel.
    trip.setLeg(trip.legIndexOf(0), train.shiftedBy(10 * 60_000));
    assertTrue(trip.update(at(1, 0)).isEmpty());
    assertTrue(trip.isOnBoard());
    assertEquals(HvvTrip.Phase.RIDE, trip.getPhase(at(1, 0)));
  }

  @Test
  public void theWayOnLeavesOutTheLine() throws Exception
  {
    final long now = at(2, 30);
    final HvvTrip trip = board(now);
    final HvvReplan.Board exit = trip.findExit(now);
    final GtiLeg ride = trip.rideTo(exit, now);
    assertEquals("Caesar", ride.getToName());
    final GtiRoute without = HvvGetOff.best(plan(exit, ride, Set.of("U9")), ride, exit);
    assertEquals(2, without.getRides().size());
    assertEquals("U9", without.getRides().get(0).getLine());
    assertEquals("Caesar", without.getRides().get(0).getToName());
    assertEquals("5", without.getRides().get(1).getLine());
    // With the line, the next train ten minutes later could take them on, but never the one that they get off.
    for (GtiRoute route : plan(exit, ride, Collections.emptySet()))
    {
      for (GtiLeg next : route.getRides())
        assertFalse(next.getLine().equals("U9") && next.getDepartureMillis() < now + 5 * 60_000);
    }
  }

  @Test
  public void theSameLineComesBackOnlyIfItSavesHalfAnHour()
  {
    final GtiRoute without = arriving(40);
    assertSame(without, HvvGetOff.choose(without, arriving(11)));
    final GtiRoute with = arriving(9);
    assertSame(with, HvvGetOff.choose(without, with));
    assertSame(with, HvvGetOff.choose(null, with));
    assertSame(without, HvvGetOff.choose(without, null));
    assertNull(HvvGetOff.choose(null, null));
  }

  @NonNull
  private static GtiRoute arriving(int minute)
  {
    return new GtiRoute(List.of(ride("5", 0, minute)), -1);
  }

  @NonNull
  private static GtiLeg ride(@NonNull String line, int from, int to)
  {
    return new GtiLeg("BUS", line, "End", "One", "Two", null, at(from, 0), at(to, 0), 0, 0, false,
                      new double[] {LAT, 10.0, LAT, 9.9}, 0);
  }

  @Test
  public void aServersAnswerIsSortedOut()
  {
    final GtiRoute same = new GtiRoute(List.of(ride("7", 0, 5), ride("U 9", 8, 20)), -1);
    final GtiRoute other = new GtiRoute(List.of(ride("7", 0, 5), ride("19", 8, 25)), -1);
    final TransitSource.Options options = new TransitSource.Options(0, false, true).withoutLines(Set.of("U9"));
    assertEquals(List.of(other), options.leaveOut(List.of(same, other)));
    assertEquals(List.of(other), options.leavingAt(LEFT).leaveOut(List.of(same, other)));
    assertTrue(options.leavingAt(LEFT).mRegionalOnly);
    assertEquals(List.of(same, other), TransitSource.Options.NOW.leaveOut(List.of(same, other)));
  }

  @Test
  public void aTripWithoutAWayOnDoesNotArrive() throws Exception
  {
    final long now = at(2, 30);
    final HvvTrip trip = board(now);
    final GtiLeg ride = trip.rideTo(trip.findExit(now), now);
    final HvvTrip open = new HvvTrip(new GtiRoute(List.of(ride), -1), HOME.mLat, HOME.mLon, HOME.mName, now, true);
    open.setOpen();
    open.update(now);
    assertTrue(open.isOnBoard());
    assertFalse(open.canGetOff(now));
    assertEquals(HvvTrip.Phase.GET_OFF, open.getPhase(now));
    assertEquals(GtiLeg.UNKNOWN_TIME, open.getEndMillis());
    // They are off, and nobody says that they have arrived or gives up on them.
    for (long time = now; time < now + 40 * 60_000; time += 10_000)
      open.update(time);
    assertFalse(open.isOnBoard());
    assertFalse(open.isEnded());
    assertEquals(HvvTrip.Phase.TO_DEST, open.getPhase(now + 40 * 60_000));
    // Without a position, the way on begins at the stop.
    assertNull(open.getPlaceNow(now + 40 * 60_000));
    assertEquals(9.96, open.getPlannedPosition(now + 40 * 60_000)[1], 1e-6);
  }

  @Test
  public void whoeverIsOffAlreadyIsWhereTheTrainWas() throws Exception
  {
    // Below the ground, it is the stop that the train is closest to by its times.
    final HvvTrip trip = board(at(2, 10));
    assertEquals(9.98, trip.getPlaceNow(at(2, 10))[1], 1e-6);
    assertEquals(9.96, trip.getPlaceNow(at(3, 20))[1], 1e-6);
    trip.onLocation(LAT + 0.001, 9.9612, 20, at(3, 30));
    assertEquals(9.9612, trip.getPlaceNow(at(3, 40))[1], 1e-6);
  }

  @Test
  public void aNewPlanStaysOffTheLineToo() throws Exception
  {
    // On bus 5 to Zeppelin, the timetable never leads back to the U9.
    final long now = at(1, 0);
    final HvvTrip trip = board(now);
    final GtiLeg ride = trip.rideLeg(0);
    final HvvReplan.Board board = trip.findBoard(now);
    final TransitSource.Destination west = new TransitSource.Destination("west", LAT, 9.90, "West", false);
    for (GtiRoute route :
         OfflineRide.plan(mTable, OfflineWalks.NONE, ride, board, west, new ArrayList<>(), Set.of("5", "7"), "en"))
    {
      for (GtiLeg leg : route.getRides())
        assertEquals("U9", leg.getLine());
    }
  }
}
