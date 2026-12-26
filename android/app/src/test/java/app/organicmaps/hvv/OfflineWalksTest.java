package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Planning offline with real walks: a river with one bridge lies between the start and the fast lines. */
@RunWith(RobolectricTestRunner.class)
public class OfflineWalksTest
{
  static OfflineTimetable table;
  static int lookups = 0;
  static final double RIVER = 53.5485;
  static final double BRIDGE = 10.02;

  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  /** Streets run north and east, and the river is crossed at the bridge. */
  static final OfflineWalks.Finder STREETS = (a, b, c, d) ->
  {
    lookups++;
    if ((a - RIVER) * (c - RIVER) < 0)
      return new double[] {a, b, a, BRIDGE, c, BRIDGE, c, d};
    return new double[] {a, b, a, d, c, d};
  };

  static List<GtiRoute> plan(OfflineWalks.Finder finder, double[] from, double[] to, String time, boolean arriveBy,
                             int count) throws GtiException
  {
    lookups = 0;
    return OfflineSource.plan(table, finder, TransitSource.Start.atPoint(from[0], from[1]),
                              new TransitSource.Destination("k", to[0], to[1], "Home", false), count,
                              new TransitSource.Options(OfflineSourceTest.at("2026-12-14T" + time), arriveBy, false),
                              new ArrayList<>(), 0, "en");
  }

  static void show(List<GtiRoute> routes)
  {
    for (GtiRoute route : routes)
    {}
  }

  /** Whether every walk to or from a stop takes as long as its way is long. */
  static boolean fits(List<GtiRoute> routes)
  {
    for (GtiRoute route : routes)
    {
      for (GtiLeg leg : route.getLegs())
      {
        if (!"FOOTPATH".equals(leg.getType()))
          continue;
        final long seconds = (leg.getArrivalMillis() - leg.getDepartureMillis()) / 1000;
        if (Math.abs(seconds - OfflineWalks.secondsOf(leg.getPath())) > 20)
          return false;
      }
    }
    return true;
  }

  @Test
  public void plansWithRealWalks() throws Exception
  {
    try (InputStream in = TestFiles.open("river.bin"))
    {
      table = OfflineTimetable.read(in);
    }
    final double[] home = {53.5500, 10.0000};
    final double[] goal = {53.6010, 10.0020};

    List<GtiRoute> routes = plan(OfflineWalks.NONE, home, goal, "08:00:00", false, 1);
    show(routes);
    check("2".equals(routes.get(0).getRides().get(0).getLine()), "by the straight line, the 2 across the river wins");
    final long estimated = routes.get(0).getEndMillis();

    routes = plan(STREETS, home, goal, "08:00:00", false, 1);
    show(routes);
    check("1".equals(routes.get(0).getRides().get(0).getLine()), "with the real ways it is the 1 on this side");
    check(routes.get(0).getEndMillis() > estimated, "which gets there later than was thought possible");
    check(fits(routes), "each walk takes as long as its way");
    check(routes.get(0).getLegs().get(0).getPath().length == 6, "and is drawn along the streets");
    check(lookups <= 8, "with few lookups: " + lookups);

    routes = plan(STREETS, home, goal, "08:00:00", false, 4);
    show(routes);
    check(routes.size() == 4 && fits(routes), "four connections with real walks, " + lookups + " lookups");

    routes = plan(STREETS, home, goal, "09:00:00", true, 2);
    show(routes);
    check(routes.size() == 2 && fits(routes) && routes.get(1).getEndMillis() <= OfflineSourceTest.at("2026-12-14T09:00")
              && "1".equals(routes.get(1).getRides().get(0).getLine()),
          "arriving by 9:00");

    // No way at all across the river, and maps that can't tell.
    final OfflineWalks.Finder closed =
        (a, b, c, d) -> (a - RIVER) * (c - RIVER) < 0 ? new double[0] : STREETS.find(a, b, c, d);
    routes = plan(closed, home, goal, "08:00:00", false, 1);
    check("1".equals(routes.get(0).getRides().get(0).getLine()), "stops that can't be reached are left out");
    routes = plan((a, b, c, d) -> null, home, goal, "08:00:00", false, 1);
    check(routes.get(0).getEndMillis() == estimated && routes.get(0).getLegs().get(0).getPath().length == 4,
          "without maps the estimates stay");

    // On foot all the way.
    final double[] across = {53.5475, 10.0010};
    routes = plan(OfflineWalks.NONE, home, across, "08:00:00", false, 2);
    check(routes.size() == 1 && routes.get(0).getRides().isEmpty(),
          "by the straight line, 300 m across the river are a walk");
    routes = plan(STREETS, home, across, "08:00:00", false, 2);
    show(routes);
    check(!routes.isEmpty() && routes.get(0).getRides().isEmpty() && fits(routes),
          "over the bridge it is a longer one");
    routes = plan(closed, home, across, "08:00:00", false, 2);
    check(routes.isEmpty(), "and none without the bridge");
    final double[] nextDoor = {53.5508, 10.0000};
    routes = plan((a, b, c, d) -> new double[0], home, nextDoor, "08:00:00", false, 2);
    check(routes.size() == 1 && routes.get(0).getLegs().size() == 1,
          "next door is a walk even if the map knows no way");

    // Planning on from the 1: getting off at Goal or at Tor, whichever is closer on foot.
    final double[] track = {53.5540, 10.0, 53.57, 10.0, 53.6000, 10.0};
    final GtiLeg ride = new GtiLeg("BUS", "1", "Tor", "Nord", "Goal", null, OfflineSourceTest.at("2026-12-14T08:10"),
                                   OfflineSourceTest.at("2026-12-14T08:30"), 0, 0, false, track, 0)
                            .withStops(new ArrayList<>())
                            .withTrip("{}", "a", "b");
    final HvvReplan.Board board = new HvvReplan.Board(
        0, 0,
        new GtiLeg.Stop("Goal", "b", 53.6000, 10.0, OfflineSourceTest.at("2026-12-14T08:30"), GtiLeg.UNKNOWN_TIME),
        OfflineSourceTest.at("2026-12-14T08:30"), GtiLeg.UNKNOWN_TIME);
    final TransitSource.Destination between = new TransitSource.Destination("k", 53.6012, 10.0040, "Home", false);
    routes = OfflineRide.plan(table, OfflineWalks.NONE, ride, board, between, new ArrayList<>(), "en");
    show(routes);
    check(routes.get(routes.size() - 1).getLegs().size() == 1, "by the straight line, getting off at Goal is best");
    final OfflineWalks.Finder wall =
        (a, b, c, d) -> b < 10.003 && d > 10.003 ? new double[] {a, b, a - 0.01, b, c, d} : new double[] {a, b, a,
                                                                                                          d, c, d};
    routes = OfflineRide.plan(table, wall, ride, board, between, new ArrayList<>(), "en");
    show(routes);
    final GtiRoute last = routes.get(routes.size() - 1);
    check(last.getRides().size() == 1 && "Tor".equals(last.getRides().get(0).getToName()) && fits(Arrays.asList(last)),
          "with a wall in the way, staying on to Tor is");
  }
}
