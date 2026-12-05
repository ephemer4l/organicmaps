package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Transitous, a public transport routing service that volunteers run for open-source apps, used until there is a
 * Geofox login. It speaks the MOTIS API and covers HVV through Germany's national timetable and real-time data. Its
 * walks are routed on OpenStreetMap, so they follow the streets.
 *
 * <p>Its terms ask every request to name the app and a contact, ask the app to credit it with a link to the sources of
 * its data, and ask apps to stay light. Departure boards from here are refreshed once a minute, and routes are only
 * planned on request.
 */
final class TransitousSource implements TransitSource
{
  private static final String BASE_URL = "https://api.transitous.org/api/";
  private static final String CONTACT = "https://github.com/ephemer4l/organicmaps";
  private static final String CREDIT_URL = "https://transitous.org/sources/";
  private static final int CONNECT_TIMEOUT_MS = 10_000;
  private static final int READ_TIMEOUT_MS = 20_000;
  private static final int HTTP_TOO_MANY_REQUESTS = 429;
  private static final int MAX_STOP_RESULTS = 10;
  private static final long REFRESH_INTERVAL_MS = 60_000;
  /** A departure that left longer ago than this is no longer on the board. */
  private static final long DEPARTED_SLACK_MS = 60_000;

  @NonNull
  private final String mUserAgent;
  /** "de" or "en", for the names of platforms. */
  @NonNull
  private final String mLanguage;

  TransitousSource(@NonNull String appVersion, @NonNull String language)
  {
    mUserAgent = "OrganicMaps-HVV/" + appVersion + " (" + CONTACT + ")";
    mLanguage = language;
  }

  @NonNull
  @Override
  public String getId()
  {
    return "transitous";
  }

