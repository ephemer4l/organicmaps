package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Answers GTI requests with made-up data, so that the HVV sections can be tried without access to GTI. It takes over
 * when the username is "mock". The requests are still built and the answers parsed by the real code, and only the
 * network is left out.
 *
 * <p>Every stop becomes "Mock stop", with a departure board of lines that leave at fixed intervals. A route search
 * returns four connections laid out along the line between the two places: one with a change on the same platform,
 * a direct one, one with a late bus and a walk to the next line, and a cancelled one. Their rides call at a stop every
 * two minutes, so following one gives every alert by the timetable. The password can ask for a failure instead:
 * "auth", "rate", "network", "server" or "noroute".
 */
final class MockGti
{
  private static final String USER = "mock";
  private static final long LATENCY_MS = 500;
  private static final ZoneId HAMBURG = ZoneId.of("Europe/Berlin");
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
  /** Closer together than this, the two places get a connection on foot only. */
  private static final double WALKING_DISTANCE_M = 400;
  private static final double WALK_M_PER_MIN = 80;
  private static final double TRAIN_M_PER_MIN = 550;
  private static final double BUS_M_PER_MIN = 300;
  private static final int TRACK_POINTS = 16;
  private static final int MINUTES_BETWEEN_STOPS = 2;
  private static final double M_PER_DEGREE = 111_320;

  /** A line on the departure board, leaving every few minutes from its first minute of the day on. */
  private static final class BoardLine
  {
    final String mName;
    final String mType;
    final String mDirection;
    final int mEveryMinutes;
    final int mFirstMinute;
    @Nullable
    final String mPlatform;
    @Nullable
    final String mRealtimePlatform;
    final int mDelaySeconds;
    final boolean mFirstCancelled;

    BoardLine(String name, String type, String direction, int everyMinutes, int firstMinute, @Nullable String platform,
              @Nullable String realtimePlatform, int delaySeconds, boolean firstCancelled)
    {
      mName = name;
      mType = type;
      mDirection = direction;
      mEveryMinutes = everyMinutes;
      mFirstMinute = firstMinute;
      mPlatform = platform;
      mRealtimePlatform = realtimePlatform;
      mDelaySeconds = delaySeconds;
      mFirstCancelled = firstCancelled;
    }
  }

  private static final BoardLine[] BOARD = {
      new BoardLine("U3", "TRAIN", "Barmbek", 5, 1, "Gleis 1", null, 0, false),
      new BoardLine("25", "BUS", "Bf. Altona", 10, 3, null, null, 180, false),
      new BoardLine("U1", "TRAIN", "Norderstedt Mitte", 5, 4, "Gleis 2", null, 0, true),
      new BoardLine("S1", "TRAIN", "Wedel", 10, 6, "Gleis 3", null, 60, false),
      new BoardLine("6", "BUS", "Borgweg", 10, 8, null, null, 0, false),
      new BoardLine("62", "SHIP", "Finkenwerder", 15, 9, null, null, 0, false),
      new BoardLine("S5", "TRAIN", "Stade", 20, 12, "Gleis 4", "Gleis 3", 0, false)};

  private MockGti() {}

  static boolean isMockUser(@NonNull String user)
  {
    return USER.equalsIgnoreCase(user.trim());
  }

