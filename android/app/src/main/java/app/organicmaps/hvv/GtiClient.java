package app.organicmaps.hvv;

import android.util.Base64;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A small client for Hochbahn's Geofox Thin Interface (GTI).
 *
 * <p>Every call is a JSON POST to https://gti.geofox.de/gti/public/&lt;method&gt;. GTI checks it with an HMAC-SHA1
 * of the exact request body, keyed with the password that HBT issued; the signature goes Base64-encoded into the
 * geofox-auth-signature header and the username into geofox-auth-user. Since the signature covers the bytes on the
 * wire, the body is serialized once and the same bytes are signed and sent.
 *
 * <p>All network methods block, so call them off the main thread. With the username "mock", {@link MockGti} answers
 * in GTI's place.
 */
public final class GtiClient
{
  private static final String BASE_URL = "https://gti.geofox.de/gti/public/";
  /** The GTI protocol version this client speaks. GTI shapes its answers to the version a client declares. */
  private static final int PROTOCOL_VERSION = 63;
  private static final int CONNECT_TIMEOUT_MS = 10_000;
  private static final int READ_TIMEOUT_MS = 15_000;
  private static final int HTTP_TOO_MANY_REQUESTS = 429;
  /** GTI's words for changing "ungern" and for walking "gern". Its usual ones are 4 and 1. */
  private static final String CHANGE_WORD = "8";
  private static final String WALK_WORD = "0";
  /** Whether GTI takes words for what the user likes, which it does as long as it hasn't refused them. */
  private static volatile boolean sTakesWords = true;

  @NonNull
  private final String mUser;
  @NonNull
  private final String mPassword;
  /** "de" or "en"; GTI translates remarks and service names, but never station names. */
  @NonNull
  private final String mLanguage;

  public GtiClient(@NonNull String user, @NonNull String password, @NonNull String language)
  {
    mUser = user;
    mPassword = password;
    mLanguage = language;
  }

  /** Whether this client answers from the mock rather than from GTI. */
  boolean isMock()
  {
    return MockGti.isMockUser(mUser);
  }

  /**
   * Asks checkName for the stations around a point. GTI returns at most ten of them and accepts a search radius of
   * up to 3000 m; every result carries its straight-line distance to the point.
   */
  @WorkerThread
  @NonNull
  public List<GtiStation> findStationsNear(double lat, double lon, int maxDistanceMeters, int maxResults)
      throws GtiException
  {
    return parseStations(call("checkName", checkNameRequest(lat, lon, maxDistanceMeters, maxResults)));
  }

