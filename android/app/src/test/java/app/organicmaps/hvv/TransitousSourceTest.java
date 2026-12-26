package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class TransitousSourceTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static String read(String name) throws Exception
  {
    return TestFiles.text(name);
  }

  static boolean near(double a, double b)
  {
    return Math.abs(a - b) < 1e-9;
  }

  static String types(GtiRoute r)
  {
    List<String> t = new ArrayList<>();
    for (GtiLeg l : r.getLegs())
      t.add(l.isRide() ? l.getLine() + "/" + l.getType() : l.getType());
    return t.toString();
  }

  static long at(String iso)
  {
    return Instant.parse(iso).toEpochMilli();
  }

  @Test
  public void readsTheAnswersOfTransitous() throws Exception
  {
    double[] g = app.organicmaps.cities.Shape.ofPolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5);
    check(g.length == 6 && near(g[0], 38.5) && near(g[1], -120.2) && near(g[2], 40.7) && near(g[3], -120.95)
              && near(g[4], 43.252) && near(g[5], -126.453),
          "Google's polyline example decodes");
    double[] u1 = app.organicmaps.cities.Shape.ofPolyline("_ywdeB_aoeR~uJn|k@~uJnyo@fgM~pr@", 6);
    check(u1.length == 8 && near(u1[0], 53.572) && near(u1[1], 10.068) && near(u1[6], 53.5527) && near(u1[7], 9.9936),
          "precision 6 decodes: " + Arrays.toString(u1));
    check(app.organicmaps.cities.Shape.ofPolyline("_p~iF~ps|U_ul", 5).length == 2,
          "a broken polyline keeps what it has");
    check(app.organicmaps.cities.Shape.ofPolyline("", 6).length == 0, "an empty polyline is empty");

    List<GtiStation> stops = TransitousSource.parseStops(new JSONArray(read("stops.json")), 53.5527, 10.0066);
    check(stops.size() == 3, "addresses are left out of the stops");
    GtiStation hbf = HvvDepartures.pickStation(stops, "Hauptbahnhof Süd");
    check(hbf != null && hbf.getId().equals("de:hbf-sued") && hbf.getDistanceMeters() < 50,
          "Hauptbahnhof Süd picked, " + (hbf == null ? -1 : hbf.getDistanceMeters()) + " m away");
    GtiStation nord = HvvDepartures.pickStation(stops, "Hauptbahnhof Nord");
    // Nord lies about 200 m further away, more than the 150 m a matching name makes up for.
    check(nord != null && nord.getId().equals("de:hbf-sued"),
          "a matching name wins only against a slightly nearer stop");

    long now = at("2026-12-05T17:00:30Z");
    List<GtiDeparture> deps = TransitousSource.parseDepartures(new JSONObject(read("stoptimes.json")), now, 120, "de");
    StringBuilder board = new StringBuilder();
    for (GtiDeparture d : deps)
      board.append(d.getLine())
          .append(d.isCancelled() ? "x" : "")
          .append(" in ")
          .append(d.getExpectedMinutes())
          .append(" (+")
          .append(d.getDelayMinutes())
          .append(") ")
          .append(d.getPlatform())
          .append(" | ");
    check(deps.size() == 3, "gone and far-off departures are left out");
    GtiDeparture u1d = deps.get(0);
    check(u1d.getLine().equals("U1") && u1d.getDelayMinutes() == 4 && u1d.getExpectedMinutes() == 2
              && "Gleis 1".equals(u1d.getPlatform()) && u1d.getColor() == 0xFF0072BC
              && "Ohlstedt".equals(u1d.getDirection()),
          "late U1 still to come, with its colour");
    GtiDeparture bus = deps.get(1);
    check(bus.getLine().equals("6") && bus.getDelayMinutes() == 0 && bus.getExpectedMinutes() == 3
              && "Pos. C".equals(bus.getPlatform()) && "BUS".equals(bus.getSimpleType()),
          "bus without real-time data");
    check(deps.get(2).isCancelled() && "TRAIN".equals(deps.get(2).getSimpleType()), "cancelled trip");
    List<GtiDeparture> en = TransitousSource.parseDepartures(new JSONObject(read("stoptimes.json")), now, 120, "en");
    check("Platform 1".equals(en.get(0).getPlatform()), "English platform word");

    List<GtiRoute> routes =
        TransitousSource.parseRoutes(new JSONObject(read("plan.json")), 4, false, "Rathausmarkt", "de");
    check(routes.size() == 2, "two connections, the slow walk left out");
    check(types(routes.get(0)).equals("[FOOTPATH, S1/TRAIN]") && routes.get(0).isCancelled(),
          "first leaves first and is cancelled: " + types(routes.get(0)));
    GtiRoute r = routes.get(1);
    check(types(r).equals("[FOOTPATH, U1/TRAIN, CHANGE, 5/BUS]"), "walk, U1, change, bus: " + types(r));
    check(r.getStartMillis() == at("2026-12-05T17:05:00Z") && r.getEndMillis() == at("2026-12-05T17:38:00Z")
              && r.getDurationMinutes() == 33 && r.getChanges() == 1,
          "times, duration and changes");
    GtiLeg ride = r.getLegs().get(1);
    check(ride.getDepartureMillis() == at("2026-12-05T17:17:00Z") && ride.getDepartureDelayMinutes() == 1
              && ride.getArrivalDelayMinutes() == 1,
          "U1 one minute late");
    check("Gleis 2".equals(ride.getPlatform()) && "Norderstedt Mitte".equals(ride.getDirection())
              && "Wandsbek Markt".equals(ride.getFromName()) && "Jungfernstieg".equals(ride.getToName()),
          "U1 details");
    check(ride.getColor() == 0xFF0072BC && r.getLegs().get(3).getColor() == 0xFFE2001A, "GTFS colours kept");
    check(ride.getPath().length == 8 && near(ride.getPath()[2], 53.566), "U1 follows its geometry");
    check(r.getLegs().get(0).getPath().length == 8, "the walk follows its geometry");
    check("Pos. C".equals(r.getLegs().get(3).getPlatform()), "bus position from the timetable");
    double[] s1 = routes.get(0).getLegs().get(1).getPath();
    check(s1.length == 4 && near(s1[0], 53.572) && near(s1[3], 10.0068), "no geometry: straight between the ends");
    check("Rathausmarkt".equals(r.getLegs().get(3).getToName()), "a ride keeps its own stop name");

    HvvConnections.Drawing d = new HvvConnections.Drawing(r);
    check(Arrays.toString(d.mColors).equals("[null, #0072BC, null, #E2001A]"),
          "map colours " + Arrays.toString(d.mColors));

    List<GtiRoute> close =
        TransitousSource.parseRoutes(new JSONObject(read("plan_close.json")), 4, false, "Kiosk", "de");
    check(close.size() == 1 && close.get(0).getRides().isEmpty()
              && "Kiosk".equals(close.get(0).getLegs().get(0).getToName()),
          "nobody takes longer than on foot, and the walk ends at the place's name");
    List<GtiRoute> capped =
        TransitousSource.parseRoutes(new JSONObject(read("plan.json")), 1, false, "Rathausmarkt", "de");
    check(capped.size() == 1 && !capped.get(0).isCancelled(), "the cap keeps the one that runs");
    check(TransitousSource.parseRoutes(new JSONObject(read("plan_none.json")), 4, false, "x", "de").isEmpty(),
          "no connection");

    check(TransitousSource.parseColor("0072BC") == 0xFF0072BC && TransitousSource.parseColor("#e2001a") == 0xFFE2001A
              && TransitousSource.parseColor("bad") == 0 && TransitousSource.parseColor(null) == 0,
          "colour parsing");
    check(TransitousSource.parseTime("2026-12-05T18:00:00+01:00") == at("2026-12-05T17:00:00Z")
              && TransitousSource.parseTime("2026-12-05T17:00:00.000Z") == at("2026-12-05T17:00:00Z")
              && TransitousSource.parseTime("soon") == GtiLeg.UNKNOWN_TIME,
          "time parsing");
    check(TransitousSource.simpleType("SUBWAY").equals("TRAIN") && TransitousSource.simpleType("FERRY").equals("SHIP")
              && TransitousSource.simpleType("COACH").equals("BUS")
              && TransitousSource.simpleType("REGIONAL_RAIL").equals("TRAIN"),
          "modes become GTI's types");

    // The station cache keeps the sources apart.
    final int[] calls = {0};
    TransitSource fake = new TransitSource() {
      public String getId()
      {
        return "fake";
      }
      public GtiStation findStation(double lat, double lon, String name)
      {
        calls[0]++;
        return hbf;
      }
      public List<GtiDeparture> getDepartures(GtiStation s, int m, int l)
      {
        return new ArrayList<>();
      }
      public List<GtiRoute> getRoutes(Start f, Destination t, int c, Options o)
      {
        return new ArrayList<>();
      }
      public GtiLeg refreshRide(GtiLeg ride)
      {
        return null;
      }
      public long getRefreshIntervalMs()
      {
        return 0;
      }
      public String getCreditName()
      {
        return "x";
      }
      public String getCreditUrl()
      {
        return "x";
      }
    };
    HvvDepartures.findStation(fake, "k", 1, 2, "n");
    HvvDepartures.findStation(fake, "k", 1, 2, "n");
    check(calls[0] == 1, "a stop is looked up once per source");
  }
}
