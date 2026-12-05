package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A start or destination for GTI's route search, in the form of GTI's SDName: a station, an address or a bare
 * coordinate. Places that checkName found are passed back to GTI as it described them.
 */
public final class GtiPlace
{
  /** The fields of an SDName. checkName adds others, such as the distance, which getRoute does not expect. */
  private static final String[] SD_NAME_FIELDS = {"name", "city", "combinedName", "id", "globalId", "provider", "type",
                                                  "coordinate", "layer", "address"};

  @NonNull
  private final JSONObject mSdName;

  private GtiPlace(@NonNull JSONObject sdName)
  {
    mSdName = sdName;
  }

  /**
   * Reads one entry of the "results" array of a checkName response, whatever kind of place it is.
   *
   * @return the place, or null if the entry has no type.
   */
  @Nullable
  static GtiPlace fromJson(@NonNull JSONObject json)
  {
    if (GtiClient.optString(json, "type") == null)
      return null;
    final JSONObject sdName = new JSONObject();
    try
    {
      for (String field : SD_NAME_FIELDS)
      {
        if (!json.isNull(field))
          sdName.put(field, json.opt(field));
      }
    }
    catch (JSONException e)
    {
      return null;
    }
    return new GtiPlace(sdName);
  }

  @NonNull
  static GtiPlace fromStation(@NonNull GtiStation station) throws JSONException
  {
    return new GtiPlace(station.toSdName());
  }

  /** A bare coordinate, for a point where GTI knows no address. */
  @NonNull
  static GtiPlace atCoordinate(double lat, double lon) throws JSONException
  {
    final JSONObject sdName = new JSONObject();
    sdName.put("type", "COORDINATE");
    sdName.put("coordinate", GtiClient.coordinate(lat, lon));
    return new GtiPlace(sdName);
  }

  @NonNull
  JSONObject toSdName()
  {
    return mSdName;
  }
}
