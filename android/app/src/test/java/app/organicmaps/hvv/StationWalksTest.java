package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The user would rather walk from one station to the next than take one more train for it. */
@RunWith(RobolectricTestRunner.class)
public class StationWalksTest
{
  private static final double[] START = {53.5500, 9.9600};
  private static final TransitSource.Destination GARDEN =
      new TransitSource.Destination("garden", 53.5600, 10.1200, "Garden", false);
  private static final TransitSource.Destination CHURCH =
      new TransitSource.Destination("church", 53.5700, 10.0800, "Church", false);
  private static final String WALKED = "08:00-08:48 S1 Anfang>Chaussee, walk, 10 Markt>Garten";

  private OfflineTimetable mTable;

  @Before
  public void readTimetable() throws Exception
  {
    try (InputStream in = TestFiles.open("walk.bin"))
    {
      mTable = OfflineTimetable.read(in);
    }
  }

  @NonNull
  private List<GtiRoute> plan(@NonNull OfflineWalks.Finder walks, @NonNull TransitSource.Destination to,
                              @NonNull String time, boolean arriveBy) throws GtiException
  {
    return OfflineSource.plan(mTable, walks, TransitSource.Start.atPoint(START[0], START[1]), to, 4,
                              new TransitSource.Options(OfflineSourceTest.at(time), arriveBy, false), new ArrayList<>(),
                              0, "en");
  }

  /** For example "08:00-08:48 S1 Anfang>Chaussee, walk, 10 Markt>Garten". Changes at a station are left out. */
  @NonNull
  private static String describe(@NonNull GtiRoute route)
  {
    final List<String> steps = new ArrayList<>();
    for (GtiLeg leg : route.getLegs())
    {
      if (leg.isRide())
        steps.add(leg.getLine() + " " + leg.getFromName() + ">" + leg.getToName());
      else if (new HvvGeo.Path(leg.getPath()).length() > 300)
        steps.add("walk");
    }
    return OfflineSourceTest.clock(route.getStartMillis()).substring(0, 5) + "-"
  + OfflineSourceTest.clock(route.getEndMillis()).substring(0, 5) + " " + String.join(", ", steps);
  }

  @NonNull
  private static GtiRoute best(@NonNull List<GtiRoute> routes, boolean arriveBy)
  {
    GtiRoute best = routes.get(0);
    for (GtiRoute route : routes)
      best = GtiRoute.compare(route, best, arriveBy) < 0 ? route : best;
    return best;
  }

  @Test
  public void theUserWalksToTheBusInsteadOfTakingOneMoreTrain() throws Exception
  {
    final GtiRoute best = best(plan(OfflineWalks.NONE, GARDEN, "2027-01-12T08:00", false), false);
    assertEquals(WALKED, describe(best));
    assertEquals(1, best.getChanges());
    // The walk has its own time, and what is left until the bus comes is to spare.
    final GtiLeg walk = best.getLegs().get(1);
    assertEquals("Chaussee", walk.getFromName());
    assertEquals("Markt", walk.getToName());
    assertTrue(walk.getArrivalMillis() < best.getRides().get(1).getDepartureMillis() - 60_000);
    assertEquals(WALKED, describe(best(plan(OfflineWalks.NONE, GARDEN, "2027-01-12T08:49", true), true)));
  }

  @Test
  public void aStationBehindARiverIsNoWalkAway() throws Exception
  {
    // The bridge is far away, or there is none.
    final OfflineWalks.Finder detour = (a, b, c, d) -> new double[] {a, b, a + 0.02, b, c, d};
    final OfflineWalks.Finder none = (a, b, c, d) -> new double[0];
    for (OfflineWalks.Finder finder : new OfflineWalks.Finder[] {detour, none})
    {
      final OfflineWalks.Finder walks =
          (a, b, c, d) -> Math.abs(d - b) > 0.008 && Math.abs(d - b) < 0.013 ? finder.find(a, b, c, d) : null;
      for (GtiRoute route : plan(walks, GARDEN, "2027-01-12T08:00", false))
        assertEquals(describe(route), 2, route.getChanges());
    }
  }

  @Test
  public void nobodyGetsOffTooEarlyForAWalk() throws Exception
  {
    for (GtiRoute route : plan(OfflineWalks.NONE, CHURCH, "2027-01-12T08:00", false))
      assertEquals(describe(route), 0, route.getChanges());
  }

  @Test
  public void aWalkInBetweenCostsLessThanAChangeButNotNothing()
  {
    final GtiLeg first = ride("S1", 0, 20);
    final GtiLeg second = ride("10", 35, 50);
    final GtiRoute walked = new GtiRoute(List.of(first, walk(20, 1000), second), -1);
    final GtiRoute changed = new GtiRoute(List.of(first, walk(20, 100), second), -1);
    assertEquals(GtiRoute.CHANGE_COST_MS, changed.getCost());
    final long more = walked.getCost() - changed.getCost();
    assertTrue(String.valueOf(more), more > 3 * 60_000 && more < 5 * 60_000);
    // The walks at both ends only cost their time.
    assertEquals(0, new GtiRoute(List.of(walk(0, 1000), second, walk(50, 1000)), -1).getCost());
  }

  /** Minutes after eight on a Tuesday. */
  private static long minute(int minute)
  {
    return OfflineSourceTest.at("2027-01-12T08:00") + minute * 60_000L;
  }

  @NonNull
  private static GtiLeg ride(@NonNull String line, int from, int to)
  {
    return new GtiLeg("TRAIN", line, "End", "One", "Two", null, minute(from), minute(to), 0, 0, false,
                      new double[] {53.55, 10.0, 53.56, 10.05}, 0);
  }

