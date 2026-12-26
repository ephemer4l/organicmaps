package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.cities.Shape;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Transitous, a public transport routing service that volunteers run for open-source apps. It is used without a
 * Geofox login, and everywhere outside the HVV area. It speaks the MOTIS API and covers much of Europe. For Germany it
 * has the national timetable and its real-time data, and both take in the long-distance trains. Its walks are routed
 * on OpenStreetMap, so they follow the streets.
 *
 * <p>Its terms ask every request to name the app and a contact, ask the app to credit it with a link to the sources of
 * its data, and ask apps to stay light. Departure boards from here are refreshed once a minute, and routes are only
 * planned on request.
 */
final class TransitousSource implements TransitSource
{
  static final String ID = "transitous";
  private static final String BASE_URL = "https://api.transitous.org/api/";
  private static final String CONTACT = "https://github.com/ephemer4l/organicmaps";
  private static final String CREDIT_URL = "https://transitous.org/sources/";
  private static final int CONNECT_TIMEOUT_MS = 10_000;
  private static final int READ_TIMEOUT_MS = 20_000;
  private static final int HTTP_TOO_MANY_REQUESTS = 429;
  private static final int MAX_STOP_RESULTS = 10;
  private static final long REFRESH_INTERVAL_MS = 60_000;
  /** Nobody rides longer than this to the first stop or from the last one. */
  private static final int MAX_BIKE_S = 25 * 60;
  /** A departure that left longer ago than this is no longer on the board. */
  private static final long DEPARTED_SLACK_MS = 60_000;
  /** What the Deutschlandticket covers: everything but long-distance trains, coaches, planes and taxis on demand. */
  private static final String REGIONAL_MODES =
      "TRAM,SUBWAY,FERRY,BUS,REGIONAL_RAIL,SUBURBAN,FUNICULAR,AERIAL_LIFT,OTHER";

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
    return ID;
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
  public List<GtiRoute> getRoutes(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options)
      throws GtiException
  {
    // The language is for the notices about disruptions. Few of them come in English.
    final String query = planQuery(from, to, count, options) + walkQuery(from, to) + paceQuery(getPlanningPace())
                       + "&language=" + mLanguage;
    try
    {
      return HvvTracks.onStreets(
          parseRoutes(new JSONObject(get(query)), count, options.mArriveBy, to.mName, mLanguage));
    }
    catch (JSONException e)
    {
      throw unreadable(e);
    }
  }

  /**
   * The connections for somebody who rides their bicycle to the first stop.
   *
   * @param takesBike whether they take it along and ride on from the last stop, or else leave it at the first one.
   */
  @WorkerThread
  @NonNull
  List<GtiRoute> getRoutesWithBike(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options,
                                   boolean takesBike) throws GtiException
  {
    final String query = planQuery(from, to, count, options) + bikeQuery(takesBike, HvvBikePace.get())
                       + paceQuery(getPlanningPace()) + "&language=" + mLanguage;
    try
    {
      return HvvTracks.onStreets(
          parseRoutes(new JSONObject(get(query)), count, options.mArriveBy, to.mName, mLanguage));
    }
    catch (JSONException e)
    {
      throw unreadable(e);
    }
  }

  /** How long the user walks to a stop or from one at most, in seconds. The server's own limit is 15 minutes. */
  private static long maxToStop()
  {
    return Math.round(OfflineSource.MAX_TO_STOP_M / HvvPace.get());
  }

  /** The part of a plan request that says how far the user walks. It also asks for walks all the way up to an hour. */
  @VisibleForTesting
  @NonNull
  static String walkQuery(@NonNull Start from, @NonNull Destination to)
  {
    final long max = maxToStop();
    final double meters = HvvDepartures.distanceMeters(from.mLat, from.mLon, to.mLat, to.mLon);
    final boolean isWalkable =
        !Double.isNaN(meters) && OfflineSource.walkSeconds(meters) <= OfflineSource.LONGEST_WALK_S;
    return "&maxPreTransitTime=" + max + "&maxPostTransitTime=" + max
  + (isWalkable ? "&maxDirectTime=" + OfflineSource.LONGEST_WALK_S : "");
  }

