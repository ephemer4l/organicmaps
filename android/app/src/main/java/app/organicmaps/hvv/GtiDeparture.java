package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import org.json.JSONObject;

/**
 * One row of a GTI departure board. GTI gives the scheduled time as minutes from the moment of the request
 * (timeOffset) and the real-time delay in seconds, so the expected departure is their sum.
 */
public final class GtiDeparture
{
  @NonNull
  private final String mLine;
  @Nullable
  private final String mDirection;
  /** GTI's coarse vehicle type: BUS, TRAIN, SHIP and a few others. */
  @Nullable
  private final String mSimpleType;
  private final int mTimeOffsetMinutes;
  private final int mDelaySeconds;
  private final boolean mCancelled;
  @Nullable
  private final String mPlatform;
  @Nullable
  private final String mRealtimePlatform;
  /** The line's colour as the source gives it, or 0 if it gives none. */
  private final int mColor;

  public GtiDeparture(@NonNull String line, @Nullable String direction, @Nullable String simpleType,
                      int timeOffsetMinutes, int delaySeconds, boolean cancelled, @Nullable String platform,
                      @Nullable String realtimePlatform, int color)
  {
    mLine = line;
    mDirection = direction;
    mSimpleType = simpleType;
    mTimeOffsetMinutes = timeOffsetMinutes;
    mDelaySeconds = delaySeconds;
    mCancelled = cancelled;
    mPlatform = platform;
    mRealtimePlatform = realtimePlatform;
    mColor = color;
  }

  /**
   * Reads one entry of the "departures" array of a departureList response.
   *
   * @return the departure, or null if the entry has no line name.
   */
  @Nullable
  static GtiDeparture fromJson(@NonNull JSONObject json)
  {
    final JSONObject line = json.optJSONObject("line");
    if (line == null)
      return null;
    final String name = GtiClient.optString(line, "name");
    if (name == null)
      return null;
    final JSONObject type = line.optJSONObject("type");
    return new GtiDeparture(name, GtiClient.optString(line, "direction"),
                            type == null ? null : GtiClient.optString(type, "simpleType"),
                            json.optInt("timeOffset", 0), json.optInt("delay", 0), json.optBoolean("cancelled", false),
                            GtiClient.optString(json, "platform"), GtiClient.optString(json, "realtimePlatform"), 0);
  }

  @NonNull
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
  public String getSimpleType()
  {
    return mSimpleType;
  }

  public boolean isCancelled()
  {
    return mCancelled;
  }

  public int getColor()
  {
    return mColor;
  }

  /** The delay rounded to whole minutes; negative when the vehicle runs early. */
  public int getDelayMinutes()
  {
    return Math.round(mDelaySeconds / 60.0f);
  }

  /** Minutes from the request until the expected departure, delay included. */
  public int getExpectedMinutes()
  {
    return mTimeOffsetMinutes + getDelayMinutes();
  }

  /** The platform the vehicle actually uses when GTI knows it, otherwise the scheduled one. */
  @Nullable
  public String getPlatform()
  {
    return mRealtimePlatform == null || mRealtimePlatform.isEmpty() ? mPlatform : mRealtimePlatform;
  }
}
