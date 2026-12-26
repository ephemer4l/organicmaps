package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The offline timetable and its planner, on the small hand-made feed. */
@RunWith(RobolectricTestRunner.class)
public class OfflineSourceTest
{
  static final ZoneId HAMBURG = ZoneId.of("Europe/Berlin");
  static OfflineTimetable table;

  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static long at(String dateTime)
  {
    return LocalDateTime.parse(dateTime).atZone(HAMBURG).toInstant().toEpochMilli();
  }

  static String clock(long millis)
  {
    if (millis == GtiLeg.UNKNOWN_TIME)
      return "?";
    final ZonedDateTime t = java.time.Instant.ofEpochMilli(millis).atZone(HAMBURG);
    return String.format("%02d:%02d:%02d", t.getHour(), t.getMinute(), t.getSecond());
  }

  static String describe(GtiRoute route)
  {
    final StringBuilder text = new StringBuilder(clock(route.getStartMillis()) + "->" + clock(route.getEndMillis()));
    for (GtiLeg leg : route.getLegs())
    {
      text.append(" | ")
          .append(leg.isRide() ? leg.getLine() : leg.getType())
          .append(' ')
          .append(leg.getFromName())
          .append('>')
          .append(leg.getToName())
          .append(' ')
          .append(clock(leg.getDepartureMillis()))
          .append('-')
          .append(clock(leg.getArrivalMillis()));
    }
    return text.toString();
  }

  static int stop(String name)
  {
    for (int s = 0; s < table.stopCount(); s++)
    {
      if (name.equals(table.string(table.mStopName[s])))
        return s;
    }
    throw new IllegalArgumentException(name);
  }

  static double[] where(String name)
  {
    final int s = stop(name);
    return new double[] {table.stopLat(s), table.stopLon(s)};
  }

  static List<GtiRoute> plan(String fromName, String toName, String time, boolean arriveBy, int count)
      throws GtiException
  {
    final double[] from = where(fromName);
    final double[] to = where(toName);
    return OfflineSource.plan(table, OfflineWalks.NONE, TransitSource.Start.atPoint(from[0], from[1]),
                              new TransitSource.Destination("k", to[0], to[1], toName, false), count,
                              new TransitSource.Options(at(time), arriveBy, false), java.util.List.of(), 0, "en");
  }

  static void times(List<GtiRoute> routes, String what, String... expected)
  {
    final List<String> got = new ArrayList<>();
    for (GtiRoute route : routes)
      got.add(clock(route.getStartMillis()).substring(0, 5) + "-" + clock(route.getEndMillis()));
    final List<String> wanted = java.util.Arrays.asList(expected);
    check(got.equals(wanted), what + ": " + got + (got.equals(wanted) ? "" : " expected " + wanted));
  }

