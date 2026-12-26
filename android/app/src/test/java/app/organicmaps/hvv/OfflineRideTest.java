package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Planning on from the vehicle the user is on, without internet, and finding the live times afterwards. */
@RunWith(RobolectricTestRunner.class)
public class OfflineRideTest
{
  static OfflineTimetable table;
  static final double LAT = 53.55;
  static final String KEY =
      "{\"lineKey\":\"HHA-U:U9\",\"serviceId\":7,\"station\":{\"id\":\"Master:1\"},\"time\":\"x\"}";

  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static long at(String clock)
  {
    return OfflineSourceTest.at("2026-12-14T" + clock);
  }

  static GtiLeg.Stop stop(String name, String id, double lon, long arrival)
  {
    return new GtiLeg.Stop(name, id, LAT, lon, arrival, arrival + 20_000);
  }

  /** The U9 of 14:00 from Anton to Caesar as GTI tells it, some seconds late. */
  static GtiLeg u9(String line, int lateSeconds, String tripId)
  {
    final double[] path = {LAT, 10.0, LAT + 0.0004, 9.99, LAT, 9.98, LAT + 0.0004, 9.97, LAT, 9.96};
    return new GtiLeg("TRAIN", line, "Friedrich", "Anton", "Caesar", "Gleis 1", at("14:00"), at("14:04"), lateSeconds,
                      lateSeconds, false, path, 0xFF123456)
        .withStops(Arrays.asList(stop("Berta", "Master:2", 9.98, at("14:02") + lateSeconds * 1000L)))
        .withTrip(tripId, "Master:1", "Master:3");
  }

  static GtiLeg bus(String line, String time, double fromLat, double fromLon, int minutes)
  {
    return new GtiLeg("BUS", line, "Zeppelin", "Caesar", "Zeppelin", null, at(time), at(time) + minutes * 60_000L, 0, 0,
                      false, new double[] {fromLat, fromLon, 53.6, 9.94}, 0);
  }

  static TransitSource.Destination to(double lat, double lon, String name)
  {
    return new TransitSource.Destination("k", lat, lon, name, false);
  }

  static HvvReplan.Board board(GtiLeg ride)
  {
    return new HvvReplan.Board(0, 0, ride.getStops().get(0), ride.getStops().get(0).getArrivalMillis(),
                               ride.getStops().get(0).getDepartureMillis());
  }

  static String show(List<GtiRoute> routes)
  {
    final List<String> lines = new ArrayList<>();
    for (GtiRoute route : routes)
      lines.add(OfflineSourceTest.describe(route));
    return String.join("\n     ", lines);
  }

  @Test
  public void plansOnFromARide() throws Exception
  {
    try (InputStream in = TestFiles.open("ride.bin"))
    {
      table = OfflineTimetable.read(in);
    }
    OfflineSourceTest.table = table;
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(at("14:00")));

    // Finding the ride in the timetable.
    final GtiLeg late = u9("U9", 180, KEY);
    final OfflineRide.Match match = OfflineRide.find(table, view, late);
    check(match != null && match.mBoard == 0 && match.mAlight == 2, "the U9 of 14:00 is found from Anton to Caesar");
    check(match != null && table.departure(view, match.mInstance, 0) == OfflineSource.seconds(view, at("14:00")),
          "it is the trip of 14:00 although it runs late");
    check(OfflineRide.find(table, view, u9("u 9", 0, KEY)) != null, "a line written with a space is the same line");
    check(OfflineRide.find(table, view, u9("U8", 0, KEY)) == null, "another line isn't");
    final GtiLeg off = new GtiLeg("TRAIN", "U9", "Friedrich", "Anton", "Caesar", null, at("14:03"), at("14:07"), 0, 0,
                                  false, new double[] {LAT, 10.0, LAT, 9.96}, 0);
    check(OfflineRide.find(table, view, off) == null, "a U9 that leaves at 14:03 isn't in the timetable");
    final GtiLeg back = new GtiLeg("TRAIN", "U9", "Anton", "Caesar", "Anton", null, at("14:04"), at("14:08"), 0, 0,
                                   false, new double[] {LAT, 9.96, LAT, 10.0}, 0);
    check(OfflineRide.find(table, view, back) == null, "nor does one go back to Anton");

