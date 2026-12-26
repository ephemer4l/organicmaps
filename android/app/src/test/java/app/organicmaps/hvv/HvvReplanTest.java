package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Planning the rest of a followed connection again from the vehicle the user is on. */
@RunWith(RobolectricTestRunner.class)
public class HvvReplanTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static long t(int minutes, int seconds)
  {
    return HvvTripTest.t(minutes, seconds);
  }

  static long t(int minutes)
  {
    return HvvTripTest.t(minutes);
  }

  static final double LAT = HvvTripTest.LAT;

  /** The U3 again from the stop at 9.98, as a search from there finds it, on to 9.93. */
  static GtiLeg u3On(String tripId)
  {
    final GtiLeg leg =
        new GtiLeg("TRAIN", "U3", "Somewhere", "Stop", "Further", "Gleis 1", t(13), t(23), 0, 0, false,
                   HvvTripTest.line(LAT, 9.98, LAT, 9.93, 11), 0)
            .withStops(Arrays.asList(HvvTripTest.stop(LAT, 9.97, t(15)), HvvTripTest.stop(LAT, 9.96, t(17)),
                                     HvvTripTest.stop(LAT, 9.95, t(19)), HvvTripTest.stop(LAT, 9.94, t(21))));
    return leg.withTrip(tripId, "s1", "s9");
  }

  static GtiLeg ride(String line, long dep, long arr, double lat1, double lon1, double lat2, double lon2)
  {
    return new GtiLeg("TRAIN", line, "There", "Stop", "To " + line, null, dep, arr, 0, 0, false,
                      HvvTripTest.line(lat1, lon1, lat2, lon2, 5), 0);
  }

  static GtiLeg walk(long dep, long arr, double lat1, double lon1, double lat2, double lon2)
  {
    return new GtiLeg("FOOTPATH", null, null, "Stop", "Dest", null, dep, arr, 0, 0, false,
                      new double[] {lat1, lon1, lat2, lon2}, 0);
  }

  static GtiRoute route(GtiLeg... legs)
  {
    return new GtiRoute(Arrays.asList(legs), -1);
  }

  @Test
  public void carriesOnFromWhereTheUserIs() throws Exception
  {
    // The path is cut at the point closest to a position, and joined without the shared point twice.
    final double[] path = HvvTripTest.line(LAT, 10.00, LAT, 9.95, 11);
    final double[] cut = new HvvGeo.Path(path).upTo(LAT + 0.0001, 9.983);
    check(cut.length == 10 && Math.abs(cut[8] - LAT) < 1e-9 && Math.abs(cut[9] - 9.983) < 1e-9,
          "cut at the closest point: " + cut.length / 2 + " points, ends at " + cut[9]);
    final double[] joined = HvvGeo.join(cut, new double[] {LAT, 9.983, LAT, 9.97});
    check(joined.length == 12 && joined[11] == 9.97, "joined without the shared point twice: " + joined.length / 2);
    check(HvvGeo.join(new double[] {1, 2}, new double[] {3, 4}).length == 4, "joined with a gap keeps both ends");

    // The U3 left at its second stop on the way.
    final GtiLeg u3 = HvvTripTest.u3(HvvTripTest.u3Stops()).withTrip("trip-1", "s0", "s5");
    final GtiLeg early = u3.endingAt(1);
    check(early.getArrivalMillis() == t(13) && early.getDepartureMillis() == t(9) && early.getStops().size() == 1,
          "left at a stop on the way: arrives 14:43 with one stop before");
    final double[] earlyPath = early.getPath();
    check(Math.abs(earlyPath[earlyPath.length - 1] - 9.98) < 1e-9, "its path ends at that stop");
    check("Stop".equals(early.getToName()) && early.getToStopId() == null && "trip-1".equals(early.getTripId()),
          "it keeps its trip and ends at the stop's name");
    check(u3.endingAt(4) == u3 && u3.endingAt(-1) == u3, "an index past the stops keeps the ride");

    // Carried on by the same trip found from that stop.
    final GtiLeg longer = early.joinedWith(u3On("trip-1"));
    check(longer.getDepartureMillis() == t(9) && longer.getArrivalMillis() == t(23)
              && "Further".equals(longer.getToName()),
          "carried on: 14:39 to 14:53 at Further");
    check(longer.getStops().size() == 6 && longer.getStops().get(1).getArrivalMillis() == t(13)
              && Math.abs(longer.getStops().get(1).getLon() - 9.98) < 1e-9,
          "the stop where they join is one on the way now: " + longer.getStops().size() + " stops");
    final double[] longerPath = longer.getPath();
    check(longerPath.length == 2 * 15 && Math.abs(longerPath[longerPath.length - 1] - 9.93) < 1e-9,
          "its path runs on to 9.93 without the joint twice: " + longerPath.length / 2 + " points");
    check("trip-1".equals(longer.getTripId()) && "s0".equals(longer.getFromStopId())
              && "s9".equals(longer.getToStopId()),
          "it keeps where it was boarded and ends where the new part does");

    // Where the search begins.
    HvvTrip trip = HvvTripTest.trip(HvvTripTest.connection(u3, HvvTripTest.u1()), t(0));
    trip.update(t(5));
    check(trip.findBoard(t(5)) == null, "no board before getting on");
    trip.update(t(9));
    HvvReplan.Board board = trip.findBoard(t(10));
    check(board != null && board.mStop == 0 && board.mArrivalMillis == t(11), "the next stop when it is a minute away");
    board = trip.findBoard(t(10, 30));
    check(board != null && board.mStop == 1 && board.mArrivalMillis == t(13),
          "the one after when the next is too close");
    trip.update(t(18));
    board = trip.findBoard(t(18));
    check(board != null && board.mStop == 4 && board.mArrivalMillis == t(19) && "To U3".equals(board.mPlace.getName())
              && Math.abs(board.mPlace.getLon() - 9.95) < 1e-9,
          "the stop where the ride is left once the others are passed");
    final GtiLeg noStops = HvvTripTest.leg("TRAIN", "U3", t(9), t(19), HvvTripTest.line(LAT, 10.00, LAT, 9.95, 11));
    HvvTrip bare = HvvTripTest.trip(HvvTripTest.connection(noStops, HvvTripTest.u1()), t(0));
    bare.update(t(10));
    board = bare.findBoard(t(10));
    check(board != null && board.mStop == 0 && board.mArrivalMillis == t(19),
          "without its stops the ride is searched on from where it is left");

    // Telling the same vehicle from another.
    final HvvReplan.Board at13 = new HvvReplan.Board(0, 1, u3.getStops().get(1), t(13), t(13, 20));
    check(HvvReplan.isSameVehicle(u3, at13, u3On("trip-1")), "Transitous: the same trip by its name");
    check(!HvvReplan.isSameVehicle(u3, at13, u3On("trip-2")), "Transitous: another name is another vehicle");
    final String keyA = "{\"lineKey\":\"HHA-U:U3\",\"station\":{\"id\":\"Master:1\"},\"time\":\"x\",\"serviceId\":7}";
    final String keyS = "{\"lineKey\":\"HHA-U:U3\",\"station\":{\"id\":\"Master:2\"},\"time\":\"y\",\"serviceId\":7}";
    final String keyOther =
        "{\"lineKey\":\"HHA-U:U3\",\"station\":{\"id\":\"Master:2\"},\"time\":\"z\",\"serviceId\":8}";
    final GtiLeg gtiRide = u3.withTrip(keyA, "Master:1", "Master:5");
    check(HvvReplan.isSameVehicle(gtiRide, at13, u3On(keyS)), "GTI: the same line and number");
    final GtiLeg later = new GtiLeg("TRAIN", "U3", "Somewhere", "Stop", "Further", null, t(23), t(33), 0, 0, false,
                                    HvvTripTest.line(LAT, 9.98, LAT, 9.93, 3), 0)
                             .withTrip(keyOther, "x", "y");
    check(!HvvReplan.isSameVehicle(gtiRide, at13, later), "GTI: the next U3 ten minutes later is another vehicle");
    final GtiLeg noKey = u3On(null);
    check(HvvReplan.isSameVehicle(u3.withTrip(null, null, null), at13, noKey),
          "no names: the same line leaving when the ride is there");
    final GtiLeg dwell = new GtiLeg("TRAIN", "U3", "Somewhere", "Stop", "Further", null, t(15), t(25), 0, 0, false,
                                    HvvTripTest.line(LAT, 9.98, LAT, 9.93, 3), 0);
    final HvvReplan.Board longStop = new HvvReplan.Board(0, 1, u3.getStops().get(1), t(13), t(15));
    check(HvvReplan.isSameVehicle(u3.withTrip(null, null, null), longStop, dwell),
          "no names: a long stop counts by the time the ride leaves");
    check(
        !HvvReplan.isSameVehicle(u3.withTrip(null, null, null), at13, ride("U1", t(13), t(20), LAT, 9.98, 53.6, 9.98)),
        "another line is another vehicle");

    // Joining the ride with what the search found.
    HvvReplan.Choice choice =
        HvvReplan.join(u3, at13, route(u3On("trip-1"), ride("U2", t(25), t(35), LAT, 9.93, 53.6, 9.93)));
    check(choice != null && choice.mStayOn && choice.mRoute.getRides().size() == 2
              && choice.mRoute.getRides().get(0).getArrivalMillis() == t(23),
          "staying on: the U3 to Further, then the U2");
    choice = HvvReplan.join(u3, at13, route(ride("S1", t(15), t(25), LAT, 9.98, 53.6, 9.98)));
    check(choice != null && !choice.mStayOn && choice.mRoute.getRides().size() == 2
              && choice.mRoute.getRides().get(0).getArrivalMillis() == t(13)
              && "S1".equals(choice.mRoute.getRides().get(1).getLine()),
          "getting off: the U3 to the stop, then the S1");
    check(HvvReplan.join(u3, at13, route(ride("S1", t(13, 30), t(25), LAT, 9.98, 53.6, 9.98))) == null,
          "a vehicle that leaves half a minute after arriving can't be caught");
    // 120 m on foot take 100 s, and changing takes a minute more.
    final double lon120 = 9.98 - 120 / (111_320 * Math.cos(Math.toRadians(LAT)));
    check(HvvReplan.join(
              u3, at13,
              route(walk(t(13), t(15), LAT, 9.98, LAT, lon120), ride("S1", t(15), t(25), LAT, lon120, 53.6, lon120)))
              == null,
          "a walk of 120 m and a minute to change don't fit into two minutes");
    check(HvvReplan.join(
              u3, at13,
              route(walk(t(13), t(15), LAT, 9.98, LAT, lon120), ride("S1", t(16), t(25), LAT, lon120, 53.6, lon120)))
              != null,
          "they fit into three");
    check(HvvReplan.join(u3, at13, route(walk(t(13), t(13), LAT, 9.98, LAT, 9.98), u3On("trip-1"))).mStayOn,
          "a walk of no length before the same vehicle is standing at the stop");

    // Picking among them.
    final List<GtiLeg> planned = Arrays.asList(u3, HvvTripTest.u1());
    final GtiLeg samePlan = new GtiLeg("TRAIN", "U3", "Somewhere", "Stop", "To U3", null, t(13), t(19), 0, 0, false,
                                       HvvTripTest.line(LAT, 9.98, LAT, 9.95, 5), 0)
                                .withTrip("trip-1", "s1", "s5");
    final GtiRoute again = route(samePlan, HvvTripTest.u1());
    final GtiRoute stayBus = route(u3On("trip-1"), ride("25", t(24), t(30), LAT, 9.93, 53.6, 9.93));
    final GtiRoute offS1 = route(ride("S1", t(15), t(27), LAT, 9.98, 53.6, 9.98));
    choice = HvvReplan.pick(u3, at13, Arrays.asList(again, stayBus, offS1), planned);
    check(choice != null && !choice.mStayOn && "S1".equals(choice.mRoute.getRides().get(1).getLine()),
          "the one that arrives first wins: the S1 at 14:57");
    choice = HvvReplan.pick(u3, at13, Arrays.asList(again, stayBus), planned);
    check(choice != null && choice.mStayOn, "the rest of the plan again is no other connection");
    check(HvvReplan.pick(u3, at13, Collections.singletonList(again), planned) == null,
          "nothing but the plan again means no other connection");
    final GtiLeg cancelledRide = new GtiLeg("TRAIN", "S1", "There", "Stop", "To S1", null, t(15), t(20), 0, 0, true,
                                            HvvTripTest.line(LAT, 9.98, 53.6, 9.98, 5), 0);
    check(HvvReplan.pick(u3, at13, Collections.singletonList(route(cancelledRide)), planned) == null,
          "a cancelled connection is not picked");

    // Following the new connection from the middle of the ride.
    final HvvReplan.Choice off = HvvReplan.join(u3, at13, offS1);
    HvvTrip next = new HvvTrip(off.mRoute, HvvTripTest.DEST_LAT, HvvTripTest.DEST_LON, "Dest", t(11, 30), true);
    final HvvTrip before = HvvTripTest.trip(HvvTripTest.connection(u3, HvvTripTest.u1()), t(0));
    before.onLocation(LAT, 9.985, 10, t(11, 30));
    next.copyPositionFrom(before);
    String events = HvvTripTest.events(next.update(t(11, 30)));
    check(events.equals("GET_OFF@0") && next.getPhase(t(11, 30)) == HvvTrip.Phase.GET_OFF,
          "getting off at the next stop is due at once, without leaving or being late: [" + events + "] "
              + next.getPhase(t(11, 30)));
    final HvvReplan.Choice stay = HvvReplan.join(u3, at13, stayBus);
    next = new HvvTrip(stay.mRoute, HvvTripTest.DEST_LAT, HvvTripTest.DEST_LON, "Dest", t(11, 30), true);
    next.copyPositionFrom(before);
    events = HvvTripTest.events(next.update(t(11, 30)));
    check(events.isEmpty() && next.getPhase(t(11, 30)) == HvvTrip.Phase.RIDE && next.isOnBoard(),
          "staying on: still riding, no alert: [" + events + "] " + next.getPhase(t(11, 30)));
    check(next.getStopsLeft(0, t(11, 30)) == 6, "six stops left to Further: " + next.getStopsLeft(0, t(11, 30)));
    // Without a position, as in a tunnel, the timetable alone puts the user on board.
    next = new HvvTrip(stay.mRoute, HvvTripTest.DEST_LAT, HvvTripTest.DEST_LON, "Dest", t(11, 30), true);
    events = HvvTripTest.events(next.update(t(11, 30)));
    check(events.isEmpty() && next.isOnBoard(), "without a position: on board, no alert: [" + events + "]");

    // The board's stop is found again after the latest times came with another list of stops.
    final List<GtiLeg.Stop> fewer = Arrays.asList(u3.getStops().get(0), u3.getStops().get(2), u3.getStops().get(3));
    final HvvReplan.Board named =
        new HvvReplan.Board(0, 2, new GtiLeg.Stop("Kellinghusenstraße", "k1", LAT, 9.97, t(15), t(15)), t(15), t(15));
    final List<GtiLeg.Stop> renamed =
        Arrays.asList(u3.getStops().get(0), new GtiLeg.Stop("Kellinghusenstraße", "k1", LAT, 9.97, t(15), t(15)),
                      u3.getStops().get(3));
    check(HvvReplan.stopIndex(u3.withStops(renamed), named) == 1,
          "the stop is found by its id after a stop dropped out");
    check(HvvReplan.stopIndex(u3, at13) == 1, "the stop is found where it was");
    final HvvReplan.Board atEnd =
        new HvvReplan.Board(0, 4, new GtiLeg.Stop("To U3", "s5", LAT, 9.95, t(19), 0), t(19), GtiLeg.UNKNOWN_TIME);
    check(HvvReplan.stopIndex(u3.withStops(fewer), atEnd) == 3, "the stop where the ride is left stays the last");

    // Picking from where the user is.
    final long now = t(10);
    final GtiRoute gone = route(ride("S1", t(8), t(20), LAT, 9.98, 53.6, 9.98));
    final GtiRoute slow = route(ride("S1", t(12), t(30), LAT, 9.98, 53.6, 9.98));
    final GtiRoute fast = route(ride("S2", t(14), t(26), LAT, 9.98, 53.6, 9.98));
    check(HvvReplan.pickFromHere(Arrays.asList(gone, slow, fast), planned, now) == fast,
          "from here: the one that arrives first among those not gone");
    final GtiRoute sameRide = route(HvvTripTest.u3(HvvTripTest.u3Stops()), HvvTripTest.u1());
    check(HvvReplan.pickFromHere(Arrays.asList(sameRide), planned, t(8)) == null,
          "from here: the ride the user is heading for again is no other");
    check(HvvReplan.pickFromHere(Arrays.asList(gone), planned, now) == null, "from here: nothing that hasn't left");

    // GTI's time for a request.
    final JSONObject nowTime = GtiLeg.gtiTime(0);
    check("heute".equals(nowTime.getString("date")) && "jetzt".equals(nowTime.getString("time")), "now in GTI words");
    final JSONObject at = GtiLeg.gtiTime(t(13, 40));
    check("05.12.2026".equals(at.getString("date")) && "14:43".equals(at.getString("time")),
          "a moment as Hamburg's date and minute: " + at);
  }
}