  @Test
  public void plansOnATimetable() throws Exception
  {
    try (InputStream in = TestFiles.open("small.bin"))
    {
      table = OfflineTimetable.read(in);
    }
    check(table.stopCount() == 8, "8 stops in use: " + table.stopCount());
    check(table.patternCount() == 4, "U1, bus 25 and S9 twice make 4 patterns: " + table.patternCount());
    check(LocalDate.ofEpochDay(table.mHeader.mFirstDay).toString().equals("2026-12-01"), "the feed starts on 1 Dec");
    check(table.mHeader.mFirstDay + table.mHeader.mDayCount - 1 == LocalDate.parse("2027-04-05").toEpochDay(),
          "the feed ends on 5 Apr");
    check(table.covers(at("2027-04-05T23:00")) && !table.covers(at("2027-04-06T08:00"))
              && !table.covers(at("2026-11-30T08:00")),
          "the timetable covers its own days only");

    // The overtaking S9 trips sit in two patterns of one trip each.
    int s9Patterns = 0;
    for (int p = 0; p < table.patternCount(); p++)
    {
      if ("S9".equals(table.string(table.mRouteShort[table.mPatternRoute[p]])))
      {
        s9Patterns++;
        check(table.mPatternTripStart[p + 1] - table.mPatternTripStart[p] == 1, "an S9 pattern has one trip");
      }
    }
    check(s9Patterns == 2, "S9 has two patterns: " + s9Patterns);
    final int central = stop("Central");
    check(table.mStopStation[central] == table.mStopStation[stopOtherCentral()], "both Central stops share a station");

    // Delta's time was missing and lies halfway between Central's departure and the end.
    final List<GtiRoute> delta = plan("Alpha", "Delta", "2026-12-14T08:00", false, 1);
    check(delta.size() == 1 && clock(delta.get(0).getEndMillis()).equals("08:09:45"),
          "Delta is reached at 08:09:45 by the interpolated time: " + (delta.isEmpty() ? "-" : describe(delta.get(0))));

    // A weekday morning: the U1 to Central, a short walk to the bus, and bus 25 to Foxtrot.
    final List<GtiRoute> monday = plan("Alpha", "Foxtrot", "2026-12-14T08:00", false, 4);
    times(monday, "Monday 08:00", "08:10-08:28:00", "08:20-08:43:00", "08:40-08:58:00", "08:50-09:13:00");
    if (!monday.isEmpty())
    {
      final GtiRoute first = monday.get(0);
      final List<GtiLeg> legs = first.getLegs();
      check(legs.size() == 3, "U1, the change and the bus are 3 legs: " + legs.size());
      if (legs.size() == 3)
      {
        final GtiLeg u1 = legs.get(0);
        final GtiLeg change = legs.get(1);
        final GtiLeg bus = legs.get(2);
        check("U1".equals(u1.getLine()) && "TRAIN".equals(u1.getType()) && "Delta".equals(u1.getDirection()),
              "the U1 is a train towards Delta");
        check("Platform 1".equals(u1.getPlatform()), "the U1 leaves from platform 1: " + u1.getPlatform());
        check(u1.getColor() == (0xFF000000 | 0x0067B2), "the U1 has its colour");
        check(u1.getStops() != null && u1.getStops().size() == 1 && "Beta".equals(u1.getStops().get(0).getName())
                  && clock(u1.getStops().get(0).getArrivalMillis()).equals("08:13:00"),
              "the U1 passes Beta at 08:13");
        check(u1.getPath().length == 6, "the U1's path runs through its three stops");
        check(u1.getTripId() != null && u1.getTripId().startsWith("offline:"), "the U1 names its trip");
        check(("o" + stop("Alpha")).equals(u1.getFromStopId()), "the U1 names its stop");
        check("CHANGE".equals(change.getType()) && clock(change.getDepartureMillis()).equals("08:16:00")
                  && clock(change.getArrivalMillis()).equals("08:18:26"),
              "the change takes 146 s from 08:16");
        check("25".equals(bus.getLine()) && "BUS".equals(bus.getType()) && "Foxtrot".equals(bus.getDirection())
                  && bus.getPlatform() == null && bus.getColor() == 0,
              "bus 25 towards Foxtrot, without a platform or a colour");
        check(clock(bus.getDepartureMillis()).equals("08:20:00") && clock(bus.getArrivalMillis()).equals("08:28:00"),
              "the bus runs 08:20 to 08:28");
        check(first.getChanges() == 1, "one change");
      }
    }

    // Saturday and Christmas run the weekend timetable.
    times(plan("Alpha", "Foxtrot", "2026-12-19T08:00", false, 2), "Saturday 08:00", "08:00-08:28:00", "08:20-08:43:00");
    times(plan("Alpha", "Foxtrot", "2026-12-25T08:00", false, 2), "Christmas 08:00", "08:00-08:28:00",
          "08:20-08:43:00");

    // Late on Friday the night trip after midnight, which belongs to Friday.
    final List<GtiRoute> friday = plan("Alpha", "Delta", "2026-12-18T23:55", false, 2);
    times(friday, "Friday 23:55", "00:10-00:19:45", "06:00-06:09:45");
    if (!friday.isEmpty())
      check(OfflineTimetable.dayOf(friday.get(0).getStartMillis()) == LocalDate.parse("2026-12-19").toEpochDay(),
            "the night trip leaves on Saturday");
    // Just after midnight the same trip comes from the day before.
    times(plan("Alpha", "Delta", "2026-12-19T00:05", false, 1), "Saturday 00:05", "00:10-00:19:45");
    // No night trip on a Thursday: the first train on Friday.
    times(plan("Alpha", "Delta", "2026-12-17T23:55", false, 1), "Thursday 23:55", "05:00-05:09:45");

    // Arriving by a time.
    times(plan("Alpha", "Foxtrot", "2026-12-14T08:30", true, 4), "arrive by 08:30", "07:20-07:43:00", "07:40-07:58:00",
          "07:50-08:13:00", "08:10-08:28:00");

    // Summer time begins on 28 March, and the timetable's 09:00 is 09:00 on the clock.
    final List<GtiRoute> dst = plan("Alpha", "Foxtrot", "2027-03-28T09:00", false, 1);
    times(dst, "28 March 09:00", "09:00-09:28:00");
    if (!dst.isEmpty())
      check(dst.get(0).getStartMillis() == at("2027-03-28T09:00"), "summer time: 09:00 is 07:00 UTC");
    // And the night before, after the clocks go forward, still finds the first trains.
    times(plan("Alpha", "Foxtrot", "2027-03-28T03:30", false, 1), "28 March 03:30", "06:00-06:28:00");

    // Late at night a walk beats waiting for the first train.
    final List<GtiRoute> late = plan("Alpha", "Beta", "2026-12-14T23:55", false, 4);
    check(late.size() == 4 && late.get(0).getRides().isEmpty() && late.get(0).getLegs().size() == 1
              && "FOOTPATH".equals(late.get(0).getLegs().get(0).getType()),
          "a walk to Beta comes first before the first train");
    if (late.size() == 4)
    {
      times(late.subList(1, 4), "the trains after the walk", "05:00-05:03:00", "05:10-05:13:00", "05:20-05:23:00");
      check(late.get(0).getLegs().get(0).getDurationMinutes() == 14,
            "the walk takes 14 min: " + late.get(0).getLegs().get(0).getDurationMinutes());
      check("Beta".equals(late.get(0).getLegs().get(0).getToName()), "the walk ends at the destination's name");
    }
    // By day the train is quicker, so the walk doesn't come first.
    final List<GtiRoute> day = plan("Alpha", "Beta", "2026-12-14T08:00", false, 2);
    check(day.size() == 2 && !day.get(0).getRides().isEmpty(), "by day the U1 to Beta comes first");

    // A place a hundred metres away is a walk, and nothing else.
    final double[] alpha = where("Alpha");
    final List<GtiRoute> near = OfflineSource.plan(
        table, OfflineWalks.NONE, TransitSource.Start.atPoint(alpha[0], alpha[1]),
        new TransitSource.Destination("k", alpha[0] + 0.0009, alpha[1], "Nearby", false), 4,
        new TransitSource.Options(at("2026-12-14T08:00"), false, false), java.util.List.of(), 0, "en");
    check(near.size() == 1 && near.get(0).getRides().isEmpty(), "a place 100 m away is only a walk: " + near.size());

    // A search from a stop of a ride starts at its platform and walks to the bus stop next to it.
    final double[] c = where("Central");
    final GtiLeg.Stop board =
        new GtiLeg.Stop("Central", "o" + central, c[0], c[1], at("2026-12-14T08:00"), at("2026-12-14T08:00"));
    final double[] f = where("Foxtrot");
    final List<GtiRoute> fromStop = OfflineSource.plan(
        table, OfflineWalks.NONE, TransitSource.Start.atStop(board),
        new TransitSource.Destination("k", f[0], f[1], "Foxtrot", false), 1,
        new TransitSource.Options(at("2026-12-14T08:00"), false, false), java.util.List.of(), 0, "en");
    check(fromStop.size() == 1, "a connection from Central's platform");
    if (!fromStop.isEmpty())
    {
      final List<GtiLeg> legs = fromStop.get(0).getLegs();
      check(legs.size() == 2 && "FOOTPATH".equals(legs.get(0).getType()) && "Central".equals(legs.get(0).getFromName())
                && clock(legs.get(0).getDepartureMillis()).equals("08:02:34")
                && clock(legs.get(1).getDepartureMillis()).equals("08:05:00"),
            "it walks from the platform to the 08:05 bus");
    }
    check(OfflineSource.stopOf(table, "o" + central, c[0], c[1]) == central, "a stop id of this timetable");
    check(OfflineSource.stopOf(table, "o" + central, c[0] + 0.01, c[1]) == -1, "a stop id of another timetable");
    check(OfflineSource.stopOf(table, "Master:123", c[0], c[1]) == -1, "a stop id of another source");
    check(OfflineSource.stopOf(table, "o99", c[0], c[1]) == -1, "a stop that doesn't exist");

    // Getting off at Delta and walking 173 m beats riding on to Delta Ende at 08:13.
    final double[] e = where("Delta Ende");
    final List<GtiRoute> ende = OfflineSource.plan(
        table, OfflineWalks.NONE, TransitSource.Start.atPoint(alpha[0], alpha[1]),
        new TransitSource.Destination("k", e[0], e[1], "Delta Ende", false), 1,
        new TransitSource.Options(at("2026-12-14T08:00"), false, false), java.util.List.of(), 0, "en");
    check(!ende.isEmpty() && clock(ende.get(0).getEndMillis()).equals("08:12:38") && ende.get(0).getLegs().size() == 2
              && "FOOTPATH".equals(ende.get(0).getLegs().get(1).getType())
              && "Delta".equals(ende.get(0).getLegs().get(0).getToName()),
          "to Delta Ende by getting off at Delta: " + (ende.isEmpty() ? "-" : describe(ende.get(0))));
    // Nobody gets on at Delta Ende, and nothing goes back to Alpha.
    final List<GtiRoute> back = OfflineSource.plan(
        table, OfflineWalks.NONE, TransitSource.Start.atPoint(e[0], e[1]),
        new TransitSource.Destination("k", alpha[0], alpha[1], "Alpha", false), 2,
        new TransitSource.Options(at("2026-12-14T08:00"), false, false), java.util.List.of(), 0, "en");
    check(back.isEmpty(), "no way back to Alpha: " + back.size());

    check(OfflineSource.simpleType(402).equals("TRAIN") && OfflineSource.simpleType(109).equals("TRAIN")
              && OfflineSource.simpleType(2).equals("TRAIN") && OfflineSource.simpleType(3).equals("BUS")
              && OfflineSource.simpleType(702).equals("BUS") && OfflineSource.simpleType(1200).equals("SHIP"),
          "HVV's route types");

    // Re-planning tells the vehicle the user is on by the trip's name within one source, and by its line and time
    // between two.
    final long t810 = at("2026-12-14T08:10");
    final GtiLeg.Stop place = new GtiLeg.Stop("Beta", "o1", 53.555, 10.0, t810, t810);
    final HvvReplan.Board boardAt = new HvvReplan.Board(0, 0, place, t810, t810);
    final GtiLeg rideOffline = ride("U1", "Delta", t810, "offline:abc:12:1000");
    check(HvvReplan.isSameVehicle(rideOffline, boardAt, ride("U1", "Delta", t810, "offline:abc:12:1000")),
          "the same offline trip is the same vehicle");
    check(!HvvReplan.isSameVehicle(rideOffline, boardAt, ride("U1", "Delta", t810, "offline:abc:13:1600")),
          "another offline trip is another vehicle, whatever its time");
    check(HvvReplan.isSameVehicle(ride("U1", "Delta", t810, "de:hvv:trip:77"), boardAt,
                                  ride("U1", "Delta", t810, "offline:abc:12:1000")),
          "a Transitous ride and an offline one of the same line at the same time are one vehicle");
    check(!HvvReplan.isSameVehicle(ride("U1", "Delta", t810, "de:hvv:trip:77"), boardAt,
                                   ride("U1", "Delta", t810 + 600_000, "offline:abc:13:1600")),
          "ten minutes later it is the next train");
    check(!HvvReplan.isSameVehicle(ride("U1", "Delta", t810, "de:hvv:trip:77"), boardAt,
                                   ride("U1", "Delta", t810, "de:hvv:trip:78")),
          "two Transitous trips stay two vehicles");

    // Outside the timetable's days there is nothing to plan.
    try
    {
      plan("Alpha", "Foxtrot", "2027-05-01T08:00", false, 1);
      check(false, "a day after the timetable fails");
    }
    catch (GtiException ex)
    {
      check(ex.getKind() == GtiException.Kind.NO_ROUTE, "a day after the timetable finds no route");
    }

    boards();
    ends();
  }

