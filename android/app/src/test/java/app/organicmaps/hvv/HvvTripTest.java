package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Following a connection: when each alert comes, by the timetable, the latest times and the position. */
@RunWith(RobolectricTestRunner.class)
public class HvvTripTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static final long T0 = Instant.parse("2026-12-05T13:30:00Z").toEpochMilli();

  /** Minutes and seconds after 14:30 in Hamburg. */
  static long t(int minutes, int seconds)
  {
    return T0 + minutes * 60_000L + seconds * 1000L;
  }

  static long t(int minutes)
  {
    return t(minutes, 0);
  }

  // The U3 runs west along 53.55 from 10.00 to 9.95, the U1 north along 9.95 from 53.55 to 53.58.
  static final double LAT = 53.55;
  static final double DEST_LAT = 53.585;
  static final double DEST_LON = 9.95;

  static double[] line(double lat1, double lon1, double lat2, double lon2, int points)
  {
    final double[] path = new double[points * 2];
    for (int i = 0; i < points; i++)
    {
      final double s = (double) i / (points - 1);
      path[2 * i] = lat1 + s * (lat2 - lat1);
      path[2 * i + 1] = lon1 + s * (lon2 - lon1);
    }
    return path;
  }

  static GtiLeg leg(String type, String line, long dep, long arr, double[] path)
  {
    return new GtiLeg(type, line, line == null ? null : "Somewhere", "From " + line, "To " + line,
                      line == null ? null : "Gleis 1", dep, arr, 0, 0, false, path, 0);
  }

  static GtiLeg.Stop stop(double lat, double lon, long time)
  {
    return new GtiLeg.Stop("Stop", null, lat, lon, time, time);
  }

  static GtiLeg u3(List<GtiLeg.Stop> stops)
  {
    return leg("TRAIN", "U3", t(9), t(19), line(LAT, 10.00, LAT, 9.95, 11)).withStops(stops);
  }

  static List<GtiLeg.Stop> u3Stops()
  {
    return Arrays.asList(stop(LAT, 9.99, t(11)), stop(LAT, 9.98, t(13)), stop(LAT, 9.97, t(15)),
                         stop(LAT, 9.96, t(17)));
  }

  static GtiLeg u1()
  {
    return leg("TRAIN", "U1", t(20), t(28), line(LAT, 9.95, 53.58, 9.95, 9))
        .withStops(Arrays.asList(stop(53.5575, 9.95, t(22)), stop(53.565, 9.95, t(24)), stop(53.5725, 9.95, t(26))));
  }

  /** Walk 5 min, U3 14:39–14:49, change at the same platform, U1 14:50–14:58, walk 6 min. */
  static GtiRoute connection(GtiLeg u3, GtiLeg u1)
  {
    final List<GtiLeg> legs = new ArrayList<>();
    legs.add(leg("FOOTPATH", null, t(4), t(9), line(53.553, 10.005, LAT, 10.00, 2)));
    legs.add(u3);
    legs.add(leg("CHANGE_SAME_PLATFORM", null, t(19), t(20), line(LAT, 9.95, LAT, 9.95, 2)));
    legs.add(u1);
    legs.add(leg("FOOTPATH", null, t(28), t(34), line(53.58, 9.95, DEST_LAT, DEST_LON, 2)));
    return new GtiRoute(legs, 30);
  }

  static HvvTrip trip(GtiRoute route, long start)
  {
    return new HvvTrip(route, DEST_LAT, DEST_LON, "Dest", start, true);
  }

  static String events(List<HvvTrip.Event> events)
  {
    final StringBuilder text = new StringBuilder();
    for (HvvTrip.Event event : events)
    {
      if (text.length() > 0)
        text.append(' ');
      text.append(event.mAlert);
      if (event.mProblem != HvvTrip.Problem.NONE)
        text.append(':').append(event.mProblem);
      if (event.mRide >= 0)
        text.append('@').append(event.mRide);
    }
    return text.toString();
  }

  static void expect(HvvTrip trip, long now, String expected, HvvTrip.Phase phase, String what)
  {
    final String got = events(trip.update(now));
    final HvvTrip.Phase gotPhase = trip.getPhase(now);
    check(got.equals(expected) && gotPhase == phase,
          what + ": [" + got + "] " + gotPhase
              + (got.equals(expected) && gotPhase == phase ? "" : " expected [" + expected + "] " + phase));
  }

  @Test
  public void followsAConnectionToItsEnd()
  {
    // By the timetable alone.
    HvvTrip trip = trip(connection(u3(u3Stops()), u1()), t(0));
    check(trip.getLeaveMillis() == t(4), "leave when the walk begins");
    check(trip.getEndMillis() == t(34), "arrives after the last walk");
    expect(trip, t(0), "", HvvTrip.Phase.BEFORE, "before leaving");
    check(trip.getNextEventMillis(t(0)) == t(4), "counting down to leaving");
    check(trip.getNextAlertMillis(t(0)) == t(2), "the next alert is the one to leave");
    expect(trip, t(1, 59), "", HvvTrip.Phase.BEFORE, "just before the alert to leave");
    expect(trip, t(2), "LEAVE@0", HvvTrip.Phase.TO_STOP, "leave two minutes early");
    check(trip.getNextEventMillis(t(3)) == t(9), "counting down to the departure");
    check(trip.getNextAlertMillis(t(3)) == t(9), "the next moment is the departure");
    check(Double.isNaN(trip.getDistanceLeftMeters(t(3))), "no distance without a position");
    expect(trip, t(8, 59), "", HvvTrip.Phase.TO_STOP, "waiting");
    expect(trip, t(9), "", HvvTrip.Phase.RIDE, "on the U3");
    check(trip.getStopsLeft(0, t(9, 30)) == 5, "five stops left: " + trip.getStopsLeft(0, t(9, 30)));
    check(trip.getStopsLeft(0, t(16, 30)) == 2, "two stops left: " + trip.getStopsLeft(0, t(16, 30)));
    check(trip.getNextEventMillis(t(10)) == t(19), "counting down to the arrival all along");
    check(trip.getNextAlertMillis(t(10)) == t(17), "the next alert is the one to get off");
    expect(trip, t(16, 59), "", HvvTrip.Phase.RIDE, "before the stop before the last");
    expect(trip, t(17), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "get off when at the stop before");
    check(trip.getNextEventMillis(t(17)) == t(19), "counting down to the arrival");
    expect(trip, t(18), "", HvvTrip.Phase.GET_OFF, "only once");
    expect(trip, t(19), "CHANGE@1", HvvTrip.Phase.CHANGE, "change on arrival");
    expect(trip, t(20), "", HvvTrip.Phase.RIDE, "on the U1");
    expect(trip, t(26), "GET_OFF@1", HvvTrip.Phase.GET_OFF, "get off the U1");
    expect(trip, t(28), "", HvvTrip.Phase.TO_DEST, "walking to the destination");
    trip.onLocation(DEST_LAT - 0.004, DEST_LON, 10, t(31));
    expect(trip, t(31), "", HvvTrip.Phase.TO_DEST, "not there yet");
    trip.onLocation(DEST_LAT - 0.0002, DEST_LON, 10, t(33));
    expect(trip, t(33), "ARRIVED", HvvTrip.Phase.ARRIVED, "arrived by position");
    check(trip.isEnded() && trip.update(t(34)).isEmpty(), "ended");

    // Starting on the U3: no alert to leave.
    trip = trip(connection(u3(u3Stops()), u1()), t(14));
    expect(trip, t(14), "", HvvTrip.Phase.RIDE, "started on the ride");
    expect(trip, t(17), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "still told to get off");

    // Starting on the U1: the U3 is over and its change is not announced.
    trip = trip(connection(u3(u3Stops()), u1()), t(22));
    check(trip.getCurrentRide() == 1, "skipped the U3");
    expect(trip, t(22), "", HvvTrip.Phase.RIDE, "on the U1 at once");
    expect(trip, t(26), "GET_OFF@1", HvvTrip.Phase.GET_OFF, "get off the U1");

    // Starting after the alert to leave: none.
    trip = trip(connection(u3(u3Stops()), u1()), t(3, 30));
    expect(trip, t(3, 30), "", HvvTrip.Phase.TO_STOP, "late start, no alert to leave");

    // A late train above ground, two stops behind, holds the alert back for a while.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    trip.update(t(9));
    trip.onLocation(LAT, 9.985, 10, t(17));
    expect(trip, t(17), "", HvvTrip.Phase.RIDE, "late train, no alert yet");
    trip.onLocation(LAT, 9.9755, 10, t(18, 30));
    expect(trip, t(18, 30), "PROBLEM:CHANGE_AT_RISK@1", HvvTrip.Phase.RIDE, "still well behind, so the change fails");
    trip.onLocation(LAT, 9.9645, 10, t(18, 50));
    expect(trip, t(18, 50), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "alert as it comes to the stop before");
    trip.onLocation(LAT, 9.957, 10, t(19, 30));
    expect(trip, t(19, 30), "", HvvTrip.Phase.GET_OFF, "late train, not arrived");
    trip.onLocation(LAT, 9.9505, 10, t(21));
    expect(trip, t(21), "CHANGE@1", HvvTrip.Phase.RIDE, "arrived late, change at once");
    // The hold is short, since a position can be wrong too.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(9));
    trip.onLocation(LAT, 9.985, 10, t(17));
    expect(trip, t(17), "", HvvTrip.Phase.RIDE, "held");
    trip.onLocation(LAT, 9.985, 10, t(19));
    expect(trip, t(19), "PROBLEM:CHANGE_AT_RISK@1 GET_OFF@0", HvvTrip.Phase.GET_OFF,
           "but not for more than two minutes");
    // One stop behind is no reason to wait.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(9));
    trip.onLocation(LAT, 9.97, 10, t(17));
    expect(trip, t(17), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "one stop behind");
    // Only a sharp position holds anything back.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(9));
    trip.onLocation(LAT, 9.985, 40, t(17));
    expect(trip, t(17), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "a 40 m position holds nothing back");

    // A position at the stop before brings the alert forward, and so does coming close to it.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    trip.update(t(9));
    trip.onLocation(LAT, 9.9605, 20, t(14));
    expect(trip, t(14), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "early alert by position");
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(9));
    trip.onLocation(LAT, 9.962, 10, t(14));
    expect(trip, t(14), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "130 m before the stop before");
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(9));
    trip.onLocation(LAT, 9.9645, 10, t(14));
    expect(trip, t(14), "", HvvTrip.Phase.RIDE, "300 m before it is too early");
    check(trip.getStopsLeft(0, t(14)) == 2, "the stops left by position: " + trip.getStopsLeft(0, t(14)));

    // A stale or rough position changes nothing.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    trip.update(t(9));
    trip.onLocation(LAT, 9.985, 10, t(16));
    expect(trip, t(17), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "a minute-old position holds nothing back");
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    trip.update(t(9));
    trip.onLocation(LAT, 9.985, 80, t(17));
    expect(trip, t(17), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "a rough position holds nothing back");

    // Live data: a cancellation, once.
    final GtiRoute plain = connection(u3(u3Stops()), u1());
    trip = trip(plain, t(0));
    trip.update(t(1));
    final GtiLeg cancelledU1 = new GtiLeg("TRAIN", "U1", "Somewhere", "From U1", "To U1", "Gleis 1", t(20), t(28), 0, 0,
                                          true, u1().getPath(), 0);
    trip.setLeg(3, cancelledU1);
    expect(trip, t(1, 20), "PROBLEM:CANCELLED@1", HvvTrip.Phase.BEFORE, "cancelled U1");
    expect(trip, t(1, 40), "", HvvTrip.Phase.BEFORE, "told once");

    // Live data: a delay that breaks the change.
    trip = trip(plain, t(0));
    trip.update(t(1));
    check(trip.getChangeMarginMillis(0) == 60_000, "a minute to change: " + trip.getChangeMarginMillis(0));
    final GtiLeg lateU3 = new GtiLeg("TRAIN", "U3", "Somewhere", "From U3", "To U3", "Gleis 1", t(9), t(19), 0, 120,
                                     false, u3(null).getPath(), 0)
                              .withStops(u3Stops());
    trip.setLeg(1, lateU3);
    expect(trip, t(1, 30), "PROBLEM:CHANGE_AT_RISK@1", HvvTrip.Phase.BEFORE, "late U3 breaks the change");
    expect(trip, t(3), "LEAVE@0", HvvTrip.Phase.TO_STOP, "still told to leave");
    expect(trip, t(19), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "get off by the late stop times");
    expect(trip, t(21), "CHANGE@1", HvvTrip.Phase.RIDE, "late arrival");

    // A walking change: its length counts against the time to change.
    final List<GtiLeg> walking = new ArrayList<>(connection(u3(u3Stops()), u1()).getLegs());
    walking.set(2, leg("CHANGE", null, t(19), t(20), line(LAT, 9.95, LAT + 0.00045, 9.95, 2)));
    trip = trip(new GtiRoute(walking, 30), t(0));
    final long margin = trip.getChangeMarginMillis(0);
    // 50 m take 42 s of the minute.
    check(margin > 15_000 && margin < 22_000, "walking eats the margin: " + margin);

    // Missing the U3: far from its line for a minute after it left.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    trip.update(t(9));
    trip.onLocation(53.565, 10.0, 10, t(10, 30));
    expect(trip, t(10, 30), "", HvvTrip.Phase.RIDE, "too soon after it left to say");
    trip.onLocation(53.565, 10.0, 10, t(12));
    expect(trip, t(12), "", HvvTrip.Phase.RIDE, "off its line for the first time");
    trip.onLocation(53.565, 10.0, 10, t(13, 5));
    expect(trip, t(13, 5), "PROBLEM:MISSED@0", HvvTrip.Phase.ENDED, "missed");
    check(trip.getEndProblem() == HvvTrip.Problem.MISSED, "ended by the missed ride");
    // On the platform when it should have left is not missing it: the train may be late.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(9));
    trip.onLocation(LAT, 10.0, 10, t(12));
    trip.update(t(12));
    trip.onLocation(LAT, 10.0, 10, t(14));
    check(trip.update(t(14)).isEmpty() && !trip.isEnded(), "waiting at the platform");

    // The alert to get off comes when the vehicle gets to the stop before, not when it leaves there.
    final List<GtiLeg.Stop> staying = new ArrayList<>(u3Stops());
    staying.set(3, new GtiLeg.Stop("Stop", null, LAT, 9.96, t(16, 30), t(17)));
    trip = trip(connection(u3(staying), u1()), t(0));
    check(trip.getGetOffMillis(0) == t(16, 30), "get off at the arrival at the stop before");

    // Without the stops: two minutes before arriving.
    trip = trip(connection(u3(null), u1()), t(0));
    check(trip.getGetOffMillis(0) == t(17), "get off two minutes before arriving");
    // A ride of one stop: half a minute after it leaves.
    trip = trip(connection(u3(new ArrayList<>()), u1()), t(0));
    check(trip.getGetOffMillis(0) == t(9, 30), "one stop: after leaving");
    check(trip.getStopsLeft(0, t(9, 10)) == 1, "one stop left");

    // A walk only.
    final GtiRoute walk =
        new GtiRoute(List.of(leg("FOOTPATH", null, t(1), t(9), line(53.58, 9.95, DEST_LAT, DEST_LON, 2))), 8);
    trip = trip(walk, t(0));
    expect(trip, t(1), "", HvvTrip.Phase.TO_DEST, "a walk has no alert to leave");
    trip.onLocation(DEST_LAT, DEST_LON + 0.0003, 15, t(8));
    expect(trip, t(8), "ARRIVED", HvvTrip.Phase.ARRIVED, "arrived on foot");

    // The last ride ends at the destination: arriving with it.
    final List<GtiLeg> atStop = new ArrayList<>(connection(u3(u3Stops()), u1()).getLegs().subList(0, 2));
    atStop.add(leg("FOOTPATH", null, t(19), t(20), line(LAT, 9.95, LAT + 0.0004, 9.95, 2)));
    trip = new HvvTrip(new GtiRoute(atStop, 20), LAT + 0.0004, 9.95, "Dest", t(0), true);
    trip.update(t(3));
    trip.update(t(9));
    // Nothing shows whether the train is there already, and it may be a minute late.
    expect(trip, t(19), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "get off, and there soon");
    check(trip.getNextAlertMillis(t(19)) == t(20, 15), "the next moment is when it is there for sure");
    expect(trip, t(20, 15), "ARRIVED", HvvTrip.Phase.ARRIVED, "there without another step");

    // Not arriving anywhere: following gives up quietly.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(28));
    check(!trip.isEnded(), "still walking");
    check(trip.update(t(34) + HvvTrip.GIVE_UP_MS + 1).isEmpty() && trip.isEnded()
              && trip.getPhase(t(60)) == HvvTrip.Phase.ENDED,
          "given up");

    // A made-up connection goes by the timetable alone, to the end.
    trip = new HvvTrip(connection(u3(u3Stops()), u1()), DEST_LAT, DEST_LON, "Dest", t(0), false);
    expect(trip, t(3), "LEAVE@0", HvvTrip.Phase.TO_STOP, "made up: leave");
    trip.onLocation(53.565, 10.0, 5, t(12));
    expect(trip, t(12), "", HvvTrip.Phase.RIDE, "made up: positions don't count");
    trip.onLocation(53.565, 10.0, 5, t(14));
    expect(trip, t(14), "", HvvTrip.Phase.RIDE, "made up: no missed ride");
    expect(trip, t(17), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "made up: get off");
    expect(trip, t(19), "CHANGE@1", HvvTrip.Phase.CHANGE, "made up: change");
    expect(trip, t(26), "GET_OFF@1", HvvTrip.Phase.GET_OFF, "made up: get off again");
    expect(trip, t(33, 59), "", HvvTrip.Phase.TO_DEST, "made up: walking");
    expect(trip, t(34), "ARRIVED", HvvTrip.Phase.ARRIVED, "made up: arrived by the timetable");

    // Waiting at the first stop: no alert to leave, and the phase says so.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.onLocation(LAT + 0.0005, 10.0, 15, t(1));
    expect(trip, t(1), "", HvvTrip.Phase.AT_STOP, "at the stop already");
    trip.onLocation(LAT + 0.0005, 10.0, 15, t(3));
    expect(trip, t(3), "", HvvTrip.Phase.AT_STOP, "no alert to leave there");
    check(trip.getNextEventMillis(t(3)) == t(9), "counting down to the departure at the stop");
    expect(trip, t(9), "", HvvTrip.Phase.RIDE, "on board");

    // On the way: how far it still is.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.onLocation(53.553, 10.005, 15, t(5));
    trip.update(t(5));
    final double distance = trip.getDistanceLeftMeters(t(5));
    check(Math.abs(distance - 470) < 10, "distance to the first stop: " + distance);
    check(trip.getPhase(t(5)) == HvvTrip.Phase.TO_STOP, "walking");

    // Too far from the first stop to get there in time: told once, after half a minute.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.onLocation(LAT + 0.02, 10.0, 15, t(5));
    expect(trip, t(5), "LEAVE@0", HvvTrip.Phase.TO_STOP, "late, the alert to leave still comes");
    trip.onLocation(LAT + 0.02, 10.0, 15, t(5, 20));
    expect(trip, t(5, 20), "", HvvTrip.Phase.TO_STOP, "not sure yet");
    trip.onLocation(LAT + 0.02, 10.0, 15, t(5, 40));
    expect(trip, t(5, 40), "PROBLEM:TOO_LATE@0", HvvTrip.Phase.TO_STOP, "too late");
    check(trip.getSearchPosition(t(5, 40)) != null, "a position to search another connection from");
    trip.onLocation(LAT + 0.02, 10.0, 15, t(6));
    expect(trip, t(6), "", HvvTrip.Phase.TO_STOP, "told once");
    check(trip.getSearchPosition(t(9)) == null, "a position too old to search from");
    // Close enough to hurry there.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    for (int s = 0; s <= 60; s += 20)
    {
      trip.onLocation(LAT + 0.0036, 10.0, 15, t(5, s));
      check(!events(trip.update(t(5, s))).contains("TOO_LATE"), "400 m in four minutes, at " + s + " s");
    }
    // On the line already, as on an earlier train, or at one of its later stops.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    for (int s = 0; s <= 60; s += 20)
    {
      trip.onLocation(LAT, 9.98, 15, t(7, s));
      check(!events(trip.update(t(7, s))).contains("TOO_LATE"), "on the line, at " + s + " s");
    }
    // A made-up connection never is.
    trip = new HvvTrip(connection(u3(u3Stops()), u1()), DEST_LAT, DEST_LON, "Dest", t(0), false);
    trip.onLocation(LAT + 0.02, 10.0, 15, t(5));
    trip.update(t(5));
    trip.onLocation(LAT + 0.02, 10.0, 15, t(6));
    check(!events(trip.update(t(6))).contains("TOO_LATE"), "made up: never too late");

    // Stops ticked off without the track, which the source gives as a straight line.
    final GtiLeg straightU3 = leg("TRAIN", "U3", t(9), t(19), line(LAT, 10.00, LAT, 9.95, 2)).withStops(u3Stops());
    trip = trip(connection(straightU3, u1()), t(0));
    trip.update(t(9));
    trip.onLocation(LAT + 0.0003, 9.98, 25, t(12, 50));
    expect(trip, t(12, 50), "", HvvTrip.Phase.RIDE, "a stop on the way, straight line");
    check(trip.getStopsLeft(0, t(12, 50)) == 3, "two stops and the last left: " + trip.getStopsLeft(0, t(12, 50)));
    check(trip.isStopPassed(0, 1, t(12, 50)) && !trip.isStopPassed(0, 2, t(12, 50)), "passed up to the second stop");
    trip.onLocation(LAT + 0.0003, 9.961, 25, t(15));
    expect(trip, t(15), "GET_OFF@0", HvvTrip.Phase.GET_OFF, "at the stop before, straight line");
    trip.onLocation(LAT + 0.0011, 9.95, 25, t(17));
    expect(trip, t(17), "", HvvTrip.Phase.GET_OFF, "120 m from the stop to get off at is not there");
    trip.onLocation(LAT + 0.0003, 9.95, 25, t(17, 20));
    expect(trip, t(17, 20), "CHANGE@1", HvvTrip.Phase.AT_STOP, "there, and at the U1's platform");

    // A ring line comes back to where it is boarded; that is not arriving.
    final GtiLeg ring = leg("BUS", "17", t(9), t(40), line(LAT, 10.0, LAT, 10.0, 2))
                            .withStops(List.of(stop(LAT, 9.99, t(20)), stop(LAT, 9.98, t(30))));
    final List<GtiLeg> ringLegs = List.of(ring);
    trip = new HvvTrip(new GtiRoute(ringLegs, 31), LAT, 10.0, "Dest", t(0), true);
    trip.onLocation(LAT, 10.0, 10, t(9, 10));
    final String ringEvents = events(trip.update(t(9, 10)));
    check(trip.getPhase(t(9, 10)) == HvvTrip.Phase.RIDE && !ringEvents.contains("ARRIVED"),
          "boarding a ring line: " + ringEvents + " " + trip.getPhase(t(9, 10)));

    // The step the user is at, for the guide.
    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    check(trip.getCurrentLegIndex() == 0, "the walk to the first stop");
    trip.update(t(10));
    check(trip.getCurrentLegIndex() == 1, "the U3");
    trip.update(t(19, 30));
    check(trip.getCurrentLegIndex() == 2, "the change: " + trip.getCurrentLegIndex());
    trip.update(t(21));
    check(trip.getCurrentLegIndex() == 3, "the U1");
    trip.update(t(29));
    check(trip.getCurrentLegIndex() == 4, "the walk to the destination");

    // Geometry.
    final HvvGeo.Path path = new HvvGeo.Path(line(LAT, 10.00, LAT, 9.95, 11));
    final HvvGeo.Projection middle = path.project(LAT + 0.001, 9.975, 0);
    check(Math.abs(middle.mAlong - path.length() / 2) < 5 && Math.abs(middle.mDistance - 111) < 2,
          "projection: " + middle.mAlong + " of " + path.length() + ", " + middle.mDistance + " m off");
    final HvvGeo.Projection ahead = path.project(LAT, 9.99, path.length() / 2);
    check(Math.abs(ahead.mAlong - path.length() / 2) < 1, "projection from halfway on: " + ahead.mAlong);
    check(new HvvGeo.Path(new double[0]).project(LAT, 10, 0) == null, "no path, no projection");
  }

  private static void expectUrgency(HvvTrip trip, long now, HvvTrip.Urgency expected, int minutes, String what)
  {
    trip.update(now);
    check(
        trip.getUrgency(now) == expected && trip.getMinutesLeft(now) == minutes,
        what + ": " + trip.getUrgency(now) + " " + trip.getMinutesLeft(now) + ", expected " + expected + " " + minutes);
  }

  @Test
  public void tellsWhetherTheUserIsInTime()
  {
    HvvTrip trip = trip(connection(u3(u3Stops()), u1()), t(0));
    expectUrgency(trip, t(0), HvvTrip.Urgency.IN_TIME, 4, "leaving in four minutes");
    expectUrgency(trip, t(1, 30), HvvTrip.Urgency.IN_TIME, 2, "nobody reckons with half a minute that isn't there");
    expectUrgency(trip, t(3), HvvTrip.Urgency.UNKNOWN, -1, "no position tells how far it is to the stop");
    // About 190 m to go on the way to the stop, which takes between two and three minutes.
    trip.setPace(1.3, Double.NaN);
    trip.onLocation(LAT + 0.0012, 10.002, 10, t(3, 1));
    expectUrgency(trip, t(3, 1), HvvTrip.Urgency.IN_TIME, 3, "there minutes before the train");
    trip.onLocation(LAT + 0.0012, 10.002, 10, t(5));
    expectUrgency(trip, t(5), HvvTrip.Urgency.TIGHT, 3, "there just before the train");
    trip.onLocation(LAT + 0.0012, 10.002, 10, t(7));
    expectUrgency(trip, t(7), HvvTrip.Urgency.LATE, 3, "too late for the train");
    trip.onLocation(LAT, 10.0001, 10, t(7, 30));
    expectUrgency(trip, t(7, 30), HvvTrip.Urgency.IN_TIME, 1, "at the stop, it is the train that counts");

    trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    expectUrgency(trip, t(10), HvvTrip.Urgency.IN_TIME, 9, "on the train");
    expectUrgency(trip, t(17, 10), HvvTrip.Urgency.TIGHT, 2, "time to get up");
    trip.update(t(19));
    trip.update(t(20));
    trip.update(t(28));
    expectUrgency(trip, t(29), HvvTrip.Urgency.IN_TIME, 5, "nothing to catch on the last walk");
  }

  @Test
  public void tellsThatSomethingIsWrong()
  {
    final GtiLeg slow = leg("TRAIN", "U3", t(9), t(22), line(LAT, 10.00, LAT, 9.95, 11)).withStops(u3Stops());
    final HvvTrip missed = trip(connection(slow, u1()), t(0));
    missed.update(t(3));
    expectUrgency(missed, t(10), HvvTrip.Urgency.LATE, 12, "the next train leaves before this one gets there");

    final GtiLeg cancelled = new GtiLeg("TRAIN", "U1", "Somewhere", "From U1", "To U1", "Gleis 1", t(20), t(28), 0, 0,
                                        true, line(LAT, 9.95, 53.58, 9.95, 9), 0);
    expectUrgency(trip(connection(u3(u3Stops()), cancelled), t(0)), t(0), HvvTrip.Urgency.LATE, 4,
                  "a train later on is canceled");
  }

  @Test
  public void aPositionThatJittersDoesNotTakeThemAway()
  {
    // The stop of the U3 counts within 150 meters and as far as the position may be off.
    final HvvTrip trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    final double metersPerLon = 111_320 * Math.cos(Math.toRadians(LAT));
    final int[] meters = {190, 155, 175, 158, 195, 170};
    for (int i = 0; i < meters.length; i++)
    {
      final long now = t(5, 5 * i);
      trip.onLocation(LAT, 10.00 + meters[i] / metersPerLon, 10, now);
      trip.update(now);
      check(trip.getPhase(now) == (i == 0 ? HvvTrip.Phase.TO_STOP : HvvTrip.Phase.AT_STOP), meters[i] + " m");
    }
    // Somebody who walks away again isn't there any more.
    trip.onLocation(LAT, 10.00 + 260 / metersPerLon, 10, t(6));
    trip.update(t(6));
    check(trip.getPhase(t(6)) == HvvTrip.Phase.TO_STOP, "gone");
  }

  @Test
  public void theButtonForAMissedRideDoesNotComeBack()
  {
    final HvvTrip trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    trip.onLocation(LAT, 10.00, 10, t(8, 50));
    trip.update(t(8, 50));
    trip.update(t(9, 5));
    check(trip.isOnBoard() && trip.canMissRide(t(9, 5)), "just left");
    // The train is 330 meters away from the stop, and then a position is wrong.
    trip.onLocation(LAT, 9.9950, 10, t(9, 40));
    trip.update(t(9, 40));
    check(!trip.canMissRide(t(9, 40)), "under way");
    trip.onLocation(LAT, 9.9990, 10, t(9, 45));
    trip.update(t(9, 45));
    check(!trip.canMissRide(t(9, 45)), "still under way");
  }

  @Test
  public void aLateTrainWithoutStopsIsNoticed()
  {
    // The timetable on the phone only knows where the train begins and ends. Its track runs up to 700 meters beside.
    final GtiLeg fast =
        leg("TRAIN", "RE7", t(9), t(19), new double[] {LAT, 10.00, LAT, 9.80}).withStops(new ArrayList<>());
    final HvvTrip trip = trip(new GtiRoute(Arrays.asList(fast), -1), t(5));
    long now = t(5);
    for (; now < t(16); now += 10_000)
    {
      // They still stand on the platform.
      trip.onLocation(LAT + (now % 20_000 == 0 ? 0.00001 : 0), 10.00, 10, now);
      trip.update(now);
    }
    check(!trip.isOnBoard() && trip.getPhase(now) == HvvTrip.Phase.AT_STOP, "the train hasn't come");
    for (int i = 1; i <= 12; i++, now += 10_000)
    {
      final double part = i * 0.015;
      trip.onLocation(LAT + 0.0063 * Math.sin(Math.PI * part), 10.00 - 0.2 * part, 10, now);
      trip.update(now);
    }
    check(trip.isOnBoard(), "they are on it");
    // It has left seven minutes late, so it also gets there later.
    final long arrival = trip.getExpectedRide(0).getArrivalMillis();
    check(arrival > t(25) && arrival < t(28), "arrives at " + (arrival - T0) / 1000);
  }

  @Test
  public void aVehicleThatStandsForeverIsLeft()
  {
    // They have got off after two stops, without telling, and sit in a café next to the line.
    final HvvTrip trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    for (int i = 0; i <= 5; i++)
    {
      trip.onLocation(LAT, 10.00 - 0.004 * i, 10, t(9 + i));
      trip.update(t(9 + i));
    }
    check(trip.isOnBoard(), "on the train");
    boolean isOver = false;
    for (long now = t(15); now < t(60) && !isOver; now += 10_000)
    {
      trip.onLocation(LAT + (now % 20_000 == 0 ? 0.00001 : 0), 9.98, 10, now);
      trip.update(now);
      isOver = trip.getCurrentRide() > 0 || trip.isEnded();
    }
    check(isOver, "the train is over");
  }

  @Test
  public void whatIsLeftBeginsWithTheCurrentRide()
  {
    final HvvTrip trip = trip(connection(u3(u3Stops()), u1()), t(0));
    trip.update(t(3));
    check(trip.getRest().getLegs().size() == 5, "all of it");
    trip.update(t(12));
    check(trip.getRest().getLegs().size() == 4 && "U3".equals(trip.getRest().getLegs().get(0).getLine()), "the U3");
    trip.update(t(19, 30));
    trip.update(t(22));
    check(trip.getRest().getLegs().size() == 2 && "U1".equals(trip.getRest().getLegs().get(0).getLine()), "the U1");
  }
}