    // Three minutes late, the U9 misses the 5 of 14:07 at Caesar. Staying on to Emil catches the 7 of 14:13.
    final GtiLeg five = bus("5", "14:07", 53.5504, 9.9603, 15);
    List<GtiRoute> routes = OfflineRide.plan(table, OfflineWalks.NONE, late, board(late), to(53.6, 9.94, "Home"),
                                             Arrays.asList(five), "en");
    check(routes.size() == 1, "one connection, and no walk of 5 km: " + routes.size());
    GtiRoute first = routes.get(0);
    final List<GtiLeg> legs = first.getLegs();
    check(legs.size() >= 3 && "U9".equals(legs.get(0).getLine()) && "Emil".equals(legs.get(0).getToName())
              && legs.get(0).getArrivalMillis() == at("14:11"),
          "it stays on to Emil, there at 14:11 with the delay");
    check(KEY.equals(legs.get(0).getTripId()), "the ride keeps the name of its trip");
    check(legs.get(0).getStops().size() == 2 && "Caesar".equals(legs.get(0).getStops().get(0).getName())
              && "Master:3".equals(legs.get(0).getStops().get(0).getId()),
          "it passes Caesar, by GTI's id, and Dora");
    check(
        "7".equals(first.getRides().get(1).getLine()) && first.getRides().get(1).getDepartureMillis() == at("14:13"),
        "then the 7 of 14:13");
    check(first.getEndMillis() == at("14:21"), "there at 14:21: " + OfflineSourceTest.clock(first.getEndMillis()));

    // The trip takes it as staying on.
    final HvvReplan.Choice choice = HvvReplan.pick(late, board(late), routes, Arrays.asList(late, five));
    check(choice != null && choice.mStayOn, "it keeps the user on board");
    final GtiLeg joined = choice.mRoute.getRides().get(0);
    check(joined.getDepartureMillis() == at("14:03") && joined.getArrivalMillis() == at("14:11")
              && "Emil".equals(joined.getToName()) && joined.getStops().size() == 3,
          "the ride runs from Anton to Emil past 3 stops: " + joined.getStops().size());

    // The 7 of 14:13 is cancelled as well.
    final GtiLeg seven = bus("7", "14:13", 53.5503, 9.9203, 8);
    routes = OfflineRide.plan(table, OfflineWalks.NONE, late, board(late), to(53.6, 9.94, "Home"),
                              Arrays.asList(five, seven), "en");
    check(routes.size() == 1 && "7".equals(routes.get(0).getRides().get(1).getLine())
              && routes.get(0).getEndMillis() == at("14:41"),
          "without the 7 of 14:13, the next one gets there at 14:41");

    // On time, the user gets off at Caesar for the 5.
    final GtiLeg onTime = u9("U9", 0, KEY);
    routes = OfflineRide.plan(table, OfflineWalks.NONE, onTime, board(onTime), to(53.6, 9.94, "Home"),
                              new ArrayList<>(), "en");
    // The 7 of 14:13 is there at 14:21, the 5 of 14:07 at 14:22.
    check(routes.get(0).getEndMillis() == at("14:21"), "on time: there at 14:21");

    // A vehicle that the timetable doesn't have goes no further than its source said.
    final GtiLeg unknown = u9("U99", 180, KEY);
    routes = OfflineRide.plan(table, OfflineWalks.NONE, unknown, board(unknown), to(53.6, 9.94, "Home"),
                              Arrays.asList(five), "en");
    check(routes.size() == 1, "an unknown line still finds a connection: " + routes.size());
    // Off the U99 at Berta onto the U9 of 14:10, which stops at Berta at 14:12 and gets to Emil at 14:18.
    check(!routes.isEmpty() && routes.get(0).getEndMillis() <= at("14:42"), "and gets there");