  /**
   * Asks departureList for the next departures at a station, with real-time data, starting now.
   *
   * @param maxDepartures how many departures to return at most.
   * @param maxTimeOffsetMinutes how far ahead to look.
   */
  @WorkerThread
  @NonNull
  public List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int maxTimeOffsetMinutes)
      throws GtiException
  {
    return parseDepartures(
        call("departureList", departureListRequest(station, maxDepartures, maxTimeOffsetMinutes)));
  }

  /**
   * Asks checkName what lies at a point. GTI answers with the nearest address within 100 m, which is the form its
   * handbook suggests for passing a position to the route search.
   *
   * @return the place, or null if GTI knows nothing there.
   */
  @WorkerThread
  @Nullable
  public GtiPlace findPlaceAt(double lat, double lon) throws GtiException
  {
    final List<GtiPlace> places = parsePlaces(call("checkName", placeRequest(lat, lon)));
    return places.isEmpty() ? null : places.get(0);
  }

  /**
   * Asks getRoute for the next connections from one place to another, leaving now, with real-time data and the
   * geometry of every leg.
   *
   * @param count how many connections to return at most.
   * @return the connections in the order they leave.
   */
  @WorkerThread
  @NonNull
  public List<GtiRoute> getRoutes(@NonNull GtiPlace start, @NonNull GtiPlace dest, int count) throws GtiException
  {
    return getRoutes(start, dest, count, TransitSource.Options.NOW);
  }

  /** Asks getRoute as {@link #getRoutes(GtiPlace, GtiPlace, int)} does, for the time that the options name. */
  @WorkerThread
  @NonNull
  List<GtiRoute> getRoutes(@NonNull GtiPlace start, @NonNull GtiPlace dest, int count,
                           @NonNull TransitSource.Options options) throws GtiException
  {
    return parseRoutes(call("getRoute", routeRequest(start, dest, count, options)), count);
  }

  /**
   * The same for somebody who would rather walk than change, with the walks timed for their own pace. If GTI doesn't
   * take the words for that, the connections are those that everybody gets, now and later on.
   */
  @WorkerThread
  @NonNull
  List<GtiRoute> getRoutesToTaste(@NonNull GtiPlace start, @NonNull GtiPlace dest, int count,
                                  @NonNull TransitSource.Options options) throws GtiException
  {
    if (!sTakesWords)
      return getRoutes(start, dest, count, options);
    try
    {
      return parseRoutes(call("getRoute", withTaste(routeRequest(start, dest, count, options), paceWord())), count);
    }
    catch (GtiException e)
    {
      if (e.getKind() != GtiException.Kind.SERVER)
        throw e;
      final List<GtiRoute> routes = getRoutes(start, dest, count, options);
      sTakesWords = false;
      return routes;
    }
  }

  /** GTI's word for the pace that connections are searched for. */
  static int paceWord()
  {
    return sTakesWords ? HvvPace.toGti(HvvPace.get()) : 0;
  }

  @VisibleForTesting
  @NonNull
  static JSONObject withTaste(@NonNull JSONObject request, int pace) throws GtiException
  {
    try
    {
      final JSONArray penalties = new JSONArray();
      penalties.put(new JSONObject().put("name", "ChangeEvent").put("value", CHANGE_WORD));
      penalties.put(new JSONObject().put("name", "Walker").put("value", WALK_WORD));
      if (pace != 0)
        penalties.put(new JSONObject().put("name", "AnyHandicap").put("value", String.valueOf(pace)));
      request.put("penalties", penalties);
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not build the getRoute request", e);
    }
    return request;
  }

  /**
   * Asks departureCourse for the latest times of a ride from getRoute. {@link GtiLeg} keeps the key for it in the
   * ride's trip name. GTI finds the trip by its number if it gave one, and otherwise by the line, the station, the time
   * and the direction. A number that leads nowhere is tried without.
   *
   * @return the ride with the latest times and the stops it calls at, or null if GTI doesn't know it.
   */
  @WorkerThread
  @Nullable
  public GtiLeg getCourse(@NonNull GtiLeg ride) throws GtiException
  {
    final String tripId = ride.getTripId();
    if (tripId == null)
      return null;
    final JSONObject key;
    try
    {
      key = new JSONObject(tripId);
    }
    catch (JSONException e)
    {
      // The trip comes from another source when the login changed while following.
      return null;
    }
    GtiLeg fresh = null;
    if (key.has("serviceId"))
    {
      try
      {
        fresh = parseCourse(call("departureCourse", courseRequest(key, true)), ride);
      }
      catch (GtiException e)
      {
        if (e.getKind() != GtiException.Kind.SERVER)
          throw e;
      }
    }
    if (fresh == null)
      fresh = parseCourse(call("departureCourse", courseRequest(key, false)), ride);
    return fresh;
  }

  /** A WGS 84 coordinate as GTI writes it, with the longitude in x and the latitude in y. */
  @NonNull
  static JSONObject coordinate(double lat, double lon) throws JSONException
  {
    final JSONObject coordinate = new JSONObject();
    coordinate.put("x", lon);
    coordinate.put("y", lat);
    coordinate.put("type", "EPSG_4326");
    return coordinate;
  }

  @VisibleForTesting
  @NonNull
  static JSONObject checkNameRequest(double lat, double lon, int maxDistanceMeters, int maxResults)
      throws GtiException
  {
    final JSONObject request = new JSONObject();
    try
    {
      final JSONObject theName = new JSONObject();
      theName.put("type", "STATION");
      theName.put("coordinate", coordinate(lat, lon));
      request.put("theName", theName);
      request.put("maxList", maxResults);
      request.put("maxDistance", maxDistanceMeters);
      request.put("coordinateType", "EPSG_4326");
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not build the checkName request", e);
    }
    return request;
  }

  @VisibleForTesting
  @NonNull
  static JSONObject departureListRequest(@NonNull GtiStation station, int maxDepartures, int maxTimeOffsetMinutes)
      throws GtiException
  {
    final JSONObject request = new JSONObject();
    try
    {
      final JSONObject time = new JSONObject();
      // GTI understands these two words as the current date and time.
      time.put("date", "heute");
      time.put("time", "jetzt");
      request.put("station", station.toSdName());
      request.put("time", time);
      request.put("maxList", maxDepartures);
      request.put("maxTimeOffset", maxTimeOffsetMinutes);
      request.put("useRealtime", true);
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not build the departureList request", e);
    }
    return request;
  }

  @VisibleForTesting
  @NonNull
  static JSONObject placeRequest(double lat, double lon) throws GtiException
  {
    final JSONObject request = new JSONObject();
    try
    {
      final JSONObject theName = new JSONObject();
      theName.put("type", "COORDINATE");
      theName.put("coordinate", coordinate(lat, lon));
      request.put("theName", theName);
      request.put("maxList", 1);
      request.put("coordinateType", "EPSG_4326");
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not build the checkName request", e);
    }
    return request;
  }

  @VisibleForTesting
  @NonNull
  static JSONObject routeRequest(@NonNull GtiPlace start, @NonNull GtiPlace dest, int count) throws GtiException
  {
    return routeRequest(start, dest, count, TransitSource.Options.NOW);
  }

  @VisibleForTesting
  @NonNull
  static JSONObject routeRequest(@NonNull GtiPlace start, @NonNull GtiPlace dest, int count,
                                 @NonNull TransitSource.Options options) throws GtiException
  {
    final JSONObject request = new JSONObject();
    try
    {
      request.put("start", start.toSdName());
      request.put("dest", dest.toSdName());
      request.put("time", GtiLeg.gtiTime(options.mTimeMillis));
      request.put("timeIsDeparture", !options.mArriveBy);
      // The connection that leaves first from the time on, and the ones after it. When arriving by the time, the
      // one that arrives last before it, and the ones before it.
      request.put("schedulesBefore", options.mArriveBy ? Math.max(0, count - 1) : 0);
      request.put("schedulesAfter", options.mArriveBy ? 0 : Math.max(0, count - 1));
      request.put("realtime", "REALTIME");
      request.put("withPaths", true);
      // Following a connection uses them to warn at the stop before the one to get off at.
      request.put("intermediateStops", true);
      request.put("toStartBy", "FOOTPATH");
      request.put("toDestBy", "FOOTPATH");
      request.put("returnPartialTickets", false);
      request.put("coordinateType", "EPSG_4326");
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not build the getRoute request", e);
    }
    return request;
  }

  @VisibleForTesting
  @NonNull
  static JSONObject courseRequest(@NonNull JSONObject key, boolean withServiceId) throws GtiException
  {
    final JSONObject request = new JSONObject();
    try
    {
      request.put("lineKey", key.getString("lineKey"));
      request.put("station", key.getJSONObject("station"));
      request.put("time", key.getString("time"));
      final String direction = optString(key, "direction");
      if (direction != null)
        request.put("direction", direction);
      if (withServiceId && key.has("serviceId"))
        request.put("serviceId", key.getInt("serviceId"));
      request.put("segments", "ALL");
      request.put("showPath", false);
      request.put("coordinateType", "EPSG_4326");
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not build the departureCourse request", e);
    }
    return request;
  }

  /**
   * Reads a departureCourse answer into the ride it was asked for: its times and delays where it is boarded and left,
   * the stops on the way with theirs, its platform, whether it is canceled, and the way of its vehicle. Each course
   * element is the way from one stop to the next.
   *
   * @return the ride, or null if the course doesn't pass the ride's stations in order.
   */
  @VisibleForTesting
  @Nullable
  static GtiLeg parseCourse(@NonNull JSONObject response, @NonNull GtiLeg ride) throws GtiException
  {
    final String returnCode = optString(response, "returnCode");
    if (!"OK".equals(returnCode))
      throw new GtiException(GtiException.Kind.SERVER, describeError(response, returnCode));
    final JSONArray elements = response.optJSONArray("courseElements");
    if (elements == null)
      return null;
    carryDelays(elements);

    int board = -1;
    for (int i = 0; i < elements.length() && board < 0; i++)
    {
      final JSONObject element = elements.optJSONObject(i);
      if (element != null && isStation(element.optJSONObject("fromStation"), ride.getFromStopId(), ride.getFromName()))
        board = i;
    }
    int alight = -1;
    for (int i = Math.max(0, board); board >= 0 && i < elements.length() && alight < 0; i++)
    {
      final JSONObject element = elements.optJSONObject(i);
      if (element != null && isStation(element.optJSONObject("toStation"), ride.getToStopId(), ride.getToName()))
        alight = i;
    }
    if (alight < 0)
      return null;

    final JSONObject first = elements.optJSONObject(board);
    final JSONObject last = elements.optJSONObject(alight);
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    for (int i = board; i < alight; i++)
    {
      final JSONObject arriving = elements.optJSONObject(i);
      final JSONObject leaving = elements.optJSONObject(i + 1);
      if (arriving == null || leaving == null)
        return null;
      final JSONObject station = arriving.optJSONObject("toStation");
      final JSONObject coordinate = station == null ? null : station.optJSONObject("coordinate");
      stops.add(new GtiLeg.Stop(station == null ? null : optString(station, "name"),
                                station == null ? null : optString(station, "id"),
                                coordinate == null ? Double.NaN : coordinate.optDouble("y", Double.NaN),
                                coordinate == null ? Double.NaN : coordinate.optDouble("x", Double.NaN),
                                withDelay(GtiLeg.parseDateTime(optString(arriving, "arrTime")),
                                          arriving.optInt("arrDelay", 0)),
                                withDelay(GtiLeg.parseDateTime(optString(leaving, "depTime")),
                                          leaving.optInt("depDelay", 0))));
    }

    String platform = optString(first, "fromRealtimePlatform");
    if (platform == null)
      platform = optString(first, "fromPlatform");
    final boolean cancelled = response.optBoolean("cancelled", false) || first.optBoolean("fromCancelled", false)
                           || last.optBoolean("toCancelled", false);
    final long departure = GtiLeg.parseDateTime(optString(first, "depTime"));
    final long arrival = GtiLeg.parseDateTime(optString(last, "arrTime"));
    if (departure == GtiLeg.UNKNOWN_TIME || arrival == GtiLeg.UNKNOWN_TIME)
      return null;
    return new GtiLeg(ride.getType(), ride.getLine(), ride.getDirection(), ride.getFromName(), ride.getToName(),
                      platform != null ? platform : ride.getPlatform(), departure, arrival, first.optInt("depDelay", 0),
                      last.optInt("arrDelay", 0), cancelled, ride.getPath(), ride.getColor())
        .withStops(stops)
        .withTrip(ride.getTripId(), ride.getFromStopId(), ride.getToStopId())
        .withNotices(ride.getNotices())
        .withCourse(readCourse(elements, board, alight, ride));
  }

  /**
   * Gives the times without a delay that come after a late one the same delay. GTI gives a vehicle in time a delay of
   * 0, so a missing one says that it doesn't know, and a late vehicle stays late.
   */
  private static void carryDelays(@NonNull JSONArray elements) throws GtiException
  {
    int delay = 0;
    for (int i = 0; i < elements.length(); i++)
    {
      final JSONObject element = elements.optJSONObject(i);
      if (element == null)
        continue;
      for (String key : new String[] {"depDelay", "arrDelay"})
      {
        if (!element.isNull(key))
          delay = element.optInt(key, 0);
        else if (delay > 0)
        {
          try
          {
            element.put(key, delay);
          }
          catch (JSONException e)
          {
            throw new GtiException(GtiException.Kind.SERVER, "Could not read the course", e);
          }
        }
      }
    }
  }

  /**
   * Reads the way of a ride's vehicle from its first stop to the one where the ride is left. GTI gives the delays
   * only with live data.
   */
  @NonNull
  private static HvvCourse readCourse(@NonNull JSONArray elements, int board, int alight, @NonNull GtiLeg ride)
  {
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    final long[] planned = new long[alight + 2];
    boolean live = false;
    for (int i = 0; i <= alight + 1; i++)
    {
      final JSONObject arriving = i == 0 ? null : elements.optJSONObject(i - 1);
      final JSONObject leaving = i > alight ? null : elements.optJSONObject(i);
      JSONObject station = arriving == null ? null : arriving.optJSONObject("toStation");
      if (station == null)
        station = leaving == null ? new JSONObject() : leaving.optJSONObject("fromStation");
      final JSONObject coordinate = station == null ? null : station.optJSONObject("coordinate");
      long arrival = GtiLeg.UNKNOWN_TIME;
      if (arriving != null)
      {
        live |= !arriving.isNull("arrDelay");
        arrival = withDelay(GtiLeg.parseDateTime(optString(arriving, "arrTime")), arriving.optInt("arrDelay", 0));
      }
      planned[i] = GtiLeg.UNKNOWN_TIME;
      if (leaving != null)
      {
        live |= !leaving.isNull("depDelay");
        planned[i] = GtiLeg.parseDateTime(optString(leaving, "depTime"));
      }
      stops.add(new GtiLeg.Stop(
          station == null ? null : optString(station, "name"), station == null ? null : optString(station, "id"),
          coordinate == null ? Double.NaN : coordinate.optDouble("y", Double.NaN),
          coordinate == null ? Double.NaN : coordinate.optDouble("x", Double.NaN), arrival,
          leaving == null ? GtiLeg.UNKNOWN_TIME : withDelay(planned[i], leaving.optInt("depDelay", 0))));
    }
    return new HvvCourse(stops, board, planned, live, System.currentTimeMillis(),
                         Collections.singletonList(new HvvCourse.Track(board, alight + 1, ride.getPath())))
        .withTracksOf(ride.getCourse());
  }

  /** Whether an SDName of a course is the station by GTI's id or by its name. A line passes each name only once. */
  private static boolean isStation(@Nullable JSONObject station, @Nullable String id, @Nullable String name)
  {
    if (station == null)
      return false;
    final String stationId = optString(station, "id");
    if (id != null && id.equals(stationId))
      return true;
    final String stationName = optString(station, "name");
    return name != null && stationName != null
        && HvvDepartures.normalize(name).equals(HvvDepartures.normalize(stationName));
  }

  private static long withDelay(long millis, int delaySeconds)
  {
    return millis == GtiLeg.UNKNOWN_TIME ? GtiLeg.UNKNOWN_TIME : millis + delaySeconds * 1000L;
  }

  @VisibleForTesting
  @NonNull
  static List<GtiStation> parseStations(@NonNull JSONObject response) throws GtiException
  {
    final String returnCode = optString(response, "returnCode");
    // Nothing nearby is not an error for us: the stop simply lies outside GTI's network.
    if (!"OK".equals(returnCode))
    {
      if ("ERROR_COMM".equals(returnCode))
        throw new GtiException(GtiException.Kind.SERVER, describeError(response, returnCode));
      return new ArrayList<>();
    }

    final List<GtiStation> stations = new ArrayList<>();
    final JSONArray results = response.optJSONArray("results");
    if (results == null)
      return stations;
    for (int i = 0; i < results.length(); i++)
    {
      final JSONObject entry = results.optJSONObject(i);
      final GtiStation station = entry == null ? null : GtiStation.fromJson(entry);
      if (station != null)
        stations.add(station);
    }
    return stations;
  }

  @VisibleForTesting
  @NonNull
  static List<GtiDeparture> parseDepartures(@NonNull JSONObject response) throws GtiException
  {
    final String returnCode = optString(response, "returnCode");
    if (!"OK".equals(returnCode))
      throw new GtiException(GtiException.Kind.SERVER, describeError(response, returnCode));

    final List<GtiDeparture> departures = new ArrayList<>();
    final JSONArray entries = response.optJSONArray("departures");
    if (entries == null)
      return departures;
    for (int i = 0; i < entries.length(); i++)
    {
      final JSONObject entry = entries.optJSONObject(i);
      final GtiDeparture departure = entry == null ? null : GtiDeparture.fromJson(entry);
      if (departure != null)
        departures.add(departure);
    }
    return departures;
  }

  @VisibleForTesting
  @NonNull
  static List<GtiPlace> parsePlaces(@NonNull JSONObject response) throws GtiException
  {
    final String returnCode = optString(response, "returnCode");
    if (!"OK".equals(returnCode))
    {
      if ("ERROR_COMM".equals(returnCode))
        throw new GtiException(GtiException.Kind.SERVER, describeError(response, returnCode));
      return new ArrayList<>();
    }

    final List<GtiPlace> places = new ArrayList<>();
    final JSONArray results = response.optJSONArray("results");
    if (results == null)
      return places;
    for (int i = 0; i < results.length(); i++)
    {
      final JSONObject entry = results.optJSONObject(i);
      final GtiPlace place = entry == null ? null : GtiPlace.fromJson(entry);
      if (place != null)
        places.add(place);
    }
    return places;
  }

  @VisibleForTesting
  @NonNull
  static List<GtiRoute> parseRoutes(@NonNull JSONObject response, int maxRoutes) throws GtiException
  {
    final String returnCode = optString(response, "returnCode");
    // ERROR_ROUTE means that GTI found no connection; START_NOT_FOUND and DEST_NOT_FOUND that it did not know a place.
    if (returnCode != null && (returnCode.equals("ERROR_ROUTE") || returnCode.endsWith("_NOT_FOUND")))
      throw new GtiException(GtiException.Kind.NO_ROUTE, describeError(response, returnCode));
    if (!"OK".equals(returnCode))
      throw new GtiException(GtiException.Kind.SERVER, describeError(response, returnCode));

    // With real-time data GTI sends both lists, and the real-time one is the one to trust.
    JSONArray schedules = response.optJSONArray("realtimeSchedules");
    if (schedules == null || schedules.length() == 0)
      schedules = response.optJSONArray("schedules");
    final List<GtiRoute> routes = new ArrayList<>();
    if (schedules == null)
      return routes;
    for (int i = 0; i < schedules.length(); i++)
    {
      final JSONObject entry = schedules.optJSONObject(i);
      final GtiRoute route = entry == null ? null : GtiRoute.fromJson(entry);
      if (route != null)
        routes.add(route);
    }
    Collections.sort(routes, (a, b) -> Long.compare(sortKey(a), sortKey(b)));
    return routes.size() > maxRoutes ? new ArrayList<>(routes.subList(0, maxRoutes)) : routes;
  }

  private static long sortKey(@NonNull GtiRoute route)
  {
    final long start = route.getStartMillis();
    return start == GtiLeg.UNKNOWN_TIME ? Long.MAX_VALUE : start;
  }

  /**
   * Sends one signed request and returns the parsed answer. HTTP errors become exceptions; GTI's own returnCode is
   * left to the caller, since "nothing found" means different things for different methods.
   */
  @WorkerThread
  @NonNull
  private JSONObject call(@NonNull String method, @NonNull JSONObject request) throws GtiException
  {
    final byte[] body;
    final String signature;
    try
    {
      request.put("version", PROTOCOL_VERSION);
      request.put("language", mLanguage);
      body = request.toString().getBytes(StandardCharsets.UTF_8);
      signature = sign(mPassword, body);
    }
    catch (JSONException | GeneralSecurityException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not prepare the " + method + " request", e);
    }

    if (MockGti.isMockUser(mUser))
      return MockGti.answer(method, request, mPassword);

    HttpURLConnection connection = null;
    try
    {
      connection = (HttpURLConnection) URI.create(BASE_URL + method).toURL().openConnection();
      connection.setRequestMethod("POST");
      connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
      connection.setReadTimeout(READ_TIMEOUT_MS);
      connection.setUseCaches(false);
      connection.setDoOutput(true);
      connection.setFixedLengthStreamingMode(body.length);
      connection.setRequestProperty("Content-Type", "application/json");
      connection.setRequestProperty("Accept", "application/json");
      connection.setRequestProperty("geofox-auth-type", "HmacSHA1");
      connection.setRequestProperty("geofox-auth-user", mUser);
      connection.setRequestProperty("geofox-auth-signature", signature);
      try (OutputStream out = connection.getOutputStream())
      {
        out.write(body);
      }

      final int status = connection.getResponseCode();
      final InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
      final String text = stream == null ? "" : readFully(stream);
      if (status == HttpURLConnection.HTTP_UNAUTHORIZED || status == HttpURLConnection.HTTP_FORBIDDEN)
        throw new GtiException(GtiException.Kind.AUTH, describeError(text, "HTTP " + status));
      if (status == HTTP_TOO_MANY_REQUESTS)
        throw new GtiException(GtiException.Kind.RATE_LIMIT, describeError(text, "HTTP " + status));
      if (status >= 400)
        throw new GtiException(GtiException.Kind.SERVER, describeError(text, "HTTP " + status));
      return new JSONObject(text);
    }
    catch (IOException e)
    {
      throw new GtiException(GtiException.Kind.NETWORK, e.getMessage(), e);
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "GTI sent an unreadable " + method + " response", e);
    }
    finally
    {
      if (connection != null)
        connection.disconnect();
    }
  }

  /** The Base64 HMAC-SHA1 of the body, keyed with the password: the value of geofox-auth-signature. */
  @VisibleForTesting
  @NonNull
  static String sign(@NonNull String password, @NonNull byte[] body) throws GeneralSecurityException
  {
    return Base64.encodeToString(hmacSha1(password, body), Base64.NO_WRAP);
  }

  @VisibleForTesting
  @NonNull
  static byte[] hmacSha1(@NonNull String password, @NonNull byte[] body) throws GeneralSecurityException
  {
    final Mac mac = Mac.getInstance("HmacSHA1");
    mac.init(new SecretKeySpec(password.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
    return mac.doFinal(body);
  }

  /**
   * Reads a string value, treating a missing key, JSON null and the empty string alike. Android's
   * {@link JSONObject#optString(String)} would turn a JSON null into the text "null".
   */
  @Nullable
  static String optString(@NonNull JSONObject json, @NonNull String key)
  {
    if (json.isNull(key))
      return null;
    final String value = json.optString(key, "");
    return value.isEmpty() ? null : value;
  }

  @NonNull
  private static String describeError(@NonNull JSONObject response, @Nullable String fallback)
  {
    String message = optString(response, "errorText");
    if (message == null)
      message = optString(response, "errorDevInfo");
    if (message == null)
      message = optString(response, "message");
    if (message != null)
      return message;
    return fallback == null ? "Unknown GTI error" : fallback;
  }

  @NonNull
  private static String describeError(@NonNull String responseText, @NonNull String fallback)
  {
    try
    {
      return describeError(new JSONObject(responseText), fallback);
    }
    catch (JSONException e)
    {
      return fallback;
    }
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