  @WorkerThread
  @Nullable
  @Override
  public GtiStation findStation(double lat, double lon, @NonNull String stopName) throws GtiException
  {
    final String query = "v1/reverse-geocode?place=" + latLon(lat, lon) + "&type=STOP&numResults=" + MAX_STOP_RESULTS;
    try
    {
      return HvvDepartures.pickStation(parseStops(new JSONArray(get(query)), lat, lon), stopName);
    }
    catch (JSONException e)
    {
      throw unreadable(e);
    }
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int lookAheadMinutes)
      throws GtiException
  {
    final String query = "v6/stoptimes?stopId=" + encode(station.getId()) + "&n=" + maxDepartures;
    try
    {
      return parseDepartures(new JSONObject(get(query)), System.currentTimeMillis(), lookAheadMinutes, mLanguage);
    }
    catch (JSONException e)
    {
      throw unreadable(e);
    }
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiRoute> getRoutes(double fromLat, double fromLon, @NonNull Destination to, int count)
      throws GtiException
  {
    // Routed transfers make the walks between two stops follow the paths as well.
    final String query = "v6/plan?fromPlace=" + latLon(fromLat, fromLon) + "&toPlace=" + latLon(to.mLat, to.mLon)
                       + "&numItineraries=" + count + "&detailedTransfers=true&useRoutedTransfers=true";
    try
    {
      return parseRoutes(new JSONObject(get(query)), count, to.mName, mLanguage);
    }
    catch (JSONException e)
    {
      throw unreadable(e);
    }
  }

  @Override
  public long getRefreshIntervalMs()
  {
    return REFRESH_INTERVAL_MS;
  }

  @NonNull
  @Override
  public String getCreditName()
  {
    return "Transitous";
  }

  @NonNull
  @Override
  public String getCreditUrl()
  {
    return CREDIT_URL;
  }

  /** Reads the stops of a reverse-geocode answer, with their distance from the point that was asked about. */
  @VisibleForTesting
  @NonNull
  static List<GtiStation> parseStops(@NonNull JSONArray matches, double lat, double lon)
  {
    final List<GtiStation> stations = new ArrayList<>();
    for (int i = 0; i < matches.length(); i++)
    {
      final JSONObject match = matches.optJSONObject(i);
      if (match == null)
        continue;
      final String type = GtiClient.optString(match, "type");
      final String id = GtiClient.optString(match, "id");
      final String name = GtiClient.optString(match, "name");
      final double stopLat = match.optDouble("lat", Double.NaN);
      final double stopLon = match.optDouble("lon", Double.NaN);
      if ((type != null && !type.equals("STOP")) || id == null || name == null || Double.isNaN(stopLat)
          || Double.isNaN(stopLon))
        continue;
      final int distance = (int) Math.round(HvvDepartures.distanceMeters(lat, lon, stopLat, stopLon));
      stations.add(new GtiStation(id, name, null, null, stopLat, stopLon, distance));
    }
    return stations;
  }

  /** Reads a stoptimes answer as a departure board, leaving out what left a while ago or leaves too late. */
  @VisibleForTesting
  @NonNull
  static List<GtiDeparture> parseDepartures(@NonNull JSONObject response, long nowMillis, int lookAheadMinutes,
                                            @NonNull String language)
  {
    final List<GtiDeparture> departures = new ArrayList<>();
    final JSONArray stopTimes = response.optJSONArray("stopTimes");
    if (stopTimes == null)
      return departures;
    for (int i = 0; i < stopTimes.length(); i++)
    {
      final JSONObject stopTime = stopTimes.optJSONObject(i);
      final JSONObject place = stopTime == null ? null : stopTime.optJSONObject("place");
      if (place == null)
        continue;
      final String line = lineName(stopTime);
      final long scheduled = parseTime(GtiClient.optString(place, "scheduledDeparture"));
      if (line == null || scheduled == GtiLeg.UNKNOWN_TIME)
        continue;
      long expected = parseTime(GtiClient.optString(place, "departure"));
      if (expected == GtiLeg.UNKNOWN_TIME || !stopTime.optBoolean("realTime", false))
        expected = scheduled;
      final long offsetMinutes = Math.floorDiv(scheduled - nowMillis, 60_000L);
      if (expected < nowMillis - DEPARTED_SLACK_MS || offsetMinutes > lookAheadMinutes)
        continue;

      final String type = simpleType(GtiClient.optString(stopTime, "mode"));
      final boolean cancelled = stopTime.optBoolean("cancelled", false) || stopTime.optBoolean("tripCancelled", false);
      departures.add(new GtiDeparture(line, GtiClient.optString(stopTime, "headsign"), type, (int) offsetMinutes,
                                      (int) ((expected - scheduled) / 1000), cancelled,
                                      platform(GtiClient.optString(place, "scheduledTrack"), type, language),
                                      platform(GtiClient.optString(place, "track"), type, language),
                                      parseColor(GtiClient.optString(stopTime, "routeColor"))));
    }
    return departures;
  }

  /**
   * Reads a plan answer as connections in the order they leave. A walk all the way comes first when it arrives no
   * later than the earliest of them.
   */
  @VisibleForTesting
  @NonNull
  static List<GtiRoute> parseRoutes(@NonNull JSONObject response, int maxRoutes, @Nullable String destName,
                                    @NonNull String language)
  {
    final List<GtiRoute> routes = new ArrayList<>();
    final JSONArray itineraries = response.optJSONArray("itineraries");
    if (itineraries != null)
    {
      for (int i = 0; i < itineraries.length(); i++)
      {
        final GtiRoute route = parseItinerary(itineraries.optJSONObject(i), destName, language);
        if (route != null)
          routes.add(route);
      }
    }
    Collections.sort(routes, (a, b) -> Long.compare(sortKey(a.getStartMillis()), sortKey(b.getStartMillis())));
    while (routes.size() > maxRoutes)
      routes.remove(routes.size() - 1);

    final JSONArray direct = response.optJSONArray("direct");
    final GtiRoute walk = direct == null ? null : parseItinerary(direct.optJSONObject(0), destName, language);
    if (walk != null && (routes.isEmpty() || sortKey(walk.getEndMillis()) <= earliestEnd(routes)))
    {
      routes.add(0, walk);
      if (routes.size() > maxRoutes)
        routes.remove(routes.size() - 1);
    }
    return routes;
  }

  @Nullable
  private static GtiRoute parseItinerary(@Nullable JSONObject itinerary, @Nullable String destName,
                                         @NonNull String language)
  {
    final JSONArray legs = itinerary == null ? null : itinerary.optJSONArray("legs");
    if (legs == null)
      return null;
    final List<GtiLeg> result = new ArrayList<>();
    for (int i = 0; i < legs.length(); i++)
    {
      final JSONObject leg = legs.optJSONObject(i);
      final boolean last = i == legs.length() - 1;
      final GtiLeg parsed = leg == null ? null : parseLeg(leg, i > 0 && !last, last ? destName : null, language);
      if (parsed != null)
        result.add(parsed);
    }
    if (result.isEmpty())
      return null;
    final int seconds = itinerary.optInt("duration", -1);
    return new GtiRoute(result, seconds < 0 ? -1 : seconds / 60);
  }

  /**
   * Reads one leg. A walk between two rides becomes a change, as GTI calls it.
   *
   * @param destName the name of the place searched to, which a last walk ends at.
   */
  @Nullable
  private static GtiLeg parseLeg(@NonNull JSONObject leg, boolean betweenRides, @Nullable String destName,
                                 @NonNull String language)
  {
    final String mode = GtiClient.optString(leg, "mode");
    final JSONObject from = leg.optJSONObject("from");
    final JSONObject to = leg.optJSONObject("to");
    if (mode == null || from == null || to == null)
      return null;

    final boolean walk = mode.equals("WALK");
    final String type = walk ? (betweenRides ? "CHANGE" : "FOOTPATH") : simpleType(mode);
    final long scheduledStart = parseTime(GtiClient.optString(leg, "scheduledStartTime"));
    final long scheduledEnd = parseTime(GtiClient.optString(leg, "scheduledEndTime"));
    final long start = parseTime(GtiClient.optString(leg, "startTime"));
    final long end = parseTime(GtiClient.optString(leg, "endTime"));
    String track = GtiClient.optString(from, "track");
    if (track == null)
      track = GtiClient.optString(from, "scheduledTrack");
    final boolean cancelled =
        leg.optBoolean("cancelled", false) || from.optBoolean("cancelled", false) || to.optBoolean("cancelled", false);
    final String toName = walk && destName != null ? destName : GtiClient.optString(to, "name");

    return new GtiLeg(type, walk ? null : lineName(leg), GtiClient.optString(leg, "headsign"),
                      GtiClient.optString(from, "name"), toName, walk ? null : platform(track, type, language),
                      scheduledStart != GtiLeg.UNKNOWN_TIME ? scheduledStart : start,
                      scheduledEnd != GtiLeg.UNKNOWN_TIME ? scheduledEnd : end, delaySeconds(scheduledStart, start),
                      delaySeconds(scheduledEnd, end), cancelled, path(leg, from, to),
                      walk ? 0 : parseColor(GtiClient.optString(leg, "routeColor")));
  }

  /** The leg's geometry, or a straight line between its ends if it comes without one. */
  @NonNull
  private static double[] path(@NonNull JSONObject leg, @NonNull JSONObject from, @NonNull JSONObject to)
  {
    final JSONObject geometry = leg.optJSONObject("legGeometry");
    final String points = geometry == null ? null : GtiClient.optString(geometry, "points");
    if (points != null)
    {
      final double[] decoded = decodePolyline(points, geometry.optInt("precision", 6));
      if (decoded.length >= 4)
        return decoded;
    }
    final double fromLat = from.optDouble("lat", Double.NaN);
    final double fromLon = from.optDouble("lon", Double.NaN);
    final double toLat = to.optDouble("lat", Double.NaN);
    final double toLon = to.optDouble("lon", Double.NaN);
    if (Double.isNaN(fromLat) || Double.isNaN(fromLon) || Double.isNaN(toLat) || Double.isNaN(toLon))
      return new double[0];
    return new double[] {fromLat, fromLon, toLat, toLon};
  }

  /**
   * Decodes a polyline in Google's encoding into latitude and longitude pairs. MOTIS stores the coordinates with
   * the given number of decimal places, 6 for its current API.
   */
  @VisibleForTesting
  @NonNull
  static double[] decodePolyline(@NonNull String encoded, int precision)
  {
    final double factor = Math.pow(10, precision);
    final List<double[]> points = new ArrayList<>();
    final int[] cursor = {0};
    long lat = 0;
    long lon = 0;
    while (cursor[0] < encoded.length())
    {
      final Long dLat = nextValue(encoded, cursor);
      final Long dLon = dLat == null ? null : nextValue(encoded, cursor);
      if (dLon == null)
        break;
      lat += dLat;
      lon += dLon;
      points.add(new double[] {lat / factor, lon / factor});
    }
    final double[] path = new double[points.size() * 2];
    for (int i = 0; i < points.size(); i++)
    {
      path[2 * i] = points.get(i)[0];
      path[2 * i + 1] = points.get(i)[1];
    }
    return path;
  }

  /** The next signed number of an encoded polyline, or null where the text breaks off. */
  @Nullable
  private static Long nextValue(@NonNull String encoded, @NonNull int[] cursor)
  {
    long result = 0;
    int shift = 0;
    int chunk;
    do
    {
      if (cursor[0] >= encoded.length() || shift > 60)
        return null;
      chunk = encoded.charAt(cursor[0]++) - 63;
      result |= (long) (chunk & 0x1f) << shift;
      shift += 5;
    }
    while (chunk >= 0x20);
    return (result & 1) != 0 ? ~(result >> 1) : (result >> 1);
  }

  /** GTI's coarse vehicle type for a MOTIS mode, so that the sections treat both sources alike. */
  @NonNull
  static String simpleType(@Nullable String mode)
  {
    if (mode == null)
      return "BUS";
    switch (mode)
    {
    case "BUS":
    case "COACH":
    case "ODM":
    case "FLEX":
    case "RIDE_SHARING": return "BUS";
    case "FERRY": return "SHIP";
    case "AIRPLANE": return "AIRPLANE";
    case "WALK": return "FOOTPATH";
    // The rail modes from the U-Bahn to long-distance trains, and the few lifts and cable cars.
    default: return "TRAIN";
    }
  }

  /** The line as riders know it, such as "U3" or "25". */
  @Nullable
  private static String lineName(@NonNull JSONObject trip)
  {
    for (String key : new String[] {"routeShortName", "displayName", "tripShortName", "routeLongName"})
    {
      final String name = GtiClient.optString(trip, key);
      if (name != null)
        return name;
    }
    return null;
  }

  /** GTFS gives the track alone, so it gets the word for it in front, as GTI's platforms have. */
  @Nullable
  private static String platform(@Nullable String track, @NonNull String type, @NonNull String language)
  {
    if (track == null)
      return null;
    if (type.equals("TRAIN"))
      return ("de".equals(language) ? "Gleis " : "Platform ") + track;
    return "Pos. " + track;
  }

  /** A GTFS colour such as "0072BC" as an opaque colour, or 0 if there is none. */
  @VisibleForTesting
  static int parseColor(@Nullable String hex)
  {
    if (hex == null)
      return 0;
    final String digits = hex.startsWith("#") ? hex.substring(1) : hex;
    if (!digits.matches("[0-9a-fA-F]{6}"))
      return 0;
    return 0xFF000000 | Integer.parseInt(digits, 16);
  }

  /** Reads a time such as "2026-12-05T16:52:00Z". */
  @VisibleForTesting
  static long parseTime(@Nullable String iso)
  {
    if (iso == null)
      return GtiLeg.UNKNOWN_TIME;
    try
    {
      return OffsetDateTime.parse(iso).toInstant().toEpochMilli();
    }
    catch (DateTimeParseException e)
    {
      return GtiLeg.UNKNOWN_TIME;
    }
  }

  private static int delaySeconds(long scheduled, long actual)
  {
    if (scheduled == GtiLeg.UNKNOWN_TIME || actual == GtiLeg.UNKNOWN_TIME)
      return 0;
    return (int) ((actual - scheduled) / 1000);
  }

  private static long sortKey(long time)
  {
    return time == GtiLeg.UNKNOWN_TIME ? Long.MAX_VALUE : time;
  }

  private static long earliestEnd(@NonNull List<GtiRoute> routes)
  {
    long earliest = Long.MAX_VALUE;
    for (GtiRoute route : routes)
      earliest = Math.min(earliest, sortKey(route.getEndMillis()));
    return earliest;
  }

  @NonNull
  private static String latLon(double lat, double lon)
  {
    return String.format(Locale.ROOT, "%.6f,%.6f", lat, lon);
  }

  @NonNull
  private static String encode(@NonNull String value) throws GtiException
  {
    try
    {
      return URLEncoder.encode(value, "UTF-8");
    }
    catch (UnsupportedEncodingException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "UTF-8 is missing", e);
    }
  }

