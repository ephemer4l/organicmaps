import app.organicmaps.cities.Api;
import app.organicmaps.cities.Call;
import app.organicmaps.cities.City;
import app.organicmaps.cities.Departure;
import app.organicmaps.cities.HttpApi;
import app.organicmaps.cities.Place;
import app.organicmaps.cities.Ride;
import app.organicmaps.cities.Search;
import app.organicmaps.cities.Stop;
import app.organicmaps.cities.Time;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Asks a city everything that the app asks, prints the answers, and points out what looks wrong. try_city.sh compiles
 * and starts it.
 */
public final class TryCity
{
  private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
  private static final int LOOK_AHEAD_MIN = 60;
  private static final int COUNT = 5;
  private static final double PACE = 1.2;
  private static final long MINUTE = 60_000;

  private static int sProblems;

  private TryCity() {}

  public static void main(String[] args) throws Exception
  {
    final City city = (City) Class.forName("app.organicmaps.cities." + args[0]).getDeclaredConstructor().newInstance();
    final double fromLat = Double.parseDouble(args[1]);
    final double fromLon = Double.parseDouble(args[2]);
    final double toLat = Double.parseDouble(args[3]);
    final double toLon = Double.parseDouble(args[4]);
    System.out.printf("%s, data from %s (%s)%n", city.getId(), city.getCreditName(), city.getCreditUrl());

    if (!city.covers(fromLat, fromLon) || !city.covers(toLat, toLon))
      problem("covers() says no to one of the two places, so the app wouldn't ask this city");
    if (city.covers(0, 0) || city.covers(-fromLat, -fromLon))
      problem("covers() says yes to a place on the other side of the world");

    final Api api = new HttpApi("try-city", Locale.getDefault().getLanguage(), readKeys(city));
    tryDepartures(city, api, fromLat, fromLon);
    final Ride ride = tryConnections(city, api, fromLat, fromLon, toLat, toLon);
    if (ride != null)
      tryTrip(city, api, ride);

    title(sProblems == 0 ? "Everything looks fine"
                         : sProblems + " things to look at. They are marked with \"?\" above");
    System.exit(sProblems == 0 ? 0 : 2);
  }

  /** Reads the keys from the environment, such as CITY_API_KEY for "API key". */
  private static Map<String, String> readKeys(City city)
  {
    final Map<String, String> keys = new HashMap<>();
    for (String name : city.getKeys())
    {
      final String variable = "CITY_" + name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
      final String key = System.getenv(variable);
      if (key == null || key.isEmpty())
      {
        System.err.println("This city needs \"" + name + "\". Set the environment variable " + variable + " to it. "
                           + "Users get it at " + city.getKeysUrl());
        System.exit(1);
      }
      keys.put(name, key);
    }
    return keys;
  }

  private static void tryDepartures(City city, Api api, double lat, double lon) throws Exception
  {
    title("Stops near the start");
    final List<Stop> stops = city.findStops(api, lat, lon);
    if (stops == null)
    {
      System.out.println("  none of its own, so departures come from Transitous");
      return;
    }
    Stop nearest = null;
    for (Stop stop : stops)
    {
      final double meters = distance(lat, lon, stop.getLat(), stop.getLon());
      System.out.printf("  %-45s %-30s %6.0f m%n", stop.getName(), stop.getId(), meters);
      if (meters > 50_000)
        problem("that is far away. Are latitude and longitude the wrong way round?");
      if (nearest == null || meters < distance(lat, lon, nearest.getLat(), nearest.getLon()))
        nearest = stop;
    }
    if (nearest == null)
    {
      problem("no stop at all. Is there really none within a few hundred meters?");
      return;
    }

    title("Departures from " + nearest.getName());
    final List<Departure> departures = city.findDepartures(api, nearest, LOOK_AHEAD_MIN);
    if (departures == null)
    {
      System.out.println("  left to Transitous");
      return;
    }
    if (departures.isEmpty())
      problem("nothing leaves within an hour. Is that right at this time of the day?");
    final long now = System.currentTimeMillis();
    int live = 0;
    int shown = 0;
    boolean isOff = false;
    for (Departure departure : departures)
    {
      final Time time = departure.getTime();
      live += time.isLive() ? 1 : 0;
      isOff |= time.getExpectedMillis() < now - 10 * MINUTE || time.getPlannedMillis() > now + 3 * 60 * MINUTE;
      if (shown++ < 12)
        System.out.printf("  %-8s %-40s %s  %s%s%n", departure.getLine().getName(), departure.getDirection(),
                          clock(time), departure.getPlatform() == null ? "" : "platform " + departure.getPlatform(),
                          departure.isCancelled() ? " canceled" : "");
      check(time, "a departure of " + departure.getLine().getName());
    }
    if (isOff)
      problem("some of these leave at quite another time than now. Is the time zone right?");
    if (live == 0 && !departures.isEmpty())
      problem("none of these times is live. Without live times, Transitous is the better source");
  }