  /** Answers one request as GTI would, after a short wait so that the loading state shows. */
  @WorkerThread
  @NonNull
  static JSONObject answer(@NonNull String method, @NonNull JSONObject request, @NonNull String password)
      throws GtiException
  {
    try
    {
      Thread.sleep(LATENCY_MS);
    }
    catch (InterruptedException e)
    {
      Thread.currentThread().interrupt();
      throw new GtiException(GtiException.Kind.NETWORK, "Interrupted", e);
    }

    final String failure = password.trim().toLowerCase(Locale.ROOT);
    switch (failure)
    {
    case "auth": throw new GtiException(GtiException.Kind.AUTH, "HTTP 401");
    case "rate": throw new GtiException(GtiException.Kind.RATE_LIMIT, "HTTP 429");
    case "network": throw new GtiException(GtiException.Kind.NETWORK, "Mock connection failure");
    default: break;
    }

    try
    {
      if (failure.equals("server"))
        return error("ERROR_COMM", "Mock server error");
      switch (method)
      {
      case "checkName": return checkName(request);
      case "departureList": return departureList(request);
      case "getRoute": return failure.equals("noroute") ? error("ERROR_ROUTE", "No route found") : getRoute(request);
      default: return error("ERROR_COMM", "The mock does not know " + method);
      }
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "The mock could not answer " + method, e);
    }
  }

  /** A station at the point for a station search, and an address there for a search with a coordinate. */
  @NonNull
  private static JSONObject checkName(@NonNull JSONObject request) throws JSONException
  {
    final JSONObject theName = request.getJSONObject("theName");
    final JSONObject coordinate = theName.getJSONObject("coordinate");
    final double lat = coordinate.getDouble("y");
    final double lon = coordinate.getDouble("x");
    final JSONObject result;
    if ("STATION".equals(GtiClient.optString(theName, "type")))
      result = station("Mock stop", String.format(Locale.ROOT, "Mock:%.5f,%.5f", lat, lon), lat, lon);
    else
      result = place("Mock address", "ADDRESS", lat, lon);
    result.put("distance", 0);

    final JSONObject response = ok();
    response.put("results", new JSONArray().put(result));
    return response;
  }

  @NonNull
  private static JSONObject departureList(@NonNull JSONObject request) throws JSONException
  {
    final int maxList = request.optInt("maxList", 12);
    final int maxOffset = request.optInt("maxTimeOffset", 120);
    final ZonedDateTime now = ZonedDateTime.now(HAMBURG);
    final int minuteOfDay = now.getHour() * 60 + now.getMinute();

    final List<JSONObject> departures = new ArrayList<>();
    for (BoardLine line : BOARD)
    {
      int offset = Math.floorMod(line.mFirstMinute - minuteOfDay, line.mEveryMinutes);
      for (int n = 0; offset <= maxOffset; n++, offset += line.mEveryMinutes)
      {
        final JSONObject departure = new JSONObject();
        departure.put("line", line(line.mName, line.mDirection, line.mType));
        departure.put("timeOffset", offset);
        departure.put("delay", line.mDelaySeconds);
        departure.put("cancelled", line.mFirstCancelled && n == 0);
        if (line.mPlatform != null)
          departure.put("platform", line.mPlatform);
        if (line.mRealtimePlatform != null)
          departure.put("realtimePlatform", line.mRealtimePlatform);
        departures.add(departure);
      }
    }
    Collections.sort(departures, (a, b) -> Integer.compare(a.optInt("timeOffset"), b.optInt("timeOffset")));

    final JSONArray board = new JSONArray();
    for (int i = 0; i < Math.min(maxList, departures.size()); i++)
      board.put(departures.get(i));
    final JSONObject response = ok();
    response.put("time", gtiTime(now));
    response.put("departures", board);
    return response;
  }

  @NonNull
  private static JSONObject getRoute(@NonNull JSONObject request) throws JSONException
  {
    final JSONObject start = request.getJSONObject("start");
    final JSONObject dest = request.getJSONObject("dest");
    final boolean german = "de".equals(GtiClient.optString(request, "language"));
    final int count = Math.max(1, Math.min(4, request.optInt("schedulesAfter", 0) + 1));
    final ZonedDateTime now = ZonedDateTime.now(HAMBURG).truncatedTo(ChronoUnit.MINUTES);

    final boolean withStops = request.optBoolean("intermediateStops", false);
    final JSONArray schedules = new JSONArray();
    final Trip walk = new Trip(start, dest, german, withStops, now.plusMinutes(1));
    if (walk.mLength < WALKING_DISTANCE_M)
    {
      walk.walkTo(1);
      schedules.put(walk.toSchedule(1));
    }
    else
    {
      for (int i = 0; i < count; i++)
        schedules.put(connection(i, start, dest, german, withStops, now));
    }
    final JSONObject response = ok();
    response.put("realtimeSchedules", schedules);
    return response;
  }

  @NonNull
  private static JSONObject connection(int index, @NonNull JSONObject start, @NonNull JSONObject dest, boolean german,
                                       boolean withStops, @NonNull ZonedDateTime now) throws JSONException
  {
    final Trip trip;
    switch (index)
    {
    case 0:
      trip = new Trip(start, dest, german, withStops, now.plusMinutes(2));
      trip.walkTo(0.08);
      trip.ride("U3", "Barmbek", "TRAIN", 0.5, "Gleis 1", 0.06, 0, 0, false);
      trip.changeOnPlatform();
      trip.ride("U1", "Norderstedt Mitte", "TRAIN", 0.92, "Gleis 2", -0.05, 0, 0, false);
      break;
    case 1:
      trip = new Trip(start, dest, german, withStops, now.plusMinutes(6));
      trip.walkTo(0.1);
      trip.ride("S1", "Wedel", "TRAIN", 0.9, "Gleis 3", 0.1, 0, 0, false);
      trip.disrupt("SERVICE_FAILURE", null, "Made up: the trains between Mock stop 1 and Mock stop 2 run irregularly.");
      break;
    case 2:
      trip = new Trip(start, dest, german, withStops, now.plusMinutes(11));
      trip.walkTo(0.06);
      trip.ride("25", "Bf. Altona", "BUS", 0.45, null, -0.08, 180, 180, false);
      trip.disrupt("ROADWORKS", "Mock stop 1 has moved",
                   "Made up: the buses stop 80 m further on until the works are over.");
      trip.changeTo(0.48, 3);
      trip.ride("U3", "Barmbek", "TRAIN", 0.95, "Gleis 1", 0.05, 0, 60, false);
      break;
    default:
      trip = new Trip(start, dest, german, withStops, now.plusMinutes(17));
      trip.walkTo(0.1);
      trip.ride("S3", "Pinneberg", "TRAIN", 0.9, "Gleis 4", 0.1, 0, 0, true);
      break;
    }
    trip.walkTo(1);
    return trip.toSchedule(index + 1);
  }

  /** One connection, built leg by leg along the straight line between its two places. */
  private static final class Trip
  {
    private final JSONObject mStart;
    private final JSONObject mDest;
    private final double mFromLat;
    private final double mFromLon;
    private final double mToLat;
    private final double mToLon;
    final double mLength;
    private final boolean mGerman;
    /** Whether the rides list the stops they call at on the way, as GTI does when it is asked to. */
    private final boolean mWithStops;
    private final ZonedDateTime mLeave;
    private final JSONArray mElements = new JSONArray();
    private ZonedDateTime mClock;
    /** How far along the line the next leg begins, from 0 at the start to 1 at the destination. */
    private double mAt;
    private JSONObject mHere;
    private int mStops;
    private int mWalkMinutes;

    Trip(@NonNull JSONObject start, @NonNull JSONObject dest, boolean german, boolean withStops,
         @NonNull ZonedDateTime leave) throws JSONException
    {
      mStart = start;
      mDest = dest;
      final JSONObject from = start.getJSONObject("coordinate");
      final JSONObject to = dest.getJSONObject("coordinate");
      mFromLat = from.getDouble("y");
      mFromLon = from.getDouble("x");
      mToLat = to.getDouble("y");
      mToLon = to.getDouble("x");
      mLength = HvvDepartures.distanceMeters(mFromLat, mFromLon, mToLat, mToLon);
      mGerman = german;
      mWithStops = withStops;
      mLeave = leave;
      mClock = leave;
      mHere = copy(start);
    }

    /** Walks to a new stop further along the line, or to the destination at 1. */
    void walkTo(double to) throws JSONException
    {
      final int minutes = minutes(Math.abs(to - mAt) * mLength, WALK_M_PER_MIN);
      final JSONObject end = to >= 1 ? copy(mDest) : newStop(to);
      final JSONObject line = line(mGerman ? "Fußweg" : "Footpath", null, "FOOTPATH");
      add(mHere, mClock, 0, end, mClock.plusMinutes(minutes), 0, line, straightTrack(to), false);
      mWalkMinutes += minutes;
      move(end, to, mClock.plusMinutes(minutes));
    }

    /**
     * Rides a line to a new stop, one minute after reaching the stop where it leaves.
     *
     * @param bend how far the track swings away from the straight line, as a share of the whole distance.
     */
    void ride(@NonNull String name, @NonNull String direction, @NonNull String type, double to,
              @Nullable String platform, double bend, int depDelaySeconds, int arrDelaySeconds, boolean cancelled)
        throws JSONException
    {
      final double speed = "BUS".equals(type) ? BUS_M_PER_MIN : TRAIN_M_PER_MIN;
      final int minutes = Math.max(2, minutes(Math.abs(to - mAt) * mLength, speed));
      final ZonedDateTime departure = mClock.plusMinutes(1);
      final ZonedDateTime arrival = departure.plusMinutes(minutes);
      final JSONObject from = copy(mHere);
      if (platform != null)
        from.put("platform", platform);
      final JSONArray stops = mWithStops ? callingStops(to, bend, departure, minutes, depDelaySeconds, arrDelaySeconds)
                                         : null;
      final JSONObject end = newStop(to);
      add(from, departure, depDelaySeconds, end, arrival, arrDelaySeconds, line(name, direction, type),
          curvedTrack(to, bend), cancelled);
      if (stops != null)
        mElements.getJSONObject(mElements.length() - 1).put("intermediateStops", stops);
      // The next leg begins once the ride has really arrived.
      move(end, to, arrival.plusSeconds(arrDelaySeconds).truncatedTo(ChronoUnit.MINUTES));
    }

    /** Gives the last ride an announcement about a disruption on that day. GTI has no summary for unplanned ones. */
    void disrupt(@NonNull String reason, @Nullable String summary, @NonNull String description) throws JSONException
    {
      final JSONObject day = new JSONObject();
      day.put("begin", GtiLeg.formatDateTime(mLeave.minusHours(6).toInstant().toEpochMilli()));
      day.put("end", GtiLeg.formatDateTime(mLeave.plusHours(6).toInstant().toEpochMilli()));
      final JSONObject announcement = new JSONObject();
      announcement.put("id", "Mock:" + reason);
      announcement.put("reason", reason);
      announcement.put("planned", summary != null);
      if (summary != null)
        announcement.put("summary", summary);
      announcement.put("description", description);
      announcement.put("validities", new JSONArray().put(day));
      announcement.put("links",
                       new JSONArray().put(new JSONObject().put("label", "hvv").put("url", "https://www.hvv.de")));
      mElements.getJSONObject(mElements.length() - 1).put("announcements", new JSONArray().put(announcement));
    }

    /** Changes to the next line on the same platform, which takes a minute and no walking. */
    void changeOnPlatform() throws JSONException
    {
      final JSONObject line = line(mGerman ? "Umstieg" : "Change", null, "CHANGE_SAME_PLATFORM");
      add(mHere, mClock, 0, copy(mHere), mClock.plusMinutes(1), 0, line, null, false);
      mClock = mClock.plusMinutes(1);
    }

    /** Walks to another platform a little further along the line. */
    void changeTo(double to, int minutes) throws JSONException
    {
      final JSONObject end = newStop(to);
      final JSONObject line = line(mGerman ? "Umstieg" : "Change", null, "CHANGE");
      add(mHere, mClock, 0, end, mClock.plusMinutes(minutes), 0, line, straightTrack(to), false);
      mWalkMinutes += minutes;
      move(end, to, mClock.plusMinutes(minutes));
    }

    @NonNull
    JSONObject toSchedule(int routeId) throws JSONException
    {
      final JSONObject schedule = new JSONObject();
      schedule.put("routeId", routeId);
      schedule.put("start", mStart);
      schedule.put("dest", mDest);
      schedule.put("time", ChronoUnit.MINUTES.between(mLeave, mClock));
      schedule.put("footpathTime", mWalkMinutes);
      schedule.put("scheduleElements", mElements);
      return schedule;
    }

    private void move(@NonNull JSONObject place, double at, @NonNull ZonedDateTime clock)
    {
      mHere = place;
      mAt = at;
      mClock = clock;
    }

    private void add(@NonNull JSONObject from, @NonNull ZonedDateTime departure, int depDelaySeconds,
                     @NonNull JSONObject to, @NonNull ZonedDateTime arrival, int arrDelaySeconds,
                     @NonNull JSONObject line, @Nullable JSONArray track, boolean cancelled) throws JSONException
    {
      final JSONObject fromCopy = copy(from);
      fromCopy.put("depTime", gtiTime(departure));
      fromCopy.put("depDelay", depDelaySeconds);
      fromCopy.put("cancelled", cancelled);
      final JSONObject toCopy = copy(to);
      toCopy.put("arrTime", gtiTime(arrival));
      toCopy.put("arrDelay", arrDelaySeconds);
      toCopy.put("cancelled", cancelled);

      final JSONObject element = new JSONObject();
      element.put("from", fromCopy);
      element.put("to", toCopy);
      element.put("line", line);
      element.put("cancelled", cancelled);
      if (track != null)
        element.put("paths", new JSONArray().put(new JSONObject().put("track", track)));
      mElements.put(element);
    }

    @NonNull
    private JSONObject newStop(double at) throws JSONException
    {
      return newStop(lat(at), lon(at));
    }

    @NonNull
    private JSONObject newStop(double lat, double lon) throws JSONException
    {
      mStops++;
      return station("Mock stop " + mStops, "Mock:" + mStops, lat, lon);
    }

    @NonNull
    private JSONArray straightTrack(double to) throws JSONException
    {
      return new JSONArray().put(GtiClient.coordinate(lat(mAt), lon(mAt))).put(GtiClient.coordinate(lat(to), lon(to)));
    }

    /** A track from here to a point further along, swinging to one side like a railway that avoids the houses. */
    @NonNull
    private JSONArray curvedTrack(double to, double bend) throws JSONException
    {
      final JSONArray track = new JSONArray();
      for (int i = 0; i <= TRACK_POINTS; i++)
      {
        final double[] point = curvePoint(to, bend, (double) i / TRACK_POINTS);
        track.put(GtiClient.coordinate(point[0], point[1]));
      }
      return track;
    }

    /** The point at a share of the way along the curved track to a point further along. */
    @NonNull
    private double[] curvePoint(double to, double bend, double share)
    {
      final double cos = Math.cos(Math.toRadians(mFromLat));
      final double east = (mToLon - mFromLon) * M_PER_DEGREE * cos;
      final double north = (mToLat - mFromLat) * M_PER_DEGREE;
      final double length = Math.hypot(east, north);
      final double at = mAt + share * (to - mAt);
      final double offset = bend * mLength * Math.sin(Math.PI * share);
      // Shifted along the left-hand normal of the line between the two places.
      return new double[] {lat(at) + offset * (east / length) / M_PER_DEGREE,
                           lon(at) - offset * (north / length) / (M_PER_DEGREE * cos)};
    }

    /** A stop every two minutes of a ride, on its track, with the delay growing from departure to arrival. */
    @NonNull
    private JSONArray callingStops(double to, double bend, @NonNull ZonedDateTime departure, int minutes,
                                   int depDelaySeconds, int arrDelaySeconds) throws JSONException
    {
      final JSONArray stops = new JSONArray();
      final int count = Math.max(0, minutes / MINUTES_BETWEEN_STOPS - 1);
      for (int i = 1; i <= count; i++)
      {
        final double share = (double) i / (count + 1);
        final double[] point = curvePoint(to, bend, share);
        final JSONObject stop = newStop(point[0], point[1]);
        final ZonedDateTime time = departure.plusMinutes(Math.round(share * minutes));
        final int delay = (int) Math.round(depDelaySeconds + share * (arrDelaySeconds - depDelaySeconds));
        stop.put("arrTime", gtiTime(time));
        stop.put("arrDelay", delay);
        stop.put("depTime", gtiTime(time));
        stop.put("depDelay", delay);
        stops.put(stop);
      }
      return stops;
    }

    private double lat(double at)
    {
      return mFromLat + at * (mToLat - mFromLat);
    }

    private double lon(double at)
    {
      return mFromLon + at * (mToLon - mFromLon);
    }
  }

  @NonNull
  private static JSONObject ok() throws JSONException
  {
    return new JSONObject().put("returnCode", "OK");
  }

  @NonNull
  private static JSONObject error(@NonNull String returnCode, @NonNull String text) throws JSONException
  {
    return new JSONObject().put("returnCode", returnCode).put("errorText", text);
  }

  @NonNull
  private static JSONObject station(@NonNull String name, @NonNull String id, double lat, double lon)
      throws JSONException
  {
    final JSONObject station = place(name, "STATION", lat, lon);
    station.put("combinedName", name);
    station.put("id", id);
    return station;
  }

  @NonNull
  private static JSONObject place(@NonNull String name, @NonNull String type, double lat, double lon)
      throws JSONException
  {
    return new JSONObject()
        .put("name", name)
        .put("city", "Hamburg")
        .put("type", type)
        .put("coordinate", GtiClient.coordinate(lat, lon));
  }

  @NonNull
  private static JSONObject line(@NonNull String name, @Nullable String direction, @NonNull String type)
      throws JSONException
  {
    final JSONObject line = new JSONObject();
    line.put("name", name);
    if (direction != null)
      line.put("direction", direction);
    line.put("type", new JSONObject().put("simpleType", type));
    return line;
  }

  @NonNull
  private static JSONObject gtiTime(@NonNull ZonedDateTime time) throws JSONException
  {
    return new JSONObject().put("date", DATE.format(time)).put("time", TIME.format(time));
  }

  @NonNull
  private static JSONObject copy(@NonNull JSONObject json) throws JSONException
  {
    return new JSONObject(json.toString());
  }

  private static int minutes(double meters, double metersPerMinute)
  {
    return Math.max(1, (int) Math.round(meters / metersPerMinute));
  }
}
