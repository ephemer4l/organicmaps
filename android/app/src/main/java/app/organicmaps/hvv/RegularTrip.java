package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/** A trip between two of the user's places that they make every week, such as the one to work. */
final class RegularTrip
{
  static final int DEFAULT_NOTICE = 15;

  @NonNull
  final String mId;
  /** The ids of the places. */
  @NonNull
  final String mFromId;
  @NonNull
  final String mToId;
  /** A bit for each day, beginning with Monday in the lowest one. */
  final int mDays;
  /** The time to be there, in minutes since midnight. */
  final int mArriveMinute;
  /** How many minutes before they have to leave the user wants to hear about it. */
  final int mNotice;
  final boolean mIsOn;

  RegularTrip(@NonNull String id, @NonNull String fromId, @NonNull String toId, int days, int arriveMinute, int notice,
              boolean isOn)
  {
    mId = id;
    mFromId = fromId;
    mToId = toId;
    mDays = days;
    mArriveMinute = arriveMinute;
    mNotice = notice;
    mIsOn = isOn;
  }

  @NonNull
  RegularTrip turned(boolean on)
  {
    return new RegularTrip(mId, mFromId, mToId, mDays, mArriveMinute, mNotice, on);
  }

  static int bitOf(@NonNull DayOfWeek day)
  {
    return 1 << (day.getValue() - 1);
  }

  boolean isOn(@NonNull DayOfWeek day)
  {
    return (mDays & bitOf(day)) != 0;
  }

  @NonNull
  Set<DayOfWeek> getDays()
  {
    final Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
    for (DayOfWeek day : DayOfWeek.values())
    {
      if (isOn(day))
        days.add(day);
    }
    return days;
  }

  long getNoticeMillis()
  {
    return mNotice * 60_000L;
  }

  /** The next time to be there after a moment, or 0 if the trip isn't made on any day. */
  long nextArrival(long after, @NonNull ZoneId zone)
  {
    final LocalDate today = Instant.ofEpochMilli(after).atZone(zone).toLocalDate();
    // The same day of the next week counts too if today's time is over.
    for (int days = 0; days <= 7; days++)
    {
      final LocalDate date = today.plusDays(days);
      if (!isOn(date.getDayOfWeek()))
        continue;
      final long arrival =
          date.atTime(LocalTime.ofSecondOfDay(mArriveMinute * 60L)).atZone(zone).toInstant().toEpochMilli();
      if (arrival > after)
        return arrival;
    }
    return 0;
  }

  @NonNull
  JSONObject toJson() throws JSONException
  {
    return new JSONObject()
        .put("id", mId)
        .put("from", mFromId)
        .put("to", mToId)
        .put("days", mDays)
        .put("arrive", mArriveMinute)
        .put("notice", mNotice)
        .put("on", mIsOn);
  }

  /** The trip that was stored, or null if it can't be read. */
  @Nullable
  static RegularTrip fromJson(@Nullable JSONObject json)
  {
    if (json == null || json.optString("id").isEmpty())
      return null;
    final int arrive = json.optInt("arrive", -1);
    if (arrive < 0 || arrive >= 24 * 60)
      return null;
    return new RegularTrip(json.optString("id"), json.optString("from"), json.optString("to"), json.optInt("days"),
                           arrive, json.optInt("notice", DEFAULT_NOTICE), json.optBoolean("on", true));
  }
}
