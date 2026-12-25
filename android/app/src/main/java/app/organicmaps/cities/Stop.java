package app.organicmaps.cities;

import androidx.annotation.NonNull;

/** A stop or a station that the API knows. */
public final class Stop
{
  @NonNull
  private final String mId;
  @NonNull
  private final String mName;
  private final double mLat;
  private final double mLon;

  /** @param id what the API calls the stop in its requests. */
  public Stop(@NonNull String id, @NonNull String name, double lat, double lon)
  {
    mId = id;
    mName = name;
    mLat = lat;
    mLon = lon;
  }

  @NonNull
  public String getId()
  {
    return mId;
  }

  @NonNull
  public String getName()
  {
    return mName;
  }

  public double getLat()
  {
    return mLat;
  }

  public double getLon()
  {
    return mLon;
  }
}
