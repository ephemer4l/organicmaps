package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The traffic lights of Hamburg that bicycles go by. The city describes each way across a junction by three lines: the
 * lane up to the light, the way across, and the lane after it.
 */
final class LightList
{
  /** A light for one way across a junction. */
  static final class Light
  {
    /** The numbers of the streams that tell its changes and the beginnings of its cycles. The second one can be 0. */
    final int mChanges;
    final int mCycles;
    /** Latitude and longitude of a place before it, of where people wait, and of where they get to. */
    @NonNull
    final double[] mFrom;
    @NonNull
    final double[] mStop;
    @NonNull
    final double[] mTo;

    Light(int changes, int cycles, @NonNull double[] from, @NonNull double[] stop, @NonNull double[] to)
    {
      mChanges = changes;
      mCycles = cycles;
      mFrom = from;
      mStop = stop;
      mTo = to;
    }
  }

  /** A light on a way. */
  static final class OnWay
  {
    @NonNull
    final Light mLight;
    /** How far along the way people wait in front of it, in meters. */
    final double mAlong;

    private OnWay(@NonNull Light light, double along)
    {
      mLight = light;
      mAlong = along;
    }
  }

  private static final int VERSION = 1;
  private static final int MAX_LIGHTS = 50_000;
  private static final double M_PER_DEGREE = 111_320;
  /** The lane is looked at from this far before the light. */
  private static final double BEFORE_M = 15;
  /** The way has to come this close to where people wait, and to where they get to. */
  private static final double STOP_ASIDE_M = 12;
  private static final double TO_ASIDE_M = 14;
  /** It has to lead across the junction in about the same direction, and over about the same distance. */
  private static final double SAME_COS = 0.75;
  private static final double MIN_PART = 0.6;
  private static final double MAX_PART = 1.6;
  private static final double SPARE_M = 12;
  /** Lights this close to each other along the way are the same one for different lanes. */
  private static final double SAME_LIGHT_M = 12;

  @NonNull
  private final List<Light> mLights;

  LightList(@NonNull List<Light> lights)
  {
    mLights = lights;
  }

  int size()
  {
    return mLights.size();
  }

  /**
   * Reads one page of the city's answer.
   *
   * @return the address of the next page, or null if this was the last one.
   */
  @Nullable
  static String addPage(@NonNull JSONObject page, @NonNull List<Light> lights) throws JSONException
  {
    final JSONArray things = page.getJSONArray("value");
    for (int i = 0; i < things.length(); i++)
    {
      final Light light = parse(things.getJSONObject(i));
      if (light != null)
        lights.add(light);
    }
    final String next = page.optString("@iot.nextLink");
    return next.isEmpty() ? null : next;
  }

  /** Reads what is known about a light, or returns null if that isn't enough. */
  @Nullable
  private static Light parse(@NonNull JSONObject thing) throws JSONException
  {
    int changes = 0;
    int cycles = 0;
    final JSONArray streams = thing.getJSONArray("Datastreams");
    for (int i = 0; i < streams.length(); i++)
    {
      final JSONObject stream = streams.getJSONObject(i);
      final String layer = stream.getJSONObject("properties").optString("layerName");
      if (layer.equals("primary_signal"))
        changes = stream.getInt("@iot.id");
      else if (layer.equals("cycle_second"))
        cycles = stream.getInt("@iot.id");
    }
    final JSONArray places = thing.getJSONArray("Locations");
    if (changes == 0 || places.length() == 0)
      return null;
    final JSONObject location = places.getJSONObject(0).getJSONObject("location");
    final JSONObject geometry = location.has("geometry") ? location.getJSONObject("geometry") : location;
    final JSONArray lines = geometry.optJSONArray("coordinates");
    if (lines == null || lines.length() != 3 || !geometry.optString("type").equals("MultiLineString"))
      return null;
    double[] before = readLine(lines.getJSONArray(0));
    double[] after = readLine(lines.getJSONArray(2));
    if (before.length < 4 || after.length < 4)
      return null;
    // Lanes are drawn from the junction on. This doesn't rely on it.
    final double[] first = {before[0], before[1]};
    final double[] last = {before[before.length - 2], before[before.length - 1]};
    if (distanceTo(after, first) < distanceTo(after, last))
      before = reversed(before);
    final double[] stop = {before[before.length - 2], before[before.length - 1]};
    if (distance(stop, after[0], after[1]) > distance(stop, after[after.length - 2], after[after.length - 1]))
      after = reversed(after);
    final HvvGeo.Path lane = new HvvGeo.Path(before);
    return new Light(changes, cycles, lane.pointAt(Math.max(0, lane.length() - BEFORE_M)), stop,
                     new double[] {after[0], after[1]});
  }

