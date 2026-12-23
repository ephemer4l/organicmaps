package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import app.organicmaps.R;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A notice about a disruption that affects a ride, from GTI's announcements or from Transitous's alerts. The texts
 * come in the source's language, which is mostly German. The cause and the effect come as one of a few words, and the
 * app names those in its own language.
 */
final class HvvNotice
{
  /** The cause as the source names it, such as ROADWORKS, or null. */
  @Nullable
  private final String mCause;
  /** The effect as the source names it, such as DETOUR, or null. GTI has none. */
  @Nullable
  private final String mEffect;
  @Nullable
  private final String mTitle;
  @Nullable
  private final String mText;
  @Nullable
  private final String mUrl;

  HvvNotice(@Nullable String cause, @Nullable String effect, @Nullable String title, @Nullable String text,
            @Nullable String url)
  {
    mCause = cause;
    mEffect = effect;
    mTitle = title;
    mText = text;
    mUrl = url;
  }

  @Nullable
  String getTitle()
  {
    return mTitle;
  }

  @Nullable
  String getText()
  {
    return mText;
  }

  @Nullable
  String getUrl()
  {
    return mUrl;
  }

  /**
   * Reads the announcements that GTI gives with a ride.
   *
   * @param from when the ride leaves. An announcement whose times all lie before that or after the arrival is about
   *     other rides.
   */
  @NonNull
  static List<HvvNotice> fromGti(@Nullable JSONArray announcements, long from, long to)
  {
    final List<HvvNotice> notices = new ArrayList<>();
    for (int i = 0; announcements != null && i < announcements.length(); i++)
    {
      final JSONObject announcement = announcements.optJSONObject(i);
      if (announcement == null || !applies(announcement.optJSONArray("validities"), "begin", from, to))
        continue;
      final JSONArray links = announcement.optJSONArray("links");
      final JSONObject link = links == null ? null : links.optJSONObject(0);
      add(notices,
          new HvvNotice(GtiClient.optString(announcement, "reason"), null, GtiClient.optString(announcement, "summary"),
                        GtiClient.optString(announcement, "description"),
                        link == null ? null : GtiClient.optString(link, "url")));
    }
    return notices;
  }

  /**
   * Reads the alerts that Transitous gives with a ride. What a train has on board comes in the same list, without a
   * cause or an effect, and is left out.
   */
  @NonNull
  static List<HvvNotice> fromTransitous(@Nullable JSONArray alerts, long from, long to)
  {
    final List<HvvNotice> notices = new ArrayList<>();
    for (int i = 0; alerts != null && i < alerts.length(); i++)
    {
      final JSONObject alert = alerts.optJSONObject(i);
      if (alert == null || !applies(alert.optJSONArray("impactPeriod"), "start", from, to))
        continue;
      final String cause = GtiClient.optString(alert, "cause");
      final String effect = GtiClient.optString(alert, "effect");
      if (cause == null && effect == null)
        continue;
      add(notices, new HvvNotice(cause, effect, GtiClient.optString(alert, "headerText"),
                                 GtiClient.optString(alert, "descriptionText"), GtiClient.optString(alert, "url")));
    }
    return notices;
  }

  /** Adds a notice that says something and isn't there yet. */
  private static void add(@NonNull List<HvvNotice> notices, @NonNull HvvNotice notice)
  {
    if ((notice.mTitle != null || notice.mText != null || causeText(notice.mCause) != 0) && !notices.contains(notice))
      notices.add(notice);
  }

  /** Whether one of the periods overlaps the ride. A notice without any always counts. */
  private static boolean applies(@Nullable JSONArray periods, @NonNull String beginKey, long from, long to)
  {
    boolean any = false;
    for (int i = 0; periods != null && i < periods.length(); i++)
    {
      final JSONObject period = periods.optJSONObject(i);
      if (period == null)
        continue;
      any = true;
      final long begin = GtiLeg.parseDateTime(GtiClient.optString(period, beginKey));
      final long end = GtiLeg.parseDateTime(GtiClient.optString(period, "end"));
      final boolean endsBefore = end != GtiLeg.UNKNOWN_TIME && from != GtiLeg.UNKNOWN_TIME && end < from;
      final boolean beginsAfter = begin != GtiLeg.UNKNOWN_TIME && to != GtiLeg.UNKNOWN_TIME && begin > to;
      if (!endsBefore && !beginsAfter)
        return true;
    }
    return !any;
  }

  /** The notices of two parts of one ride, each of them once. */
  @NonNull
  static List<HvvNotice> merge(@NonNull List<HvvNotice> first, @NonNull List<HvvNotice> second)
  {
    final List<HvvNotice> merged = new ArrayList<>(first);
    for (HvvNotice notice : second)
      add(merged, notice);
    return merged;
  }

