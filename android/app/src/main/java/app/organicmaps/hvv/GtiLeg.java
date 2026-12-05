package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One leg of a GTI connection, which GTI calls a schedule element: a ride on one line, or a walk to, from or between
 * stops. Times come as the scheduled time plus a real-time delay in seconds.
 */
public final class GtiLeg
{
  /** Time value for a leg that GTI gives no time for. */
  public static final long UNKNOWN_TIME = Long.MIN_VALUE;

  private static final ZoneId HAMBURG = ZoneId.of("Europe/Berlin");
  private static final DateTimeFormatter GTI_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);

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
  /** The line's colour as the source gives it, or 0 if it gives none. */
  private final int mColor;

  public GtiLeg(@NonNull String type, @Nullable String line, @Nullable String direction, @Nullable String fromName,
                @Nullable String toName, @Nullable String platform, long departureMillis, long arrivalMillis,
                int departureDelaySeconds, int arrivalDelaySeconds, boolean cancelled, @NonNull double[] path,
                int color)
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
    return new GtiLeg(type, GtiClient.optString(line, "name"), GtiClient.optString(line, "direction"),
                      GtiClient.optString(from, "name"), GtiClient.optString(to, "name"), platform,
                      parseTime(from.optJSONObject("depTime")), parseTime(to.optJSONObject("arrTime")),
                      from.optInt("depDelay", 0), to.optInt("arrDelay", 0), cancelled, readPath(json, from, to), 0);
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
   * Joins the tracks of the leg's paths. Without them, as for a leg that GTI has no geometry for, the leg runs
   * straight from one end to the other.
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
        for (int j = 0; j < track.length(); j++)
          addPoint(points, track.optJSONObject(j));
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
    switch (mType)
    {
    case "FOOTPATH":
    case "CHANGE":
    case "CHANGE_SAME_PLATFORM":
    case "BICYCLE":
    case "ACTIVITY_BIKE_AND_RIDE": return false;
    default: return mLine != null;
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

  /** The expected departure, with the delay, or {@link #UNKNOWN_TIME}. */
  public long getDepartureMillis()
  {
    return mDepartureMillis == UNKNOWN_TIME ? UNKNOWN_TIME : mDepartureMillis + mDepartureDelaySeconds * 1000L;
  }

  /** The expected arrival, with the delay, or {@link #UNKNOWN_TIME}. */
  public long getArrivalMillis()
  {
    return mArrivalMillis == UNKNOWN_TIME ? UNKNOWN_TIME : mArrivalMillis + mArrivalDelaySeconds * 1000L;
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
}