    // A destination within a walk of the U9's last stop.
    routes = OfflineRide.plan(table, OfflineWalks.NONE, late, board(late), to(53.5509, 9.90, "Corner"),
                              new ArrayList<>(), "en");
    final GtiRoute walk = routes.get(routes.size() - 1);
    check(walk.getRides().size() == 1 && "Friedrich".equals(walk.getRides().get(0).getToName())
              && walk.getLegs().size() == 2 && !walk.getLegs().get(1).isRide(),
          "staying on to Friedrich and walking from there");
    final HvvReplan.Choice toCorner = HvvReplan.pick(late, board(late), routes, Arrays.asList(late, five));
    check(toCorner != null && toCorner.mStayOn && toCorner.mRoute.getRides().size() == 1, "which is what gets picked");

    // A stop without a position begins the search where the ride is left.
    final HvvReplan.Board nowhere = new HvvReplan.Board(
        0, 1, new GtiLeg.Stop("Caesar", null, Double.NaN, Double.NaN, at("14:07"), GtiLeg.UNKNOWN_TIME), at("14:07"),
        GtiLeg.UNKNOWN_TIME);
    routes =
        OfflineRide.plan(table, OfflineWalks.NONE, late, nowhere, to(53.6, 9.94, "Home"), Arrays.asList(five), "en");
    check(routes.size() == 1 && routes.get(0).getEndMillis() == at("14:21")
              && routes.get(0).getRides().get(0).getDepartureMillis() == at("14:07"),
          "from Caesar on when its place isn't known");

    // Outside the timetable's days.
    final HvvReplan.Board far =
        new HvvReplan.Board(0, 0, late.getStops().get(0), OfflineSourceTest.at("2027-08-01T14:00"), 0);
    check(OfflineRide.plan(table, OfflineWalks.NONE, late, far, to(53.6, 9.94, "Home"), new ArrayList<>(), "en")
              .isEmpty(),
          "nothing on a day the timetable doesn't cover");

    // The live ride for one from the timetable.
    final GtiLeg planned =
        OfflineSource
            .plan(table, OfflineWalks.NONE, TransitSource.Start.atPoint(LAT, 10.0), to(LAT, 9.96, "Caesar"), 1,
                  new TransitSource.Options(at("13:58"), false, false), new ArrayList<>(), 0, "en")
            .get(0)
            .getRides()
            .get(0);
    check(HvvLiveRides.isFromTimetable(planned) && !HvvLiveRides.isFromTimetable(late), "whose ride it is shows");
    final GtiLeg next = new GtiLeg("TRAIN", "U9", "Friedrich", "Anton", "Caesar", null, at("14:10"), at("14:14"), 0, 0,
                                   false, new double[] {LAT, 10.0, LAT, 9.96}, 0);
    GtiLeg live = HvvLiveRides.pick(
        Arrays.asList(new GtiRoute(Arrays.asList(next), -1), new GtiRoute(Arrays.asList(late), -1)), planned);
    check(live == late, "the live U9 of 14:00 is the one although it runs late");
    check(HvvLiveRides.pick(Arrays.asList(new GtiRoute(Arrays.asList(next), -1)), planned) == null,
          "the one ten minutes later isn't");
    final GtiLeg further = new GtiLeg("TRAIN", "U9", "Friedrich", "Anton", "Emil", null, at("14:00"), at("14:08"), 0, 0,
                                      false, new double[] {LAT, 10.0, LAT, 9.92}, 0);
    check(HvvLiveRides.pick(Arrays.asList(new GtiRoute(Arrays.asList(further), -1)), planned) == null,
          "nor one that is left elsewhere");

    // Following the live one from then on.
    final HvvTrip trip = new HvvTrip(new GtiRoute(Arrays.asList(planned), -1), LAT, 9.96, "Caesar", at("13:59"), true);
    check(trip.setLeg(0, late), "the ride comes with another path once it is found live");
    check(!trip.setLeg(0, late.withStops(late.getStops())), "and with the same path at the next look");

