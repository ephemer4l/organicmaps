package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One leg of a GTI connection, which GTI calls a schedule element: a ride on one line, or a walk to, from or between
 * stops. Times come as the scheduled time plus a real-time delay in seconds.
 *
 * <p>Some facts only come from some sources, and a leg without them gets them from the with… methods: the stops a ride
 * calls at on the way, the trip it belongs to, notices about disruptions, and where a walk comes up from a station to
 * the street.
 */
public final class GtiLeg
{
  /** Time value for a leg that GTI gives no time for. */
  public static final long UNKNOWN_TIME = Long.MIN_VALUE;

  private static final ZoneId HAMBURG = ZoneId.of("Europe/Berlin");
  private static final DateTimeFormatter GTI_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);
  private static final DateTimeFormatter GTI_CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
  /** GTI writes a dateTime such as 2026-12-10T14:39:00.000+0100 in this pattern. */
  private static final DateTimeFormatter GTI_DATE_TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.ROOT);

  /** A stop that a ride calls at between the one where it is boarded and the one where it is left. */
  public static final class Stop
  {
    @Nullable
    private final String mName;
    @Nullable
    private final String mId;
    private final double mLat;
    private final double mLon;
    private final long mArrivalMillis;
    private final long mDepartureMillis;

    /**
     * @param lat the latitude, or NaN if the source gives no position.
     * @param arrivalMillis the expected arrival with any delay, or {@link GtiLeg#UNKNOWN_TIME}.
     * @param departureMillis the expected departure with any delay, or {@link GtiLeg#UNKNOWN_TIME}.
     */
    public Stop(@Nullable String name, @Nullable String id, double lat, double lon, long arrivalMillis,
                long departureMillis)
    {
      mName = name;
      mId = id;
      mLat = lat;
      mLon = lon;
      mArrivalMillis = arrivalMillis;
      mDepartureMillis = departureMillis;
    }

    @Nullable
    public String getName()
    {
      return mName;
    }

    @Nullable
    public String getId()
    {
      return mId;
    }

    public double getLat()
    {
      return mLat;
    }

    public double getLon()
    {
      return mLon;
    }

    public boolean hasPosition()
    {
      return !Double.isNaN(mLat) && !Double.isNaN(mLon);
    }

    public long getArrivalMillis()
    {
      return mArrivalMillis;
    }

    public long getDepartureMillis()
    {
      return mDepartureMillis;
    }

    /** When the vehicle leaves the stop, or arrives if the source only gives that, or {@link GtiLeg#UNKNOWN_TIME}. */
    public long getLeaveMillis()
    {
      return mDepartureMillis != UNKNOWN_TIME ? mDepartureMillis : mArrivalMillis;
    }
  }

  /** GTI's coarse type of the leg: BUS, TRAIN or SHIP for rides, FOOTPATH or CHANGE for walks, and a few others. */
  @NonNull
  private final String mType;
  @Nullable
  private final String mLine;
  @Nullable
  private final String mDirection;
  @Nullable
  private final String mFromName;
  @Nullable
  private final String mToName;
  /** The platform the ride leaves from, as GTI words it, for example "Gleis 2". */
  @Nullable
  private final String mPlatform;
  private final long mDepartureMillis;
  private final long mArrivalMillis;
  private final int mDepartureDelaySeconds;
  private final int mArrivalDelaySeconds;
  private final boolean mCancelled;
  /** Latitude and longitude pairs along the leg. */
  @NonNull
  private final double[] mPath;
  /** The line's color as the source gives it, or 0 if it gives none. */
  private final int mColor;
  /** The stops a ride calls at on the way, or null if the source doesn't say. */
  @Nullable
  private final List<Stop> mStops;
  /** The source's name for the trip that a ride belongs to, for asking about it again. */
  @Nullable
  private final String mTripId;
  @Nullable
  private final String mFromStopId;
  @Nullable
  private final String mToStopId;
  /** The first named street of a walk, outside the station it may begin in. */
  @Nullable
  private final String mStreetName;
  /** Latitude and longitude of where a walk comes up from another level to the street, if it does. */
  @Nullable
  private final double[] mSurfacePoint;
  /**
   * Whether the source told the levels of a walk, as it does for one that begins or ends below or above the street.
   * A walk with known levels and no surface point never comes up to the street.
   */
  private final boolean mLevelsKnown;
  /** What disrupts a ride, by the notices that count at its time. */
  @NonNull
  private final List<HvvNotice> mNotices;
  /** The way of the ride's vehicle by the last answer about it, or null before the first one. */
  @Nullable
  private final HvvCourse mCourse;

  public GtiLeg(@NonNull String type, @Nullable String line, @Nullable String direction, @Nullable String fromName,
                @Nullable String toName, @Nullable String platform, long departureMillis, long arrivalMillis,
                int departureDelaySeconds, int arrivalDelaySeconds, boolean cancelled, @NonNull double[] path,
                int color)
  {
    this(type, line, direction, fromName, toName, platform, departureMillis, arrivalMillis, departureDelaySeconds,
         arrivalDelaySeconds, cancelled, path, color, null, null, null, null, null, null, false,
         Collections.emptyList(), null);
  }

  private GtiLeg(@NonNull String type, @Nullable String line, @Nullable String direction, @Nullable String fromName,
                 @Nullable String toName, @Nullable String platform, long departureMillis, long arrivalMillis,
                 int departureDelaySeconds, int arrivalDelaySeconds, boolean cancelled, @NonNull double[] path,
                 int color, @Nullable List<Stop> stops, @Nullable String tripId, @Nullable String fromStopId,
                 @Nullable String toStopId, @Nullable String streetName, @Nullable double[] surfacePoint,
                 boolean levelsKnown, @NonNull List<HvvNotice> notices, @Nullable HvvCourse course)
  {
    mType = type;
    mLine = line;
    mDirection = direction;
    mFromName = fromName;
    mToName = toName;
    mPlatform = platform;
    mDepartureMillis = departureMillis;
    mArrivalMillis = arrivalMillis;
    mDepartureDelaySeconds = departureDelaySeconds;
    mArrivalDelaySeconds = arrivalDelaySeconds;
    mCancelled = cancelled;
    mPath = path;
    mColor = color;
    mStops = stops == null ? null : Collections.unmodifiableList(new ArrayList<>(stops));
    mTripId = tripId;
    mFromStopId = fromStopId;
    mToStopId = toStopId;
    mStreetName = streetName;
    mSurfacePoint = surfacePoint;
    mLevelsKnown = levelsKnown;
    mNotices = notices;
    mCourse = course;
  }

  /** The same leg along another line. */
  @NonNull
  GtiLeg withPath(@NonNull double[] path)
  {
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, mDepartureMillis, mArrivalMillis,
                      mDepartureDelaySeconds, mArrivalDelaySeconds, mCancelled, path, mColor, mStops, mTripId,
                      mFromStopId, mToStopId, mStreetName, mSurfacePoint, mLevelsKnown, mNotices, mCourse);
  }

  /**
   * The same walk along another way.
   *
   * @param seconds how long it takes.
   * @param fromBegin whether it begins when it did and ends at another time, or the other way round.
   */
  @NonNull
  GtiLeg withWay(@NonNull double[] path, long seconds, boolean fromBegin)
  {
    final long known = fromBegin ? mDepartureMillis : mArrivalMillis;
    final int delay = fromBegin ? mDepartureDelaySeconds : mArrivalDelaySeconds;
    if (known == UNKNOWN_TIME)
      return withPath(path);
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform,
                      fromBegin ? known : known - seconds * 1000, fromBegin ? known + seconds * 1000 : known, delay,
                      delay, mCancelled, path, mColor, mStops, mTripId, mFromStopId, mToStopId, mStreetName,
                      mSurfacePoint, mLevelsKnown, mNotices, mCourse);
  }

  /** The same leg with the stops that the ride calls at on the way. */
  @NonNull
  public GtiLeg withStops(@Nullable List<Stop> stops)
  {
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, mDepartureMillis, mArrivalMillis,
                      mDepartureDelaySeconds, mArrivalDelaySeconds, mCancelled, mPath, mColor, stops, mTripId,
                      mFromStopId, mToStopId, mStreetName, mSurfacePoint, mLevelsKnown, mNotices, mCourse);
  }

  /** The same leg with the source's names for its trip and for the stops where it is boarded and left. */
  @NonNull
  public GtiLeg withTrip(@Nullable String tripId, @Nullable String fromStopId, @Nullable String toStopId)
  {
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, mDepartureMillis, mArrivalMillis,
                      mDepartureDelaySeconds, mArrivalDelaySeconds, mCancelled, mPath, mColor, mStops, tripId,
                      fromStopId, toStopId, mStreetName, mSurfacePoint, mLevelsKnown, mNotices, mCourse);
  }

  /**
   * The same walk with what the source knows about its way out of a station.
   *
   * @param surfacePoint the latitude and longitude of where the walk comes up to the street, or null.
   * @param levelsKnown whether the source told the levels the walk passes, so that a walk without a surface point
   *     is known to stay below or above the street.
   */
  @NonNull
  public GtiLeg withWalk(@Nullable String streetName, @Nullable double[] surfacePoint, boolean levelsKnown)
  {
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, mDepartureMillis, mArrivalMillis,
                      mDepartureDelaySeconds, mArrivalDelaySeconds, mCancelled, mPath, mColor, mStops, mTripId,
                      mFromStopId, mToStopId, streetName, surfacePoint, levelsKnown, mNotices, mCourse);
  }

  /** The same ride with the notices about it. */
  @NonNull
  GtiLeg withNotices(@NonNull List<HvvNotice> notices)
  {
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, mDepartureMillis, mArrivalMillis,
                      mDepartureDelaySeconds, mArrivalDelaySeconds, mCancelled, mPath, mColor, mStops, mTripId,
                      mFromStopId, mToStopId, mStreetName, mSurfacePoint, mLevelsKnown,
                      Collections.unmodifiableList(new ArrayList<>(notices)), mCourse);
  }

  /** The same ride with the way of its vehicle. */
  @NonNull
  GtiLeg withCourse(@Nullable HvvCourse course)
  {
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, mDepartureMillis, mArrivalMillis,
                      mDepartureDelaySeconds, mArrivalDelaySeconds, mCancelled, mPath, mColor, mStops, mTripId,
                      mFromStopId, mToStopId, mStreetName, mSurfacePoint, mLevelsKnown, mNotices, course);
  }

  /**
   * Reads one entry of the "scheduleElements" array of a getRoute schedule.
   *
   * @return the leg, or null if the entry lacks its ends or its type.
   */
  @Nullable
  static GtiLeg fromJson(@NonNull JSONObject json)
  {
    final JSONObject from = json.optJSONObject("from");
    final JSONObject to = json.optJSONObject("to");
    final JSONObject line = json.optJSONObject("line");
    if (from == null || to == null || line == null)
      return null;
    final JSONObject serviceType = line.optJSONObject("type");
    final String type = serviceType == null ? null : GtiClient.optString(serviceType, "simpleType");
    if (type == null)
      return null;

    String platform = GtiClient.optString(from, "realtimePlatform");
    if (platform == null)
      platform = GtiClient.optString(from, "platform");
    final boolean cancelled =
        json.optBoolean("cancelled", false) || from.optBoolean("cancelled", false) || to.optBoolean("cancelled", false);
    final long departure = parseTime(from.optJSONObject("depTime"));
    final String name = GtiClient.optString(line, "name");
    final double[] path = readPath(json, from, to);
    final GtiLeg leg =
        new GtiLeg(type, name, GtiClient.optString(line, "direction"), GtiClient.optString(from, "name"),
                   GtiClient.optString(to, "name"), platform, departure, parseTime(to.optJSONObject("arrTime")),
                   from.optInt("depDelay", 0), to.optInt("arrDelay", 0), cancelled,
                   isRide(type, name) ? HvvGeo.withoutWrongWays(path) : path, 0);
    return leg.withStops(readStops(json.optJSONArray("intermediateStops")))
        .withTrip(courseKey(json, line, from, departure), GtiClient.optString(from, "id"),
                  GtiClient.optString(to, "id"))
        .withNotices(
            HvvNotice.fromGti(json.optJSONArray("announcements"), leg.getDepartureMillis(), leg.getArrivalMillis()));
  }

  /**
   * What departureCourse needs to find a ride again. It goes into the trip name as JSON and holds the line's key, the
   * station where the ride is boarded, the time it leaves there by the timetable, its direction and GTI's number for
   * the trip if there is one.
   *
   * @return the key, or null for a walk or a ride that GTI gives too little about.
   */
  @Nullable
  private static String courseKey(@NonNull JSONObject element, @NonNull JSONObject line, @NonNull JSONObject from,
                                  long departure)
  {
    final String lineKey = GtiClient.optString(line, "id");
    final String stationId = GtiClient.optString(from, "id");
    final String stationName = GtiClient.optString(from, "name");
    if (lineKey == null || stationId == null || stationName == null || departure == UNKNOWN_TIME)
      return null;
    try
    {
      final JSONObject station = new JSONObject();
      station.put("name", stationName);
      station.put("id", stationId);
      station.put("type", "STATION");
      final JSONObject key = new JSONObject();
      key.put("lineKey", lineKey);
      key.put("station", station);
      key.put("time", formatDateTime(departure));
      final String direction = GtiClient.optString(line, "direction");
      if (direction != null)
        key.put("direction", direction);
      if (element.has("serviceId") && !element.isNull("serviceId"))
        key.put("serviceId", element.optInt("serviceId"));
      return key.toString();
    }
    catch (JSONException e)
    {
      return null;
    }
  }

  /**
   * A GTITime for a request: the moment as a date and a time in Hamburg, or GTI's words for now. GTI counts in whole
   * minutes, so the seconds are dropped.
   *
   * @param millis the moment, or 0 for now.
   */
  @NonNull
  static JSONObject gtiTime(long millis) throws JSONException
  {
    final JSONObject time = new JSONObject();
    if (millis == 0)
    {
      // GTI understands these two words as the current date and time.
      time.put("date", "heute");
      time.put("time", "jetzt");
      return time;
    }
    final ZonedDateTime at = Instant.ofEpochMilli(millis).atZone(HAMBURG);
    time.put("date", GTI_DATE.format(at));
    time.put("time", GTI_CLOCK.format(at));
    return time;
  }

  /**
   * The same ride left at one of its stops on the way. The part of its path after that stop is dropped, and the time
   * it gets there counts as its timetable's.
   *
   * @param stop the index of the stop among the stops on the way. An index past them keeps the ride as it is.
   */
  @NonNull
  GtiLeg endingAt(int stop)
  {
    if (mStops == null || stop < 0 || stop >= mStops.size())
      return this;
    final Stop end = mStops.get(stop);
    final long arrival = end.getArrivalMillis() != UNKNOWN_TIME ? end.getArrivalMillis() : end.getLeaveMillis();
    final double[] path = end.hasPosition() ? new HvvGeo.Path(mPath).upTo(end.getLat(), end.getLon()) : mPath;
    return new GtiLeg(mType, mLine, mDirection, mFromName, end.getName(), mPlatform, mDepartureMillis, arrival,
                      mDepartureDelaySeconds, 0, mCancelled, path, mColor, mStops.subList(0, stop), mTripId,
                      mFromStopId, end.getId(), null, null, false, mNotices, null);
  }

  /**
   * The same ride with another vehicle of the line that runs earlier or later by some time. It has no name for its
   * trip, since the source's live times under the old one are those of the other vehicle.
   */
  @NonNull
  GtiLeg shiftedBy(long millis)
  {
    List<Stop> stops = null;
    if (mStops != null)
    {
      stops = new ArrayList<>();
      for (Stop stop : mStops)
        stops.add(new Stop(stop.mName, stop.mId, stop.mLat, stop.mLon, shift(stop.mArrivalMillis, millis),
                           shift(stop.mDepartureMillis, millis)));
    }
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, shift(getDepartureMillis(), millis),
                      shift(getArrivalMillis(), millis), 0, 0, mCancelled, mPath, mColor, stops, null, mFromStopId,
                      mToStopId, mStreetName, mSurfacePoint, mLevelsKnown, mNotices, null);
  }

  /**
   * The same ride if its vehicle runs later than its latest times say, or earlier. One that is early waits somewhere,
   * so it doesn't get to the end before the time of the timetable.
   *
   * @param fromStop the first of the stops on the way that are still to come.
   */
  @NonNull
  GtiLeg runningLater(long millis, int fromStop)
  {
    final int delay = Math.max(Math.min(0, mArrivalDelaySeconds), mArrivalDelaySeconds + (int) (millis / 1000));
    final long by = (delay - mArrivalDelaySeconds) * 1000L;
    List<Stop> stops = null;
    if (mStops != null)
    {
      stops = new ArrayList<>(mStops);
      for (int i = Math.max(0, fromStop); i < stops.size(); i++)
      {
        final Stop stop = stops.get(i);
        stops.set(i, new Stop(stop.mName, stop.mId, stop.mLat, stop.mLon, shift(stop.mArrivalMillis, by),
                              shift(stop.mDepartureMillis, by)));
      }
    }
    return new GtiLeg(mType, mLine, mDirection, mFromName, mToName, mPlatform, mDepartureMillis, mArrivalMillis,
                      mDepartureDelaySeconds, delay, mCancelled, mPath, mColor, stops, mTripId, mFromStopId, mToStopId,
                      mStreetName, mSurfacePoint, mLevelsKnown, mNotices, mCourse);
  }

  private static long shift(long time, long by)
  {
    return time == UNKNOWN_TIME ? time : time + by;
  }

  /**
   * The ride carried on by the next part of the same trip. Another search found that part from the stop where this
   * ride is left, and the stop becomes one on the way.
   */
  @NonNull
  GtiLeg joinedWith(@NonNull GtiLeg next)
  {
    final int n = mPath.length;
    final double jointLat = n >= 2 ? mPath[n - 2] : next.mPath.length >= 2 ? next.mPath[0] : Double.NaN;
    final double jointLon = n >= 2 ? mPath[n - 1] : next.mPath.length >= 2 ? next.mPath[1] : Double.NaN;
    final List<Stop> stops = new ArrayList<>();
    if (mStops != null)
      stops.addAll(mStops);
    stops.add(new Stop(mToName, mToStopId, jointLat, jointLon, getArrivalMillis(), next.getDepartureMillis()));
    if (next.mStops != null)
      stops.addAll(next.mStops);
    return new GtiLeg(mType, mLine, mDirection != null ? mDirection : next.mDirection, mFromName, next.mToName,
                      mPlatform, mDepartureMillis, next.mArrivalMillis, mDepartureDelaySeconds,
                      next.mArrivalDelaySeconds, mCancelled || next.mCancelled, HvvGeo.join(mPath, next.mPath),
                      mColor != 0 ? mColor : next.mColor, stops, mTripId, mFromStopId, next.mToStopId, null, null,
                      false, HvvNotice.merge(mNotices, next.mNotices), null);
  }

  /** Writes a time as GTI does for Hamburg: 2026-12-10T14:39:00.000+0100 for 14:39 in winter. */
  @NonNull
  static String formatDateTime(long millis)
  {
    return GTI_DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(HAMBURG));
  }

  /**
   * Reads GTI's dateTime. GTI writes the offset without a colon as "+0100". The ISO parser doesn't take that, so the
   * colon is put in first. A time without an offset is a Hamburg time.
   *
   * @return the time, or {@link #UNKNOWN_TIME} if the text is not a time.
   */
  static long parseDateTime(@Nullable String text)
  {
    if (text == null)
      return UNKNOWN_TIME;
    String iso = text.trim();
    final int length = iso.length();
    if (length > 5 && (iso.charAt(length - 5) == '+' || iso.charAt(length - 5) == '-')
        && Character.isDigit(iso.charAt(length - 4)) && Character.isDigit(iso.charAt(length - 3))
        && Character.isDigit(iso.charAt(length - 2)) && Character.isDigit(iso.charAt(length - 1)))
      iso = iso.substring(0, length - 2) + ':' + iso.substring(length - 2);
    try
    {
      return OffsetDateTime.parse(iso).toInstant().toEpochMilli();
    }
    catch (DateTimeParseException e)
    {
      try
      {
        return LocalDateTime.parse(iso).atZone(HAMBURG).toInstant().toEpochMilli();
      }
      catch (DateTimeParseException e2)
      {
        return UNKNOWN_TIME;
      }
    }
  }

  /** Writes the leg as JSON for the file that keeps a followed connection. */
  @NonNull
  JSONObject toJson() throws JSONException
  {
    final JSONObject json = new JSONObject();
    json.put("type", mType);
    putIfSet(json, "line", mLine);
    putIfSet(json, "direction", mDirection);
    putIfSet(json, "fromName", mFromName);
    putIfSet(json, "toName", mToName);
    putIfSet(json, "platform", mPlatform);
    json.put("departure", mDepartureMillis);
    json.put("arrival", mArrivalMillis);
    json.put("departureDelay", mDepartureDelaySeconds);
    json.put("arrivalDelay", mArrivalDelaySeconds);
    json.put("cancelled", mCancelled);
    json.put("path", toArray(mPath));
    json.put("color", mColor);
    if (mStops != null)
    {
      final JSONArray stops = new JSONArray();
      for (Stop stop : mStops)
      {
        final JSONObject entry = new JSONObject();
        putIfSet(entry, "name", stop.mName);
        putIfSet(entry, "id", stop.mId);
        // JSON has no NaN, so a stop without a position goes without one.
        if (stop.hasPosition())
        {
          entry.put("lat", stop.mLat);
          entry.put("lon", stop.mLon);
        }
        entry.put("arrival", stop.mArrivalMillis);
        entry.put("departure", stop.mDepartureMillis);
        stops.put(entry);
      }
      json.put("stops", stops);
    }
    putIfSet(json, "tripId", mTripId);
    putIfSet(json, "fromStopId", mFromStopId);
    putIfSet(json, "toStopId", mToStopId);
    putIfSet(json, "streetName", mStreetName);
    if (mSurfacePoint != null)
      json.put("surfacePoint", toArray(mSurfacePoint));
    json.put("levelsKnown", mLevelsKnown);
    if (!mNotices.isEmpty())
    {
      final JSONArray notices = new JSONArray();
      for (HvvNotice notice : mNotices)
        notices.put(notice.toJson());
      json.put("notices", notices);
    }
    return json;
  }

  /** Reads a leg that {@link #toJson} wrote. */
  @NonNull
  static GtiLeg fromSaved(@NonNull JSONObject json) throws JSONException
  {
    List<Stop> stops = null;
    final JSONArray savedStops = json.optJSONArray("stops");
    if (savedStops != null)
    {
      stops = new ArrayList<>();
      for (int i = 0; i < savedStops.length(); i++)
      {
        final JSONObject stop = savedStops.getJSONObject(i);
        stops.add(new Stop(GtiClient.optString(stop, "name"), GtiClient.optString(stop, "id"),
                           stop.optDouble("lat", Double.NaN), stop.optDouble("lon", Double.NaN),
                           stop.getLong("arrival"), stop.getLong("departure")));
      }
    }
    final JSONArray surface = json.optJSONArray("surfacePoint");
    return new GtiLeg(json.getString("type"), GtiClient.optString(json, "line"), GtiClient.optString(json, "direction"),
                      GtiClient.optString(json, "fromName"), GtiClient.optString(json, "toName"),
                      GtiClient.optString(json, "platform"), json.getLong("departure"), json.getLong("arrival"),
                      json.optInt("departureDelay", 0), json.optInt("arrivalDelay", 0),
                      json.optBoolean("cancelled", false), fromArray(json.getJSONArray("path")),
                      json.optInt("color", 0), stops, GtiClient.optString(json, "tripId"),
                      GtiClient.optString(json, "fromStopId"), GtiClient.optString(json, "toStopId"),
                      GtiClient.optString(json, "streetName"), surface == null ? null : fromArray(surface),
                      json.optBoolean("levelsKnown", false), HvvNotice.fromSaved(json.optJSONArray("notices")), null);
  }

  private static void putIfSet(@NonNull JSONObject json, @NonNull String key, @Nullable String value)
      throws JSONException
  {
    if (value != null)
      json.put(key, value);
  }

  @NonNull
  private static JSONArray toArray(@NonNull double[] values) throws JSONException
  {
    final JSONArray array = new JSONArray();
    for (double value : values)
      array.put(value);
    return array;
  }

  @NonNull
  private static double[] fromArray(@NonNull JSONArray array) throws JSONException
  {
    final double[] values = new double[array.length()];
    for (int i = 0; i < values.length; i++)
      values[i] = array.getDouble(i);
    return values;
  }

  /** Reads the stops that GTI lists for a ride when it is asked for them, or null if it lists none. */
  @Nullable
  private static List<Stop> readStops(@Nullable JSONArray stops)
  {
    if (stops == null)
      return null;
    final List<Stop> result = new ArrayList<>();
    for (int i = 0; i < stops.length(); i++)
    {
      final JSONObject stop = stops.optJSONObject(i);
      if (stop == null)
        continue;
      final JSONObject coordinate = stop.optJSONObject("coordinate");
      final double lat = coordinate == null ? Double.NaN : coordinate.optDouble("y", Double.NaN);
      final double lon = coordinate == null ? Double.NaN : coordinate.optDouble("x", Double.NaN);
      result.add(new Stop(GtiClient.optString(stop, "name"), GtiClient.optString(stop, "id"), lat, lon,
                          withDelay(parseTime(stop.optJSONObject("arrTime")), stop.optInt("arrDelay", 0)),
                          withDelay(parseTime(stop.optJSONObject("depTime")), stop.optInt("depDelay", 0))));
    }
    return result;
  }

  private static long withDelay(long millis, int delaySeconds)
  {
    return millis == UNKNOWN_TIME ? UNKNOWN_TIME : millis + delaySeconds * 1000L;
  }

  /** Reads a GTITime, a date such as "05.12.2026" with a time such as "14:37", as a time in Hamburg. */
  @VisibleForTesting
  static long parseTime(@Nullable JSONObject gtiTime)
  {
    if (gtiTime == null)
      return UNKNOWN_TIME;
    final String date = GtiClient.optString(gtiTime, "date");
    final String time = GtiClient.optString(gtiTime, "time");
    if (date == null || time == null)
      return UNKNOWN_TIME;
    try
    {
      return LocalDate.parse(date, GTI_DATE).atTime(LocalTime.parse(time)).atZone(HAMBURG).toInstant().toEpochMilli();
    }
    catch (DateTimeParseException e)
    {
      return UNKNOWN_TIME;
    }
  }

  /**
   * Joins the tracks of the leg's paths. GTI calls them the possible ways, so one that doesn't go on from the end of
   * the ones before is another way for the whole leg and is left out. Without any, as for a leg that GTI has no
   * geometry for, the leg runs straight from one end to the other.
   */
  @NonNull
  private static double[] readPath(@NonNull JSONObject leg, @NonNull JSONObject from, @NonNull JSONObject to)
  {
    final List<double[]> points = new ArrayList<>();
    final JSONArray paths = leg.optJSONArray("paths");
    if (paths != null)
    {
      for (int i = 0; i < paths.length(); i++)
      {
        final JSONObject path = paths.optJSONObject(i);
        final JSONArray track = path == null ? null : path.optJSONArray("track");
        if (track == null)
          continue;
        final List<double[]> next = new ArrayList<>();
        for (int j = 0; j < track.length(); j++)
          addPoint(next, track.optJSONObject(j));
        if (points.isEmpty() || (!next.isEmpty() && goesOn(points, next.get(0))))
          points.addAll(next);
      }
    }
    if (points.size() < 2)
    {
      points.clear();
      addPoint(points, from.optJSONObject("coordinate"));
      addPoint(points, to.optJSONObject("coordinate"));
    }

    final double[] path = new double[points.size() * 2];
    for (int i = 0; i < points.size(); i++)
    {
      path[2 * i] = points.get(i)[0];
      path[2 * i + 1] = points.get(i)[1];
    }
    return path;
  }

  /** Whether a point is closer to the end of a line than to its beginning. */
  private static boolean goesOn(@NonNull List<double[]> line, @NonNull double[] point)
  {
    final double[] begin = line.get(0);
    final double[] end = line.get(line.size() - 1);
    return HvvDepartures.distanceMeters(end[0], end[1], point[0], point[1])
 <= HvvDepartures.distanceMeters(begin[0], begin[1], point[0], point[1]);
  }

  private static void addPoint(@NonNull List<double[]> points, @Nullable JSONObject coordinate)
  {
    if (coordinate == null)
      return;
    // GTI puts the longitude in x and the latitude in y.
    final double lat = coordinate.optDouble("y", Double.NaN);
    final double lon = coordinate.optDouble("x", Double.NaN);
    if (!Double.isNaN(lat) && !Double.isNaN(lon))
      points.add(new double[] {lat, lon});
  }

  /** True for a ride on a line, false for walking, changing platforms and the like. */
  public boolean isRide()
  {
    return isRide(mType, mLine);
  }

  private static boolean isRide(@NonNull String type, @Nullable String line)
  {
    switch (type)
    {
    case "FOOTPATH":
    case "CHANGE":
    case "CHANGE_SAME_PLATFORM":
    case "BICYCLE":
    case "ACTIVITY_BIKE_AND_RIDE": return false;
    default: return line != null;
    }
  }

  @NonNull
  public String getType()
  {
    return mType;
  }

  @Nullable
  public String getLine()
  {
    return mLine;
  }

  @Nullable
  public String getDirection()
  {
    return mDirection;
  }

  @Nullable
  public String getFromName()
  {
    return mFromName;
  }

  @Nullable
  public String getToName()
  {
    return mToName;
  }

  @Nullable
  public String getPlatform()
  {
    return mPlatform;
  }

  public boolean isCancelled()
  {
    return mCancelled;
  }

  public int getColor()
  {
    return mColor;
  }

  /** The timetable's departure, without any delay, or {@link #UNKNOWN_TIME}. */
  long getPlannedDepartureMillis()
  {
    return mDepartureMillis;
  }

  /** The timetable's arrival, without any delay, or {@link #UNKNOWN_TIME}. */
  long getPlannedArrivalMillis()
  {
    return mArrivalMillis;
  }

  /** The expected departure, with the delay, or {@link #UNKNOWN_TIME}. */
  public long getDepartureMillis()
  {
    return withDelay(mDepartureMillis, mDepartureDelaySeconds);
  }

  /** The expected arrival, with the delay, or {@link #UNKNOWN_TIME}. */
  public long getArrivalMillis()
  {
    return withDelay(mArrivalMillis, mArrivalDelaySeconds);
  }

  public int getDepartureDelayMinutes()
  {
    return Math.round(mDepartureDelaySeconds / 60.0f);
  }

  public int getArrivalDelayMinutes()
  {
    return Math.round(mArrivalDelaySeconds / 60.0f);
  }

  /** How long the leg takes in minutes, or -1 if GTI gives no times for it. */
  public int getDurationMinutes()
  {
    final long departure = getDepartureMillis();
    final long arrival = getArrivalMillis();
    if (departure == UNKNOWN_TIME || arrival == UNKNOWN_TIME || arrival < departure)
      return -1;
    return (int) ((arrival - departure) / 60_000);
  }

  /** Latitude and longitude pairs along the leg; fewer than two points if GTI gave no positions for it. */
  @NonNull
  public double[] getPath()
  {
    return mPath;
  }

  /** What disrupts the ride. */
  @NonNull
  List<HvvNotice> getNotices()
  {
    return mNotices;
  }

  /** The way of the ride's vehicle by the last answer about it, or null before the first one. */
  @Nullable
  HvvCourse getCourse()
  {
    return mCourse;
  }

  /** The stops a ride calls at between the ones where it is boarded and left, or null if the source doesn't say. */
  @Nullable
  public List<Stop> getStops()
  {
    return mStops;
  }

  @Nullable
  public String getTripId()
  {
    return mTripId;
  }

  @Nullable
  public String getFromStopId()
  {
    return mFromStopId;
  }

  @Nullable
  public String getToStopId()
  {
    return mToStopId;
  }

  @Nullable
  public String getStreetName()
  {
    return mStreetName;
  }

  /** Latitude and longitude of where a walk comes up to the street from another level, or null. */
  @Nullable
  public double[] getSurfacePoint()
  {
    return mSurfacePoint;
  }

  /**
   * True if the source told the levels of the walk. Then a walk without a surface point never comes up to the
   * street, as between two underground platforms.
   */
  public boolean knowsLevels()
  {
    return mLevelsKnown;
  }
}
