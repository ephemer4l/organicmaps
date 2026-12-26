package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Connections outside the HVV area: which source plans them, the search options, and long-distance trains. */
@RunWith(RobolectricTestRunner.class)
public class GermanyTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static void area(boolean expected, String place, double lat, double lon)
  {
    final boolean got = HvvDepartures.isInArea(lat, lon);
    check(got == expected, place + (expected ? " is" : " is not") + " in the HVV area");
  }

  /** A source that answers with fixed routes or an error, and remembers where it was asked from. */
  static final class Fake implements TransitSource
  {
    final String mId;
    final List<GtiRoute> mRoutes;
    final GtiException mError;
    Start mAskedFrom;

    Fake(String id, List<GtiRoute> routes, GtiException error)
    {
      mId = id;
      mRoutes = routes;
      mError = error;
    }

    public String getId()
    {
      return mId;
    }
    public GtiStation findStation(double lat, double lon, String name)
    {
      return null;
    }
    public List<GtiDeparture> getDepartures(GtiStation s, int m, int l)
    {
      return new ArrayList<>();
    }
    public List<GtiRoute> getRoutes(Start from, Destination to, int count, Options options) throws GtiException
    {
      mAskedFrom = from;
      if (mError != null)
        throw mError;
      return mRoutes;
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
      return mId;
    }
    public String getCreditUrl()
    {
      return mId;
    }
  }

  @Test
  public void plansOutsideOfHamburg() throws Exception
  {
    area(true, "Hamburg Hbf", 53.5530, 10.0069);
    area(true, "Blankenese", 53.5650, 9.8040);
    area(true, "Norderstedt", 53.7060, 9.9960);
    area(true, "Bad Segeberg", 53.9360, 10.3090);
    area(true, "Elmshorn", 53.7530, 9.6530);
    area(true, "Itzehoe", 53.9250, 9.5160);
    area(true, "Bad Oldesloe", 53.8110, 10.3790);
    area(true, "Ratzeburg", 53.6990, 10.7570);
    area(true, "Lüneburg", 53.2490, 10.4070);
    area(true, "Buchholz", 53.3270, 9.8790);
    area(true, "Stade", 53.6010, 9.4760);
    area(true, "Drochtersen", 53.7090, 9.3830);
    area(false, "Lübeck", 53.8660, 10.6870);
    area(false, "Bremen", 53.0790, 8.8020);
    area(false, "Bremerhaven", 53.5400, 8.5800);
    area(false, "Cuxhaven", 53.8710, 8.6940);
    area(false, "Neumünster", 54.0730, 9.9840);
    area(false, "Kiel", 54.3230, 10.1230);
    area(false, "Brunsbüttel", 53.8960, 9.1390);
    area(false, "Rotenburg (Wümme)", 53.1110, 9.4060);
    area(false, "Uelzen", 52.9650, 10.5590);
    area(false, "Schwerin", 53.6350, 11.4010);
    area(false, "Berlin", 52.5250, 13.3690);
    area(false, "München", 48.1400, 11.5600);

    // Long-distance trains go by their number, other lines by their name.
    final JSONObject ice = new JSONObject()
                               .put("mode", "HIGHSPEED_RAIL")
                               .put("routeShortName", "28")
                               .put("displayName", "ICE 1003")
                               .put("tripShortName", "ICE 1003");
    check("ICE 1003".equals(TransitousSource.lineName(ice)), "an ICE by its number");
    final JSONObject ic =
        new JSONObject().put("mode", "LONG_DISTANCE").put("routeShortName", "20").put("tripShortName", "ECE 7");
    check("ECE 7".equals(TransitousSource.lineName(ic)), "a EuroCity Express by its number without a display name");
    final JSONObject re =
        new JSONObject().put("mode", "REGIONAL_RAIL").put("routeShortName", "RE8").put("displayName", "RE8 (21234)");
    check("RE8".equals(TransitousSource.lineName(re)), "a regional train by its line");
    final JSONObject u3 = new JSONObject().put("mode", "SUBWAY").put("routeShortName", "U3").put("displayName", "U3");
    check("U3".equals(TransitousSource.lineName(u3)), "the U3 as before");

    // A plan answer with an ICE in it.
    final JSONObject plan = new JSONObject(
        "{\"itineraries\":[{\"duration\":7200,\"legs\":["
        + "{\"mode\":\"HIGHSPEED_RAIL\",\"routeShortName\":\"28\",\"displayName\":\"ICE 1003\",\"headsign\":\"München "
        + "Hbf\","
        + "\"tripId\":\"20261211_ICE1003\",\"scheduledStartTime\":\"2026-12-11T12:01:00Z\","
        + "\"startTime\":\"2026-12-11T12:06:00Z\",\"scheduledEndTime\":\"2026-12-11T13:20:00Z\","
        + "\"endTime\":\"2026-12-11T13:24:00Z\",\"realTime\":true,"
        + "\"from\":{\"name\":\"Hamburg "
        + "Hbf\",\"stopId\":\"de:02000:10950\",\"lat\":53.553,\"lon\":10.007,\"track\":\"7\"},"
        + "\"to\":{\"name\":\"Hannover Hbf\",\"stopId\":\"de:03241:31\",\"lat\":52.377,\"lon\":9.742},"
        + "\"intermediateStops\":[{\"name\":\"Hamburg-Harburg\",\"stopId\":\"de:02000:80953\",\"lat\":53.456,"
        + "\"lon\":9.991,\"scheduledArrival\":\"2026-12-11T12:13:00Z\",\"arrival\":\"2026-12-11T12:18:00Z\","
        + "\"scheduledDeparture\":\"2026-12-11T12:15:00Z\",\"departure\":\"2026-12-11T12:20:00Z\"}]}"
        + "]}]}");
    final List<GtiRoute> routes = TransitousSource.parseRoutes(plan, 4, false, "Hannover", "en");
    final GtiLeg leg = routes.get(0).getLegs().get(0);
    check("ICE 1003".equals(leg.getLine()) && "TRAIN".equals(leg.getType()) && "Platform 7".equals(leg.getPlatform())
              && leg.getDepartureDelayMinutes() == 5 && "20261211_ICE1003".equals(leg.getTripId())
              && leg.getStops().size() == 1,
          "the ICE leg: " + leg.getLine() + ", " + leg.getPlatform() + ", +" + leg.getDepartureDelayMinutes());

    // The plan request.
    final TransitSource.Destination munich =
        new TransitSource.Destination("48.14000,11.56000", 48.14, 11.56, "München", false);
    String query =
        TransitousSource.planQuery(TransitSource.Start.atPoint(53.553, 10.007), munich, 4, TransitSource.Options.NOW);
    check(query.equals("v6/plan?fromPlace=53.553000,10.007000&toPlace=48.140000,11.560000&numItineraries=8"
                       + "&detailedTransfers=true&useRoutedTransfers=true"),
          "leaving now from a point, with more connections than needed to pick from: " + query);
    query = TransitousSource.walkQuery(TransitSource.Start.atPoint(53.553, 10.007), munich);
    check(query.equals("&maxPreTransitTime=1250&maxPostTransitTime=1250"), "1.5 km on foot: " + query);
    query = TransitousSource.walkQuery(TransitSource.Start.atPoint(48.15, 11.56), munich);
    check(query.endsWith("&maxPostTransitTime=1250&maxDirectTime=3600"), "or an hour all the way: " + query);
    final long at = Instant.parse("2026-12-12T08:30:00Z").toEpochMilli() + 456;
    query = TransitousSource.planQuery(TransitSource.Start.atPoint(53.553, 10.007), munich, 4,
                                       new TransitSource.Options(at, true, true));
    check(query.endsWith("&time=2026-12-12T08%3A30%3A00Z&arriveBy=true"
                         + "&transitModes=TRAM,SUBWAY,FERRY,BUS,REGIONAL_RAIL,SUBURBAN,FUNICULAR,AERIAL_LIFT,OTHER"),
          "arriving by a time on the Deutschlandticket: " + query);
    final GtiLeg.Stop harburg = new GtiLeg.Stop("Hamburg-Harburg", "de-DELFI_de:02000:80953", 53.456, 9.991, 0, 0);
    query = TransitousSource.planQuery(TransitSource.Start.atStop(harburg), munich, 4,
                                       new TransitSource.Options(at, false, false));
    check(query.startsWith("v6/plan?fromPlace=de-DELFI_de%3A02000%3A80953&")
              && query.endsWith("&time=2026-12-12T08%3A30%3A00Z"),
          "from a stop at a time: " + query);
    check(!new TransitSource.Options(0, true, false).mArriveBy, "arriving by now is leaving now");
    final TransitSource.Options moved = new TransitSource.Options(at, true, true).leavingAt(at + 60_000);
    check(moved.mTimeMillis == at + 60_000 && !moved.mArriveBy && moved.mRegionalOnly,
          "leaving at another time keeps the choice of trains");

    // GTI's request for a time.
    final GtiPlace from = GtiPlace.atCoordinate(53.55, 10.0);
    final GtiPlace to = GtiPlace.atCoordinate(53.6, 10.0);
    JSONObject request = GtiClient.routeRequest(from, to, 4, new TransitSource.Options(at, true, false));
    check(!request.getBoolean("timeIsDeparture") && request.getInt("schedulesBefore") == 3
              && request.getInt("schedulesAfter") == 0
              && "12.12.2026".equals(request.getJSONObject("time").getString("date"))
              && "09:30".equals(request.getJSONObject("time").getString("time")),
          "GTI arriving by 9:30 on Saturday: " + request.getJSONObject("time") + ", before "
              + request.getInt("schedulesBefore"));
    request = GtiClient.routeRequest(from, to, 4);
    check(request.getBoolean("timeIsDeparture") && request.getInt("schedulesBefore") == 0
              && request.getInt("schedulesAfter") == 3
              && "jetzt".equals(request.getJSONObject("time").getString("time")),
          "GTI leaving now as before");
    final GtiStation station = new GtiStation("Master:10950", "Hauptbahnhof", null, null, 53.553, 10.007, 0);
    final JSONObject sdName = GtiPlace.fromStation(station).toSdName();
    check("STATION".equals(sdName.getString("type")) && "Master:10950".equals(sdName.getString("id")),
          "a stop of a GTI ride goes to GTI as its station");

    // GTI finds nothing outside its area, and Transitous is asked from where the stop lies.
    final GtiRoute found = new GtiRoute(Arrays.asList(HvvTripTest.u1()), -1);
    final Fake gti = new Fake("gti", null, new GtiException(GtiException.Kind.NO_ROUTE, "ERROR_ROUTE"));
    final Fake transitous = new Fake("transitous", Arrays.asList(found), null);
    HvvConnections.Found result = HvvConnections.find(
        gti, transitous, TransitSource.Start.atStop(new GtiLeg.Stop("Hbf", "Master:1", 53.5, 10.0, 0, 0)), munich,
        TransitSource.Options.NOW);
    check(result.mSource == transitous && result.mRoutes != null && result.mRoutes.size() == 1 && result.mError == null,
          "no connection from GTI: Transitous answers");
    check(transitous.mAskedFrom.mStopId == null && transitous.mAskedFrom.mLat == 53.5,
          "Transitous gets the point, not GTI's stop");
    final Fake empty = new Fake("gti", new ArrayList<>(), null);
    result = HvvConnections.find(empty, transitous, TransitSource.Start.atPoint(53.5, 10.0), munich,
                                 TransitSource.Options.NOW);
    check(result.mSource == transitous, "an empty answer from GTI counts as nothing found");
    final Fake down = new Fake("gti", null, new GtiException(GtiException.Kind.NETWORK, "down"));
    result = HvvConnections.find(down, transitous, TransitSource.Start.atPoint(53.5, 10.0), munich,
                                 TransitSource.Options.NOW);
    check(result.mSource == down && result.mError != null && result.mError.getKind() == GtiException.Kind.NETWORK,
          "a network error is shown as it is, not hidden by asking elsewhere");
    final Fake refused = new Fake("gti", null, new GtiException(GtiException.Kind.AUTH, "HTTP 401"));
    result = HvvConnections.find(refused, transitous, TransitSource.Start.atPoint(53.5, 10.0), munich,
                                 TransitSource.Options.NOW);
    check(result.mSource == refused && result.mError.getKind() == GtiException.Kind.AUTH,
          "a rejected login is shown, so that it can be fixed");
    final Fake broken = new Fake("gti", null, new GtiException(GtiException.Kind.SERVER, "ERROR_COMM"));
    result = HvvConnections.find(broken, transitous, TransitSource.Start.atPoint(53.5, 10.0), munich,
                                 TransitSource.Options.NOW);
    check(result.mSource == transitous && result.mRoutes.size() == 1, "an error on GTI's side: Transitous answers");
    final Fake gtiOk = new Fake("gti", Arrays.asList(found), null);
    result = HvvConnections.find(gtiOk, transitous, TransitSource.Start.atPoint(53.5, 10.0), munich,
                                 TransitSource.Options.NOW);
    check(result.mSource == gtiOk, "GTI's own answer stays");
    result = HvvConnections.find(transitous, null, TransitSource.Start.atPoint(53.5, 10.0), munich,
                                 TransitSource.Options.NOW);
    check(result.mSource == transitous && result.mRoutes.size() == 1, "Transitous without a fallback");
  }
}