  /** The part of a plan request that puts the user on their bicycle, and on trains that take it along. */
  @VisibleForTesting
  @NonNull
  static String bikeQuery(boolean takesBike, double pace)
  {
    final String max = String.valueOf(MAX_BIKE_S);
    // The usual speed of MOTIS, rounded to a tenth as the one for walking is.
    final double speed = Math.round(42 * pace) / 10.0;
    final String toStop = "&preTransitModes=BIKE&maxPreTransitTime=" + max + "&cyclingSpeed=" + speed;
    return takesBike ? toStop + "&postTransitModes=BIKE&maxPostTransitTime=" + max + "&requireBikeTransport=true"
                     : toStop + "&maxPostTransitTime=" + maxToStop();
  }

  /**
   * The plan request for a search. Routed transfers make the walks between two stops follow the paths as well. The
   * server doesn't know what a change is worth, so it is asked for more connections than needed to pick from.
   */
  @VisibleForTesting
  @NonNull
  static String planQuery(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options)
      throws GtiException
  {
    final StringBuilder query = new StringBuilder("v6/plan?fromPlace=");
    query.append(from.mStopId != null ? encode(from.mStopId) : latLon(from.mLat, from.mLon));
    query.append("&toPlace=").append(latLon(to.mLat, to.mLon));
    query.append("&numItineraries=").append(2 * count).append("&detailedTransfers=true&useRoutedTransfers=true");
    if (options.mTimeMillis != 0)
    {
      final String time = Instant.ofEpochMilli(options.mTimeMillis).truncatedTo(ChronoUnit.SECONDS).toString();
      query.append("&time=").append(encode(time));
      if (options.mArriveBy)
        query.append("&arriveBy=true");
    }
    // MOTIS splits the list at its commas, so they stay as they are.
    if (options.mRegionalOnly)
      query.append("&transitModes=").append(REGIONAL_MODES);
    return query.toString();
  }

  /** The part of a plan request that tells how fast the user walks. MOTIS reckons with the usual pace by itself. */
  @VisibleForTesting
  @NonNull
  static String paceQuery(double pace)
  {
    return pace == HvvPace.USUAL ? "" : "&pedestrianSpeed=" + pace;
  }

  /** The pace rounded to a tenth, which is as much as a stranger needs to know. */
  @Override
  public double getPlanningPace()
  {
    return Math.round(HvvPace.get() * 10) / 10.0;
  }

  @WorkerThread
  @Nullable
  @Override
  public GtiLeg refreshRide(@NonNull GtiLeg ride) throws GtiException
  {
    final String tripId = ride.getTripId();
    if (tripId == null)
      return null;
    // The ride keeps the shape it was drawn with. The vehicle's way there is only asked for once.
    final HvvCourse known = ride.getCourse();
    final boolean detailed = known == null || !known.hasTrackFrom(0);
    final String query = "v6/trip?tripId=" + encode(tripId) + "&detailedLegs=" + detailed;
    try
    {
      return parseTrip(new JSONObject(get(query)), ride, mLanguage);
    }
    catch (JSONException e)
    {
      throw unreadable(e);
    }
  }

