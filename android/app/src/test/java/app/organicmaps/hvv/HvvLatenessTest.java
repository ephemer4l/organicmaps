package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Whether the countdown and the times on a ride keep up with where the vehicle really is. */
@RunWith(RobolectricTestRunner.class)
public class HvvLatenessTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  private static final double M = 1 / 111_320.0, LAT = 53.55, LON = 10, E = M / Math.cos(Math.toRadians(LAT));
  private static final long T = java.time.Instant.parse("2026-12-25T12:00:00Z").toEpochMilli(), MIN = 60_000,
                            U = GtiLeg.UNKNOWN_TIME;

  /** Stops every 500 m to the east and two minutes apart, from T + 5 min on. */
  private static GtiLeg bus(int hops, int delay)
  {
    final double[] path = new double[2 * (10 * hops + 1)];
    for (int i = 0; i <= 10 * hops; i++)
    {
      path[2 * i] = LAT;
      path[2 * i + 1] = LON + 50 * i * E;
    }
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    for (int i = 1; i < hops; i++)
      stops.add(new GtiLeg.Stop("S" + i, "s" + i, LAT, LON + 500 * i * E, T + (5 + 2 * i) * MIN + delay * 1000L,
                                T + (5 + 2 * i) * MIN + delay * 1000L));
    return new GtiLeg("BUS", "263", "X", "S0", "S" + hops, null, T + 5 * MIN, T + (5 + 2 * hops) * MIN, delay, delay,
                      false, path, 0)
        .withStops(stops)
        .withTrip("{}", "s0", "s" + hops);
  }

  private static GtiLeg next(double at, long departure)
  {
    return new GtiLeg("BUS", "9", "Y", "N0", "N1", null, departure, departure + 10 * MIN, 0, 0, false,
                      new double[] {LAT, LON + at * E, LAT + 1000 * M, LON + at * E, LAT + 2000 * M, LON + at * E}, 0)
        .withStops(new ArrayList<>());
  }

  private static HvvTrip trip(GtiLeg... legs)
  {
    final double[] p = legs[legs.length - 1].getPath();
    return new HvvTrip(new GtiRoute(Arrays.asList(legs), -1), p[p.length - 2], p[p.length - 1] + 400 * E, "Goal", T,
                       true);
  }

  private static final Random sRandom = new Random(5);
  private static List<HvvTrip.Event> move(HvvTrip trip, double x, long now)
  {
    trip.onLocation(LAT + sRandom.nextGaussian() * 4 * M, LON + (x + sRandom.nextGaussian() * 4) * E, 10, now);
    return trip.update(now);
  }

  /** Where a bus that leaves `late` ms after the plan is, with 20 s at each stop. */
  private static double place(long now, long late, int hops)
  {
    final double t = (now - late - (T + 5 * MIN)) / 120_000.0;
    if (t <= 0)
      return 0;
    if (t >= hops)
      return 500 * hops;
    final double part = t - Math.floor(t), stay = 20 / 120.0;
    return 500 * (Math.floor(t) + Math.max(0, (part - stay) / (1 - stay)));
  }

  /** The largest error of the countdown on the way, and how often it jumps. */
  private static double[] ride(int hops, int told, long late, boolean course)
  {
    GtiLeg leg = bus(hops, told);
    if (course)
      leg = leg.withCourse(HvvCourse.ofRide(leg));
    final HvvTrip trip = trip(leg);
    trip.update(T);
    final long arrival = T + (5 + 2 * hops) * MIN + late;
    double worst = 0;
    int jumps = 0;
    long before = 0;
    for (long now = T + MIN; now < arrival - 20_000; now += 1000)
    {
      move(trip, place(now, late, hops), now);
      if (now < T + 5 * MIN + late + 150_000)
        continue;
      final long when = trip.getNextEventMillis(now);
      if ((trip.getCurrentRide() != 0 || !trip.isOnBoard()) && now > arrival - 45_000)
        break;
      if (trip.getCurrentRide() != 0 || !trip.isOnBoard())
      {
        check(false, "still on the bus at " + (now - T) / 1000 + " s, late " + late);
        return new double[] {9e9, 0};
      }
      worst = Math.max(worst, Math.abs(when - arrival) / 1000.0);
      if (before != 0 && when != before)
        jumps++;
      before = when;
    }
    return new double[] {worst, jumps};
  }

  @Test
  public void theVehicleTellsHowLateItIs() throws Exception
  {
    for (boolean course : new boolean[] {false, true})
      for (long late : new long[] {0, 30_000, 60_000, 90_000, 150_000, 180_000, 300_000})
      {
        final double[] r = ride(8, 0, late, course);
        check(r[0] <= 80, "off by little");
        check(r[1] <= 8, "a calm countdown");
      }
    for (int[] c : new int[][] {{180, 180}, {180, 0}, {180, 60}, {120, 300}, {300, 120}})
    {
      final double[] r = ride(8, c[0], c[1] * 1000L, true);
      check(r[0] <= 80, "off by little when told wrong");
    }

    // The words and the times of the stops go with the countdown.
    {
      final HvvTrip trip = trip(bus(8, 0));
      trip.update(T);
      for (long now = T + MIN; now <= T + 12 * MIN; now += 1000)
        move(trip, place(now, 180_000, 8), now);
      final GtiLeg expected = trip.getExpectedRide(0);
      check(expected.getArrivalMillis() == trip.getNextEventMillis(T + 12 * MIN), "one arrival for all");
      check(expected.getArrivalDelayMinutes() >= 2 && expected.getArrivalDelayMinutes() <= 3,
            "it shows as late, " + expected.getArrivalDelayMinutes());
      check(expected.getStops().get(0).getArrivalMillis() == trip.rideLeg(0).getStops().get(0).getArrivalMillis(),
            "a stop that is over keeps its time");
      check(expected.getStops().get(6).getArrivalMillis()
                > trip.rideLeg(0).getStops().get(6).getArrivalMillis() + 2 * MIN,
            "one ahead doesn't");
      check(trip.getEndMillis() > T + 21 * MIN + 2 * MIN, "and the goal comes later");
      // New live times that know of it.
      trip.setLeg(0, bus(8, 180));
      final long now = T + 12 * MIN + 500;
      trip.update(now);
      check(Math.abs(trip.getNextEventMillis(now) - (T + 24 * MIN)) <= 45_000,
            "times that know of the delay don't count it twice, " + (trip.getNextEventMillis(now) - T) / 1000);
      // Then a tunnel: nothing new to see for minutes.
      trip.setLeg(0, bus(8, 240));
      trip.update(now + 40_000);
      check(trip.getNextEventMillis(now + 40_000) == T + 25 * MIN, "without a position the source's times count");
    }
    // The phone repeats its last position below the ground.
    {
      final HvvTrip trip = trip(bus(8, 0));
      trip.update(T);
      long now = T + MIN;
      for (; now <= T + 9 * MIN; now += 1000)
        move(trip, place(now, 0, 8), now);
      final double x = LON + place(now, 0, 8) * E;
      for (; now <= T + 15 * MIN; now += 1000)
      {
        trip.onLocation(LAT, x, 10, now);
        trip.update(now);
      }
      check(trip.getNextEventMillis(now) == T + 21 * MIN,
            "a frozen position makes nothing late, " + (trip.getNextEventMillis(now) - T) / 1000);
    }
    // Still at the stop: the bus is late, and the arrival moves on with it.
    {
      final HvvTrip trip = trip(bus(8, 0));
      trip.update(T);
      long now = T + MIN;
      for (; now <= T + 5 * MIN + 70_000; now += 1000)
        move(trip, 0, now);
      check(trip.getNextEventMillis(now) >= T + 21 * MIN, "waiting for a late bus");
    }
    // A change that only the position shows to be at risk: 3 minutes to change, no walk.
    for (long late : new long[] {0, 60_000, 90_000, 240_000})
    {
      final HvvTrip trip = trip(bus(8, 0), next(4000, T + 24 * MIN));
      trip.update(T);
      long risk = 0;
      for (long now = T + MIN; now <= T + 18 * MIN && risk == 0; now += 1000)
        for (HvvTrip.Event event : move(trip, place(now, late, 8), now))
          if (event.mProblem == HvvTrip.Problem.CHANGE_AT_RISK)
            risk = now;
      check(late < 180_000 ? risk == 0 : risk != 0, "an alarm only for a change that fails");
    }
    // Alerts don't depend on it: a wrong position mustn't hold back getting off for long.
    {
      final HvvTrip trip = trip(bus(8, 0));
      trip.update(T);
      long alert = 0;
      for (long now = T + MIN; now <= T + 25 * MIN && alert == 0; now += 1000)
        for (HvvTrip.Event event : move(trip, Math.min(1200, place(now, 0, 8)), now))
          if (event.mAlert == HvvTrip.Alert.GET_OFF)
            alert = now;
      check(alert != 0 && alert <= T + 19 * MIN + HvvTrip.MAX_HOLD_MS + 2000,
            "the alert to get off still comes, " + (alert - T) / 1000);
    }
    delays();
    refresh();
  }

  private static JSONObject station(int i) throws JSONException
  {
    return new JSONObject()
        .put("name", "S" + i)
        .put("id", "s" + i)
        .put("coordinate", new JSONObject().put("x", LON + 500 * i * E).put("y", LAT));
  }

  /** @param delays for each element the delays of its departure and its arrival, null for none. */
  private static GtiLeg course(Integer[]... delays) throws Exception
  {
    final JSONArray elements = new JSONArray();
    for (int i = 0; i < delays.length; i++)
    {
      final JSONObject e = new JSONObject()
                               .put("fromStation", station(i))
                               .put("toStation", station(i + 1))
                               .put("depTime", GtiLeg.formatDateTime(T + (5 + 2 * i) * MIN))
                               .put("arrTime", GtiLeg.formatDateTime(T + (7 + 2 * i) * MIN));
      if (delays[i][0] != null)
        e.put("depDelay", delays[i][0]);
      if (delays[i][1] != null)
        e.put("arrDelay", delays[i][1]);
      elements.put(e);
    }
    final GtiLeg ride = new GtiLeg("BUS", "263", "X", "S3", "S5", null, T + 11 * MIN, T + 15 * MIN, 0, 0, false,
                                   new double[] {LAT, LON + 1500 * E, LAT, LON + 2000 * E, LAT, LON + 2500 * E}, 0)
                            .withTrip("{}", "s3", "s5");
    return GtiClient.parseCourse(new JSONObject().put("returnCode", "OK").put("courseElements", elements), ride);
  }

  private static void delays() throws Exception
  {
    final Integer n = null;
    GtiLeg leg = course(new Integer[] {180, 180}, new Integer[] {180, n}, new Integer[] {n, n}, new Integer[] {n, n},
                        new Integer[] {n, n}, new Integer[] {n, n});
    check(leg.getDepartureMillis() == T + 14 * MIN && leg.getArrivalMillis() == T + 18 * MIN,
          "a late bus stays late where GTI says nothing");
    check(leg.getStops().get(0).getArrivalMillis() == T + 16 * MIN, "at the stops on the way too");
    check(leg.getCourse().getStops().get(3).getLeaveMillis() == T + 14 * MIN, "and on the map");
    leg = course(new Integer[] {180, 180}, new Integer[] {120, 60}, new Integer[] {0, 0}, new Integer[] {0, 0},
                 new Integer[] {0, 0}, new Integer[] {0, 0});
    check(leg.getDepartureMillis() == T + 11 * MIN, "a bus that catches up is in time again");
    leg = course(new Integer[] {-60, -60}, new Integer[] {n, n}, new Integer[] {n, n}, new Integer[] {n, n},
                 new Integer[] {n, n}, new Integer[] {n, n});
    check(leg.getDepartureMillis() == T + 11 * MIN, "an early one waits");
    leg = course(new Integer[] {n, n}, new Integer[] {n, n}, new Integer[] {n, n}, new Integer[] {n, n},
                 new Integer[] {n, n}, new Integer[] {n, n});
    check(leg.getDepartureMillis() == T + 11 * MIN && !leg.getCourse().isLive(System.currentTimeMillis()),
          "and without any delay there are no live times");
  }

  private static void refresh()
  {
    final GtiLeg gti = bus(8, 0);
    final String source = TransitSource.idOfRide(gti);
    check(HvvLiveRides.refreshInterval(gti, true, T) == 10_000, "every 10 s with the map open");
    check(HvvLiveRides.refreshInterval(gti, false, T) == 20_000, "every 20 s shortly before");
    check(HvvLiveRides.refreshInterval(gti, false, T - 10 * MIN) == 60_000, "every minute long before");
    check(HvvLiveRides.refreshInterval(gti, false, T + 16 * MIN) == 60_000, "and on the way");
  }
}