  @NonNull
  private static GtiException unreadable(@NonNull JSONException e)
  {
    return new GtiException(GtiException.Kind.SERVER, "Transitous sent an unreadable answer", e);
  }

  /** Sends one GET request and returns the body. HTTP errors become exceptions. */
  @WorkerThread
  @NonNull
  private String get(@NonNull String pathAndQuery) throws GtiException
  {
    HttpURLConnection connection = null;
    try
    {
      connection = (HttpURLConnection) URI.create(BASE_URL + pathAndQuery).toURL().openConnection();
      connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
      connection.setReadTimeout(READ_TIMEOUT_MS);
      connection.setUseCaches(false);
      connection.setRequestProperty("User-Agent", mUserAgent);
      connection.setRequestProperty("Accept", "application/json");

      final int status = connection.getResponseCode();
      final InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
      final String text = stream == null ? "" : readFully(stream);
      if (status == HTTP_TOO_MANY_REQUESTS)
        throw new GtiException(GtiException.Kind.RATE_LIMIT, "HTTP " + status);
      if (status >= 400)
        throw new GtiException(GtiException.Kind.SERVER, describeError(status, text));
      return text;
    }
    catch (IOException e)
    {
      throw new GtiException(GtiException.Kind.NETWORK, e.getMessage(), e);
    }
    finally
    {
      if (connection != null)
        connection.disconnect();
    }
  }

  /** MOTIS explains its errors in a JSON object with an "error" field, or in plain text. */
  @NonNull
  private static String describeError(int status, @NonNull String text)
  {
    try
    {
      final String error = GtiClient.optString(new JSONObject(text), "error");
      if (error != null)
        return error;
    }
    catch (JSONException e)
    {
      // Not JSON: the text itself may say what went wrong.
    }
    final String trimmed = text.trim();
    if (trimmed.isEmpty() || trimmed.length() > 120)
      return "HTTP " + status;
    return trimmed;
  }

  @NonNull
  private static String readFully(@NonNull InputStream stream) throws IOException
  {
    try (InputStream in = stream)
    {
      final ByteArrayOutputStream out = new ByteArrayOutputStream();
      final byte[] buffer = new byte[8192];
      int read;
      while ((read = in.read(buffer)) != -1)
        out.write(buffer, 0, read);
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
  }
}
