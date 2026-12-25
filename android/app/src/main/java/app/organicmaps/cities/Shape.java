package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Reads the way of a ride from the usual formats, as the latitude and longitude of each point in turn. */
public final class Shape
{
  private static final String[] CONTAINERS = {"features", "geometries", "coordinates"};

  private Shape() {}

  /**
   * Reads GeoJSON of any kind: a LineString, some of them in a row, or a FeatureCollection with the points.
   *
   * @return the points, or null if there are none.
   */
  @Nullable
  public static double[] ofGeoJson(@Nullable JSONObject geoJson)
  {
    final List<double[]> points = new ArrayList<>();
    addObject(geoJson, points);
    return points.isEmpty() ? null : toArray(points);
  }

  private static void addObject(@Nullable JSONObject json, @NonNull List<double[]> points)
  {
    if (json == null)
      return;
    addObject(json.optJSONObject("geometry"), points);
    for (String key : CONTAINERS)
      addArray(json.optJSONArray(key), points);
  }

  private static void addArray(@Nullable JSONArray array, @NonNull List<double[]> points)
  {
    if (array == null)
      return;
    // GeoJSON has the longitude first.
    if (array.length() >= 2 && array.opt(0) instanceof Number && array.opt(1) instanceof Number)
    {
      points.add(new double[] {array.optDouble(1), array.optDouble(0)});
      return;
    }
    for (int i = 0; i < array.length(); i++)
    {
      addArray(array.optJSONArray(i), points);
      addObject(array.optJSONObject(i), points);
    }
  }

  /**
   * Reads a polyline in Google's encoding.
   *
   * @param precision the number of decimal places of its coordinates, which is 5 for most and 6 for some.
   */
  @NonNull
  public static double[] ofPolyline(@NonNull String encoded, int precision)
  {
    final double factor = Math.pow(10, precision);
    final List<double[]> points = new ArrayList<>();
    final int[] cursor = {0};
    long lat = 0;
    long lon = 0;
    while (cursor[0] < encoded.length())
    {
      final Long dLat = nextValue(encoded, cursor);
      final Long dLon = dLat == null ? null : nextValue(encoded, cursor);
      if (dLon == null)
        break;
      lat += dLat;
      lon += dLon;
      points.add(new double[] {lat / factor, lon / factor});
    }
    return toArray(points);
  }

  /** The next signed number of an encoded polyline, or null where the text breaks off. */
  @Nullable
  private static Long nextValue(@NonNull String encoded, @NonNull int[] cursor)
  {
    long result = 0;
    int shift = 0;
    int chunk;
    do
    {
      if (cursor[0] >= encoded.length() || shift > 60)
        return null;
      chunk = encoded.charAt(cursor[0]++) - 63;
      result |= (long) (chunk & 0x1f) << shift;
      shift += 5;
    }
    while (chunk >= 0x20);
    return (result & 1) != 0 ? ~(result >> 1) : (result >> 1);
  }

  @NonNull
  private static double[] toArray(@NonNull List<double[]> points)
  {
    final double[] shape = new double[points.size() * 2];
    for (int i = 0; i < points.size(); i++)
    {
      shape[2 * i] = points.get(i)[0];
      shape[2 * i + 1] = points.get(i)[1];
    }
    return shape;
  }
}
