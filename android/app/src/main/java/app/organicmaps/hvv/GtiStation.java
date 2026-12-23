package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A station as GTI knows it, for example "Hauptbahnhof Süd" with the id "Master:10950". The id is what
 * departureList needs; the coordinate and the distance come from the checkName search around a map stop.
 */
public final class GtiStation
{
  /** Distance value used when GTI does not report one. */
  public static final int UNKNOWN_DISTANCE = Integer.MAX_VALUE;

  @NonNull
  private final String mId;
  @NonNull
  private final String mName;
  @Nullable
  private final String mCity;
  @Nullable
  private final String mCombinedName;
  private final double mLat;
  private final double mLon;
  private final int mDistanceMeters;

  public GtiStation(@NonNull String id, @NonNull String name, @Nullable String city, @Nullable String combinedName,
                    double lat, double lon, int distanceMeters)
  {
    mId = id;
    mName = name;
    mCity = city;
    mCombinedName = combinedName;
    mLat = lat;
    mLon = lon;
    mDistanceMeters = distanceMeters;
  }

  /**
   * Reads one entry of the "results" array of a checkName response.
   *
   * @return the station, or null if the entry is not a station or has no id.
   */
  @Nullable
  static GtiStation fromJson(@NonNull JSONObject json)
  {
    final String type = GtiClient.optString(json, "type");
    final String id = GtiClient.optString(json, "id");
    final String name = GtiClient.optString(json, "name");
    if (!"STATION".equals(type) || id == null || name == null)
      return null;

    double lat = Double.NaN;
    double lon = Double.NaN;
    final JSONObject coordinate = json.optJSONObject("coordinate");
    if (coordinate != null)
    {
      // GTI puts the longitude in x and the latitude in y.
      lon = coordinate.optDouble("x", Double.NaN);
      lat = coordinate.optDouble("y", Double.NaN);
    }
    final int distance = json.isNull("distance") ? UNKNOWN_DISTANCE : json.optInt("distance", UNKNOWN_DISTANCE);
    return new GtiStation(id, name, GtiClient.optString(json, "city"), GtiClient.optString(json, "combinedName"),
                          lat, lon, distance);
  }

  /** Builds the SDName object that departureList expects for this station. */
  @NonNull
  JSONObject toSdName() throws JSONException
  {
    final JSONObject sdName = new JSONObject();
    sdName.put("name", mName);
    if (mCity != null)
      sdName.put("city", mCity);
    if (mCombinedName != null)
      sdName.put("combinedName", mCombinedName);
    sdName.put("id", mId);
    sdName.put("type", "STATION");
    if (!Double.isNaN(mLat) && !Double.isNaN(mLon))
    {
      final JSONObject coordinate = new JSONObject();
      coordinate.put("x", mLon);
      coordinate.put("y", mLat);
      coordinate.put("type", "EPSG_4326");
      sdName.put("coordinate", coordinate);
    }
    return sdName;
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

  double getLat()
  {
    return mLat;
  }

  double getLon()
  {
    return mLon;
  }

  public int getDistanceMeters()
  {
    return mDistanceMeters;
  }
}