  /** @return a ride whose trip can be asked for, or null. */
  private static Ride tryConnections(City city, Api api, double fromLat, double fromLon, double toLat, double toLon)
      throws Exception
  {
    title("Connections");
    final long now = System.currentTimeMillis();
    final Search search = new Search(new Place(fromLat, fromLon, null, null), new Place(toLat, toLon, null, null), now,
                                     false, COUNT, PACE);
    final List<List<Ride>> connections = city.findConnections(api, search);
    if (connections == null)
    {
      System.out.println("  none of its own, so they come from Transitous");
      return null;
    }
    if (connections.isEmpty())
      problem("no connection at all");
    Ride known = null;
    int number = 0;
    for (List<Ride> rides : connections)
    {
      System.out.printf("  %d.%s%n", ++number, rides.isEmpty() ? " on foot" : "");
      Ride before = null;
      for (Ride ride : rides)
      {
        print(ride);
        check(ride);
        if (before != null && departure(ride) < arrival(before) - 5 * MINUTE)
          problem("this ride leaves before the one above gets there. Are the rides in order?");
        before = ride;
        if (known == null && ride.getTripId() != null)
          known = ride;
      }
      if (rides.isEmpty())
        continue;
      final Stop first = first(rides.get(0)).getStop();
      final Stop last = last(rides.get(rides.size() - 1)).getStop();
      if (distance(fromLat, fromLon, first.getLat(), first.getLon()) > 5000
          || distance(toLat, toLon, last.getLat(), last.getLon()) > 5000)
        problem("the rides begin or end far away from the two places");
      if (departure(rides.get(0)) < now - 10 * MINUTE)
        problem("the first ride has left already. Is the time zone right?");
    }
    if (known == null && !connections.isEmpty())
      problem("no ride has a name for its trip. With one, the app would get its latest times by findTrip()");
    return known;
  }

  private static void tryTrip(City city, Api api, Ride ride) throws Exception
  {
    title("The whole trip of " + ride.getLine().getName());
    final Ride trip = city.findTrip(api, ride.getTripId());
    if (trip == null)
    {
      System.out.println("  not known, so the app searches again for its latest times");
      return;
    }
    print(trip);
    check(trip);
    for (Call end : new Call[] {first(ride), last(ride)})
    {
      boolean isThere = false;
      for (Call call : trip.getCalls())
        isThere |= call.getStop().getId().equals(end.getStop().getId())
                || call.getStop().getName().equalsIgnoreCase(end.getStop().getName());
      if (!isThere)
        problem("the trip doesn't call at " + end.getStop().getName() + ", although the ride does");
    }
  }

