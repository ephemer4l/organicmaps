package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** One end of the connections that a user looks for. */
public final class Place
{
  private final double mLat;
  private final double mLon;
  @NonNull
  private final String mName;
  @Nullable
  private final String mStopId;

  public Place(double lat, double lon, @Nullable String name, @Nullable String stopId)
  {
    mLat = lat;
    mLon = lon;
    mName = name != null && !name.isEmpty() ? name : lat + "," + lon;
    mStopId = stopId;
  }

  public double getLat()
  {
    return mLat;
  }

  public double getLon()
  {
    return mLon;
  }

  /** The name of the place, or its coordinates if it has none. */
  @NonNull
  public String getName()
  {
    return mName;
  }

  /**
   * The API's id of a stop if the search begins right there, and null otherwise. Searches begin at a stop when the app
   * plans the rest of a trip again. An API that only takes coordinates can do without the id.
   */
  @Nullable
  public String getStopId()
  {
    return mStopId;
  }
}