  static String board(List<GtiDeparture> departures)
  {
    final List<String> rows = new ArrayList<>();
    for (GtiDeparture departure : departures)
      rows.add(departure.getLine() + ">" + departure.getDirection() + " " + departure.getExpectedMinutes());
    return rows.toString();
  }

  /** The departure boards from the timetable. */
  static void boards()
  {
    final double[] c = where("Central");
    final GtiStation central = OfflineSource.findStation(table, c[0], c[1], "Central");
    check(central != null && "Central".equals(central.getName()) && central.getDistanceMeters() == 0,
          "the station for Central's platform");
    final double[] a = where("Alpha");
    final GtiStation alpha = OfflineSource.findStation(table, a[0], a[1], "Alpha");
    check(alpha != null && "Alpha".equals(alpha.getName()), "the station for Alpha, named by its parent");
    check(OfflineSource.findStation(table, 53.40, 9.80, "Nowhere") == null, "no station far from every stop");
    if (central == null || alpha == null)
      return;

    // At 08:00 on a weekday: bus 25 leaves the bus stop at 08:05, the U1 the platform at 08:06:30, 08:16:30, ...
    final List<GtiDeparture> board =
        OfflineSource.departures(table, central.getId(), 4, 120, at("2026-12-14T08:00"), "en");
    final String expected = "[25>Foxtrot 5, U1>Delta 6, U1>Delta 16, 25>Foxtrot 20]";
    check(board(board).equals(expected), "Central at 08:00: " + board(board));
    if (board.size() == 4)
    {
      check(board.get(0).getPlatform() == null && board.get(0).getColor() == 0, "the bus has no platform or colour");
      check("Platform 2".equals(board.get(1).getPlatform()) && board.get(1).getColor() == (0xFF000000 | 0x0067B2)
                && "TRAIN".equals(board.get(1).getSimpleType()) && board.get(1).getDelayMinutes() == 0
                && !board.get(1).isCancelled(),
            "the U1 has its platform and colour, and no delay");
    }
    // A bus that left half a minute ago still shows, and one that left over a minute ago doesn't.
    check(board(OfflineSource.departures(table, central.getId(), 1, 120, at("2026-12-14T08:05:30"), "en"))
              .equals("[25>Foxtrot -1]"),
          "half a minute after the bus");
    check(board(OfflineSource.departures(table, central.getId(), 1, 120, at("2026-12-14T08:06:01"), "en"))
              .equals("[U1>Delta 0]"),
          "a minute after the bus, the U1 is next");
    // Only what leaves within the look-ahead.
    check(OfflineSource.departures(table, central.getId(), 12, 10, at("2026-12-14T08:00"), "en").size() == 2,
          "two departures within ten minutes");
    // Nothing leaves from where the U1 ends.
    final double[] e = where("Delta Ende");
    final GtiStation ende = OfflineSource.findStation(table, e[0], e[1], "Delta Ende");
    check(ende != null && OfflineSource.departures(table, ende.getId(), 4, 120, at("2026-12-14T08:00"), "en").isEmpty(),
          "no departures where the U1 ends");
    // Just after midnight on Saturday, Friday's night trip.
    check(board(OfflineSource.departures(table, alpha.getId(), 1, 120, at("2026-12-19T00:05"), "en"))
              .equals("[U1>Delta 5]"),
          "Friday's night trip on Saturday's board");
    check(OfflineSource.departures(table, central.getId(), 4, 120, at("2027-05-01T08:00"), "en").isEmpty(),
          "no board after the timetable ends");
    check(OfflineSource.departures(table, "t999", 4, 120, at("2026-12-14T08:00"), "en").isEmpty()
              && OfflineSource.departures(table, "Master:1", 4, 120, at("2026-12-14T08:00"), "en").isEmpty(),
          "no board for a station that isn't in the timetable");
  }

