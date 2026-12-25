package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.TemporalAccessor;
import java.util.Locale;

/** When a vehicle gets to a stop or leaves it: the time in the timetable, and the expected one if the API has it. */
public final class Time
{
  /** Takes "2026-12-25T18:04:00+01:00", and also "+0100" or nothing at the end. */
  private static final DateTimeFormatter ISO = new DateTimeFormatterBuilder()
                                                   .append(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                                                   .appendPattern("[XXX][XX][X]")
                                                   .toFormatter(Locale.ROOT);

  private final long mPlannedMillis;
  private final long mExpectedMillis;
  private final boolean mIsLive;

  private Time(long plannedMillis, long expectedMillis, boolean isLive)
  {
    mPlannedMillis = plannedMillis;
    mExpectedMillis = expectedMillis;
    mIsLive = isLive;
  }

  /** A time of which only the timetable is known, in milliseconds since 1970. */
  @NonNull
  public static Time of(long plannedMillis)
  {
    return new Time(plannedMillis, plannedMillis, false);
  }

  /** A time with live data, both in milliseconds since 1970. */
  @NonNull
  public static Time of(long plannedMillis, long expectedMillis)
  {
    return new Time(plannedMillis, expectedMillis, true);
  }

  /**
   * Reads times in ISO 8601, such as "2026-12-25T18:04:00+01:00".
   *
   * @param planned the time in the timetable.
   * @param expected the time by the live data, or null if there is none.
   * @return the time, or null if there is no planned one, as for the arrival at a first stop.
   */
  @Nullable
  public static Time parse(@Nullable String planned, @Nullable String expected)
  {
    return parse(planned, expected, null);
  }

  /** The same for an API that gives times without an offset, such as "2026-12-25T18:04:00", in the zone of its city. */
  @Nullable
  public static Time parse(@Nullable String planned, @Nullable String expected, @Nullable ZoneId zone)
  {
    if (planned == null || planned.isEmpty())
      return null;
    final long plannedMillis = toMillis(planned, zone);
    return expected == null || expected.isEmpty() ? of(plannedMillis) : of(plannedMillis, toMillis(expected, zone));
  }

  private static long toMillis(@NonNull String text, @Nullable ZoneId zone)
  {
    final TemporalAccessor time = ISO.parseBest(text, OffsetDateTime::from, LocalDateTime::from);
    if (time instanceof OffsetDateTime)
      return ((OffsetDateTime) time).toInstant().toEpochMilli();
    if (zone == null)
      throw new IllegalArgumentException("\"" + text + "\" doesn't tell its time zone, so parse() needs one");
    return ((LocalDateTime) time).atZone(zone).toInstant().toEpochMilli();
  }

  public long getPlannedMillis()
  {
    return mPlannedMillis;
  }

  public long getExpectedMillis()
  {
    return mExpectedMillis;
  }

  /** Whether the expected time comes from live data. */
  public boolean isLive()
  {
    return mIsLive;
  }
}
