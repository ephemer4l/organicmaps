package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.regex.Pattern;

/**
 * Which vehicles in the HVV area take bicycles along, and when. The U-Bahn, the S-Bahn and the AKN don't from Monday to
 * Friday between 6 and 9 and between 16 and 18. That doesn't count on public holidays and in Hamburg's summer holidays.
 * Regional trains and the ferries in the harbor always do. Some buses do too, but only if there is room, so nobody is
 * sent there.
 *
 * <p>See https://www.hvv.de/en/service/cyclists.
 */
final class BikeRules
{
  /** The hours of a working day at which the trains in the city take no bicycles. */
  static final int[][] CLOSED_HOURS = {{6, 9}, {16, 18}};
  /** Nobody puts a bicycle off the train because of the last few minutes. */
  static final int GRACE_S = 5 * 60;
  /** U1, S3 or A2, but not RE7 or ICE. */
  private static final Pattern CITY_TRAIN = Pattern.compile("[USA]\\d.*");
  /** Trains that take bicycles only with a reservation. */
  private static final Pattern LONG_DISTANCE = Pattern.compile("(ICE|IC|EC|ECE|EN|NJ|RJ|RJX|FLX|TGV|THA|EST)\\b.*");
  /** The first and the last day of Hamburg's summer holidays. They are known up to this year. */
  private static final String[][] SUMMER_HOLIDAYS = {{"2026-07-09", "2026-08-19"},
                                                     {"2027-07-01", "2027-08-11"},
                                                     {"2028-07-03", "2028-08-11"},
                                                     {"2029-07-02", "2029-08-10"},
                                                     {"2030-07-04", "2030-08-14"}};

  private BikeRules() {}

  /** Whether a kind of vehicle takes bicycles at all. */
  static boolean takesBikes(@NonNull String type, @NonNull String line)
  {
    return ("TRAIN".equals(type) || "SHIP".equals(type)) && !LONG_DISTANCE.matcher(line).matches();
  }

  /** Whether a line has hours at which it takes none. */
  static boolean hasClosedHours(@NonNull String type, @NonNull String line)
  {
    return "TRAIN".equals(type) && CITY_TRAIN.matcher(line).matches();
  }

  /** Whether the user can take a connection from one stop to another with their bicycle. */
  static boolean allows(@NonNull GtiRoute route)
  {
    for (GtiLeg ride : route.getRides())
    {
      final String line = ride.getLine() == null ? "" : ride.getLine();
      if (!takesBikes(ride.getType(), line))
        return false;
      if (hasClosedHours(ride.getType(), line) && isClosedBetween(ride.getDepartureMillis(), ride.getArrivalMillis()))
        return false;
    }
    return true;
  }

  /** Whether closed hours fall into a time, apart from a few minutes at its end. */
  static boolean isClosedBetween(long from, long to)
  {
    if (from == GtiLeg.UNKNOWN_TIME || to == GtiLeg.UNKNOWN_TIME)
      return false;
    LocalDate day = Instant.ofEpochMilli(from).atZone(OfflineTimetable.HAMBURG).toLocalDate();
    final LocalDate last = Instant.ofEpochMilli(to).atZone(OfflineTimetable.HAMBURG).toLocalDate();
    for (; !day.isAfter(last); day = day.plusDays(1))
    {
      if (!hasClosedHours(day))
        continue;
      for (int[] hours : CLOSED_HOURS)
      {
        if (from < millis(day, hours[1]) && to > millis(day, hours[0]) + GRACE_S * 1000L)
          return true;
      }
    }
    return false;
  }

  /** The closed hours of a day as seconds since 1970, or an empty array on a day without them. */
  @NonNull
  static long[][] getClosedTimes(int epochDay)
  {
    final LocalDate day = LocalDate.ofEpochDay(epochDay);
    if (!hasClosedHours(day))
      return new long[0][];
    final long[][] times = new long[CLOSED_HOURS.length][];
    for (int i = 0; i < times.length; i++)
      times[i] = new long[] {millis(day, CLOSED_HOURS[i][0]) / 1000, millis(day, CLOSED_HOURS[i][1]) / 1000};
    return times;
  }

  private static long millis(@NonNull LocalDate day, int hour)
  {
    return ZonedDateTime.of(day, LocalTime.of(hour, 0), OfflineTimetable.HAMBURG).toInstant().toEpochMilli();
  }

  @VisibleForTesting
  static boolean hasClosedHours(@NonNull LocalDate day)
  {
    if (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY || isHoliday(day))
      return false;
    for (String[] holidays : SUMMER_HOLIDAYS)
    {
      if (!day.isBefore(LocalDate.parse(holidays[0])) && !day.isAfter(LocalDate.parse(holidays[1])))
        return false;
    }
    return true;
  }

  /** Whether a day is a public holiday in Hamburg. */
  @VisibleForTesting
  static boolean isHoliday(@NonNull LocalDate day)
  {
    switch (day.getMonthValue() * 100 + day.getDayOfMonth())
    {
    case 101:
    case 501:
    case 1003:
    case 1031:
    case 1225:
    case 1226: return true;
    default: break;
    }
    // Good Friday, Easter Monday, Ascension Day and Whit Monday.
    final long afterEaster = day.toEpochDay() - getEaster(day.getYear()).toEpochDay();
    return afterEaster == -2 || afterEaster == 1 || afterEaster == 39 || afterEaster == 50;
  }

  /** Easter Sunday, after the Gregorian calendar's rule. */
  @NonNull
  private static LocalDate getEaster(int year)
  {
    final int a = year % 19;
    final int b = year / 100;
    final int c = year % 100;
    final int d = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
    final int e = (32 + 2 * (b % 4) + 2 * (c / 4) - d - c % 4) % 7;
    final int f = d + e - 7 * ((a + 11 * d + 22 * e) / 451) + 114;
    return LocalDate.of(year, f / 31, f % 31 + 1);
  }
}