  private static void print(Ride ride)
  {
    final Call first = first(ride);
    final Call last = last(ride);
    System.out.printf("     %s (%s) to %s%s: %s %s - %s %s, %d stops, %s%s%n", ride.getLine().getName(),
                      ride.getLine().getVehicle(), ride.getDirection(), ride.isCancelled() ? ", canceled" : "",
                      first.getStop().getName(), clock(leaves(first)), last.getStop().getName(), clock(arrives(last)),
                      ride.getCalls().size(),
                      ride.getShape() == null ? "no shape" : ride.getShape().length / 2 + " points",
                      ride.getNotices().isEmpty() ? "" : ", " + ride.getNotices().size() + " notices");
  }

  private static void check(Ride ride)
  {
    final String name = ride.getLine().getName();
    if (name.isEmpty())
      problem("the line has no name");
    if (leaves(first(ride)) == null || arrives(last(ride)) == null)
    {
      problem("the ride has no times at its ends, and the app can't show it");
      return;
    }
    long before = Long.MIN_VALUE;
    for (Call call : ride.getCalls())
    {
      for (Time time : new Time[] {call.getArrival(), call.getDeparture()})
      {
        if (time == null)
          continue;
        check(time, call.getStop().getName());
        if (time.getPlannedMillis() < before)
          problem("the times go back at " + call.getStop().getName() + ". Are the stops in order?");
        before = Math.max(before, time.getPlannedMillis());
      }
    }
    final double[] shape = ride.getShape();
    if (shape == null)
      return;
    for (Call call : new Call[] {first(ride), last(ride)})
    {
      double nearest = Double.MAX_VALUE;
      for (int i = 0; i + 1 < shape.length; i += 2)
        nearest = Math.min(nearest, distance(call.getStop().getLat(), call.getStop().getLon(), shape[i], shape[i + 1]));
      if (nearest > 1000)
        problem(String.format("the shape comes no closer to %s than %.0f km. Are latitude and longitude the wrong way "
                                  + "round, or is the precision wrong?",
                              call.getStop().getName(), nearest / 1000));
    }
  }

  private static void check(Time time, String what)
  {
    if (Math.abs(time.getExpectedMillis() - time.getPlannedMillis()) > 6 * 60 * MINUTE)
      problem("the planned and the expected time are hours apart for " + what);
  }

  private static void title(String text)
  {
    System.out.println();
    System.out.println(text);
  }

  private static void problem(String text)
  {
    sProblems++;
    System.out.println("  ? " + text);
  }

  private static Call first(Ride ride)
  {
    return ride.getCalls().get(0);
  }

  private static Call last(Ride ride)
  {
    return ride.getCalls().get(ride.getCalls().size() - 1);
  }

  private static Time leaves(Call call)
  {
    return call.getDeparture() != null ? call.getDeparture() : call.getArrival();
  }

  private static Time arrives(Call call)
  {
    return call.getArrival() != null ? call.getArrival() : call.getDeparture();
  }

  private static long departure(Ride ride)
  {
    final Time time = leaves(first(ride));
    return time == null ? Long.MAX_VALUE : time.getExpectedMillis();
  }

  private static long arrival(Ride ride)
  {
    final Time time = arrives(last(ride));
    return time == null ? Long.MIN_VALUE : time.getExpectedMillis();
  }

  /** "18:04", or "18:04 +3" with the delay in minutes if the time is live. */
  private static String clock(Time time)
  {
    if (time == null)
      return "?";
    final String planned = CLOCK.format(Instant.ofEpochMilli(time.getPlannedMillis()));
    final long delay = Math.round((time.getExpectedMillis() - time.getPlannedMillis()) / (double) MINUTE);
    return time.isLive() ? String.format("%s %+d", planned, delay) : planned;
  }

  /** The distance between two places in meters. */
  private static double distance(double lat1, double lon1, double lat2, double lon2)
  {
    final double north = (lat2 - lat1) * 111_320;
    final double east = (lon2 - lon1) * 111_320 * Math.cos(Math.toRadians(lat1));
    return Math.hypot(north, east);
  }
}
