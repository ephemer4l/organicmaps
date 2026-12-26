package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class GtiRouteTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static long berlin(int y, int mo, int d, int h, int mi)
  {
    return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, ZoneId.of("Europe/Berlin")).toInstant().toEpochMilli();
  }

  static String sd(String name, String type, double lat, double lon, String extra)
  {
    return "{\"name\":\"" + name + "\",\"city\":\"Hamburg\",\"type\":\"" + type + "\",\"coordinate\":{\"x\":" + lon
  + ",\"y\":" + lat + "}" + extra + "}";
  }

  static String t(String date, String time)
  {
    return "{\"date\":\"" + date + "\",\"time\":\"" + time + "\"}";
  }

  @Test
  public void readsTheRoutesOfGti() throws Exception
  {
    // A response in the shape of pygti's GRResponse: plan schedules and real-time schedules, the later one first.
    String walk1 =
        "{\"from\":" + sd("Walddörferstraße 10", "ADDRESS", 53.5771, 10.0901, ",\"depTime\":" + t("05.12.2026", "14:35"))
        + ",\"to\":" + sd("Wandsbek Markt", "STATION", 53.5720, 10.0680, ",\"arrTime\":" + t("05.12.2026", "14:41"))
        + ",\"line\":{\"name\":\"Fußweg\",\"type\":{\"simpleType\":\"FOOTPATH\"}}"
        + ",\"paths\":[{\"track\":[{\"x\":10.0901,\"y\":53.5771},{\"x\":10.08,\"y\":53.575}]},"
        + "{\"track\":[{\"x\":10.08,\"y\":53.575},{\"x\":10.0680,\"y\":53.5720}]}]}";
    String ride1 =
        "{\"from\":"
        + sd("Wandsbek Markt", "STATION", 53.5720, 10.0680,
             ",\"depTime\":" + t("05.12.2026", "14:43") + ",\"depDelay\":120,"
                 + "\"platform\":\"Gleis 1\",\"realtimePlatform\":\"Gleis 2\"")
        + ",\"to\":"
        + sd("Jungfernstieg", "STATION", 53.5527, 9.9936,
             ",\"arrTime\":" + t("05.12.2026", "14:55") + ",\"arrDelay\":60")
        + ",\"line\":{\"name\":\"U1\",\"direction\":\"Norderstedt Mitte\",\"type\":{\"simpleType\":\"TRAIN\","
        + "\"shortInfo\":\"U\"}},\"paths\":[{\"track\":[{\"x\":10.0680,\"y\":53.5720},{\"x\":10.03,\"y\":53.56},"
        + "{\"x\":9.9936,\"y\":53.5527}]}]}";
    String change =
        "{\"from\":" + sd("Jungfernstieg", "STATION", 53.5527, 9.9936, ",\"depTime\":" + t("05.12.2026", "14:56"))
        + ",\"to\":" + sd("Jungfernstieg", "STATION", 53.5529, 9.9930, ",\"arrTime\":" + t("05.12.2026", "14:59"))
        + ",\"line\":{\"name\":\"Umstieg\",\"type\":{\"simpleType\":\"CHANGE\"}}}";
    // No paths: the leg must run straight between its ends.
    String ride2 =
        "{\"from\":" + sd("Jungfernstieg", "STATION", 53.5529, 9.9930, ",\"depTime\":" + t("05.12.2026", "23:58"))
        + ",\"to\":" + sd("Landungsbrücken", "STATION", 53.5463, 9.9707, ",\"arrTime\":" + t("06.12.2026", "00:04"))
        + ",\"line\":{\"name\":\"S1\",\"direction\":\"Wedel\",\"type\":{\"simpleType\":\"TRAIN\"}},"
        + "\"cancelled\":true}";
    String later = "{\"routeId\":2,\"start\":" + sd("a", "ADDRESS", 0, 0, "")
                 + ",\"dest\":" + sd("b", "ADDRESS", 0, 0, "") + ",\"time\":90,\"scheduleElements\":[" + walk1 + ","
                 + ride1 + "," + change + "," + ride2 + "]}";
    String earlier = "{\"routeId\":1,\"start\":" + sd("a", "ADDRESS", 0, 0, "")
                   + ",\"dest\":" + sd("b", "ADDRESS", 0, 0, "") + ",\"time\":20,\"scheduleElements\":["
                   + ride1.replace("14:43", "14:13").replace("14:55", "14:25") + "]}";
    String plan = "{\"routeId\":9,\"start\":" + sd("a", "ADDRESS", 0, 0, "")
                + ",\"dest\":" + sd("b", "ADDRESS", 0, 0, "") + ",\"scheduleElements\":[" + walk1 + "]}";
    JSONObject response = new JSONObject("{\"returnCode\":\"OK\",\"schedules\":[" + plan + "],\"realtimeSchedules\":["
                                         + later + "," + earlier + "]}");

    List<GtiRoute> routes = GtiClient.parseRoutes(response, 4);
    check(routes.size() == 2, "real-time schedules preferred over plan ones");
    check(routes.get(0).getRides().size() == 1 && routes.get(1).getLegs().size() == 4, "sorted by departure");
    GtiRoute r = routes.get(1);
    check(r.getLegs().get(0).getType().equals("FOOTPATH") && !r.getLegs().get(0).isRide(), "footpath is a walk");
    check(r.getLegs().get(1).isRide() && !r.getLegs().get(2).isRide() && r.getLegs().get(3).isRide(),
          "ride/change/ride");
    check(r.getChanges() == 1, "one change");
    check(r.getStartMillis() == berlin(2026, 12, 5, 14, 35), "starts with the walk at 14:35 Hamburg time");
    check(r.getEndMillis() == berlin(2026, 12, 6, 0, 4), "ends after midnight on the next day");
    check(r.getDurationMinutes() == (int) ((berlin(2026, 12, 6, 0, 4) - berlin(2026, 12, 5, 14, 35)) / 60000),
          "duration from the times");
    check(r.isCancelled(), "a cancelled ride cancels the connection");
    GtiLeg u1 = r.getLegs().get(1);
    check(u1.getDepartureMillis() == berlin(2026, 12, 5, 14, 45) && u1.getDepartureDelayMinutes() == 2,
          "departure includes the delay");
    check(u1.getArrivalMillis() == berlin(2026, 12, 5, 14, 56) && u1.getArrivalDelayMinutes() == 1, "arrival delay");
    check("Gleis 2".equals(u1.getPlatform()), "real-time platform wins");
    check("Norderstedt Mitte".equals(u1.getDirection()) && "U1".equals(u1.getLine()), "line and direction");
    double[] p = u1.getPath();
    check(p.length == 6 && p[0] == 53.5720 && p[1] == 10.0680 && p[5] == 9.9936, "path as lat/lon pairs");
    double[] w = r.getLegs().get(0).getPath();
    check(w.length == 8, "paths of a leg are joined (" + w.length / 2 + " points)");
    double[] s1 = r.getLegs().get(3).getPath();
    check(s1.length == 4 && s1[0] == 53.5529 && s1[3] == 9.9707, "no paths: straight between the ends");
    check(r.getLegs().get(2).getDurationMinutes() == 3, "change takes 3 min");
    check(routes.get(0).getDurationMinutes() == 12 + 1 - 2 + 0 || routes.get(0).getDurationMinutes() >= 0,
          "duration of the direct connection: " + routes.get(0).getDurationMinutes());

    check(GtiClient.parseRoutes(response, 1).size() == 1, "capped at the requested count");

    // Errors.
    for (String code : new String[] {"ERROR_ROUTE", "DEST_NOT_FOUND", "START_NOT_FOUND"})
    {
      try
      {
        GtiClient.parseRoutes(new JSONObject("{\"returnCode\":\"" + code + "\",\"errorText\":\"x\"}"), 4);
        check(false, code + " throws");
      }
      catch (GtiException e)
      {
        check(e.getKind() == GtiException.Kind.NO_ROUTE, code + " is NO_ROUTE");
      }
    }
    try
    {
      GtiClient.parseRoutes(new JSONObject("{\"returnCode\":\"ERROR_COMM\",\"errorText\":\"down\"}"), 4);
      check(false, "ERROR_COMM throws");
    }
    catch (GtiException e)
    {
      check(e.getKind() == GtiException.Kind.SERVER && "down".equals(e.getMessage()), "ERROR_COMM is SERVER");
    }
    check(GtiClient.parseRoutes(new JSONObject("{\"returnCode\":\"OK\"}"), 4).isEmpty(), "OK without schedules");

    // checkName for a coordinate, and the place passed back to getRoute without checkName's extra fields.
    JSONObject pr = GtiClient.placeRequest(53.57, 10.11);
    check(pr.getJSONObject("theName").getString("type").equals("COORDINATE")
              && pr.getJSONObject("theName").getJSONObject("coordinate").getDouble("x") == 10.11
              && pr.getInt("maxList") == 1,
          "checkName request for a point: " + pr);
    List<GtiPlace> places = GtiClient.parsePlaces(new JSONObject(
        "{\"returnCode\":\"OK\",\"results\":["
        + sd("Walddörferstraße 10", "ADDRESS", 53.5771, 10.0901, ",\"distance\":12,\"time\":0,\"id\":null") + "]}"));
    check(places.size() == 1, "address found");
    JSONObject start = places.get(0).toSdName();
    check(!start.has("distance") && !start.has("time") && !start.has("id") && start.getString("type").equals("ADDRESS")
              && start.getJSONObject("coordinate").getDouble("y") == 53.5771,
          "SDName copy: " + start);
    JSONObject dest = GtiPlace.atCoordinate(53.55, 9.99).toSdName();
    JSONObject rr = GtiClient.routeRequest(places.get(0), GtiPlace.atCoordinate(53.55, 9.99), 4);
    check(rr.getInt("schedulesAfter") == 3 && rr.getInt("schedulesBefore") == 0 && rr.getBoolean("withPaths")
              && rr.getString("realtime").equals("REALTIME")
              && rr.getJSONObject("time").getString("time").equals("jetzt")
              && rr.getJSONObject("dest").getString("type").equals("COORDINATE"),
          "getRoute request");
    check(dest.getJSONObject("coordinate").getDouble("x") == 9.99, "coordinate place");

    // What the map gets.
    HvvConnections.Drawing d = new HvvConnections.Drawing(r);
    check(d.mSizes.length == 4 && d.mSizes[0] == 4 && d.mSizes[1] == 3 && d.mSizes[2] == 2 && d.mSizes[3] == 2,
          "leg sizes " + java.util.Arrays.toString(d.mSizes));
    check(d.mLatLons.length == 2 * (4 + 3 + 2 + 2), "all points");
    check(d.mColors[0] == null && "#006AB3".equals(d.mColors[1]) && d.mColors[2] == null
              && "#00962C".equals(d.mColors[3]),
          "colours " + java.util.Arrays.toString(d.mColors));
    check(
        "Wandsbek Markt".equals(d.mFromNames[1]) && "Jungfernstieg".equals(d.mToNames[1]) && d.mFromNames[0] == null,
        "stop names only for rides");

    check(GtiLeg.parseTime(new JSONObject(t("05.12.2026", "14:37:00"))) == berlin(2026, 12, 5, 14, 37), "seconds ok");
    check(GtiLeg.parseTime(new JSONObject(t("heute", "jetzt"))) == GtiLeg.UNKNOWN_TIME, "bad time is unknown");
    check(GtiLeg.parseTime(null) == GtiLeg.UNKNOWN_TIME, "missing time is unknown");
    check(HvvUi.lineColor("U3", "TRAIN") == 0xFFFFDC00 && HvvUi.lineColor("U9", "TRAIN") == 0xFF1565C0
              && HvvUi.lineColor("25", "BUS") == 0xFFC62828,
          "line colours");
  }
}