  /** Changes at one platform, and walks that go on along a footpath at either end. */
  static void ends() throws Exception
  {
    try (InputStream in = TestFiles.open("ends.bin"))
    {
      table = OfflineTimetable.read(in);
    }
    final String time = "2026-12-14T06:00";

    final List<GtiRoute> zulu = plan("Xray", "Zulu", time, false, 1);
    check(zulu.size() == 1, "Xray to Zulu");
    if (!zulu.isEmpty())
    {
      final List<GtiLeg> legs = zulu.get(0).getLegs();
      check(legs.size() == 3 && "CHANGE_SAME_PLATFORM".equals(legs.get(1).getType())
                && clock(legs.get(2).getDepartureMillis()).equals("06:12:00"),
            "bus 1 to Yankee, then bus 2 from the same platform at 06:12");
    }

    // Yankee's platforms 1 and 2 are one station, 56 m apart, so the footpath between them takes 60 s and 56 s.
    final List<GtiRoute> whiskey = plan("Xray", "Whiskey", time, false, 1);
    check(whiskey.size() == 1, "Xray to Whiskey");
    if (!whiskey.isEmpty())
    {
      final List<GtiLeg> legs = whiskey.get(0).getLegs();
      check(legs.size() == 3 && "CHANGE".equals(legs.get(1).getType())
                && clock(legs.get(1).getArrivalMillis()).equals("06:11:56")
                && clock(legs.get(2).getDepartureMillis()).equals("06:13:00"),
            "bus 1, the walk to platform 2 and bus 3 at 06:13");
    }

    // A place 980 m north of platform 2 is 1035 m from platform 1, too far for the walk to begin there. Bus 1 ends at
    // platform 1, and the walk goes on from there by the footpath to platform 2.
    final double[] y2 = where("Yankee");
    final double north = 0.0088;
    final List<GtiRoute> beyond =
        OfflineSource.plan(table, OfflineWalks.NONE, TransitSource.Start.atPoint(53.5, 10.0),
                           new TransitSource.Destination("k", 53.5205 + north, 10.0, "Beyond", false), 1,
                           new TransitSource.Options(at(time), false, false), java.util.List.of(), 0, "en");
    check(beyond.size() == 1, "a connection to the place beyond Yankee");
    if (!beyond.isEmpty())
    {
      final List<GtiLeg> legs = beyond.get(0).getLegs();
      final int walk = OfflineSource.walkSeconds(HvvDepartures.distanceMeters(53.5205, 10.0, 53.5205 + north, 10.0));
      check(legs.size() == 2 && "FOOTPATH".equals(legs.get(1).getType()) && "Beyond".equals(legs.get(1).getToName())
                && legs.get(1).getArrivalMillis() - legs.get(1).getDepartureMillis() == (116 + walk) * 1000L,
            "bus 1, then one walk along the footpath and on to the place: " + (116 + walk) + " s");
    }
    // The other way round: from 980 m south of platform 1 the walk goes on to platform 2 for bus 3.
    final TransitSource.Start south = TransitSource.Start.atPoint(53.52 - north, 10.0);
    final double[] w = where("Whiskey");
    final TransitSource.Destination toWhiskey = new TransitSource.Destination("k", w[0], w[1], "Whiskey", false);
    final List<GtiRoute> leave =
        OfflineSource.plan(table, OfflineWalks.NONE, south, toWhiskey, 1,
                           new TransitSource.Options(at(time), false, false), java.util.List.of(), 0, "en");
    final List<GtiRoute> arrive = OfflineSource.plan(table, OfflineWalks.NONE, south, toWhiskey, 1,
                                                     new TransitSource.Options(at("2026-12-14T06:35"), true, false),
                                                     java.util.List.of(), 0, "en");
    final int walk = OfflineSource.walkSeconds(HvvDepartures.distanceMeters(53.52 - north, 10.0, 53.52, 10.0)) + 116;
    for (List<GtiRoute> routes : List.of(leave, arrive))
    {
      check(routes.size() == 1, "a connection from south of Yankee");
      if (routes.isEmpty())
        continue;
      final List<GtiLeg> legs = routes.get(0).getLegs();
      check(legs.size() == 2 && "FOOTPATH".equals(legs.get(0).getType()) && "3".equals(legs.get(1).getLine())
                && clock(legs.get(1).getDepartureMillis()).equals("06:23:00")
                && legs.get(0).getArrivalMillis() - legs.get(0).getDepartureMillis() == walk * 1000L,
            "the walk on to platform 2 and bus 3 at 06:23, leaving at a time and arriving by one alike");
    }
  }

  static GtiLeg ride(String line, String direction, long departure, String tripId)
  {
    return new GtiLeg("TRAIN", line, direction, "Alpha", "Delta", null, departure, departure + 600_000, 0, 0, false,
                      new double[] {53.55, 9.99, 53.565, 10.02}, 0)
        .withTrip(tripId, null, null);
  }

  static int stopOtherCentral()
  {
    int found = -1;
    for (int s = 0; s < table.stopCount(); s++)
    {
      if ("Central".equals(table.string(table.mStopName[s])) && s != stop("Central"))
        found = s;
    }
    return found;
  }
}