    // The names of stops from two sources.
    final GtiLeg.Stop byTable = new GtiLeg.Stop("Caesar", "o2", LAT, 9.96, at("14:07"), at("14:07"));
    final GtiLeg withIds = joined.withStops(Arrays.asList(stop("Berta", "Master:2", 9.98, at("14:05")),
                                                          stop("Neu", "Master:9", 9.97, at("14:06")),
                                                          stop("Caesar", "Master:3", 9.96, at("14:07"))));
    check(HvvReplan.stopIndex(withIds, new HvvReplan.Board(0, 1, byTable, at("14:07"), at("14:07"))) == 2,
          "a stop of the timetable is found by its name among GTI's");
    check(OfflineSource.isStopId("o12") && !OfflineSource.isStopId("o") && !OfflineSource.isStopId("openov_1")
              && !OfflineSource.isStopId("Master:1"),
          "ids of the timetable's stops are told apart");

    // Transitous finds the end of a ride that was carried on by the timetable by its name.
    final JSONObject leg = new JSONObject();
    leg.put("mode", "SUBWAY");
    leg.put("from", place("Anton", "de:1", "2026-12-14T13:00:00Z"));
    leg.put("intermediateStops", new JSONArray().put(place("Caesar", "de:3", "2026-12-14T13:07:00Z")));
    leg.put("to", place("Emil", "de:5", "2026-12-14T13:11:00Z"));
    final JSONObject answer = new JSONObject().put("legs", new JSONArray().put(leg));
    final GtiLeg carriedOn = joined.withTrip("20261214_14:00_x", "de:1", "o7");
    final GtiLeg fresh = TransitousSource.parseTrip(answer, carriedOn, "en");
    check(fresh != null && fresh.getArrivalMillis() == at("14:11") && fresh.getStops().size() == 1,
          "Transitous finds Emil by its name");
    check(TransitousSource.parseTrip(answer, joined.withTrip("x", "de:1", "de:3"), "en").getArrivalMillis()
              == at("14:07"),
          "and a stop of its own by its id");

    // A vehicle on a track that bends far from the straight line between two stops is no missed ride.
    final double[] stops = {53.55, 10.0, 53.55, 9.90, 53.55, 9.80};
    final GtiLeg regional =
        new GtiLeg("TRAIN", "RB1", "West", "Ost", "West", null, at("14:00"), at("14:12"), 0, 0, false, stops, 0)
            .withStops(Arrays.asList(new GtiLeg.Stop("Mitte", "o1", 53.55, 9.90, at("14:06"), at("14:06"))));
    check(!missed(regional, 53.565, 9.95), "1.7 km off the straight line in the middle of 6.6 km is still the train");
    check(missed(regional, 53.62, 9.95), "7.8 km off is not");
    check(missed(regional, 53.55, 10.03), "nor is 2 km the other way");
    final double[] track = {53.55, 10.0, 53.5501, 9.97, 53.5502, 9.95, 53.5501, 9.92, 53.55, 9.90, 53.55, 9.80};
    final GtiLeg withTrack =
        new GtiLeg("TRAIN", "RB1", "West", "Ost", "West", null, at("14:00"), at("14:12"), 0, 0, false, track, 0)
            .withStops(regional.getStops());
    check(missed(withTrack, 53.565, 9.95), "with its track known, 1.7 km off is a missed ride");
  }

  static JSONObject place(String name, String id, String time) throws Exception
  {
    return new JSONObject()
        .put("name", name)
        .put("stopId", id)
        .put("lat", LAT)
        .put("lon", 9.9)
        .put("arrival", time)
        .put("departure", time)
        .put("scheduledArrival", time)
        .put("scheduledDeparture", time);
  }

  /** Whether positions at one place from two minutes after the departure on end following. */
  static boolean missed(GtiLeg ride, double lat, double lon)
  {
    final HvvTrip trip = new HvvTrip(new GtiRoute(Arrays.asList(ride), -1), 53.55, 9.80, "West", at("13:59"), true);
    for (long t = at("14:00"); t <= at("14:05"); t += 5_000)
    {
      trip.onLocation(lat, lon, 10, t);
      trip.update(t);
      if (trip.isEnded())
        return trip.getEndProblem() == HvvTrip.Problem.MISSED;
    }
    return false;
  }
}
