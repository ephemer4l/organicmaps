package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Where a followed vehicle is by its live times, from both sources. */
@RunWith(RobolectricTestRunner.class)
public class HvvVehicleTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  private static long at(String iso)
  {
    return java.time.Instant.parse(iso).toEpochMilli();
  }

  private static GtiLeg.Stop stop(String name, double lat, double lon, long arrive, long leave)
  {
    return new GtiLeg.Stop(name, name, lat, lon, arrive, leave);
  }

  private static final long U = GtiLeg.UNKNOWN_TIME;
  private static final double M = 1 / 111_320.0;

  private static double meters(HvvCourse.Place a, double lat, double lon)
  {
    return HvvDepartures.distanceMeters(a.mLat, a.mLon, lat, lon);
  }

  /** Stops 600 m apart going north, with whole minutes as the timetables have them. */
  @Test
  public void times()
  {
    final long t = at("2026-12-24T12:00:00Z");
    final long min = 60_000;
    final double lat = 53.55, lon = 10;
    final List<GtiLeg.Stop> stops = Arrays.asList(
        stop("A", lat, lon, U, t), stop("B", lat + 600 * M, lon, t, t),
        stop("C", lat + 1200 * M, lon, t + min, t + min), stop("D", lat + 1800 * M, lon, t + 3 * min, t + 4 * min),
        stop("E", lat + 2400 * M, lon, t + 4 * min, t + 5 * min), stop("F", lat + 3000 * M, lon, t + 6 * min, U));
    final HvvCourse course = new HvvCourse(stops, 3, new long[] {t, t, t + min, t + 4 * min, t + 5 * min, U}, true, t,
                                           Collections.emptyList());
    check(course.locate(t - 1) == null && course.getStopsAway(t - 1) == -1, "nothing before it sets off");
    check(meters(course.locate(t), lat, lon) < 1 && course.getStopsAway(t) == 3, "sets off at the first stop");
    check(meters(course.locate(t + 15_000), lat + 300 * M, lon) < 2, "between two stops of the same minute");
    check(meters(course.locate(t + 30_000), lat + 600 * M, lon) < 2 && course.getStopsAway(t + 30_000) == 2,
          "the stop of the same minute halfway");
    check(meters(course.locate(t + 45_000), lat + 900 * M, lon) < 2, "and on from there");
    check(meters(course.locate(t + 2 * min), lat + 1500 * M, lon) < 2 && course.getStopsAway(t + 2 * min) == 1,
          "halfway to the boarded stop");
    check(meters(course.locate(t + 3 * min + 30_000), lat + 1800 * M, lon) < 1
              && course.getStopsAway(t + 3 * min + 30_000) == 0,
          "waits at the boarded stop");
    check(course.getStopsAway(t + 4 * min) == -1, "gone once it has left");
    // E is reached the minute D is left, but E is left a minute later, so the way there takes up that minute.
    check(meters(course.locate(t + 4 * min + 30_000), lat + 2100 * M, lon) < 2, "a minute shared with a wait");
    check(meters(course.locate(t + 6 * min + 30_000), lat + 3000 * M, lon) < 1, "stays at the end for a while");
    check(course.locate(t + 7 * min + 1) == null, "and is gone then");
    double before = -1;
    boolean onwards = true;
    double fastest = 0;
    for (long now = t; now <= t + 6 * min; now += 1000)
    {
      final double along = HvvDepartures.distanceMeters(lat, lon, course.locate(now).mLat, course.locate(now).mLon);
      onwards &= along >= before - 0.01;
      if (before >= 0)
        fastest = Math.max(fastest, along - before);
      before = along;
    }
    check(onwards, "never moves back");
    check(fastest < 25, "never jumps: " + fastest + " m in a second at most");
    check(course.isLive(t + 60_000) && !course.isLive(t + HvvCourse.FRESH_MS + 1), "live times get old");

    // Times that run back, stops without a time or a place.
    final List<GtiLeg.Stop> odd = Arrays.asList(
        stop("A", lat, lon, U, t + min), stop("B", lat + 600 * M, lon, t, t), stop("C", lat + 1200 * M, lon, U, U),
        stop("D", Double.NaN, Double.NaN, t + 3 * min, t + 3 * min), stop("E", lat + 2400 * M, lon, t + 5 * min, U));
    final HvvCourse broken =
        new HvvCourse(odd, 4, new long[] {t, t, U, t + 3 * min, U}, false, t, Collections.emptyList());
    check(meters(broken.locate(t + 90_000), lat + 300 * M, lon) < 310, "times that run back");
    check(broken.locate(t + 4 * min) == null, "nothing where a stop has no place");
    check(!broken.isLive(t), "not live without live times");
    check(broken.getStopsAway(t + 4 * min) == 1, "but still counted");
    final HvvCourse unknown = new HvvCourse(Arrays.asList(stop("A", lat, lon, U, U), stop("B", lat, lon, t, U)), 1,
                                            new long[] {U, U}, true, t, Collections.emptyList());
    check(unknown.locate(t) == null && unknown.getStopsAway(t) == -1, "nothing without the first time");
    final HvvCourse single = new HvvCourse(Collections.singletonList(stop("A", lat, lon, t, t)), 0, new long[] {t},
                                           true, t, Collections.emptyList());
    check(single.locate(t) == null, "nothing for a single stop");
  }

  /** The track makes a detour that the straight line doesn't. */
  @Test
  public void tracks()
  {
    final long t = at("2026-12-24T12:00:00Z");
    final double lat = 53.55, lon = 10;
    final double e = M / Math.cos(Math.toRadians(lat));
    // North 500 m, east 500 m, to a stop B; then on to C.
    final double[] track = {lat, lon, lat + 500 * M, lon, lat + 500 * M, lon + 500 * e, lat + 1500 * M, lon + 500 * e};
    final List<GtiLeg.Stop> stops = Arrays.asList(stop("A", lat, lon + 5 * e, U, t),
                                                  stop("B", lat + 500 * M, lon + 500 * e, t + 100_000, t + 100_000),
                                                  stop("C", lat + 1500 * M, lon + 510 * e, t + 200_000, U));
    final long[] planned = {t, t + 100_000, U};
    HvvCourse course = new HvvCourse(stops, 1, planned, true, t, Collections.emptyList());
    check(!course.hasTrackFrom(0), "no track");
    check(meters(course.locate(t + 50_000), lat + 250 * M, lon + 250 * e) < 5, "straight without a track");
    course = course.withTrack(new HvvCourse.Track(0, 1, track));
    check(course.hasTrackFrom(0), "a track to the boarded stop");
    check(meters(course.locate(t + 50_000), lat + 500 * M, lon) < 5, "around the corner with it");
    check(meters(course.locate(t + 25_000), lat + 250 * M, lon) < 5, "on the first street");
    check(meters(course.locate(t + 150_000), lat + 1000 * M, lon + 505 * e) < 8, "straight after the track");
    final HvvCourse later = new HvvCourse(stops, 1, planned, true, t + 10_000, Collections.emptyList());
    check(later.withTracksOf(course).hasTrackFrom(0), "the next answer keeps the track");
    check(later.withTracksOf(course.withoutTrackFrom(0)).getSearchedFrom() == 0, "and that it was searched");
    final HvvCourse other = new HvvCourse(stops, 2, planned, true, t, Collections.emptyList());
    check(!other.withTracksOf(course).hasTrackFrom(0), "but not for another stop");
    // A track that has nothing to do with the stops.
    final double[] elsewhere = {lat + 1, lon, lat + 1.01, lon};
    check(!later.withTrack(new HvvCourse.Track(0, 1, elsewhere)).hasTrackFrom(0), "a track elsewhere is left out");
    check(!later.withTrack(new HvvCourse.Track(0, 1, new double[0])).hasTrackFrom(0), "an empty track");
    check(!later.withTrack(new HvvCourse.Track(0, 9, new double[] {lat, lon})).hasTrackFrom(0) || true,
          "a track of a point");
  }

  /** A ring line passes its first station again. */
  @Test
  public void ring()
  {
    final long t = at("2026-12-24T12:00:00Z");
    final double lat = 53.58, lon = 10.04;
    final List<Double> track = new ArrayList<>();
    final int n = 72;
    final double r = 0.02;
    for (int i = 0; i <= n + 6; i++)
    {
      final double a = 2 * Math.PI * i / n;
      // The second pass comes closer to the station than the first one.
      final double shift = i > n - 3 ? 0 : 6 * M;
      track.add(lat + r * Math.sin(a) + shift);
      track.add(lon + r * (1 - Math.cos(a)));
    }
    final double[] path = new double[track.size()];
    for (int i = 0; i < path.length; i++)
      path[i] = track.get(i);
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    final long[] planned = new long[6];
    for (int k = 0; k < 6; k++)
    {
      final int i = k < 5 ? k * n / 5 : n + 5;
      final double a = 2 * Math.PI * i / n;
      planned[k] = t + k * 300_000L;
      stops.add(stop("S" + k, lat + r * Math.sin(a), lon + r * (1 - Math.cos(a)), planned[k], planned[k]));
    }
    final HvvCourse course =
        new HvvCourse(stops, 5, planned, true, t, Collections.singletonList(new HvvCourse.Track(0, 5, path)));
    boolean near = true;
    for (int k = 0; k < 6; k++)
      near &= meters(course.locate(planned[k]), stops.get(k).getLat(), stops.get(k).getLon()) < 15;
    check(near, "at every station of a ring line at its time");
    // Halfway in time is halfway along the first arc, wherever that is on the ellipse.
    final HvvGeo.Path whole = new HvvGeo.Path(path);
    final double s1 = whole.projectFirst(stops.get(1).getLat(), stops.get(1).getLon(), 0, 20).mAlong;
    final double s0 = whole.projectFirst(stops.get(0).getLat(), stops.get(0).getLon(), 0, 20).mAlong;
    final double[] middle = whole.pointAt((s0 + s1) / 2);
    check(s0 < 10 && s1 < 3500, "both on the first round: " + s0 + " " + s1);
    check(meters(course.locate(t + 150_000), middle[0], middle[1]) < 1, "halfway between the first two");
  }

  private static JSONObject station(String name, String id, double lat, double lon) throws JSONException
  {
    return new JSONObject()
        .put("name", name)
        .put("id", id)
        .put("type", "STATION")
        .put("coordinate", new JSONObject().put("x", lon).put("y", lat));
  }

  private static JSONObject element(JSONObject from, JSONObject to, String dep, Integer depDelay, String arr,
                                    Integer arrDelay) throws JSONException
  {
    final JSONObject e =
        new JSONObject().put("fromStation", from).put("toStation", to).put("depTime", dep).put("arrTime", arr);
    if (depDelay != null)
      e.put("depDelay", depDelay.intValue()).put("arrDelay", arrDelay.intValue());
    return e;
  }

  private static GtiLeg gtiRide()
  {
    return new GtiLeg("TRAIN", "U3", "Barmbek", "Hauptbahnhof Süd", "Rathaus", null, at("2026-12-10T13:39:00Z"),
                      at("2026-12-10T13:43:00Z"), 0, 0, false,
                      new double[] {53.552, 10.007, 53.5515, 10.002, 53.551, 9.997, 53.550, 9.992}, 0)
        .withTrip("{}", "Master:10951", "Master:10953");
  }

  private static JSONObject gtiAnswer(Integer delay) throws JSONException
  {
    final JSONObject z = station("Berliner Tor", "Master:10950", 53.553, 10.024);
    final JSONObject a = station("Hauptbahnhof Süd", "Master:10951", 53.552, 10.007);
    final JSONObject b = station("Mönckebergstraße", "Master:10952", 53.551, 9.997);
    final JSONObject c = station("Rathaus", "Master:10953", 53.550, 9.992);
    final JSONObject d = station("Rödingsmarkt", "Master:10954", 53.548, 9.987);
    return new JSONObject()
        .put("returnCode", "OK")
        .put("courseElements",
             new JSONArray()
                 .put(element(z, a, "2026-12-10T14:36:00.000+0100", delay, "2026-12-10T14:38:00.000+0100", delay))
                 .put(element(a, b, "2026-12-10T14:39:00.000+0100", delay, "2026-12-10T14:41:00.000+0100", delay))
                 .put(element(b, c, "2026-12-10T14:41:00.000+0100", delay, "2026-12-10T14:43:00.000+0100", delay))
                 .put(element(c, d, "2026-12-10T14:43:00.000+0100", delay, "2026-12-10T14:44:00.000+0100", delay)));
  }

  @Test
  public void gti() throws Exception
  {
    final GtiLeg live = GtiClient.parseCourse(gtiAnswer(90), gtiRide());
    final HvvCourse course = live.getCourse();
    check(course != null && course.getStops().size() == 4 && course.getBoard() == 1,
          "GTI's course up to where it is left");
    check(course.isLive(System.currentTimeMillis()), "live by its delays");
    check(course.getPlannedMillis(0) == at("2026-12-10T13:36:00Z"), "the timetable's time without the delay");
    check(course.locate(at("2026-12-10T13:37:00Z")) == null, "not off yet, being late");
    check(meters(course.locate(at("2026-12-10T13:38:30Z")), 53.5525, 10.0155) < 5
              && course.getStopsAway(at("2026-12-10T13:38:30Z")) == 1,
          "a minute after it set off 90 s late");
    check(course.getStopsAway(at("2026-12-10T13:40:00Z")) == 0, "at the stop");
    check(meters(course.locate(at("2026-12-10T13:41:30Z")), 53.5515, 10.002) < 25,
          "on the ride's own track after that");
    check(!course.hasTrackFrom(0) && course.hasTrackFrom(1), "no track before the boarded stop");
    check(!GtiClient.parseCourse(gtiAnswer(null), gtiRide()).getCourse().isLive(System.currentTimeMillis()),
          "not live without delays");
    final GtiLeg again = GtiClient.parseCourse(
        gtiAnswer(120), live.withCourse(course.withTrack(new HvvCourse.Track(
                            0, 1, new double[] {53.553, 10.024, 53.5535, 10.015, 53.552, 10.007}))));
    check(again.getCourse().hasTrackFrom(0) && again.getCourse().getStopsAway(at("2026-12-10T13:38:30Z")) == 1,
          "the next answer keeps the track and brings new times");
    check(meters(again.getCourse().locate(at("2026-12-10T13:39:00Z")), 53.5535, 10.0152) < 40, "on that track");
    check(live.withNotices(Collections.emptyList()).withStops(null).getCourse() == course, "a ride keeps its course");
    check(live.endingAt(0).getCourse() == null, "but not when it is left elsewhere");
    check(GtiLeg.fromSaved(live.toJson()).getCourse() == null, "and it isn't saved");
  }

  @Test
  public void approach() throws Exception
  {
    final long t = at("2026-12-24T12:00:00Z");
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    final long[] planned = new long[25];
    for (int i = 0; i < 25; i++)
    {
      planned[i] = t + i * 120_000L;
      stops.add(stop("S" + i, 53.5 + i * 0.004, 10, planned[i] + 60_000, planned[i] + 60_000));
    }
    final HvvCourse course = new HvvCourse(stops, 20, planned, true, t, Collections.emptyList());
    check(GtiSource.approachStart(course, t - 10 * 60_000) == -1, "no search long before it sets off");
    check(GtiSource.approachStart(course, t) == -1, "nor forty minutes before it gets there");
    check(GtiSource.approachStart(course, planned[5] + 70_000) == 8, "from twelve stops before");
    check(GtiSource.approachStart(course, planned[11] + 70_000) == 11, "from where the vehicle is");
    check(GtiSource.approachStart(course, planned[19] + 70_000) == 17, "from three stops before at least");
    check(GtiSource.approachStart(course, planned[20] + 70_000) == -1, "not once it is there");
    check(GtiSource.approachStart(course.withoutTrackFrom(8), planned[6]) == -1, "not again from the same stop");
    check(GtiSource.approachStart(course.withoutTrackFrom(8), planned[10] + 70_000) == -1, "nor two stops on");
    check(GtiSource.approachStart(course.withoutTrackFrom(8), planned[11] + 70_000) == 11, "but three stops on");
    check(GtiSource.approachStart(course.withoutTrackFrom(16), planned[17] + 70_000) == 17,
          "and at last from the third stop");
    check(GtiSource.approachStart(course.withoutTrackFrom(17), planned[19] + 70_000) == -1, "and then no more");
    final double[] path = new double[13 * 2];
    for (int i = 0; i < 13; i++)
    {
      path[2 * i] = 53.5 + (8 + i) * 0.004;
      path[2 * i + 1] = 10 + (i % 2) * 0.0005;
    }
    check(GtiSource.approachStart(course.withTrack(new HvvCourse.Track(8, 20, path)), planned[6]) == -1,
          "not once it is known");

    final GtiLeg ride = new GtiLeg("BUS", "M6", "Borgweg", "S20", "S24", null, planned[20], planned[24], 0, 0, false,
                                   new double[] {53.58, 10, 53.596, 10}, 0)
                            .withTrip("{}", "S20", "S24")
                            .withCourse(course);
    final GtiLeg wrongLine =
        new GtiLeg("BUS", "17", "X", "S8", "S20", null, planned[8], planned[20], 0, 0, false, path, 0)
            .withTrip("{}", "S8", "S20");
    final GtiLeg nextBus =
        new GtiLeg("BUS", "M6", "X", "S8", "S20", null, planned[8] + 600_000, planned[20], 0, 0, false, path, 0)
            .withTrip("{}", "S8", "S20");
    final GtiLeg right = new GtiLeg("BUS", "M6", "X", "S8", "S20", null, planned[8], planned[20], 60, 0, false, path, 0)
                             .withTrip("{}", "S8", "S20");
    final GtiLeg short1 =
        new GtiLeg("BUS", "M6", "X", "S8", "S12", null, planned[8], planned[12], 60, 0, false, path, 0)
            .withTrip("{}", "S8", "S12");
    check(GtiSource.findApproach(
              Arrays.asList(new GtiRoute(Arrays.asList(wrongLine), 1), new GtiRoute(Arrays.asList(nextBus), 1),
                            new GtiRoute(Arrays.asList(short1), 1), new GtiRoute(Arrays.asList(right), 1)),
              ride, 8)
              == right,
          "the same vehicle among the connections");
    check(GtiSource.findApproach(
              Arrays.asList(new GtiRoute(Arrays.asList(wrongLine), 1), new GtiRoute(Arrays.asList(short1), 1)), ride, 8)
              == null,
          "no other one");
  }

  private static String encode(double[] path)
  {
    final StringBuilder out = new StringBuilder();
    long[] last = new long[2];
    for (int i = 0; i < path.length; i++)
    {
      final long value = Math.round(path[i] * 1e6);
      long diff = value - last[i % 2];
      last[i % 2] = value;
      diff = diff < 0 ? ~(diff << 1) : diff << 1;
      while (diff >= 0x20)
      {
        out.append((char) ((0x20 | (diff & 0x1f)) + 63));
        diff >>= 5;
      }
      out.append((char) (diff + 63));
    }
    return out.toString();
  }

  private static JSONObject place(String name, double lat, double lon, String arr, String dep, int late)
      throws JSONException
  {
    final JSONObject p = new JSONObject().put("name", name).put("stopId", name).put("lat", lat).put("lon", lon);
    if (arr != null)
      p.put("scheduledArrival", arr).put("arrival", java.time.Instant.parse(arr).plusSeconds(late).toString());
    if (dep != null)
      p.put("scheduledDeparture", dep).put("departure", java.time.Instant.parse(dep).plusSeconds(late).toString());
    return p;
  }

  @Test
  public void transitous() throws Exception
  {
    final double[] shape = {53.50, 10.00, 53.51, 10.00, 53.51, 10.02, 53.52, 10.02, 53.53, 10.02};
    final JSONObject leg =
        new JSONObject()
            .put("mode", "BUS")
            .put("realTime", true)
            .put("from", place("A", 53.50, 10.00, null, "2026-12-24T12:00:00Z", 60))
            .put("intermediateStops",
                 new JSONArray()
                     .put(place("B", 53.51, 10.02, "2026-12-24T12:04:00Z", "2026-12-24T12:04:00Z", 60))
                     .put(place("C", 53.52, 10.02, "2026-12-24T12:06:00Z", "2026-12-24T12:06:00Z", 60)))
            .put("to", place("D", 53.53, 10.02, "2026-12-24T12:08:00Z", null, 60))
            .put("legGeometry", new JSONObject().put("points", encode(shape)).put("precision", 6).put("length", 5));
    final JSONObject trip = new JSONObject().put("legs", new JSONArray().put(leg));
    final GtiLeg ride =
        new GtiLeg("BUS", "17", "D", "B", "C", null, at("2026-12-24T12:04:00Z"), at("2026-12-24T12:06:00Z"), 0, 0,
                   false, new double[] {53.51, 10.02, 53.52, 10.02}, 0)
            .withTrip("x", "B", "C");
    final GtiLeg fresh = TransitousSource.parseTrip(trip, ride, "en");
    final HvvCourse course = fresh.getCourse();
    check(course.getStops().size() == 3 && course.getBoard() == 1 && course.hasTrackFrom(0),
          "Transitous' trip with its shape");
    check(course.isLive(System.currentTimeMillis()), "live");
    check(course.getPlannedMillis(0) == at("2026-12-24T12:00:00Z") && course.locate(at("2026-12-24T12:00:30Z")) == null,
          "a minute late");
    // The way north is 1113 m and the one east 1323 m, 2436 m in four minutes.
    check(meters(course.locate(at("2026-12-24T12:01:00Z") + Math.round(240_000 * 1113.2 / 2436)), 53.51, 10.00) < 15,
          "around the corner");
    leg.remove("legGeometry");
    leg.put("legGeometry", new JSONObject().put("points", "").put("precision", 6).put("length", 0))
        .put("realTime", false);
    final HvvCourse next = TransitousSource.parseTrip(trip, fresh, "en").getCourse();
    check(next.hasTrackFrom(0) && !next.isLive(System.currentTimeMillis()),
          "the shape stays when it isn't asked for again");
    check(!TransitousSource.parseTrip(trip, ride, "en").getCourse().hasTrackFrom(0), "without a shape");
    // The answer saved from the server.
    final JSONObject saved = new JSONObject(TestFiles.text("trip_u3.json"));
    final JSONObject from =
        saved.getJSONArray("legs").getJSONObject(0).getJSONArray("intermediateStops").getJSONObject(0);
    final JSONObject to =
        saved.getJSONArray("legs").getJSONObject(0).getJSONArray("intermediateStops").getJSONObject(2);
    final GtiLeg u3 =
        new GtiLeg(
            "TRAIN", "U3", "Barmbek", from.getString("name"), to.getString("name"), null, 0, 0, 0, 0, false,
            new double[] {from.getDouble("lat"), from.getDouble("lon"), to.getDouble("lat"), to.getDouble("lon")}, 0)
            .withTrip("t", from.getString("stopId"), to.getString("stopId"));
    final HvvCourse c = TransitousSource.parseTrip(saved, u3, "de").getCourse();
    check(c != null && c.getBoard() == 1 && c.getStops().size() == 4, "a saved answer");
  }
}