  @Override
  public boolean canLeaveOutLongDistance()
  {
    return true;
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
   * Reads the best connections of a plan answer, in the order they leave. A walk all the way comes first when it is as
   * good as the best of them, and a connection that takes longer than walking is left out.
   */
  @VisibleForTesting
  @NonNull
  static List<GtiRoute> parseRoutes(@NonNull JSONObject response, int maxRoutes, boolean arriveBy,
                                    @Nullable String destName, @NonNull String language)
  {
    final JSONArray direct = response.optJSONArray("direct");
    final GtiRoute walk = direct == null ? null : parseItinerary(direct.optJSONObject(0), destName, language);
    final List<GtiRoute> routes = new ArrayList<>();
    final JSONArray itineraries = response.optJSONArray("itineraries");
    if (itineraries != null)
    {
      for (int i = 0; i < itineraries.length(); i++)
      {
        final GtiRoute route = parseItinerary(itineraries.optJSONObject(i), destName, language);
        if (route != null && (walk == null || route.getDurationMinutes() < walk.getDurationMinutes()))
          routes.add(route);
      }
    }
    if (walk != null)
    {
      boolean isBest = true;
      for (GtiRoute route : routes)
        isBest &= GtiRoute.compare(walk, route, arriveBy) <= 0;
      if (isBest)
        routes.add(0, walk);
    }
    return GtiRoute.pickBest(routes, maxRoutes, arriveBy);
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
    final String type = walk && betweenRides ? "CHANGE" : simpleType(mode);
    // Whether the user gets there by themselves.
    final boolean own = walk || type.equals(BikeWays.LEG_TYPE);
    final long scheduledStart = parseTime(GtiClient.optString(leg, "scheduledStartTime"));
    final long scheduledEnd = parseTime(GtiClient.optString(leg, "scheduledEndTime"));
    final long start = parseTime(GtiClient.optString(leg, "startTime"));
    final long end = parseTime(GtiClient.optString(leg, "endTime"));
    String track = GtiClient.optString(from, "track");
    if (track == null)
      track = GtiClient.optString(from, "scheduledTrack");
    final boolean cancelled =
        leg.optBoolean("cancelled", false) || from.optBoolean("cancelled", false) || to.optBoolean("cancelled", false);
    final String toName = own && destName != null ? destName : GtiClient.optString(to, "name");

    final GtiLeg parsed =
        new GtiLeg(type, own ? null : lineName(leg), GtiClient.optString(leg, "headsign"),
                   GtiClient.optString(from, "name"), toName, own ? null : platform(track, type, language),
                   scheduledStart != GtiLeg.UNKNOWN_TIME ? scheduledStart : start,
                   scheduledEnd != GtiLeg.UNKNOWN_TIME ? scheduledEnd : end, delaySeconds(scheduledStart, start),
                   delaySeconds(scheduledEnd, end), cancelled, path(leg, from, to),
                   own ? 0 : parseColor(GtiClient.optString(leg, "routeColor")));
    if (own)
      return walk ? withWalkDetails(parsed, leg.optJSONArray("steps")) : parsed;
    return parsed.withStops(readStops(leg.optJSONArray("intermediateStops"), 0, Integer.MAX_VALUE))
        .withTrip(GtiClient.optString(leg, "tripId"), GtiClient.optString(from, "stopId"),
                  GtiClient.optString(to, "stopId"))
        .withNotices(HvvNotice.fromTransitous(leg.optJSONArray("alerts"), parsed.getDepartureMillis(),
                                              parsed.getArrivalMillis()));
  }

  /**
   * Reads some of the places that a ride calls at as its stops on the way.
   *
   * @param begin the first place to read.
   * @param end the place after the last one to read.
   */
  @Nullable
  private static List<GtiLeg.Stop> readStops(@Nullable JSONArray places, int begin, int end)
  {
    if (places == null)
      return null;
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    for (int i = Math.max(0, begin); i < Math.min(end, places.length()); i++)
    {
      final JSONObject place = places.optJSONObject(i);
      if (place != null)
        stops.add(readStop(place));
    }
    return stops;
  }

  @NonNull
  private static GtiLeg.Stop readStop(@NonNull JSONObject place)
  {
    return new GtiLeg.Stop(GtiClient.optString(place, "name"), GtiClient.optString(place, "stopId"),
                           place.optDouble("lat", Double.NaN), place.optDouble("lon", Double.NaN),
                           expectedTime(place, "arrival", "scheduledArrival"),
                           expectedTime(place, "departure", "scheduledDeparture"));
  }

  /** The live time of a place where there is one, and the timetable's otherwise. */
  private static long expectedTime(@NonNull JSONObject place, @NonNull String liveKey, @NonNull String scheduledKey)
  {
    final long live = parseTime(GtiClient.optString(place, liveKey));
    return live != GtiLeg.UNKNOWN_TIME ? live : parseTime(GtiClient.optString(place, scheduledKey));
  }

  /**
   * Adds what the steps of a walk tell about its way out of a station: where it comes up to the street after
   * stairs, escalators or lifts, and the first street it follows from there.
   */
  @VisibleForTesting
  @NonNull
  static GtiLeg withWalkDetails(@NonNull GtiLeg walk, @Nullable JSONArray steps)
  {
    if (steps == null || steps.length() == 0)
      return walk;

    // The first step on the street after one on another level, or -1.
    boolean offStreet = false;
    int surfaceStep = -1;
    for (int i = 0; i < steps.length() && surfaceStep < 0; i++)
    {
      final JSONObject step = steps.optJSONObject(i);
      if (step == null)
        continue;
      if (!isOnStreet(step))
        offStreet = true;
      else if (offStreet)
        surfaceStep = i;
    }

    double[] surfacePoint = null;
    if (surfaceStep >= 0)
    {
      surfacePoint = firstPoint(steps.optJSONObject(surfaceStep));
      if (surfacePoint == null)
        surfacePoint = lastPoint(steps.optJSONObject(surfaceStep - 1));
    }

    // A walk that never comes up has no street to name.
    String streetName = null;
    if (!offStreet || surfaceStep >= 0)
    {
      for (int i = Math.max(0, surfaceStep); i < steps.length() && streetName == null; i++)
      {
        final JSONObject step = steps.optJSONObject(i);
        if (step != null && isOnStreet(step))
          streetName = GtiClient.optString(step, "streetName");
      }
    }
    return walk.withWalk(streetName, surfacePoint, offStreet);
  }

  /** Steps on the street have level 0, which OpenStreetMap gives everything that has no level of its own. */
  private static boolean isOnStreet(@NonNull JSONObject step)
  {
    return step.optDouble("fromLevel", 0) == 0 && step.optDouble("toLevel", 0) == 0;
  }

  @Nullable
  private static double[] firstPoint(@Nullable JSONObject step)
  {
    final double[] points = stepPoints(step);
    return points.length < 2 ? null : new double[] {points[0], points[1]};
  }

  @Nullable
  private static double[] lastPoint(@Nullable JSONObject step)
  {
    final double[] points = stepPoints(step);
    final int n = points.length;
    return n < 2 ? null : new double[] {points[n - 2], points[n - 1]};
  }

  @NonNull
  private static double[] stepPoints(@Nullable JSONObject step)
  {
    final JSONObject polyline = step == null ? null : step.optJSONObject("polyline");
    final String points = polyline == null ? null : GtiClient.optString(polyline, "points");
    return points == null ? new double[0] : Shape.ofPolyline(points, polyline.optInt("precision", 6));
  }

  /**
   * Reads a trip answer as the given ride with the trip's latest times between the stops where it is boarded and
   * left.
   *
   * @return the ride with its new times, or null if the trip doesn't call at both stops.
   */
  @VisibleForTesting
  @Nullable
  static GtiLeg parseTrip(@NonNull JSONObject itinerary, @NonNull GtiLeg ride, @NonNull String language)
  {
    final JSONArray legs = itinerary.optJSONArray("legs");
    if (legs == null)
      return null;

    // The trip's stops in order. A trip that changes its line on the way comes as several legs.
    final JSONArray places = new JSONArray();
    boolean tripCancelled = false;
    boolean live = false;
    double[] way = new double[0];
    for (int i = 0; i < legs.length(); i++)
    {
      final JSONObject leg = legs.optJSONObject(i);
      if (leg == null || "WALK".equals(GtiClient.optString(leg, "mode")))
        continue;
      tripCancelled |= leg.optBoolean("cancelled", false);
      live |= leg.optBoolean("realTime", false);
      final double[] shape = shapeOf(leg);
      way = way.length == 0 ? shape : HvvGeo.join(way, shape);
      final JSONObject from = leg.optJSONObject("from");
      final JSONObject last = places.length() == 0 ? null : places.optJSONObject(places.length() - 1);
      if (from != null && (last == null || !sameStop(last, GtiClient.optString(from, "stopId"), null)))
        places.put(from);
      final JSONArray stops = leg.optJSONArray("intermediateStops");
      for (int j = 0; stops != null && j < stops.length(); j++)
        places.put(stops.opt(j));
      final JSONObject to = leg.optJSONObject("to");
      if (to != null)
        places.put(to);
    }

    final int board = findStop(places, ride.getFromStopId(), ride.getFromName(), 0);
    final int alight = board < 0 ? -1 : findStop(places, ride.getToStopId(), ride.getToName(), board + 1);
    if (alight < 0)
      return null;
    final JSONObject from = places.optJSONObject(board);
    final JSONObject to = places.optJSONObject(alight);

    final long scheduledStart = parseTime(GtiClient.optString(from, "scheduledDeparture"));
    final long scheduledEnd = parseTime(GtiClient.optString(to, "scheduledArrival"));
    final long start = parseTime(GtiClient.optString(from, "departure"));
    final long end = parseTime(GtiClient.optString(to, "arrival"));
    String track = GtiClient.optString(from, "track");
    if (track == null)
      track = GtiClient.optString(from, "scheduledTrack");
    final String platform = platform(track, ride.getType(), language);
    final boolean cancelled =
        tripCancelled || from.optBoolean("cancelled", false) || to.optBoolean("cancelled", false);

    return new GtiLeg(ride.getType(), ride.getLine(), ride.getDirection(), ride.getFromName(), ride.getToName(),
                      platform != null ? platform : ride.getPlatform(),
                      scheduledStart != GtiLeg.UNKNOWN_TIME ? scheduledStart : start,
                      scheduledEnd != GtiLeg.UNKNOWN_TIME ? scheduledEnd : end, delaySeconds(scheduledStart, start),
                      delaySeconds(scheduledEnd, end), cancelled, ride.getPath(), ride.getColor())
        .withStops(readStops(places, board + 1, alight))
        .withTrip(ride.getTripId(), ride.getFromStopId(), ride.getToStopId())
        .withNotices(ride.getNotices())
        .withCourse(readCourse(places, board, alight, live, way, ride));
  }

  /**
   * The way of a ride's vehicle from its first stop to the one where the ride is left.
   *
   * @param way the shape of the whole trip, or nothing if the answer came without it.
   */
  @NonNull
  private static HvvCourse readCourse(@NonNull JSONArray places, int board, int alight, boolean live,
                                      @NonNull double[] way, @NonNull GtiLeg ride)
  {
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    final long[] planned = new long[alight + 1];
    for (int i = 0; i <= alight; i++)
    {
      final JSONObject place = places.optJSONObject(i) == null ? new JSONObject() : places.optJSONObject(i);
      stops.add(readStop(place));
      planned[i] = parseTime(GtiClient.optString(place, "scheduledDeparture"));
    }
    final HvvCourse.Track track =
        way.length >= 4 ? new HvvCourse.Track(0, alight, way) : new HvvCourse.Track(board, alight, ride.getPath());
    return new HvvCourse(stops, board, planned, live, System.currentTimeMillis(), Collections.singletonList(track))
        .withTracksOf(ride.getCourse());
  }

  /**
   * The index of the first place from the given one on that is the stop, by its id or else by its name. The id tells
   * nothing if the trip leaves from another platform now, or if the timetable in the app planned the ride on.
   */
  private static int findStop(@NonNull JSONArray places, @Nullable String stopId, @Nullable String name, int from)
  {
    for (int i = from; stopId != null && i < places.length(); i++)
    {
      final JSONObject place = places.optJSONObject(i);
      if (place != null && sameStop(place, stopId, null))
        return i;
    }
    for (int i = from; name != null && i < places.length(); i++)
    {
      final JSONObject place = places.optJSONObject(i);
      final String placeName = place == null ? null : GtiClient.optString(place, "name");
      if (placeName != null && HvvDepartures.normalize(name).equals(HvvDepartures.normalize(placeName)))
        return i;
    }
    return -1;
  }

  private static boolean sameStop(@NonNull JSONObject place, @Nullable String stopId, @Nullable String name)
  {
    if (stopId != null)
      return stopId.equals(GtiClient.optString(place, "stopId"));
    return name != null && name.equalsIgnoreCase(GtiClient.optString(place, "name"));
  }

  /** The leg's geometry, or a straight line between its ends if it comes without one. */
  @NonNull
  private static double[] path(@NonNull JSONObject leg, @NonNull JSONObject from, @NonNull JSONObject to)
  {
    final double[] shape = shapeOf(leg);
    if (shape.length >= 4)
      return shape;
    final double fromLat = from.optDouble("lat", Double.NaN);
    final double fromLon = from.optDouble("lon", Double.NaN);
    final double toLat = to.optDouble("lat", Double.NaN);
    final double toLon = to.optDouble("lon", Double.NaN);
    if (Double.isNaN(fromLat) || Double.isNaN(fromLon) || Double.isNaN(toLat) || Double.isNaN(toLon))
      return new double[0];
    return new double[] {fromLat, fromLon, toLat, toLon};
  }

  /** The leg's geometry, or nothing if it comes without one. */
  @NonNull
  private static double[] shapeOf(@NonNull JSONObject leg)
  {
    final JSONObject geometry = leg.optJSONObject("legGeometry");
    final String points = geometry == null ? null : GtiClient.optString(geometry, "points");
    // MOTIS stores the coordinates with six decimal places in its current API.
    return points == null ? new double[0] : Shape.ofPolyline(points, geometry.optInt("precision", 6));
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
    case "BIKE": return BikeWays.LEG_TYPE;
    // The rail modes from the U-Bahn to long-distance trains, and the few lifts and cable cars.
    default: return "TRAIN";
    }
  }