  /** The cause and the effect in the app's words, such as "Construction work · Diversion". Without either it is "". */
  @NonNull
  String kindText(@NonNull Context context)
  {
    final int cause = causeText(mCause);
    final int effect = effectText(mEffect);
    if (cause == 0)
      return effect == 0 ? "" : context.getString(effect);
    return effect == 0 ? context.getString(cause) : context.getString(cause) + " · " + context.getString(effect);
  }

  @StringRes
  private static int causeText(@Nullable String cause)
  {
    if (cause == null)
      return 0;
    switch (cause)
    {
    case "ROADWORKS": return R.string.hvv_notice_roadworks;
    case "CONSTRUCTION": return R.string.hvv_notice_construction;
    case "MAINTENANCE": return R.string.hvv_notice_maintenance;
    case "CONGESTION": return R.string.hvv_notice_congestion;
    case "SPECIAL_EVENT": return R.string.hvv_notice_event;
    case "SLIPPERINESS": return R.string.hvv_notice_slippery;
    case "WEATHER": return R.string.hvv_notice_weather;
    case "POLICE_REQUEST":
    case "POLICE_ACTIVITY": return R.string.hvv_notice_police;
    case "FIRE_BRIGADE_SAFETY_CHECKS": return R.string.hvv_notice_fire_brigade;
    case "STATION_OVERRUN": return R.string.hvv_notice_station_crowded;
    case "SERVICE_FAILURE":
    case "TECHNICAL_PROBLEM": return R.string.hvv_notice_technical;
    case "ROAD_CLOSED": return R.string.hvv_notice_road_closed;
    case "VEHICLE_ON_THE_LINE": return R.string.hvv_notice_vehicle_on_line;
    case "ACCIDENT": return R.string.hvv_notice_accident;
    case "DEMONSTRATION": return R.string.hvv_notice_demonstration;
    case "STAFF_ABSENCE": return R.string.hvv_notice_staff;
    case "STRIKE": return R.string.hvv_notice_strike;
    case "BOMB_ALERT": return R.string.hvv_notice_bomb;
    case "LOW_WATER_LEVEL": return R.string.hvv_notice_low_water;
    case "ROUGH_SEA": return R.string.hvv_notice_rough_water;
    case "ROUTE_BLOCKAGE": return R.string.hvv_notice_blocked;
    case "MEDICAL_EMERGENCY": return R.string.hvv_notice_medical;
    case "HOLIDAY": return R.string.hvv_notice_holiday;
    default: return 0;
    }
  }

  @StringRes
  private static int effectText(@Nullable String effect)
  {
    if (effect == null)
      return 0;
    switch (effect)
    {
    case "NO_SERVICE": return R.string.hvv_notice_no_service;
    case "REDUCED_SERVICE": return R.string.hvv_notice_fewer_trips;
    case "SIGNIFICANT_DELAYS": return R.string.hvv_notice_delays;
    case "DETOUR": return R.string.hvv_notice_detour;
    case "MODIFIED_SERVICE": return R.string.hvv_notice_changed;
    case "STOP_MOVED": return R.string.hvv_notice_stop_moved;
    case "ACCESSIBILITY_ISSUE": return R.string.hvv_notice_accessibility;
    default: return 0;
    }
  }

  /** Writes the notice as JSON for the file that keeps a followed connection. */
  @NonNull
  JSONObject toJson() throws JSONException
  {
    // A null value leaves its key out.
    return new JSONObject().putOpt("cause", mCause).putOpt("effect", mEffect).putOpt("title", mTitle)
        .putOpt("text", mText).putOpt("url", mUrl);
  }

  /** Reads the notices that {@link #toJson} wrote. */
  @NonNull
  static List<HvvNotice> fromSaved(@Nullable JSONArray saved)
  {
    final List<HvvNotice> notices = new ArrayList<>();
    for (int i = 0; saved != null && i < saved.length(); i++)
    {
      final JSONObject json = saved.optJSONObject(i);
      if (json != null)
      {
        notices.add(new HvvNotice(GtiClient.optString(json, "cause"), GtiClient.optString(json, "effect"),
                                  GtiClient.optString(json, "title"), GtiClient.optString(json, "text"),
                                  GtiClient.optString(json, "url")));
      }
    }
    return notices.isEmpty() ? Collections.emptyList() : notices;
  }

  @Override
  public boolean equals(@Nullable Object other)
  {
    if (!(other instanceof HvvNotice))
      return false;
    final HvvNotice notice = (HvvNotice) other;
    return Objects.equals(mCause, notice.mCause) && Objects.equals(mEffect, notice.mEffect)
        && Objects.equals(mTitle, notice.mTitle) && Objects.equals(mText, notice.mText);
  }

  @Override
  public int hashCode()
  {
    return Objects.hash(mCause, mEffect, mTitle, mText);
  }
}