  /** The latitude and longitude pairs of a line whose points have their longitude first. */
  @NonNull
  private static double[] readLine(@NonNull JSONArray points) throws JSONException
  {
    final double[] line = new double[2 * points.length()];
    for (int i = 0; i < points.length(); i++)
    {
      line[2 * i] = points.getJSONArray(i).getDouble(1);
      line[2 * i + 1] = points.getJSONArray(i).getDouble(0);
    }
    return line;
  }

  @NonNull
  private static double[] reversed(@NonNull double[] line)
  {
    final double[] result = new double[line.length];
    for (int i = 0; i + 1 < line.length; i += 2)
    {
      result[line.length - 2 - i] = line[i];
      result[line.length - 1 - i] = line[i + 1];
    }
    return result;
  }

  private static double distance(@NonNull double[] point, double lat, double lon)
  {
    return HvvDepartures.distanceMeters(point[0], point[1], lat, lon);
  }

  private static double distanceTo(@NonNull double[] line, @NonNull double[] point)
  {
    return Math.min(distance(point, line[0], line[1]), distance(point, line[line.length - 2], line[line.length - 1]));
  }

  /** Finds the lights on a way in the order in which the user gets to them. */
  @NonNull
  List<OnWay> findOn(@NonNull double[] way)
  {
    if (way.length < 4)
      return Collections.emptyList();
    double minLat = Double.MAX_VALUE;
    double minLon = Double.MAX_VALUE;
    double maxLat = -Double.MAX_VALUE;
    double maxLon = -Double.MAX_VALUE;
    for (int i = 0; i + 1 < way.length; i += 2)
    {
      minLat = Math.min(minLat, way[i]);
      maxLat = Math.max(maxLat, way[i]);
      minLon = Math.min(minLon, way[i + 1]);
      maxLon = Math.max(maxLon, way[i + 1]);
    }
    final double spare = 2 * STOP_ASIDE_M / M_PER_DEGREE;
    final HvvGeo.Path path = new HvvGeo.Path(way);
    final List<OnWay> found = new ArrayList<>();
    final List<Double> ranks = new ArrayList<>();
    for (Light light : mLights)
    {
      final double[] stop = light.mStop;
      if (stop[0] < minLat - spare || stop[0] > maxLat + spare || stop[1] < minLon - spare || stop[1] > maxLon + spare)
        continue;
      // A way can come past a junction twice.
      double from = 0;
      while (from < path.length())
      {
        final HvvGeo.Projection at = nextPass(path, stop, from);
        if (at == null)
          break;
        from = at.mAlong + 2 * STOP_ASIDE_M;
        final double aside = getAsideAfter(path, light, at);
        if (Double.isNaN(aside))
          continue;
        found.add(new OnWay(light, at.mAlong));
        ranks.add(at.mDistance + aside);
      }
    }
    return withoutOtherLanes(found, ranks);
  }

  /** The next place where a path passes a point, from some way along it on, or null. */
  @Nullable
  private static HvvGeo.Projection nextPass(@NonNull HvvGeo.Path path, @NonNull double[] point, double from)
  {
    final double step = 40;
    for (double along = from; along < path.length(); along += step)
    {
      final HvvGeo.Projection at = path.project(point[0], point[1], along, along + step);
      if (at.mDistance > STOP_ASIDE_M)
        continue;
      // It may come even closer a bit further on.
      final HvvGeo.Projection next = path.project(point[0], point[1], at.mAlong, at.mAlong + step);
      return next.mDistance < at.mDistance ? next : at;
    }
    return null;
  }

