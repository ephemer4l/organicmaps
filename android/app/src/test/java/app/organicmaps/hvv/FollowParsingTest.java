package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.time.Instant;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The parts of the sources that following needs: stops on the way, trips, walks out of stations, exits. */
@RunWith(RobolectricTestRunner.class)
public class FollowParsingTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static String read(String name) throws Exception
  {
    return TestFiles.text(name);
  }

  static long at(String iso)
  {
    return Instant.parse(iso).toEpochMilli();
  }

  static boolean near(double a, double b)
  {
    return Math.abs(a - b) < 1e-6;
  }

  static GtiLeg walk(double[] path, String type)
  {
    return new GtiLeg(type, null, null, "A", "B", null, 0, 60_000, 0, 0, false, path, 0);
  }

  static GtiLeg ride(String type, double[] path)
  {
    return new GtiLeg(type, "U3", "Barmbek", "A", "B", null, 0, 600_000, 0, 0, false, path, 0);
  }

  @Test
  public void readsWhatFollowingNeeds() throws Exception
  {
    // Transitous: stops, trips and walks.
    final List<GtiRoute> routes =
        TransitousSource.parseRoutes(new JSONObject(read("plan_follow.json")), 4, false, "Alsterhaus", "de");
    check(routes.size() == 2, "two connections");
    final GtiRoute first = routes.get(0);
    check(first.getLegs().size() == 3, "walk, ride, walk");
    final GtiLeg u3 = first.getLegs().get(1);
    check("20261205_17:10_u3".equals(u3.getTripId()), "trip id");
    check("s:A".equals(u3.getFromStopId()) && "s:D".equals(u3.getToStopId()), "stop ids");
    final List<GtiLeg.Stop> stops = u3.getStops();
    check(stops != null && stops.size() == 2, "two stops on the way");
    check("Mönckebergstraße".equals(stops.get(0).getName()) && "s:B".equals(stops.get(0).getId()), "first stop");
    check(stops.get(0).getArrivalMillis() == at("2026-12-05T17:13:00Z")
              && stops.get(0).getDepartureMillis() == at("2026-12-05T17:13:30Z"),
          "live times of a stop");
    check(stops.get(1).getArrivalMillis() == at("2026-12-05T17:14:00Z")
              && stops.get(1).getLeaveMillis() == at("2026-12-05T17:14:30Z"),
          "timetable times of a stop without live ones");
    check(near(stops.get(1).getLat(), 53.5505) && stops.get(1).hasPosition(), "stop position");

    final GtiLeg walkIn = first.getLegs().get(0);
    check(walkIn.knowsLevels() && walkIn.getSurfacePoint() == null && walkIn.getStreetName() == null,
          "a walk down into a station comes up nowhere");
    check(walkIn.getStops() == null && walkIn.getTripId() == null, "a walk has no stops and no trip");
    final GtiLeg walkOut = first.getLegs().get(2);
    check(walkOut.knowsLevels(), "the walk out knows its levels");
    final double[] surface = walkOut.getSurfacePoint();
    check(surface != null && near(surface[0], 53.5536) && near(surface[1], 9.9938), "surface point after the stairs");
    check("Neuer Jungfernstieg".equals(walkOut.getStreetName()), "first named street: " + walkOut.getStreetName());

    final GtiRoute second = routes.get(1);
    check(second.getLegs().size() == 4 && "CHANGE".equals(second.getLegs().get(2).getType()), "a change below");
    final GtiLeg below = second.getLegs().get(2);
    check(below.knowsLevels() && below.getSurfacePoint() == null && below.getStreetName() == null,
          "a change between platforms stays below");
    final GtiLeg u2 = second.getLegs().get(3);
    check(u2.getStops() != null && u2.getStops().isEmpty(), "a ride of one stop has an empty list");

    // A walk without levels: no surface point, the first named street.
    final JSONArray flat = new JSONArray("[{\"fromLevel\":0,\"toLevel\":0,\"streetName\":\"\"},{\"fromLevel\":0,"
                                         + "\"toLevel\":0,\"streetName\":\"Ballindamm\"}]");
    final GtiLeg flatWalk =
        TransitousSource.withWalkDetails(walk(new double[] {53.55, 10.0, 53.56, 10.0}, "FOOTPATH"), flat);
    check(
        !flatWalk.knowsLevels() && flatWalk.getSurfacePoint() == null && "Ballindamm".equals(flatWalk.getStreetName()),
        "a walk on the street");

    // Transitous: the live trip.
    final GtiLeg live = TransitousSource.parseTrip(new JSONObject(read("trip_u3.json")), u3, "de");
    check(live != null, "trip found");
    check(live.getDepartureMillis() == at("2026-12-05T17:12:00Z") && live.getDepartureDelayMinutes() == 2,
          "live departure");
    check(live.getArrivalMillis() == at("2026-12-05T17:19:00Z") && live.getArrivalDelayMinutes() == 2, "live arrival");
    check("Gleis 3".equals(live.getPlatform()), "live platform: " + live.getPlatform());
    check(live.getStops() != null && live.getStops().size() == 2, "stops between boarding and leaving");
    check(live.getStops().get(1).getLeaveMillis() == at("2026-12-05T17:16:00Z"), "live time of the last stop");
    check(live.getPath() == u3.getPath() && "20261205_17:10_u3".equals(live.getTripId())
              && "s:D".equals(live.getToStopId()),
          "keeps the path and ids");
    check(!live.isCancelled() && "U3".equals(live.getLine()) && "Barmbek".equals(live.getDirection()), "same ride");

    final JSONObject cancelledTrip = new JSONObject(read("trip_u3.json"));
    cancelledTrip.getJSONArray("legs").getJSONObject(0).put("cancelled", true);
    check(TransitousSource.parseTrip(cancelledTrip, u3, "de").isCancelled(), "cancelled trip");
    final GtiLeg otherPlatform = u3.withTrip(u3.getTripId(), "s:A", "s:nowhere");
    check(TransitousSource.parseTrip(new JSONObject(read("trip_u3.json")), otherPlatform, "de") != null,
          "a stop with another id is found by its name");
    final GtiLeg elsewhere =
        new GtiLeg(u3.getType(), u3.getLine(), u3.getDirection(), u3.getFromName(), "Nirgendwo", null,
                   u3.getDepartureMillis(), u3.getArrivalMillis(), 0, 0, false, u3.getPath(), 0)
            .withTrip(u3.getTripId(), "s:A", "s:nowhere");
    check(TransitousSource.parseTrip(new JSONObject(read("trip_u3.json")), elsewhere, "de") == null,
          "a trip that doesn't call at the stop");
    final GtiLeg byName = u3.withTrip(u3.getTripId(), null, null);
    final GtiLeg named = TransitousSource.parseTrip(new JSONObject(read("trip_u3.json")), byName, "de");
    check(named != null && named.getArrivalMillis() == at("2026-12-05T17:19:00Z"), "stops found by name");

    // GTI: the stops of a ride.
    final JSONObject element = new JSONObject(
        "{\"from\":{\"name\":\"A\",\"depTime\":{\"date\":\"05.12.2026\",\"time\":\"14:39\"}},"
        + "\"to\":{\"name\":\"D\",\"arrTime\":{\"date\":\"05.12.2026\",\"time\":\"14:49\"}},"
        + "\"line\":{\"name\":\"U3\",\"type\":{\"simpleType\":\"TRAIN\"}},"
        + "\"intermediateStops\":[{\"name\":\"B\",\"id\":\"Master:1\",\"coordinate\":{\"x\":10.0,\"y\":53.55},"
        + "\"arrTime\":{\"date\":\"05.12.2026\",\"time\":\"14:42\"},\"arrDelay\":60,"
        + "\"depTime\":{\"date\":\"05.12.2026\",\"time\":\"14:43\"},\"depDelay\":60}]}");
    final GtiLeg gti = GtiLeg.fromJson(element);
    check(gti.getStops() != null && gti.getStops().size() == 1, "GTI stops");
    final GtiLeg.Stop b = gti.getStops().get(0);
    check(
        "B".equals(b.getName()) && "Master:1".equals(b.getId()) && near(b.getLat(), 53.55) && near(b.getLon(), 10.0),
        "GTI stop name and place");
    check(b.getArrivalMillis() == at("2026-12-05T13:43:00Z") && b.getDepartureMillis() == at("2026-12-05T13:44:00Z"),
          "GTI stop times with delay, in Hamburg time");
    element.remove("intermediateStops");
    check(GtiLeg.fromJson(element).getStops() == null, "GTI without stops");

    final JSONObject request =
        GtiClient.routeRequest(GtiPlace.atCoordinate(53.55, 10.0), GtiPlace.atCoordinate(53.56, 10.0), 4);
    check(request.optBoolean("intermediateStops", false), "getRoute asks for the stops");

    // Exits.
    final List<HvvExits.Entrance> entrances =
        HvvExits.parse(new String[] {"Ballindamm", "", "53.55360", "9.99380", "", "A2", "53.55300", "9.99200",
                                     "Neuer Wall", "", "53.55450", "9.99250", "broken", "", "x", "9.9"});
    check(entrances.size() == 3, "three entrances with positions");
    check("A2".equals(entrances.get(1).getLabel()) && entrances.get(0).getLabel().equals("Ballindamm"), "labels");
    check("Ballindamm".equals(HvvExits.pick(entrances, u3, walkOut, null)), "exit by the surface point");
    check(HvvExits.pick(entrances, u3, below, u2) == null, "no exit for a change below");
    check(HvvExits.pick(entrances, u3, walkIn, null) == null, "no exit for a walk down");

    // Without levels: the first entrance along a routed walk.
    final double[] routed = {53.5530, 9.9930, 53.5532, 9.9925, 53.5530, 9.9921, 53.5545, 9.9925, 53.5560, 9.9900};
    check("A2".equals(HvvExits.pick(entrances, ride("TRAIN", routed), walk(routed, "FOOTPATH"), null)),
          "first entrance passed");
    check(HvvExits.pick(entrances, ride("BUS", routed), walk(routed, "FOOTPATH"), null) == null,
          "a bus stops on the street");
    check(HvvExits.pick(entrances, ride("TRAIN", routed), walk(routed, "CHANGE_SAME_PLATFORM"), null) == null,
          "no exit at the same platform");
    final double[] shortChange = {53.5530, 9.9930, 53.5534, 9.9936, 53.5537, 9.9939};
    check(HvvExits.pick(entrances, ride("TRAIN", routed), walk(shortChange, "CHANGE"), ride("TRAIN", routed)) == null,
          "a short change between trains stays in the station");
    check("Ballindamm".equals(
              HvvExits.pick(entrances, ride("TRAIN", routed), walk(shortChange, "CHANGE"), ride("BUS", routed))),
          "a change to a bus leaves the station");
    // A straight walk: the entrance nearest to its line.
    final double[] straight = {53.5530, 9.9930, 53.5570, 9.9930};
    check("Neuer Wall".equals(HvvExits.pick(entrances, ride("TRAIN", routed), walk(straight, "FOOTPATH"), null)),
          "nearest to a straight walk");

    // The mock lists stops when asked.
    final GtiClient mock = new GtiClient("mock", "x", "en");
    final List<GtiRoute> mocked =
        mock.getRoutes(GtiPlace.atCoordinate(53.57, 10.11), GtiPlace.atCoordinate(53.55, 9.99), 4);
    int withStops = 0;
    for (GtiRoute route : mocked)
    {
      for (GtiLeg leg : route.getRides())
      {
        final List<GtiLeg.Stop> calls = leg.getStops();
        if (calls == null)
          continue;
        withStops++;
        long last = leg.getDepartureMillis();
        boolean ordered = true;
        for (GtiLeg.Stop stop : calls)
        {
          ordered &=
              stop.getLeaveMillis() >= last && stop.getLeaveMillis() <= leg.getArrivalMillis() && stop.hasPosition();
          last = stop.getLeaveMillis();
        }
        check(ordered, "mock stops in order for " + leg.getLine() + " (" + calls.size() + ")");
      }
    }
    check(withStops >= 5, "mock rides have stops: " + withStops);
  }
}
