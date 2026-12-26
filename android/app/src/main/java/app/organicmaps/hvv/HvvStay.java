package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The user's stay at a stop of a followed connection. It tells from the positions whether they are still there or have
 * set off. In a big shop or a mall they walk around too, so setting off takes some distance.
 */
final class HvvStay
{
  /** With an open stay, the user has set off once they are this far from where they stayed. */
  static final double SET_OFF_M = 150;
  /** Leaving much earlier than they meant to takes this distance, so that a walk around the block doesn't count. */
  static final double SET_OFF_EARLY_M = 300;
  /**
   * Nobody is followed any longer this long after they meant to go on, or after they came if they didn't know. It is
   * enough for an evening with friends.
   */
  static final long MAX_MS = 6 * 60 * 60_000;
  /** One position may be wrong, so they have to stay away for this long. */
  static final long SET_OFF_FOR_MS = 20_000;
  private static final float GOOD_ACCURACY_M = 50;
  /** The first position counts as where the user stays if it is this close to the stop. */
  private static final double AT_PLACE_M = 400;
  /** Somebody this close to where they stay, by a position this good, is still there. */
  private static final double HERE_M = 60;
  private static final float HERE_ACCURACY_M = 30;
  private static final long HERE_FRESH_MS = 45_000;
  /** In a tunnel, a phone can repeat its last position. A real one always jitters by more than this. */
  private static final double JITTER_M = 0.2;

  @NonNull
  private final TransitSource.Destination mPlace;
  @NonNull
  private final HvvTour.Kind mKind;
  /** When the user means to go on, or 0 if they don't know yet. */
  private final long mUntil;
  private final long mSince;

  /** Where the user was seen first. The point of a big place on the map can be far from its door. */
  private double mSpotLat = Double.NaN;
  private double mSpotLon = Double.NaN;
  /** Whether they have been at the point on the map itself since. Where they came in doesn't matter any more then. */
  private boolean mWasClose;
  private long mAwaySince;
  private long mAwayUntil;
  private double mLastLat = Double.NaN;
  private double mLastLon = Double.NaN;
  private long mHereAt;

  HvvStay(@NonNull TransitSource.Destination place, long until, long since)
  {
    this(place, HvvTour.Kind.USUAL, until, since);
  }

  HvvStay(@NonNull TransitSource.Destination place, @NonNull HvvTour.Kind kind, long until, long since)
  {
    mPlace = place;
    mKind = kind;
    mUntil = until;
    mSince = since;
  }

  /** The same stay until another time, or an open one with 0. */
  @NonNull
  HvvStay until(long until)
  {
    final HvvStay stay = new HvvStay(mPlace, mKind, until, mSince);
    stay.mSpotLat = mSpotLat;
    stay.mSpotLon = mSpotLon;
    stay.mWasClose = mWasClose;
    stay.mHereAt = mHereAt;
    return stay;
  }

  @NonNull
  TransitSource.Destination getPlace()
  {
    return mPlace;
  }

  /** What the user is there for. */
  @NonNull
  HvvTour.Kind getKind()
  {
    return mKind;
  }

  /** When the user means to go on, or 0 if they don't know yet. */
  long getUntil()
  {
    return mUntil;
  }

  boolean isOpen()
  {
    return mUntil == 0;
  }

  /** Whether the user has stayed for so long that they have most likely gone their own way. */
  boolean isOver(long now)
  {
    return now > Math.max(mSince, mUntil) + MAX_MS;
  }

  void onLocation(double lat, double lon, float accuracy, long time)
  {
    if (accuracy > GOOD_ACCURACY_M)
      return;
    final double toPlace = HvvDepartures.distanceMeters(lat, lon, mPlace.mLat, mPlace.mLon);
    mWasClose |= toPlace <= HERE_M;
    if (Double.isNaN(mSpotLat))
    {
      mSpotLat = toPlace <= AT_PLACE_M ? lat : mPlace.mLat;
      mSpotLon = toPlace <= AT_PLACE_M ? lon : mPlace.mLon;
    }
    final double away =
        mWasClose ? toPlace : Math.min(toPlace, HvvDepartures.distanceMeters(lat, lon, mSpotLat, mSpotLon));
    if (away - accuracy <= (isOpen() ? SET_OFF_M : SET_OFF_EARLY_M))
      mAwaySince = 0;
    else
    {
      if (mAwaySince == 0)
        mAwaySince = time;
      mAwayUntil = time;
    }

    final boolean moved =
        Double.isNaN(mLastLat) || HvvDepartures.distanceMeters(lat, lon, mLastLat, mLastLon) > JITTER_M;
    if (moved && away <= HERE_M && accuracy <= HERE_ACCURACY_M)
      mHereAt = time;
    mLastLat = lat;
    mLastLon = lon;
  }

  /** Whether the user has left the place. */
  boolean hasSetOff()
  {
    return mAwaySince != 0 && mAwayUntil - mAwaySince >= SET_OFF_FOR_MS;
  }

  /** Whether good positions keep showing the user where they stay. */
  boolean isStillHere(long now)
  {
    return mHereAt != 0 && now - mHereAt <= HERE_FRESH_MS;
  }

  @NonNull
  JSONObject toJson() throws JSONException
  {
    return new JSONObject()
        .put("place", mPlace.toJson())
        .put("kind", mKind.mKey)
        .put("until", mUntil)
        .put("since", mSince);
  }

  @NonNull
  static HvvStay fromJson(@NonNull JSONObject json) throws JSONException
  {
    return new HvvStay(TransitSource.Destination.fromJson(json.getJSONObject("place")),
                       HvvTour.Kind.of(GtiClient.optString(json, "kind")), json.getLong("until"),
                       json.getLong("since"));
  }
}