  @NonNull
  private static GtiLeg walk(int from, double meters)
  {
    return new GtiLeg("FOOTPATH", null, null, "Two", "Three", null, minute(from), minute(from + 12), 0, 0, false,
                      new double[] {53.56, 10.05, 53.56 + meters / 111_320, 10.05}, 0);
  }

  @Test
  public void aTrainThatTheUserIsOnTakesThemToTheWalk() throws Exception
  {
    // They are between the first two stations, and the train is a minute late.
    final GtiRoute planned = best(plan(OfflineWalks.NONE, CHURCH, "2027-01-12T08:00", false), false);
    final GtiLeg train = planned.getRides().get(0);
    final GtiLeg.Stop next = train.getStops().get(0);
    final long there = next.getArrivalMillis() + 60_000;
    final HvvReplan.Board board = new HvvReplan.Board(0, 0, next, there, there + 30_000);
    final List<GtiRoute> onward =
        OfflineRide.plan(mTable, OfflineWalks.NONE, train, board, GARDEN, new ArrayList<>(), "en");
    assertEquals("08:11-08:48 S1 Bahnhof>Chaussee, walk, 10 Markt>Garten", describe(best(onward, false)));
    // The walk can also begin where they get off next.
    final GtiLeg.Stop second = train.getStops().get(1);
    final HvvReplan.Board later =
        new HvvReplan.Board(0, 1, second, second.getArrivalMillis(), second.getDepartureMillis());
    assertEquals(
        "08:18-08:48 walk, 10 Markt>Garten",
        describe(
            best(OfflineRide.plan(mTable, OfflineWalks.NONE, train, later, GARDEN, new ArrayList<>(), "en"), false)));
  }

  /** A server that knows the lines but no walks. */
  private static final class Server implements TransitSource
  {
    final List<String> mAsked = new ArrayList<>();
    int mLate;

    @NonNull
    @Override
    public String getId()
    {
      return "server";
    }

    @NonNull
    @Override
    public List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int lookAheadMinutes)
    {
      return new ArrayList<>();
    }

    @Nullable
    @Override
    public GtiLeg refreshRide(@NonNull GtiLeg ride)
    {
      return null;
    }

    @Override
    public long getRefreshIntervalMs()
    {
      return 0;
    }

    @NonNull
    @Override
    public String getCreditName()
    {
      return "Server";
    }

    @NonNull
    @Override
    public String getCreditUrl()
    {
      return "https://example.org";
    }

    @NonNull
    @Override
    public GtiStation findStation(double lat, double lon, @NonNull String stopName)
    {
      return new GtiStation("server:" + stopName, stopName, null, null, lat, lon, 0);
    }

    @NonNull
    @Override
    public List<GtiRoute> getRoutes(@NonNull TransitSource.Start from, @NonNull TransitSource.Destination to, int count,
                                    @NonNull TransitSource.Options options)
    {
      mAsked.add((from.mStopId == null ? "here" : from.mStopId) + ">" + to.mName);
      final List<GtiRoute> routes = new ArrayList<>();
      final boolean isSecond = "server:Markt".equals(from.mStopId);
      for (int i = 0; i < 4; i++)
      {
        final int start = (isSecond ? 24 : 0) + 10 * i;
        final GtiLeg leg = isSecond ? ride("10", start, start + 14) : ride("S1", start + mLate, start + 18 + mLate);
        if (options.mTimeMillis <= leg.getDepartureMillis())
          routes.add(new GtiRoute(Collections.singletonList(leg), -1));
      }
      return routes;
    }
  }

  @NonNull
  private List<GtiRoute> askLive(@NonNull Server server, @NonNull GtiRoute... found)
  {
    final TransitSource.Options options =
        new TransitSource.Options(OfflineSourceTest.at("2027-01-12T08:00"), false, false);
    final List<GtiRoute> all = new ArrayList<>(List.of(found));
    all.addAll(LiveWalks.find(()
                                  -> plan(OfflineWalks.NONE, GARDEN, "2027-01-12T08:00", false),
                              false, List.of(found), server, TransitSource.Start.atPoint(START[0], START[1]), GARDEN,
                              options));
    return GtiRoute.pickBest(all, 4, false);
  }

  @NonNull
  private static GtiRoute twoChanges(int start, int end)
  {
    return new GtiRoute(
        List.of(ride("S1", start, start + 10), ride("U1", start + 14, start + 26), ride("10", end - 14, end)), -1);
  }

  @Test
  public void theServerTellsTheRidesAroundTheWalk()
  {
    final Server server = new Server();
    final List<GtiRoute> routes = askLive(server, twoChanges(0, 48), twoChanges(10, 58));
    assertEquals(List.of("here>Chaussee", "server:Markt>Garden"), server.mAsked);
    final GtiRoute best = best(routes, false);
    assertEquals("08:00-08:48 S1 One>Two, walk, 10 One>Two", describe(best));
    assertEquals("Markt", best.getLegs().get(1).getToName());
    // The connections with one more change get there at the same time, so nobody would take them.
    for (GtiRoute route : routes)
      assertEquals(describe(route), 1, route.getChanges());

    // A train that is five minutes late misses the bus after the walk.
    server.mLate = 5;
    assertEquals("08:05-08:58 S1 One>Two, walk, 10 One>Two", describe(best(askLive(server, twoChanges(0, 60)), false)));
  }

  @Test
  public void theServerIsNotAskedForNothing()
  {
    final Server server = new Server();
    final GtiRoute direct = new GtiRoute(Collections.singletonList(ride("X1", 0, 50)), -1);
    assertSame(direct, askLive(server, direct).get(0));
    assertTrue(server.mAsked.isEmpty());
  }
}