  /**
   * The line as riders know it, such as "U3" or "25". Long-distance trains go by their number instead. The national
   * timetable gives them only the number of their route, so "ICE 1003" comes from the name of the trip.
   */
  @VisibleForTesting
  @Nullable
  static String lineName(@NonNull JSONObject trip)
  {
    final String mode = GtiClient.optString(trip, "mode");
    final boolean longDistance =
        "HIGHSPEED_RAIL".equals(mode) || "LONG_DISTANCE".equals(mode) || "NIGHT_RAIL".equals(mode);
    final String[] keys = longDistance
                            ? new String[] {"displayName", "tripShortName", "routeShortName", "routeLongName"}
                            : new String[] {"routeShortName", "displayName", "tripShortName", "routeLongName"};
    for (String key : keys)
    {
      final String name = GtiClient.optString(trip, key);
      if (name != null)
        return name;
    }
    return null;
  }

  /** GTFS gives the track alone, so it gets the word for it in front, as GTI's platforms have. */
  @Nullable
  static String platform(@Nullable String track, @NonNull String type, @NonNull String language)
  {
    if (track == null)
      return null;
    if (type.equals("TRAIN"))
      return ("de".equals(language) ? "Gleis " : "Platform ") + track;
    return "Pos. " + track;
  }

  /** A GTFS color such as "0072BC" as an opaque color, or 0 if there is none. */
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
