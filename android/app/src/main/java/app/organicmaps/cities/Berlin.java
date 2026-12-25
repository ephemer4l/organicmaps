package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Berlin, as an example of a city. It asks the open API at v6.vbb.transport.rest, which needs no key and allows 100
 * requests a minute.
 */
public final class Berlin extends City
{
  private static final String SERVER = "https://v6.vbb.transport.rest";

  public Berlin()
  {
    super("berlin", "VBB", "https://www.vbb.de");
  }

  @Override
  public boolean covers(double lat, double lon)
  {
    return isWithin(35, lat, lon, 52.52, 13.405);
  }

  @NonNull
  @Override
  public List<Stop> findStops(@NonNull Api api, double lat, double lon) throws IOException, JSONException
  {
    final String url = Api.url(SERVER + "/locations/nearby", "latitude", lat, "longitude", lon, "distance", 400);
    final List<Stop> stops = new ArrayList<>();
    for (JSONObject stop : Json.list(api.getArray(url)))
      stops.add(readStop(stop));
    return stops;
  }

  @NonNull
  @Override
  public List<Departure> findDepartures(@NonNull Api api, @NonNull Stop stop, int minutes)
      throws IOException, JSONException
  {
    final String url = Api.url(SERVER + "/stops/" + Api.encode(stop.getId()) + "/departures", "duration", minutes,
                               "language", api.getLanguage());
    final List<Departure> departures = new ArrayList<>();
    for (JSONObject json : Json.list(api.getObject(url), "departures"))
    {
      final Time time = readTime(json, "plannedWhen", "when", "delay");
      if (time != null)
        departures.add(new Departure(readLine(json), Json.text(json, "direction"), time)
                           .withPlatform(Json.text(json, "platform"))
                           .withCancelled(json.optBoolean("cancelled")));
    }
    return departures;
  }

  @NonNull
  @Override
  public List<List<Ride>> findConnections(@NonNull Api api, @NonNull Search search) throws IOException, JSONException
  {
    final Place from = search.getFrom();
    final Place to = search.getTo();
    // The API takes the stop if there is one, and the address otherwise.
    final String url =
        Api.url(SERVER + "/journeys", "from", from.getStopId(), "from.latitude", from.getLat(), "from.longitude",
                from.getLon(), "from.address", from.getName(), "to.latitude", to.getLat(), "to.longitude", to.getLon(),
                "to.address", to.getName(), search.isArrival() ? "arrival" : "departure", search.getTimeMillis() / 1000,
                "results", search.getCount(), "stopovers", true, "polylines", true, "language", api.getLanguage());
    final List<List<Ride>> connections = new ArrayList<>();
    for (JSONObject journey : Json.list(api.getObject(url), "journeys"))
    {
      final List<Ride> rides = new ArrayList<>();
      for (JSONObject leg : Json.list(journey, "legs"))
      {
        if (!leg.optBoolean("walking"))
          rides.add(readRide(leg).withTrip(Json.text(leg, "tripId")));
      }
      connections.add(rides);
    }
    return connections;
  }

  @NonNull
  @Override
  public Ride findTrip(@NonNull Api api, @NonNull String tripId) throws IOException, JSONException
  {
    final String url =
        Api.url(SERVER + "/trips/" + Api.encode(tripId), "polyline", true, "language", api.getLanguage());
    return readRide(api.getObject(url).getJSONObject("trip"));
  }

  /** Reads a leg of a journey or a whole trip, which look the same. */
  @NonNull
  private static Ride readRide(@NonNull JSONObject json) throws JSONException
  {
    final List<Call> calls = new ArrayList<>();
    for (JSONObject call : Json.list(json, "stopovers"))
      calls.add(new Call(readStop(call.getJSONObject("stop")),
                         readTime(call, "plannedArrival", "arrival", "arrivalDelay"),
                         readTime(call, "plannedDeparture", "departure", "departureDelay"))
                    .withPlatform(Json.text(call, "departurePlatform"))
                    .withCancelled(call.optBoolean("cancelled")));
    final Ride ride = new Ride(readLine(json), Json.text(json, "direction"), calls)
                          .withShape(Shape.ofGeoJson(json.optJSONObject("polyline")))
                          .withCancelled(json.optBoolean("cancelled"));
    for (JSONObject remark : Json.list(json, "remarks"))
    {
      if ("warning".equals(Json.text(remark, "type")))
        ride.withNotice(Json.text(remark, "summary"), Json.text(remark, "text"), null);
    }
    return ride;
  }

  @NonNull
  private static Stop readStop(@NonNull JSONObject json) throws JSONException
  {
    final JSONObject location = json.getJSONObject("location");
    return new Stop(json.getString("id"), json.getString("name"), location.getDouble("latitude"),
                    location.getDouble("longitude"));
  }

  @NonNull
  private static Line readLine(@NonNull JSONObject json) throws JSONException
  {
    final JSONObject line = json.getJSONObject("line");
    return new Line(line.getString("name"), readVehicle(line.optString("product")));
  }

  @NonNull
  private static Vehicle readVehicle(@NonNull String product)
  {
    switch (product)
    {
    case "bus": return Vehicle.BUS;
    case "tram": return Vehicle.TRAM;
    case "subway": return Vehicle.SUBWAY;
    case "express": return Vehicle.LONG_DISTANCE_TRAIN;
    case "ferry": return Vehicle.FERRY;
    default: return Vehicle.TRAIN;
    }
  }

  /** Without live data, the API repeats the planned time as the expected one, and it gives no delay. */
  @Nullable
  private static Time readTime(@NonNull JSONObject json, @NonNull String planned, @NonNull String expected,
                               @NonNull String delay)
  {
    return Time.parse(Json.text(json, planned), json.isNull(delay) ? null : Json.text(json, expected));
  }
}
