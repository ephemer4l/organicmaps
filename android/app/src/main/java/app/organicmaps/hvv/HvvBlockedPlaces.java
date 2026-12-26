package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Remembers where the user doesn't get through. Somebody who says so once is believed, on foot as well as on a bicycle.
 * Somebody who only turns away from their way has to do that at the same place on another walk or ride, too, and it
 * only counts for how they got around. After two weeks, or once the user has got through there after all, a way is open
 * again.
 */
final class HvvBlockedPlaces
{
  static final long MAX_AGE_MS = 14 * 24 * 60 * 60_000L;

  private static final String TAG = HvvBlockedPlaces.class.getSimpleName();
  /** Two of them this close to each other are the same. */
  private static final double SAME_M = 30;
  /** Turning away there after this time counts as another walk or ride. */
  private static final long OTHER_WALK_MS = 30 * 60_000;
  /** Whoever is this far on one side of the line and then on the other one has got through. */
  private static final double PAST_M = 15;
  /** The line has to be this much wider, since positions are never exact. */
  private static final double SPARE_M = 3;
  /** Whoever gets this far away has gone around it, or somewhere else. */
  private static final double AWAY_M = 60;
  private static final double AWAY_ASIDE_M = 15;
  private static final float MAX_ACCURACY_M = 15;
  private static final double M_PER_DEGREE = 111_320;
  /** Stands for anything when it is stored. */
  private static final String ANY = "ANY";

  static final class Place
  {
    /** The latitude and longitude of both ends of a line across the way. */
    @NonNull
    final double[] mLine;
    final long mSince;
    /** Whether the user has said so, or has turned away there more than once. */
    final boolean mIsSure;
    /** What the user can't get through with, or null if that is anything. */
    @Nullable
    final HvvMeans mMeans;
    /** What the map says about the place, such as an address, or nothing. */
    @NonNull
    final String mName;
    /** On which side of the line the user is right now, or 0. */
    private int mSide;

    Place(@NonNull double[] line, long since, boolean isSure, @Nullable HvvMeans means, @NonNull String name)
    {
      mLine = line;
      mSince = since;
      mIsSure = isSure;
      mMeans = means;
      mName = name;
    }

    boolean isFor(@NonNull HvvMeans means)
    {
      return mMeans == null || mMeans == means;
    }

    double getLat()
    {
      return (mLine[0] + mLine[2]) / 2;
    }

    double getLon()
    {
      return (mLine[1] + mLine[3]) / 2;
    }

    private double getWidth()
    {
      return HvvDepartures.distanceMeters(mLine[0], mLine[1], mLine[2], mLine[3]);
    }

    private boolean isAt(@NonNull Place other)
    {
      return HvvDepartures.distanceMeters(getLat(), getLon(), other.getLat(), other.getLon()) <= SAME_M;
    }

    /** Takes a position of the user and says whether they have got through by now. */
    private boolean isPassed(double lat, double lon)
    {
      final double cos = Math.cos(Math.toRadians(lat));
      final double east = (mLine[3] - mLine[1]) * cos;
      final double north = mLine[2] - mLine[0];
      final double length = Math.hypot(east, north);
      if (length == 0)
        return false;
      final double x = (lon - getLon()) * cos * M_PER_DEGREE;
      final double y = (lat - getLat()) * M_PER_DEGREE;
      final double aside = Math.abs(x * east + y * north) / length - getWidth() / 2;
      final double ahead = (x * north - y * east) / length;
      if (aside > AWAY_ASIDE_M || Math.abs(ahead) > AWAY_M)
        mSide = 0;
      if (aside > SPARE_M || Math.abs(ahead) < PAST_M || Math.abs(ahead) > AWAY_M)
        return false;
      final int side = ahead > 0 ? 1 : -1;
      final boolean isPassed = mSide == -side;
      mSide = side;
      return isPassed;
    }
  }

  private final List<Place> mPlaces = new ArrayList<>();

  /** The places that ways lead around. */
  @NonNull
  List<Place> getSure()
  {
    final List<Place> sure = new ArrayList<>();
    for (Place place : mPlaces)
    {
      if (place.mIsSure)
        sure.add(place);
    }
    return Collections.unmodifiableList(sure);
  }

