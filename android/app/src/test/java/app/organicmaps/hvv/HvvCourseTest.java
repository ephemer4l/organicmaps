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

/** GTI's departureCourse for the live times of a followed ride, and keeping a followed connection in a file. */
@RunWith(RobolectricTestRunner.class)
public class HvvCourseTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static long at(String iso)
  {
    return Instant.parse(iso).toEpochMilli();
  }

  static JSONObject station(String name, String id, double lat, double lon) throws Exception
  {
    return new JSONObject()
        .put("name", name)
        .put("id", id)
        .put("type", "STATION")
        .put("coordinate", new JSONObject().put("x", lon).put("y", lat).put("type", "EPSG_4326"));
  }

  static JSONObject element(JSONObject from, JSONObject to, String dep, int depDelay, String arr, int arrDelay)
      throws Exception
  {
    return new JSONObject()
        .put("fromStation", from)
        .put("toStation", to)
        .put("depTime", dep)
        .put("depDelay", depDelay)
        .put("arrTime", arr)
        .put("arrDelay", arrDelay)
        .put("fromPlatform", "Gleis 1");
  }

  @Test
  public void readsAndFollowsTheCourseOfARide() throws Exception
  {
    // The times GTI writes, with and without a colon in the offset.
    check(GtiLeg.parseDateTime("2026-12-10T14:39:00.000+0100") == at("2026-12-10T13:39:00Z"), "GTI's dateTime");
    check(GtiLeg.parseDateTime("2026-12-10T14:39:00+01:00") == at("2026-12-10T13:39:00Z"), "ISO with a colon");
    check(GtiLeg.parseDateTime("2026-07-10T14:39:00.000+0200") == at("2026-07-10T12:39:00Z"), "summer time");
    check(GtiLeg.parseDateTime("2026-12-10T13:39:00Z") == at("2026-12-10T13:39:00Z"), "UTC");
    check(GtiLeg.parseDateTime("2026-12-10T14:39:00") == at("2026-12-10T13:39:00Z"), "no offset is Hamburg time");
    check(GtiLeg.parseDateTime("14:39") == GtiLeg.UNKNOWN_TIME && GtiLeg.parseDateTime(null) == GtiLeg.UNKNOWN_TIME,
          "not a time");
    check("2026-12-10T14:39:00.000+0100".equals(GtiLeg.formatDateTime(at("2026-12-10T13:39:00Z"))),
          "written as GTI writes it: " + GtiLeg.formatDateTime(at("2026-12-10T13:39:00Z")));
    check("2026-07-10T14:39:00.000+0200".equals(GtiLeg.formatDateTime(at("2026-07-10T12:39:00Z"))),
          "written in summer time");

    // getRoute: a ride keeps what departureCourse needs to find it again.
    final JSONObject scheduleElement = new JSONObject(
        "{\"from\":{\"name\":\"Hauptbahnhof Süd\",\"id\":\"Master:10951\",\"type\":\"STATION\","
        + "\"coordinate\":{\"x\":10.007,\"y\":53.552},\"depTime\":{\"date\":\"10.12.2026\",\"time\":\"14:39\"},"
        + "\"depDelay\":120},"
        + "\"to\":{\"name\":\"Kellinghusenstraße\",\"id\":\"Master:20003\",\"type\":\"STATION\","
        + "\"coordinate\":{\"x\":9.99,\"y\":53.588},\"arrTime\":{\"date\":\"10.12.2026\",\"time\":\"14:51\"}},"
        + "\"line\":{\"name\":\"U3\",\"direction\":\"Barmbek\",\"id\":\"HHA-U:U3_HHA-U\","
        + "\"type\":{\"simpleType\":\"TRAIN\"}},\"serviceId\":60848}");
    final GtiLeg ride = GtiLeg.fromJson(scheduleElement);
    check("Master:10951".equals(ride.getFromStopId()) && "Master:20003".equals(ride.getToStopId()), "station ids");
    final JSONObject key = new JSONObject(ride.getTripId());
    check("HHA-U:U3_HHA-U".equals(key.getString("lineKey")), "line key");
    check("2026-12-10T14:39:00.000+0100".equals(key.getString("time")), "timetable time, without the delay");
    check("Barmbek".equals(key.getString("direction")) && key.getInt("serviceId") == 60848, "direction and trip");
    check("Master:10951".equals(key.getJSONObject("station").getString("id"))
              && "STATION".equals(key.getJSONObject("station").getString("type")),
          "boarding station");

    final JSONObject request = GtiClient.courseRequest(key, true);
    check("HHA-U:U3_HHA-U".equals(request.getString("lineKey")) && request.getInt("serviceId") == 60848
              && "ALL".equals(request.getString("segments")) && !request.getBoolean("showPath"),
          "departureCourse request");
    check(!GtiClient.courseRequest(key, false).has("serviceId"), "and without the trip's number");

    final JSONObject walkElement = new JSONObject(scheduleElement.toString());
    walkElement.getJSONObject("line").remove("id");
    check(GtiLeg.fromJson(walkElement).getTripId() == null, "no key without a line key");
    final JSONObject noService = new JSONObject(scheduleElement.toString());
    noService.remove("serviceId");
    check(!new JSONObject(GtiLeg.fromJson(noService).getTripId()).has("serviceId"), "no trip number if GTI gave none");

    // departureCourse: a course from before the boarding station to after the one where the ride is left.
    final JSONObject before = station("Berliner Tor", "Master:10950", 53.553, 10.024);
    final JSONObject from = station("Hauptbahnhof Süd", "Master:10951", 53.552, 10.007);
    final JSONObject b = station("Mönckebergstraße", "Master:10952", 53.551, 9.997);
    final JSONObject c = station("Rathaus", "Master:10953", 53.550, 9.992);
    final JSONObject to = station("Kellinghusenstraße", "Master:20003", 53.588, 9.99);
    final JSONObject after = station("Sierichstraße", "Master:20004", 53.59, 10.0);
    final JSONArray course =
        new JSONArray()
            .put(element(before, from, "2026-12-10T14:37:00.000+0100", 120, "2026-12-10T14:38:00.000+0100", 120))
            .put(element(from, b, "2026-12-10T14:39:00.000+0100", 120, "2026-12-10T14:41:00.000+0100", 150))
            .put(element(b, c, "2026-12-10T14:41:30.000+0100", 150, "2026-12-10T14:43:00.000+0100", 180))
            .put(element(c, to, "2026-12-10T14:43:30.000+0100", 180, "2026-12-10T14:51:00.000+0100", 240))
            .put(element(to, after, "2026-12-10T14:51:30.000+0100", 240, "2026-12-10T14:53:00.000+0100", 240));
    course.getJSONObject(1).put("fromRealtimePlatform", "Gleis 2");
    final JSONObject response = new JSONObject().put("returnCode", "OK").put("courseElements", course);
    final GtiLeg live = GtiClient.parseCourse(response, ride);
    check(live != null, "ride found in the course");
    check(live.getDepartureMillis() == at("2026-12-10T13:41:00Z") && live.getDepartureDelayMinutes() == 2,
          "live departure");
    check(live.getArrivalMillis() == at("2026-12-10T13:55:00Z") && live.getArrivalDelayMinutes() == 4, "live arrival");
    check("Gleis 2".equals(live.getPlatform()), "real-time platform first: " + live.getPlatform());
    final List<GtiLeg.Stop> stops = live.getStops();
    check(stops != null && stops.size() == 2, "two stops on the way");
    check("Mönckebergstraße".equals(stops.get(0).getName()) && "Master:10952".equals(stops.get(0).getId())
              && Math.abs(stops.get(0).getLat() - 53.551) < 1e-9 && Math.abs(stops.get(0).getLon() - 9.997) < 1e-9,
          "first stop and its place");
    check(stops.get(0).getArrivalMillis() == at("2026-12-10T13:43:30Z")
              && stops.get(0).getDepartureMillis() == at("2026-12-10T13:44:00Z"),
          "its arrival and departure, each with its own delay");
    check(stops.get(1).getDepartureMillis() == at("2026-12-10T13:46:30Z"), "second stop leaves");
    check(live.getPath() == ride.getPath() && live.getTripId().equals(ride.getTripId()) && "U3".equals(live.getLine()),
          "the same ride");
    check(!live.isCancelled(), "not cancelled");

    course.getJSONObject(3).put("toCancelled", true);
    check(GtiClient.parseCourse(response, ride).isCancelled(), "cancelled where it is left");
    course.getJSONObject(3).put("toCancelled", false);
    check(!GtiClient.parseCourse(response, ride).isCancelled(), "and not");

    // Found by the name where the ids differ.
    final GtiLeg byName = ride.withTrip(ride.getTripId(), "10951", "20003");
    check(GtiClient.parseCourse(response, byName) != null, "stations found by name");
    final GtiLeg renamed = new GtiLeg("TRAIN", "U3", "Barmbek", "Somewhere", "Kellinghusenstraße", null, 0, 0, 0, 0,
                                      false, ride.getPath(), 0)
                               .withTrip(ride.getTripId(), "Master:1", "Master:2");
    check(GtiClient.parseCourse(response, renamed) == null, "a course that doesn't pass the ride's station");
    // A course that only runs the other way doesn't count.
    final JSONArray reversed =
        new JSONArray()
            .put(element(to, c, "2026-12-10T14:43:30.000+0100", 0, "2026-12-10T14:51:00.000+0100", 0))
            .put(element(c, from, "2026-12-10T14:51:30.000+0100", 0, "2026-12-10T14:53:00.000+0100", 0));
    check(GtiClient.parseCourse(new JSONObject().put("returnCode", "OK").put("courseElements", reversed), ride) == null,
          "the other direction");
    try
    {
      GtiClient.parseCourse(new JSONObject().put("returnCode", "ERROR_COMM").put("errorText", "no"), ride);
      check(false, "an error is thrown");
    }
    catch (GtiException e)
    {
      check(e.getKind() == GtiException.Kind.SERVER, "an error is thrown");
    }

    // The mock's rides are made up: nothing to ask GTI.
    check(new GtiSource(new GtiClient("mock", "x", "en")).refreshRide(ride) == null, "the mock refreshes nothing");
    // A trip of another source.
    check(new GtiClient("mock", "x", "en").getCourse(ride.withTrip("20261205_17:10_u3", null, null)) == null,
          "a trip that is no GTI key");

    // Keeping a followed connection.
    final GtiLeg walk =
        new GtiLeg("FOOTPATH", null, null, "Home", "Hauptbahnhof Süd", null, at("2026-12-10T13:30:00Z"),
                   at("2026-12-10T13:38:00Z"), 0, 0, false, new double[] {53.56, 10.01, 53.552, 10.007}, 0)
            .withWalk("Steintorwall", new double[] {53.553, 10.006}, true);
    final List<GtiLeg> legs = new ArrayList<>(Arrays.asList(walk, live));
    final GtiLeg noPlace =
        new GtiLeg("BUS", "6", "Borgweg", "Kellinghusenstraße", "Borgweg", "B", 0, 0, 30, 0, true, new double[0],
                   0xFF00FF)
            .withStops(Arrays.asList(
                new GtiLeg.Stop(null, null, Double.NaN, Double.NaN, GtiLeg.UNKNOWN_TIME, at("2026-12-10T14:00:00Z"))));
    legs.add(noPlace);
    final GtiRoute route = new GtiRoute(legs, 27);
    final TransitSource.Destination dest =
        new TransitSource.Destination("53.59000,9.99000", 53.59, 9.99, "Stadtpark", false);
    final HvvTripStore.Saved saved = HvvTripStore.fromJson(new JSONObject(
        HvvTripStore.toJson(new HvvTripStore.Saved(route, HvvTour.to(dest), null, "gti", false)).toString()));
    check(saved != null && "gti".equals(saved.mSourceId) && !saved.mMadeUp, "saved and read back");
    check("Stadtpark".equals(saved.mTour.getGoal().mName) && saved.mTour.getGoal().mLat == 53.59
              && "53.59000,9.99000".equals(saved.mTour.getGoal().mKey),
          "destination");
    check(same(route, saved.mRoute), "every leg as it was");
    check(saved.mRoute.getDurationMinutes() == route.getDurationMinutes(), "the same duration");
    final JSONObject old =
        HvvTripStore.toJson(new HvvTripStore.Saved(route, HvvTour.to(dest), null, "gti", true)).put("version", 0);
    check(HvvTripStore.fromJson(old) == null, "an older file is not read");
    check(HvvTripStore
              .fromJson(HvvTripStore.toJson(new HvvTripStore.Saved(route, HvvTour.to(dest), null, "transitous", true)))
              .mMadeUp,
          "made up");

    // Route planning picks the first connection that hasn't left.
    final long now = at("2026-12-10T13:40:00Z");
    final List<HvvPlan> picks = new ArrayList<>();
    for (GtiLeg leg : List.of(leg(now - 5 * 60_000, false), leg(now + 2 * 60_000, true), leg(now + 4 * 60_000, false)))
      picks.add(new HvvPlan(new GtiRoute(List.of(leg), 10), HvvTour.to(dest), TransitSource.transitous()));
    check(HvvConnections.pickFirst(picks, now) == 2, "left and cancelled ones are skipped");
    check(HvvConnections.pickFirst(picks.subList(0, 1), now) == 0, "the first if all have left");
    check(HvvConnections.pickFirst(new ArrayList<>(), now) == -1, "none");
  }

  static GtiLeg leg(long departure, boolean cancelled)
  {
    return new GtiLeg("TRAIN", "U1", "Ohlstedt", "A", "B", null, departure, departure + 600_000, 0, 0, cancelled,
                      new double[] {53.5, 10.0, 53.6, 10.0}, 0);
  }

  static boolean same(GtiRoute a, GtiRoute b) throws Exception
  {
    if (a.getLegs().size() != b.getLegs().size())
      return false;
    for (int i = 0; i < a.getLegs().size(); i++)
    {
      final String x = a.getLegs().get(i).toJson().toString();
      final String y = b.getLegs().get(i).toJson().toString();
      if (!x.equals(y))
      {
        return false;
      }
    }
    return true;
  }
}