  /** How far a path that passes a light is from where that light's way leads, or NaN if it leads somewhere else. */
  private static double getAsideAfter(@NonNull HvvGeo.Path path, @NonNull Light light, @NonNull HvvGeo.Projection at)
  {
    final double[] before = path.pointAt(Math.max(0, at.mAlong - BEFORE_M));
    final double[] stop = path.pointAt(at.mAlong);
    if (at.mAlong > 5 && getCos(before, stop, light.mFrom, light.mStop) < SAME_COS)
      return Double.NaN;
    final double across = distance(light.mStop, light.mTo[0], light.mTo[1]);
    final HvvGeo.Projection to = path.project(light.mTo[0], light.mTo[1], at.mAlong + MIN_PART * across,
                                              at.mAlong + MAX_PART * across + SPARE_M);
    if (to.mDistance > TO_ASIDE_M || getCos(stop, path.pointAt(to.mAlong), light.mStop, light.mTo) < SAME_COS)
      return Double.NaN;
    return to.mDistance;
  }

  /** The cosine of the angle between the directions from a to b and from c to d. */
  private static double getCos(@NonNull double[] a, @NonNull double[] b, @NonNull double[] c, @NonNull double[] d)
  {
    final double cos = Math.cos(Math.toRadians(a[0]));
    final double x1 = (b[1] - a[1]) * cos;
    final double y1 = b[0] - a[0];
    final double x2 = (d[1] - c[1]) * cos;
    final double y2 = d[0] - c[0];
    final double length = Math.hypot(x1, y1) * Math.hypot(x2, y2);
    return length == 0 ? 0 : (x1 * x2 + y1 * y2) / length;
  }

  /** Leaves the light of the lane that fits best where there are several next to each other. */
  @NonNull
  private static List<OnWay> withoutOtherLanes(@NonNull List<OnWay> found, @NonNull List<Double> ranks)
  {
    final List<OnWay> result = new ArrayList<>();
    for (int i = 0; i < found.size(); i++)
    {
      boolean isBest = true;
      for (int k = 0; k < found.size() && isBest; k++)
      {
        if (k == i || Math.abs(found.get(k).mAlong - found.get(i).mAlong) > SAME_LIGHT_M)
          continue;
        final int compared = Double.compare(ranks.get(k), ranks.get(i));
        isBest = compared > 0 || (compared == 0 && k > i);
      }
      if (isBest)
        result.add(found.get(i));
    }
    Collections.sort(result, (a, b) -> Double.compare(a.mAlong, b.mAlong));
    return result;
  }

  void write(@NonNull File file) throws IOException
  {
    try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file))))
    {
      out.writeInt(VERSION);
      out.writeInt(mLights.size());
      for (Light light : mLights)
      {
        out.writeInt(light.mChanges);
        out.writeInt(light.mCycles);
        for (double[] place : new double[][] {light.mFrom, light.mStop, light.mTo})
        {
          out.writeDouble(place[0]);
          out.writeDouble(place[1]);
        }
      }
    }
  }

  @NonNull
  static LightList read(@NonNull File file) throws IOException
  {
    try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file))))
    {
      final int version = in.readInt();
      final int size = in.readInt();
      if (version != VERSION || size < 0 || size > MAX_LIGHTS)
        throw new IOException("Another version of the traffic lights: " + version);
      final List<Light> lights = new ArrayList<>(size);
      for (int i = 0; i < size; i++)
      {
        lights.add(new Light(in.readInt(), in.readInt(), new double[] {in.readDouble(), in.readDouble()},
                             new double[] {in.readDouble(), in.readDouble()},
                             new double[] {in.readDouble(), in.readDouble()}));
      }
      return new LightList(lights);
    }
  }
}
