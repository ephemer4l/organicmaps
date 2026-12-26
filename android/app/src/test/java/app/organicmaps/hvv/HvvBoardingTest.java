package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Whether the app notices who is on a ride and who is still at the stop. */
@RunWith(RobolectricTestRunner.class)
public class HvvBoardingTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static final long T = HvvTourGuideTest.T, MIN = 60_000, U = GtiLeg.UNKNOWN_TIME;
  static final double LAT = 53.55, LON = 10, M = 1 / 111_320.0, E = M / Math.cos(Math.toRadians(LAT));

  /**
   * A bus along a street from 0 m that leaves at 12:10 and stops every 500 m, 90 s apart, and a walk of 200 m after
   * it.
   */
  static GtiLeg bus(int stops, long departure, String id)
  {
    final double[] path = new double[2 * (stops * 5 + 1)];
    for (int i = 0; i <= stops * 5; i++)
    {
      path[2 * i] = LAT;
      path[2 * i + 1] = LON + i * 100 * E;
    }
    final List<GtiLeg.Stop> list = new ArrayList<>();
    for (int i = 1; i < stops; i++)
      list.add(new GtiLeg.Stop("S" + i, "s" + i, LAT, LON + i * 500 * E, departure + i * 90_000 - 15_000,
                               departure + i * 90_000));
    return new GtiLeg("BUS", "6", "Ost", "S0", "S" + stops, null, departure, departure + stops * 90_000L, 0, 0, false,
                      path, 0xFF00FF)
        .withStops(list)
        .withTrip(id, "s0", "s" + stops);
  }

  static GtiLeg live(GtiLeg bus, long departure, long askedAt)
  {
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    stops.add(new GtiLeg.Stop("S0", "s0", LAT, LON, departure, departure));
    stops.addAll(bus.getStops());
    final long[] planned = new long[stops.size()];
    return bus.withCourse(new HvvCourse(stops, 0, planned, true, askedAt, List.of()));
  }

  static final class Sim
  {
    HvvTrip mTrip;
    long mNow = T + 5 * MIN;
    double mX = -200, mY = 0;
    boolean mFix = true, mJitter = true, mLive;
    long mDeparture = T + 10 * MIN;
    int mStops;
    float mAccuracy = 8;
    final Random mRandom = new Random(3);
    final List<String> mLog = new ArrayList<>();

    Sim(int stops, boolean live)
    {
      mStops = stops;
      mLive = live;
      final double end = stops * 500;
      final GtiLeg there = new GtiLeg("FOOTPATH", null, null, null, "S0", null, mDeparture - 167_000, mDeparture, 0, 0,
                                      false, new double[] {LAT, LON - 200 * E, LAT, LON - 100 * E, LAT, LON}, 0);
      final GtiLeg on =
          new GtiLeg("FOOTPATH", null, null, null, "Goal", null, mDeparture + stops * 90_000L,
                     mDeparture + stops * 90_000L + 167_000, 0, 0, false,
                     new double[] {LAT, LON + end * E, LAT + 100 * M, LON + end * E, LAT + 200 * M, LON + end * E}, 0);
      mTrip = new HvvTrip(new GtiRoute(List.of(there, bus(stops, mDeparture, "20261224_x"), on), -1), LAT + 200 * M,
                          LON + end * E, "Goal", mNow, true);
    }

    void second()
    {
      mNow += 1000;
      if (mLive && mNow % 60_000 == 0 && mTrip.getLegs().get(1).getTripId() != null)
        mTrip.setLeg(1, live(bus(mStops, mDeparture, "20261224_x"), mDeparture, mNow));
      if (mFix)
        mTrip.onLocation(LAT + (mY + (mJitter ? mRandom.nextGaussian() * 3 : 0)) * M,
                         LON + (mX + (mJitter ? mRandom.nextGaussian() * 3 : 0)) * E, mAccuracy, mNow);
      for (HvvTrip.Event event : mTrip.update(mNow))
        mLog.add((mNow - T) / 1000 + " " + event.mAlert
                 + (event.mProblem == HvvTrip.Problem.NONE ? "" : " " + event.mProblem) + " at " + Math.round(mX));
    }

    void stand(double seconds)
    {
      for (int i = 0; i < seconds; i++)
        second();
    }
    void until(long time)
    {
      while (mNow < time)
        second();
    }
    void go(double x, double y, double speed)
    {
      while (Math.hypot(x - mX, y - mY) > speed)
      {
        final double d = Math.hypot(x - mX, y - mY);
        mX += (x - mX) / d * speed;
        mY += (y - mY) / d * speed;
        second();
      }
      mX = x;
      mY = y;
      second();
    }
    void ride()
    {
      for (int i = 1; i <= mStops; i++)
      {
        go(i * 500, 0, 7);
        if (i < mStops)
          stand(15);
      }
    }
    long when(String what)
    {
      for (String l : mLog)
        if (l.contains(what))
          return Long.parseLong(l.split(" ")[0]);
      return -1;
    }
    int count(String what)
    {
      int n = 0;
      for (String l : mLog)
        if (l.contains(what))
          n++;
      return n;
    }
  }

  @Test
  public void noticesARideThatLeftWithoutTheUser()
  {
    // Half a minute late at the stop, with live times.
    Sim s = new Sim(6, true);
    s.until(s.mDeparture - 113_000);
    s.go(0, 0, 1.4);
    s.stand(200);
    long after = s.when("LEFT_BEHIND") - (s.mDeparture - T) / 1000;
    check(after >= 75 && after <= 110 && s.mTrip.hasLeftForSure() && s.mTrip.getPhase(s.mNow) == HvvTrip.Phase.AT_STOP,
          "missed by half a minute: " + s.mLog);
    s.stand(900);
    check(s.count("GET_OFF") == 0 && s.count("ARRIVED") == 0 && s.count("LEFT_BEHIND") == 1 && !s.mTrip.isEnded(),
          "no wrong alerts: " + s.mLog);
    s.stand(400);
    check(s.mTrip.isEnded() && s.mTrip.getEndProblem() == HvvTrip.Problem.MISSED, "and in the end given up");

    // Without live times, nobody knows for five minutes.
    s = new Sim(6, false);
    s.go(0, 0, 1.4);
    s.until(s.mDeparture + 400_000);
    after = s.when("LEFT_BEHIND") - (s.mDeparture - T) / 1000;
    check(after >= 300 && after <= 305 && !s.mTrip.hasLeftForSure() && s.count("GET_OFF") == 0,
          "no live times: " + s.mLog);
    // It comes after all.
    s.ride();
    check(s.mTrip.isOnBoard() || s.mTrip.getPhase(s.mNow) == HvvTrip.Phase.TO_DEST,
          "a late bus after all: " + s.mTrip.getPhase(s.mNow));
    check(s.count("GET_OFF") == 1 && s.mLog.toString().matches(".*GET_OFF at 2[3-5]\\d\\d.*"),
          "the alert comes at the right stop: " + s.mLog);
    s.go(3000, 200, 1.4);
    check(s.count("ARRIVED") == 1, "there");

    // Riding along as planned, with a red light right after the stop.
    for (boolean live : new boolean[] {true, false})
    {
      for (int light : new int[] {70, 100, 140})
      {
        s = new Sim(6, live);
        s.go(0, 0, 1.4);
        s.until(s.mDeparture + 5_000);
        s.go(light, 0, 7);
        s.stand(90);
        s.ride();
        s.go(3000, 200, 1.4);
        check(s.count("LEFT_BEHIND") == 0 && s.count("GET_OFF") == 1 && s.count("ARRIVED") == 1,
              "on the bus at a red light after " + light + " m: " + s.mLog);
        check(!live || s.mTrip.getLegs().get(1).getTripId() != null, "still the planned bus");
      }
    }
    // It leaves a little early.
    s = new Sim(6, true);
    s.go(0, 0, 1.4);
    s.until(s.mDeparture - 60_000);
    s.ride();
    check(s.mTrip.getLegs().get(1).getTripId() != null && s.count("GET_OFF") == 1 && s.count("PROBLEM") == 0,
          "a minute early is the same bus: " + s.mLog);

    // The bus before is late and takes them along.
    for (int stops : new int[] {2, 3, 8})
    {
      s = new Sim(stops, true);
      s.mTrip = s.mTrip;
      s.go(0, 0, 1.4);
      s.until(s.mDeparture - 150_000 - (stops == 8 ? 0 : 60_000 * stops));
      final long left = s.mNow;
      s.stand(10);
      s.ride();
      check(s.count("GET_OFF") == 1 && s.count("PROBLEM") == 0,
            stops + " stops with an earlier bus: " + s.mLog + ", left " + (left - T) / 1000);
      check(s.mTrip.getLegs().get(1).getTripId() == null
                && Math.abs(s.mTrip.getLegs().get(1).getDepartureMillis() - left) < 60_000,
            "its times are those of that bus");
      s.go(stops * 500, 200, 1.4);
      check(s.count("ARRIVED") == 1, "there");
    }
    // Walking along the line to the next stop, and one wrong position.
    s = new Sim(6, true);
    s.mNow = T;
    s.go(0, 0, 1.4);
    s.go(500, 0, 1.9);
    check(!s.mTrip.isOnBoard() && s.mTrip.getLegs().get(1).getTripId() != null, "walking isn't riding: " + s.mLog);
    s = new Sim(6, true);
    s.go(0, 0, 1.4);
    s.mX = 900;
    s.second();
    s.mX = 0;
    s.stand(5);
    check(!s.mTrip.isOnBoard(), "one wrong position isn't either");

    // Below the ground.
    s = new Sim(6, true);
    s.go(0, 0, 1.4);
    s.mFix = false;
    s.until(s.mDeparture + 120_000);
    check(s.count("LEFT_BEHIND") == 0 && s.mTrip.isOnBoard() && s.mTrip.canMissRide(s.mNow),
          "no positions, no alarm, but a button");
    check(s.mTrip.sayMissedRide(s.mNow).size() == 1 && s.mTrip.isLeftBehind() && s.mTrip.hasLeftForSure()
              && s.mTrip.getPhase(s.mNow) == HvvTrip.Phase.AT_STOP,
          "missed by their word");
    check(s.mTrip.sayMissedRide(s.mNow).isEmpty() && !s.mTrip.canMissRide(s.mNow), "only once");
    s = new Sim(6, true);
    s.go(0, 0, 1.4);
    s.mJitter = false;
    s.until(s.mDeparture + 200_000);
    check(s.count("LEFT_BEHIND") == 0, "a repeated position doesn't count");
    s = new Sim(6, true);
    s.go(0, 0, 1.4);
    s.until(s.mDeparture);
    s.go(600, 0, 7);
    check(!s.mTrip.canMissRide(s.mNow), "no button for somebody who is on the way");

    // The bus turns out to be late.
    s = new Sim(6, true);
    s.go(0, 0, 1.4);
    s.until(s.mDeparture + 130_000);
    check(s.count("LEFT_BEHIND") == 1, "taken for missed");
    s.mDeparture += 5 * MIN;
    s.stand(61);
    check(!s.mTrip.isLeftBehind() && !s.mTrip.isOnBoard(), "waiting again once it is put off");
    s.until(s.mDeparture + 5_000);
    s.ride();
    check(s.count("GET_OFF") == 1 && s.count("LEFT_BEHIND") == 1 && s.mTrip.getLegs().get(1).getTripId() != null,
          "and on it: " + s.mLog);

    // The end of a long platform.
    s = new Sim(6, true);
    s.go(-110, 0, 1.4);
    s.stand(400);
    check(s.count("LEFT_BEHIND") == 1, "at the end of a platform: " + s.mLog);

    final GtiLeg missed = bus(6, T, "a");
    final GtiRoute same = new GtiRoute(List.of(bus(6, T + 30_000, "b")), -1),
                   next = new GtiRoute(List.of(bus(6, T + 10 * MIN, "c")), -1);
    check(HvvReplan.withoutRide(List.of(same, next), missed).equals(List.of(next)),
          "the ride that has left is no other connection");
  }
}