  /** The user says that they don't get through at a line. */
  void report(@NonNull double[] line, long now, @NonNull String name)
  {
    block(line, now, null, name);
  }

  private void block(@NonNull double[] line, long now, @Nullable HvvMeans means, @NonNull String name)
  {
    Place place = new Place(line, now, true, means, name);
    final Iterator<Place> places = mPlaces.iterator();
    while (places.hasNext())
    {
      final Place old = places.next();
      if (!old.isAt(place) || (means != null && !old.isFor(means)))
        continue;
      // If the other sidewalk was blocked as well, it still is.
      if (old.getWidth() > place.getWidth())
        place = new Place(old.mLine, now, true, means, name);
      places.remove();
    }
    mPlaces.add(place);
  }

  /**
   * The user has turned away from their way in front of a line.
   *
   * @return whether that is blocked from now on, and wasn't before.
   */
  boolean suspect(@NonNull double[] line, long now, @NonNull HvvMeans means, @NonNull String name)
  {
    final Place place = new Place(line, now, false, means, name);
    for (Place old : mPlaces)
    {
      if (!old.isAt(place) || !old.isFor(means))
        continue;
      if (old.mIsSure || now - old.mSince < OTHER_WALK_MS)
        return false;
      block(line, now, means, name);
      return true;
    }
    mPlaces.add(place);
    return false;
  }

  /** Takes a position of the user. It says whether a way is open again because they have got through. */
  boolean onPosition(double lat, double lon, float accuracy, @NonNull HvvMeans means)
  {
    if (accuracy > MAX_ACCURACY_M)
      return false;
    boolean isOpen = false;
    final Iterator<Place> places = mPlaces.iterator();
    while (places.hasNext())
    {
      final Place place = places.next();
      if (!place.isFor(means) || !place.isPassed(lat, lon))
        continue;
      places.remove();
      isOpen = true;
    }
    return isOpen;
  }

  void open(@NonNull Place place)
  {
    mPlaces.remove(place);
  }

  /** Whether one of the places is right there. */
  boolean isNear(double lat, double lon, @NonNull HvvMeans means)
  {
    for (Place place : mPlaces)
    {
      if (place.mIsSure && place.isFor(means)
          && HvvDepartures.distanceMeters(place.getLat(), place.getLon(), lat, lon) <= SAME_M)
        return true;
    }
    return false;
  }

  /** Opens all ways that have been blocked for too long, and says whether there were any. */
  boolean expire(long now)
  {
    final int before = mPlaces.size();
    final Iterator<Place> places = mPlaces.iterator();
    while (places.hasNext())
    {
      if (now - places.next().mSince > MAX_AGE_MS)
        places.remove();
    }
    return mPlaces.size() < before;
  }

  @NonNull
  JSONArray toJson() throws JSONException
  {
    final JSONArray array = new JSONArray();
    for (Place place : mPlaces)
    {
      final JSONArray line = new JSONArray();
      for (double number : place.mLine)
        line.put(number);
      array.put(new JSONObject()
                    .put("line", line)
                    .put("since", place.mSince)
                    .put("sure", place.mIsSure)
                    .put("means", place.mMeans == null ? ANY : place.mMeans.name())
                    .put("name", place.mName));
    }
    return array;
  }

  @NonNull
  static HvvBlockedPlaces fromJson(@Nullable String json)
  {
    final HvvBlockedPlaces places = new HvvBlockedPlaces();
    if (json == null)
      return places;
    try
    {
      final JSONArray array = new JSONArray(json);
      for (int i = 0; i < array.length(); i++)
      {
        final JSONObject place = array.getJSONObject(i);
        final JSONArray numbers = place.getJSONArray("line");
        final double[] line = new double[4];
        for (int k = 0; k < line.length; k++)
          line[k] = numbers.getDouble(k);
        places.mPlaces.add(new Place(line, place.getLong("since"), place.getBoolean("sure"),
                                     getMeans(place.optString("means", ANY)), place.optString("name")));
      }
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not read the blocked ways", e);
    }
    return places;
  }

  @Nullable
  private static HvvMeans getMeans(@NonNull String name)
  {
    for (HvvMeans means : HvvMeans.values())
    {
      if (means.name().equals(name))
        return means;
    }
    return null;
  }
}
