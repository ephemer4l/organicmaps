package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Stops on the way: a user who walks, rides, shops and dawdles on a made-up street with a bus every ten minutes. */
@RunWith(RobolectricTestRunner.class)
public class HvvTourGuideTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static final long T = java.time.Instant.parse("2026-12-24T12:00:00Z").toEpochMilli();
  static final long MIN = 60_000, U = GtiLeg.UNKNOWN_TIME;
  private static final double LAT = 53.55, LON = 10, M = 1 / 111_320.0, E = M / Math.cos(Math.toRadians(LAT));

  /** A place some meters east on the street and north of it. */
  static TransitSource.Destination place(String name, double x, double y)
  {
    final double lat = LAT + y * M, lon = LON + x * E;
    return new TransitSource.Destination(HvvDepartures.stopKey(lat, lon), lat, lon, name, false);
  }

  static double x(double lon)
  {
    return (lon - LON) / E;
  }
  static double y(double lat)
  {
    return (lat - LAT) / M;
  }

  // The bus runs along the street both ways and stops every 1000 m. It takes two minutes from stop to stop, and one
  // leaves each end, at 0 m and at 10000 m, at each full ten minutes.
  static GtiRoute connect(double x1, double y1, double x2, double y2, String to, long leave)
  {
    final double direct = Math.hypot(x2 - x1, y2 - y1);
    final double s1 = Math.round(x1 / 1000) * 1000, s2 = Math.round(x2 / 1000) * 1000;
    if (s1 == s2 || direct < 900)
      return new GtiRoute(Arrays.asList(walk(x1, y1, x2, y2, to, leave)), -1);
    final long walk = (long) (Math.hypot(s1 - x1, y1) / 1.2 * 1000);
    final long offset = since(s1, s2 > s1);
    final long dep = (leave + walk - offset + 10 * MIN - 1) / (10 * MIN) * (10 * MIN) + offset;
    final int hops = (int) Math.round(Math.abs(s2 - s1) / 1000);
    final long arr = dep + hops * 2 * MIN;
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    final double[] path = new double[2 * (hops + 1)];
    for (int i = 0; i <= hops; i++)
    {
      final double s = s1 + (s2 - s1) * i / hops;
      path[2 * i] = LAT;
      path[2 * i + 1] = LON + s * E;
      if (i > 0 && i < hops)
        stops.add(new GtiLeg.Stop("S" + s, "S" + s, LAT, LON + s * E, dep + i * 2 * MIN, dep + i * 2 * MIN));
    }
    final GtiLeg bus = new GtiLeg("BUS", "6", "X", "S" + s1, "S" + s2, null, dep, arr, 0, 0, false, path, 0)
                           .withStops(stops)
                           .withTrip("bus" + (dep - offset - T) / MIN + (s2 > s1 ? "E" : "W"), "S" + s1, "S" + s2);
    return new GtiRoute(Arrays.asList(walk(x1, y1, s1, 0, "S" + s1, dep - walk), bus, walk(s2, 0, x2, y2, to, arr)),
                        -1);
  }

  /** How long after leaving the end a bus leaves a stop. */
  private static long since(double s, boolean east)
  {
    return Math.round((east ? s : 10000 - s) / 1000 * 2 * MIN);
  }

  private static GtiLeg walk(double x1, double y1, double x2, double y2, String to, long leave)
  {
    final double[] path = {LAT + y1 * M, LON + x1 * E, LAT + (y1 + y2) / 2 * M, LON + (x1 + x2) / 2 * E,
                           LAT + y2 * M, LON + x2 * E};
    return new GtiLeg("FOOTPATH", null, null, null, to, null, leave,
                      leave + (long) (Math.hypot(x2 - x1, y2 - y1) / 1.2 * 1000), 0, 0, false, path, 0);
  }

  /** Finds the connections. */
  interface Planner
  {
    GtiRoute find(double lat, double lon, TransitSource.Destination to, long leave);
    /** Those from the next stop of a ride on. */
    List<GtiRoute> findOn(GtiLeg ride, HvvReplan.Board board, TransitSource.Destination to);
  }

  static class Street implements Planner
  {
    @Override
    public GtiRoute find(double lat, double lon, TransitSource.Destination to, long leave)
    {
      return connect(x(lon), y(lat), x(to.mLon), y(to.mLat), to.mName, leave);
    }
    @Override
    public List<GtiRoute> findOn(GtiLeg ride, HvvReplan.Board board, TransitSource.Destination to)
    {
      return Arrays.asList(find(board.mPlace.getLat(), board.mPlace.getLon(), to, board.mArrivalMillis));
    }
  }

  /** The service without Android. */
  static class Host implements HvvTourGuide.Host
  {
    HvvTrip mTrip;
    HvvTour mTour;
    final HvvTourGuide mGuide = new HvvTourGuide(this);
    final List<String> mLog = new ArrayList<>();
    boolean mEnded, mNoNetwork;
    long mNow, mSearchTime = 3000;
    double mX, mY;
    boolean mHasPosition = true;
    float mAccuracy = 8;
    final Random mRandom = new Random(7);
    HvvTourGuide.Request mPending;
    HvvTrip mPendingTrip;
    long mAnswerAt;
    int mSearches;
    Planner mPlanner = new Street();

    Host(GtiRoute route, TransitSource.Destination goal, long now, Planner planner)
    {
      mPlanner = planner;
      mNow = now;
      mTour = HvvTour.to(goal);
      mTrip = new HvvTrip(route, goal.mLat, goal.mLon, goal.mName, now, true);
    }

    Host(double x, double y, TransitSource.Destination goal, long now)
    {
      mX = x;
      mY = y;
      mNow = now;
      mTour = HvvTour.to(goal);
      mTrip = new HvvTrip(connect(x, y, x(goal.mLon), y(goal.mLat), goal.mName, now), goal.mLat, goal.mLon, goal.mName,
                          now, true);
    }

    void log(String what)
    {
      mLog.add((mNow - T) / 1000 / 60 + ":" + String.format("%02d", (mNow - T) / 1000 % 60) + " " + what);
    }
    boolean logged(String what)
    {
      for (String l : mLog)
        if (l.contains(what))
          return true;
      return false;
    }
    int count(String what)
    {
      int n = 0;
      for (String l : mLog)
        if (l.contains(what))
          n++;
      return n;
    }
    long when(String what)
    {
      for (String l : mLog)
        if (l.contains(what))
        {
          String[] t = l.split(" ")[0].split(":");
          return (Long.parseLong(t[0]) * 60 + Long.parseLong(t[1])) * 1000;
        }
      return -1;
    }

    @Override
    public HvvTrip getFollowedTrip()
    {
      return mTrip;
    }
    @Override
    public HvvTour getFollowedTour()
    {
      return mTour;
    }
    @Override
    public void setTour(HvvTour tour)
    {
      mTour = tour;
      mTrip.setNextStop(tour.hasStops() ? tour.getStops().get(0) : null);
    }
    @Override
    public void follow(GtiRoute route, HvvStay stay, TransitSource source, long now)
    {
      final TransitSource.Destination next = mTour.getNext();
      final HvvTrip trip = HvvTrip.along(mTour, route, stay, now, true);
      trip.copyPositionFrom(mTrip);
      final List<HvvTrip.Event> first = trip.update(now);
      mTrip = trip;
      log("follow "
          + (route == null ? "nothing" : "to " + next.mName + " at " + (route.getStartMillis() - T) / 1000 / 60)
          + (stay == null    ? ""
             : stay.isOpen() ? ", open stay"
                             : ", stay"));
      mGuide.onEvents(trip, first, now);
    }
    @Override
    public void onEvent(HvvTrip trip, HvvTrip.Event event, long now)
    {
      log(event.mAlert + (event.mProblem == HvvTrip.Problem.NONE ? "" : " " + event.mProblem));
    }
    @Override
    public TransitSource sourceById(String id)
    {
      return null;
    }
    @Override
    public double[] whereabouts(long now)
    {
      final double[] position = mTrip.getSearchPosition(now);
      return position != null ? position : mTrip.getPlannedPosition(now);
    }
    @Override
    public boolean isSearching()
    {
      return mPending != null;
    }
    @Override
    public void search(HvvTourGuide.Request request, HvvTrip trip, long now)
    {
      mSearches++;
      mPending = request;
      mPendingTrip = trip;
      mAnswerAt = now + mSearchTime;
    }
    @Override
    public void onStopReached(long now)
    {
      log("AT " + mTrip.getStay().getPlace().mName);
    }
    @Override
    public void onWayFound(long now)
    {
      log("WAY");
    }
    @Override
    public void onFulfilled(HvvTourGuide.Wish wish, long before, long after)
    {
      log("DONE " + wish.mKind + " " + (before == U ? "?" : (before - T) / 1000 / 60) + " -> "
          + (after == U ? "?" : (after - T) / 1000 / 60));
    }
    @Override
    public void onNothingFound(TransitSource.Destination place, boolean offline)
    {
      log("NOTHING");
    }
    @Override
    public void onNoWay(TransitSource.Destination place, boolean offline)
    {
      log("NO WAY to " + place.mName + (offline ? " offline" : ""));
    }
    @Override
    public void end()
    {
      mEnded = true;
      log("END");
    }

    void answer()
    {
      final HvvTourGuide.Request request = mPending;
      final HvvTour tour = request.mTour;
      final TransitSource.Destination to = tour.getNext();
      GtiRoute route = null;
      if (!request.mKeepsTrip && !mNoNetwork)
      {
        final HvvReplan.Board board = mPendingTrip.findBoard(mAnswerAt - mSearchTime);
        if (board != null)
        {
          final HvvReplan.Choice choice =
              HvvReplan.pick(mPendingTrip.rideLeg(board.mRide), board,
                             mPlanner.findOn(mPendingTrip.rideLeg(board.mRide), board, to), new ArrayList<>());
          route = choice == null ? null : choice.mRoute;
        }
        else
        {
          final HvvStay stay = request.mStay;
          final boolean before = mPendingTrip.getStay() == null && mPendingTrip.getPhase(mNow) == HvvTrip.Phase.BEFORE;
          final double[] from = stay != null ? new double[] {stay.getPlace().mLat, stay.getPlace().mLon}
                              : before       ? mPendingTrip.getStartPoint()
                                             : whereabouts(mNow);
          route =
              findBy(HvvTourGuide.wayTo(tour, mPendingTrip, stay != null ? stay : mPendingTrip.getStay()), from[0],
                     from[1], to,
                     stay != null ? Math.max(mNow, stay.getUntil())
                     : before ? Math.max(mNow, Math.min(mPendingTrip.getStartMillis(), mPendingTrip.getLeaveMillis()))
                              : mNow);
        }
      }
      final long arrival = request.mKeepsTrip ? mPendingTrip.getEndMillis() : route == null ? U : route.getEndMillis();
      final HvvTour planned = tour.planOnward(
          (a, b, at)
              -> mNoNetwork ? null : found(findBy(a.mKind.mOnward, a.mPlace.mLat, a.mPlace.mLon, b, at)),
          arrival);
      mPending = null;
      mGuide.onAnswer(request, mPendingTrip, new HvvTourGuide.Answer(route, null, mNoNetwork, planned), mNow);
      process();
    }

    /** The bus takes bicycles here, and the street is straight. */
    private GtiRoute findBy(HvvTour.Way way, double lat, double lon, TransitSource.Destination to, long leave)
    {
      return way == HvvTour.Way.BY_BIKE ? BikeTripTest.bike(x(lon), y(lat), to, leave)
                                        : mPlanner.find(lat, lon, to, leave);
    }

    private static HvvTour.Found found(GtiRoute route)
    {
      return route == null ? null : new HvvTour.Found(route, "transitous");
    }

    void process()
    {
      if (mEnded)
        return;
      final HvvTrip trip = mTrip;
      mGuide.onEvents(trip, trip.update(mNow), mNow);
      if (mGuide.step(mNow))
      {
        process();
        return;
      }
      if (trip.isEnded() && !isSearching())
        end();
    }

    void second()
    {
      mNow += 1000;
      if (mEnded)
        return;
      if (mPending != null && mNow >= mAnswerAt)
        answer();
      if (mHasPosition)
        mTrip.onLocation(LAT + (mY + mRandom.nextGaussian() * 3) * M, LON + (mX + mRandom.nextGaussian() * 3) * E,
                         mAccuracy, mNow);
      process();
    }

    void stand(double minutes)
    {
      for (int i = 0; i < minutes * 60 && !mEnded; i++)
        second();
    }

    void walkTo(double x, double y)
    {
      goTo(x, y, 1.3);
    }

    /** @param speed in meters per second. */
    void goTo(double x, double y, double speed)
    {
      while (!mEnded && Math.hypot(x - mX, y - mY) > speed)
      {
        final double d = Math.hypot(x - mX, y - mY);
        mX += (x - mX) / d * speed;
        mY += (y - mY) / d * speed;
        second();
      }
    }

    /** Waits for the bus at a stop of the street and rides to another one. */
    void ride(double to)
    {
      while ((mNow - T - since(mX, to > mX)) % (10 * MIN) >= 1000)
        second();
      final double from = mX;
      final double seconds = Math.abs(to - from) / 1000 * 120;
      for (int i = 1; i <= seconds; i++)
      {
        mX = from + (to - from) * i / seconds;
        second();
      }
    }
  }

  private static final TransitSource.Destination GOAL = place("Goal", 8000, 400);

  @Test
  public void order()
  {
    HvvTour tour = HvvTour.to(GOAL);
    check(!tour.hasStops() && tour.getNext() == GOAL && tour.getGoalMillis(T) == T, "a tour without stops");
    tour = tour.withStop(place("B", 5000, 0), 10, LAT, LON, HvvTour.Way.TRANSIT);
    tour = tour.withStop(place("A", 2000, 0), 5, LAT, LON, HvvTour.Way.TRANSIT);
    tour = tour.withStop(place("C", 6500, 100), HvvTour.OPEN, LAT, LON, HvvTour.Way.TRANSIT);
    check(tour.getStops().get(0).mPlace.mName.equals("A") && tour.getStops().get(1).mPlace.mName.equals("B")
              && tour.getStops().get(2).mPlace.mName.equals("C") && tour.getGoal() == GOAL,
          "stops in the order of the way");
    check(tour.indexOf(LAT, LON + 5005 * E) == 1 && tour.indexOf(LAT, LON + 5100 * E) == -1, "found by its place");
    final HvvTour planned = tour.planOnward(
        (a, b, at)
            -> new HvvTour.Found(connect(x(a.mPlace.mLon), y(a.mPlace.mLat), x(b.mLon), y(b.mLat), b.mName, at), "s"),
        T + 20 * MIN);
    check(planned.getStops().get(0).mOnward.getStartMillis() >= T + 25 * MIN
              && planned.getStops().get(1).mOnward != null && planned.getStops().get(2).mOnward == null
              && planned.getGoalMillis(T) == U,
          "planned up to the open stay");
    check(!planned.isOnwardStale(T + 20 * MIN) && planned.isOnwardStale(T + 40 * MIN)
              && planned.isOnwardStale(T + 10 * MIN) && !planned.isOnwardStale(U),
          "looked up again when the times change");
    check(planned.withoutStop(2).getStops().size() == 2, "without one");
  }

  /** A shop on the way, for ten minutes. */
  @Test
  public void fixed()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.stand(0.2);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    host.stand(0.2);
    check(host.logged("DONE ADD") && host.mTour.hasStops(), "added: " + host.mLog);
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 300);
    check(host.logged("AT Shop") && host.mTrip.getStay() != null
              && host.mTrip.getPhase(host.mNow) == HvvTrip.Phase.BEFORE,
          "at the shop");
    check(host.mTrip.getDestName().equals("Goal") && !host.mTour.hasStops(), "going to the goal next");
    final long at = host.when("AT Shop");
    while (!host.logged("LEAVE") && host.mNow < T + 60 * MIN)
      host.second();
    final long leave = host.when("LEAVE");
    check(leave - at >= 7 * MIN && leave - at < 20 * MIN, "told to leave after " + (leave - at) / 60000.0 + " min");
    host.walkTo(4000, 0);
    check(host.mTrip.getStay() == null || !host.mTrip.isOnlyStay(), "on the way");
    host.ride(8000);
    host.walkTo(8000, 400);
    host.stand(1);
    check(host.logged("ARRIVED") && host.mEnded && host.count("LEAVE") == 1 && !host.logged("TOO_LATE")
              && !host.logged("MISSED"),
          "there: " + host.mLog);
    check(host.mSearches <= 4, "searches: " + host.mSearches);
  }

  /** Added on the bus, for a place it passes. */
  @Test
  public void onBoard()
  {
    final Host host = new Host(0, 100, GOAL, T + 2 * MIN);
    host.walkTo(0, 0);
    host.ride(1500);
    check(host.mTrip.isOnBoard(), "on the bus");
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 60), 5));
    host.stand(0.1);
    check(host.logged("DONE ADD") && host.mTrip.isOnBoard() && host.mTrip.rideLeg(0).getToName().equals("S4000.0"),
          "still on the bus, and off it earlier: " + host.mLog);
  }

  /** Nobody knows how long. */
  @Test
  public void open()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Mall", 4000, 300), HvvTour.OPEN));
    host.stand(0.2);
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 300);
    check(host.logged("AT Mall") && host.mTrip.isOnlyStay() && host.mTrip.getPhase(host.mNow) == HvvTrip.Phase.STAY,
          "an open stay");
    final int before = host.mSearches;
    // Shopping: around in the mall, within a hundred meters.
    for (int i = 0; i < 6; i++)
    {
      host.walkTo(4000 + 70 * Math.cos(i), 300 + 70 * Math.sin(i));
      host.stand(5);
    }
    check(host.mSearches == before && host.mTrip.isOnlyStay() && !host.logged("LEAVE"),
          "left alone while they shop: " + host.mSearches + " after " + before + " " + host.mLog);
    host.walkTo(4000, 300);
    host.walkTo(4000, 0);
    host.stand(0.2);
    check(host.logged("WAY") && !host.mTrip.isOnlyStay() && host.mTrip.getStay() == null,
          "the way on once they have set off: " + host.mLog);
    host.ride(8000);
    host.walkTo(8000, 400);
    host.stand(1);
    check(host.logged("ARRIVED") && host.mEnded, "there: " + host.mLog);
  }

  /** Five minutes that become forty. */
  @Test
  public void overstayed()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 5));
    host.stand(0.2);
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 300);
    host.stand(40);
    check(host.count("LEAVE") == 1 && host.mTrip.isOnlyStay() && host.mTrip.getStay().isOpen(),
          "one alert, then left alone: " + host.mLog);
    check(!host.logged("TOO_LATE") && !host.logged("MISSED") && !host.mEnded, "no alarm");
    host.walkTo(4000, 0);
    host.stand(0.5);
    check(host.logged("WAY") && !host.mTrip.isOnlyStay(), "and led on when they go");
    host.mHasPosition = true;
    final Host gone = new Host(0, 200, GOAL, T + 2 * MIN);
    gone.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), HvvTour.OPEN));
    gone.stand(0.2);
    gone.walkTo(0, 0);
    gone.ride(4000);
    gone.walkTo(4000, 300);
    gone.stand(300);
    check(!gone.mEnded && gone.mSearches <= 2, "still there after five hours: " + gone.mSearches);
    gone.stand(100);
    check(gone.mEnded, "given up after six");
  }

  @Test
  public void buttons()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    host.stand(0.2);
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 300);
    final long leave = host.mTrip.getLeaveMillis();
    host.stand(1);
    host.mGuide.wish(HvvTourGuide.Wish.stayLonger(host.mTrip.getStay().getPlace()));
    host.stand(0.2);
    check(host.logged("DONE STAY_LONGER") && host.mTrip.getLeaveMillis() >= leave + 10 * MIN, "ten minutes longer");
    final TransitSource.Destination shop = host.mTrip.getStay().getPlace();
    host.mGuide.wish(HvvTourGuide.Wish.goOn(shop));
    host.mGuide.wish(HvvTourGuide.Wish.goOn(shop));
    host.mGuide.wish(HvvTourGuide.Wish.stayLonger(shop));
    host.stand(0.4);
    check(host.count("WAY") == 1 && host.count("STAY_LONGER") == 1, "tapped twice, and only once done: " + host.mLog);
    check(host.logged("WAY") && host.mTrip.getStay() == null && host.mTrip.getLeaveMillis() < leave + 10 * MIN,
          "or on right now: " + host.mLog);
    // The same place again with another length of stay.
    final Host over = new Host(0, 200, GOAL, T + 2 * MIN);
    over.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    over.stand(0.2);
    over.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 30));
    over.stand(0.2);
    check(over.mTour.getStops().size() == 1 && over.mTour.getStops().get(0).mMinutes == 30
              && over.mTour.getStops().get(0).mOnward != null,
          "a longer stay instead of a second stop");
    // Somewhere close while they stay as long as they like: that is where they go next, and not where they are.
    final Host mall = new Host(0, 200, GOAL, T + 2 * MIN);
    mall.mGuide.wish(HvvTourGuide.Wish.add(place("Mall", 4000, 300), HvvTour.OPEN));
    mall.stand(0.2);
    mall.walkTo(0, 0);
    mall.ride(4000);
    mall.walkTo(4000, 300);
    mall.mGuide.wish(HvvTourGuide.Wish.add(place("Cafe", 4060, 300), 10));
    mall.stand(5);
    check(mall.mTrip.isOnlyStay() && mall.mTrip.getStay().getPlace().mName.equals("Mall") && mall.mTour.hasStops(),
          "still in the mall: " + mall.mLog);
    // Where the user is already.
    final Host here = new Host(0, 200, GOAL, T + 2 * MIN);
    here.stand(0.5);
    here.mGuide.wish(HvvTourGuide.Wish.add(place("Kiosk", 30, 200), 5));
    here.stand(0.2);
    check(here.logged("AT Kiosk") && here.mTrip.getStay().getUntil() >= T + 7 * MIN
              && here.mTrip.getLeaveMillis() >= T + 7 * MIN,
          "a stop right here: " + here.mLog);
  }

  /** The shop is right at the bus stop, so being near the stop doesn't mean that they are ready. */
  @Test
  public void nextDoor()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Bakery", 4000, 25), 5));
    host.stand(0.2);
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 25);
    check(host.logged("AT Bakery"), "at the bakery: " + host.mLog);
    host.stand(12);
    check(host.count("LEAVE") == 1, "told to leave though the stop is next door: " + host.mLog);
    // They don't: the bus leaves without them, and the phone keeps showing them there.
    host.stand(15);
    check(host.mTrip.isOnlyStay() && host.mTrip.getStay().isOpen() && host.count("GET_OFF") == 1,
          "the bus left without them: " + host.mLog);
    // This time they take the bus from next door.
    final Host rides = new Host(0, 200, GOAL, T + 2 * MIN);
    rides.mGuide.wish(HvvTourGuide.Wish.add(place("Bakery", 4000, 25), 5));
    rides.stand(0.2);
    rides.walkTo(0, 0);
    rides.ride(4000);
    rides.walkTo(4000, 25);
    rides.stand(6);
    rides.walkTo(4000, 0);
    rides.ride(8000);
    check(rides.count("GET_OFF") == 2 && rides.mTrip.getStay() == null, "and with them: " + rides.mLog);
    rides.walkTo(8000, 400);
    rides.stand(1);
    check(rides.logged("ARRIVED"), "there: " + rides.mLog);
    // Without positions in a tunnel, the ride goes by the timetable, and nobody takes them for staying.
    final Host tunnel = new Host(0, 200, GOAL, T + 2 * MIN);
    tunnel.mGuide.wish(HvvTourGuide.Wish.add(place("Kiosk", 4000, 25), 5));
    tunnel.stand(0.2);
    tunnel.walkTo(0, 0);
    tunnel.ride(4000);
    tunnel.walkTo(4000, 25);
    tunnel.stand(6);
    tunnel.mHasPosition = false;
    tunnel.ride(8000);
    check(tunnel.count("GET_OFF") == 2, "alert to get off without positions: " + tunnel.mLog);
  }

  /** Inside a building without positions. */
  @Test
  public void indoors()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Library", 4000, 400), 15));
    host.stand(0.2);
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 200);
    host.mHasPosition = false;
    host.walkTo(4000, 400);
    host.stand(30);
    check(host.logged("AT Library") && host.logged("LEAVE"), "the stay goes by the clock: " + host.mLog);
  }

  @Test
  public void noNetwork()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mNoNetwork = true;
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    host.stand(0.2);
    check(host.logged("NOTHING") && !host.mTour.hasStops() && host.mTrip.getDestName().equals("Goal"),
          "nothing changes without a network");
    host.mNoNetwork = false;
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    host.stand(0.2);
    host.mNoNetwork = true;
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 300);
    host.mGuide.wish(HvvTourGuide.Wish.stayLonger(host.mTrip.getStay().getPlace()));
    host.stand(5);
    check(host.mTrip.isOnlyStay() && !host.mTrip.getStay().isOpen(), "longer all the same: " + host.mLog);
    host.mNoNetwork = false;
    host.stand(3);
    check(!host.mTrip.isOnlyStay() && host.mTrip.getStay() != null, "and the way on once there is a network");
    final int alerts = host.count("LEAVE");
    host.stand(25);
    check(host.count("LEAVE") == alerts + 1, "with an alert to leave: " + host.mLog);
    // Setting off without a network.
    final Host off = new Host(0, 200, GOAL, T + 2 * MIN);
    off.mGuide.wish(HvvTourGuide.Wish.add(place("Mall", 4000, 300), HvvTour.OPEN));
    off.stand(0.2);
    off.walkTo(0, 0);
    off.ride(4000);
    off.walkTo(4000, 300);
    off.mNoNetwork = true;
    off.stand(5);
    off.walkTo(4000, 0);
    off.stand(2);
    check(off.mTrip.isOnlyStay() && off.mSearches <= 16 && off.count("NO WAY to Goal offline") == 1,
          "still looking: " + off.mSearches + " " + off.mLog);
    off.mNoNetwork = false;
    off.stand(0.6);
    check(off.logged("WAY"), "found");
  }

  @Test
  public void removed()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    final TransitSource.Destination a = place("A", 2000, 100), b = place("B", 5000, 100);
    host.mGuide.wish(HvvTourGuide.Wish.add(b, 10));
    host.stand(0.2);
    host.mGuide.wish(HvvTourGuide.Wish.add(a, 10));
    host.stand(0.2);
    check(host.mTour.getStops().size() == 2 && host.mTour.getNext() == a && host.mTrip.getDestName().equals("A"),
          "two stops, the nearer one first");
    final HvvTrip toA = host.mTrip;
    host.mGuide.wish(HvvTourGuide.Wish.remove(b));
    host.stand(0.2);
    check(host.mTour.getStops().size() == 1 && host.mTrip == toA && host.mTour.getGoalMillis(U) != U,
          "the later one removed without a new trip");
    host.mGuide.wish(HvvTourGuide.Wish.remove(a));
    host.stand(0.2);
    check(!host.mTour.hasStops() && host.mTrip.getDestName().equals("Goal"), "and the next one");
  }

  /** They ride past the shop. */
  @Test
  public void skipped()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 800), 10));
    host.stand(0.2);
    host.walkTo(0, 0);
    host.ride(6000);
    host.stand(45);
    check(host.logged("WAY") || host.logged("MISSED"), "led on from where they are: " + host.mLog);
  }

  /** The bus to the stop is late, so the connection after it doesn't fit any more. */
  @Test
  public void late()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    host.stand(0.2);
    final long before = host.mTour.getStops().get(0).mOnward.getStartMillis();
    final GtiLeg bus = host.mTrip.rideLeg(0);
    final GtiLeg late =
        new GtiLeg("BUS", "6", "X", bus.getFromName(), bus.getToName(), null, bus.getPlannedDepartureMillis(),
                   bus.getPlannedDepartureMillis() + 8 * MIN, 540, 540, false, bus.getPath(), 0)
            .withStops(new ArrayList<>())
            .withTrip(bus.getTripId(), bus.getFromStopId(), bus.getToStopId());
    host.mTrip.setLeg(host.mTrip.legIndexOf(0), late);
    host.stand(2.5);
    check(host.mTour.getStops().get(0).mOnward.getStartMillis() > before, "a later one after the stop");
    check(host.mTrip.getDestName().equals("Shop") && host.count("follow") == 1, "without another trip there");
  }

  /** Several at once, and while a search is under way. */
  @Test
  public void many()
  {
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mSearchTime = 20_000;
    host.mGuide.wish(HvvTourGuide.Wish.add(place("A", 2000, 100), 10));
    host.stand(0.1);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("B", 4000, 100), 10));
    host.mGuide.wish(HvvTourGuide.Wish.add(place("C", 6000, 100), 10));
    host.stand(2);
    check(host.mTour.getStops().size() == 3 && host.count("DONE ADD") == 3 && host.mTour.getGoalMillis(U) != U,
          "none gets lost: " + host.mLog);
    // Added at a stop with an open end, before the goal.
    final Host mall = new Host(0, 200, GOAL, T + 2 * MIN);
    mall.mGuide.wish(HvvTourGuide.Wish.add(place("Mall", 4000, 300), HvvTour.OPEN));
    mall.stand(0.2);
    mall.walkTo(0, 0);
    mall.ride(4000);
    mall.walkTo(4000, 300);
    mall.mGuide.wish(HvvTourGuide.Wish.add(place("Cafe", 6000, 100), 20));
    mall.stand(1);
    check(mall.mTrip.isOnlyStay() && mall.mTrip.getDestName().equals("Cafe") && mall.mTour.getStops().size() == 1,
          "another one from a stay: " + mall.mLog);
    mall.stand(10);
    mall.walkTo(4000, 0);
    mall.ride(6000);
    mall.walkTo(6000, 100);
    check(mall.logged("AT Cafe") && mall.mTrip.getStay().getUntil() > mall.mNow + 15 * MIN, "and there: " + mall.mLog);
    // The network fails before the stop, and the connection found before still works.
    final Host down = new Host(0, 200, GOAL, T + 2 * MIN);
    down.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    down.stand(0.2);
    final GtiRoute onward = down.mTour.getStops().get(0).mOnward;
    down.mNoNetwork = true;
    final GtiLeg bus = down.mTrip.rideLeg(0);
    down.mTrip.setLeg(
        down.mTrip.legIndexOf(0),
        new GtiLeg("BUS", "6", "X", bus.getFromName(), bus.getToName(), null, bus.getPlannedDepartureMillis(),
                   bus.getArrivalMillis() - 6 * MIN, 0, 0, false, bus.getPath(), 0)
            .withStops(new ArrayList<>())
            .withTrip(bus.getTripId(), bus.getFromStopId(), bus.getToStopId()));
    down.stand(3);
    check(down.mTour.getStops().get(0).mOnward == onward && down.mSearches >= 2,
          "the connection after the stop stays without a network: " + down.mSearches);
  }

  /** The next place is next door. */
  @Test
  public void near()
  {
    for (int away : new int[] {80, 120, 166})
    {
      final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
      host.mGuide.wish(HvvTourGuide.Wish.add(place("Mall", 4000, 300), HvvTour.OPEN));
      host.stand(0.2);
      host.mGuide.wish(HvvTourGuide.Wish.add(place("Cafe", 4000 + away, 300), 20));
      host.stand(0.2);
      if (!host.mTour.getNext().mName.equals("Mall"))
        continue;
      host.walkTo(0, 0);
      host.ride(4000);
      host.walkTo(4000, 300);
      host.stand(20);
      check(host.logged("AT Mall") && !host.logged("AT Cafe"), away + " m: still in the mall: " + host.mLog);
      host.walkTo(4000 + away, 300);
      host.stand(3);
      check(host.logged("AT Cafe") && !host.mTour.hasStops(), away + " m: in the cafe next door: " + host.mLog);
    }
  }

  /** There is no way on. */
  @Test
  public void nowhere()
  {
    final boolean[] none = {false};
    final Street street = new Street() {
      @Override
      public GtiRoute find(double lat, double lon, TransitSource.Destination to, long leave)
      {
        return none[0] ? null : super.find(lat, lon, to, leave);
      }
    };
    final Host host = new Host(0, 200, GOAL, T + 2 * MIN);
    host.mPlanner = street;
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Mall", 4000, 300), HvvTour.OPEN));
    host.stand(0.2);
    host.walkTo(0, 0);
    host.ride(4000);
    host.walkTo(4000, 300);
    none[0] = true;
    host.walkTo(4000, 0);
    host.stand(60);
    check(host.count("NO WAY to Goal") == 1 && host.mSearches < 25,
          "told once, and searched ever less often: " + host.mSearches + " " + host.mLog);
    none[0] = false;
    host.stand(6);
    check(host.logged("WAY") && !host.mTrip.isOnlyStay(), "found at last");
    // The same for a stay of ten minutes.
    final Host shop = new Host(0, 200, GOAL, T + 2 * MIN);
    shop.mPlanner = street;
    shop.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    none[0] = false;
    shop.stand(0.1);
    none[0] = true;
    shop.stand(0.1);
    shop.walkTo(0, 0);
    shop.ride(4000);
    shop.walkTo(4000, 300);
    shop.mTour = shop.mTour;
    shop.mGuide.wish(HvvTourGuide.Wish.stayLonger(shop.mTrip.getStay().getPlace()));
    shop.stand(5);
    check(shop.mTrip.isOnlyStay() && !shop.logged("NO WAY"), "longer, and no way on yet: " + shop.mLog);
    shop.stand(30);
    check(shop.count("NO WAY to Goal") == 1, "told when the time has come: " + shop.mLog);
  }

  /** An earlier bus than the planned one is there. */
  @Test
  public void early()
  {
    final Host host = new Host(0, 200, GOAL, T + 9 * MIN);
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 5));
    host.stand(0.1);
    // Planned for 20:00, but the bus of 10:00 is a little late and still there.
    host.mX = 0;
    host.mY = 0;
    host.ride(4000);
    host.walkTo(4000, 300);
    host.stand(1.2);
    check(host.logged("AT Shop") && host.mNow < T + 30 * MIN && host.count("LEAVE") + host.count("GET_OFF") <= 2,
          "at the shop before the planned bus gets there: " + host.mLog);
    // Riding through and past the stop, without having got there.
    final Host passes = new Host(0, 100, place("Goal", 3000, 700), T + 1 * MIN);
    passes.walkTo(0, 0);
    passes.ride(3000);
    check(!passes.logged("ARRIVED"), "not there yet: " + passes.mLog);
    passes.walkTo(3000, 700);
    check(passes.logged("ARRIVED"), "there now");
  }

  /** A connection for later, followed long before it begins, and from somewhere else. */
  @Test
  public void before()
  {
    final Host host = new Host(8000, 400, GOAL, T);
    host.mTrip = new HvvTrip(connect(0, 200, x(GOAL.mLon), y(GOAL.mLat), "Goal", T + 60 * MIN), GOAL.mLat, GOAL.mLon,
                             "Goal", T, true);
    host.stand(5);
    check(!host.logged("ARRIVED") && !host.mEnded, "at the goal long before the connection there begins");
    host.mGuide.wish(HvvTourGuide.Wish.add(place("Shop", 4000, 300), 10));
    host.stand(0.2);
    check(host.mTrip.getStartMillis() >= T + 60 * MIN && Math.abs(x(host.mTrip.getStartPoint()[1])) < 1
              && host.mTour.hasStops(),
          "a stop on a connection for later: " + host.mLog);
    // The shop is next door, and they leave in half an hour.
    final Host door = new Host(0, 200, GOAL, T);
    door.mTrip = new HvvTrip(connect(0, 200, x(GOAL.mLon), y(GOAL.mLat), "Goal", T + 30 * MIN), GOAL.mLat, GOAL.mLon,
                             "Goal", T, true);
    door.mGuide.wish(HvvTourGuide.Wish.add(place("Bakery", 60, 200), 10));
    door.stand(0.2);
    check(door.mTrip.getStay() == null || door.mTrip.getLeaveMillis() >= T + 40 * MIN,
          "nobody is sent off early: " + door.mLog + " " + (door.mTrip.getLeaveMillis() - T) / MIN);
  }

  @Test
  public void saved() throws Exception
  {
    HvvTour tour = HvvTour.to(GOAL)
                       .withStop(place("A", 2000, 0), 5, LAT, LON, HvvTour.Way.TRANSIT)
                       .withStop(place("B", 5000, 0), HvvTour.OPEN, LAT, LON, HvvTour.Way.TRANSIT);
    tour = tour.planOnward(
        (a, b, at)
            -> new HvvTour.Found(connect(x(a.mPlace.mLon), y(a.mPlace.mLat), x(b.mLon), y(b.mLat), b.mName, at), "gti"),
        T);
    final GtiRoute route = connect(0, 100, 2000, 0, "A", T);
    HvvTripStore.Saved saved = HvvTripStore.fromJson(
        new JSONObject(HvvTripStore.toJson(new HvvTripStore.Saved(route, tour, null, "gti", false)).toString()));
    check(saved.mTour.getStops().size() == 2
              && saved.mTour.getStops().get(0).mOnward.getEndMillis() == tour.getStops().get(0).mOnward.getEndMillis()
              && saved.mTour.getStops().get(0).mSourceId.equals("gti") && saved.mTour.getStops().get(1).isOpen()
              && saved.mTour.getGoal().mName.equals("Goal") && saved.mStay == null
              && saved.mRoute.getLegs().size() == 3,
          "saved and read again");
    check(saved.at(T) == saved && saved.at(route.getEndMillis() + 10 * MIN) == saved, "goes on soon after");
    HvvTripStore.Saved later = saved.at(route.getEndMillis() + 60 * MIN);
    check(later.mRoute == null && later.mStay.isOpen() && later.mStay.getPlace().mName.equals("A")
              && later.mTour.getNext().mName.equals("B"),
          "an hour later they are at the stop");
    check(saved.at(route.getEndMillis() + 5 * 60 * MIN) == null, "and gone after five");
    final HvvTripStore.Saved stay = HvvTripStore.fromJson(new JSONObject(HvvTripStore.toJson(later).toString()));
    check(stay.mRoute == null && stay.mStay.isOpen() && stay.at(route.getEndMillis() + 60 * MIN) == stay,
          "a stay is kept too");
    final HvvTripStore.Saved over = new HvvTripStore.Saved(route, HvvTour.to(GOAL), null, "gti", false);
    check(over.at(route.getEndMillis() + 60 * MIN) == null, "one without stops is over");
    final HvvTripStore.Saved slept =
        new HvvTripStore.Saved(route, HvvTour.to(GOAL), new HvvStay(place("A", 0, 100), T, T - 5 * MIN), "gti", false);
    check(slept.at(route.getEndMillis() + 60 * MIN).mStay.isOpen(), "one that began with a stay may not have begun");
    // The file from before there were stops.
    final JSONObject old = new JSONObject()
                               .put("version", 1)
                               .put("route", route.toJson())
                               .put("destination", GOAL.toJson())
                               .put("source", "gti")
                               .put("madeUp", false);
    check(HvvTripStore.fromJson(old).mTour.getNext().mName.equals("Goal"), "an old file");
  }
}
