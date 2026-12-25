package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.hvv.HvvRoads;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lays the lines of buses on the streets of the downloaded maps, on the side that the buses drive on. */
@WorkerThread
final class HvvTracks
{
  private static final String TAG = HvvTracks.class.getSimpleName();
  /** Coaches across the country run on motorways, where nobody looks for the side. */
  private static final double MAX_LENGTH_M = 60_000;
  private static final int CACHE_SIZE = 100;

  /** The lines on the streets by those that the sources gave. Every search finds the same ones again. */
  private static final Map<Line, double[]> sCache = new LinkedHashMap<Line, double[]>(CACHE_SIZE, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<Line, double[]> eldest)
    {
      return size() > CACHE_SIZE;
    }
  };

  private static final class Line
  {
    @NonNull
    private final double[] mLatLons;

    Line(@NonNull double[] latLons)
    {
      mLatLons = latLons;
    }

    @Override
    public boolean equals(Object other)
    {
      return other instanceof Line && Arrays.equals(mLatLons, ((Line) other).mLatLons);
    }

    @Override
    public int hashCode()
    {
      return Arrays.hashCode(mLatLons);
    }
  }

  private HvvTracks() {}

  @NonNull
  static List<GtiRoute> onStreets(@NonNull List<GtiRoute> routes)
  {
    final List<GtiRoute> result = new ArrayList<>();
    for (GtiRoute route : routes)
    {
      final List<GtiLeg> legs = new ArrayList<>();
      for (GtiLeg leg : route.getLegs())
        legs.add(onStreets(leg));
      result.add(route.withLegs(legs));
    }
    return result;
  }

  @NonNull
  static GtiLeg onStreets(@NonNull GtiLeg leg)
  {
    final double[] line = leg.getPath();
    final int stops = leg.getStops() == null ? 0 : leg.getStops().size();
    // Without a course, some sources join the stops by straight lines, and following a ride has to know these again.
    if (!leg.isRide() || !"BUS".equals(leg.getType()) || line.length / 2 <= stops + 2)
      return leg;
    final double[] onStreets = onStreets(line);
    return onStreets == line ? leg : leg.withPath(onStreets);
  }

  @NonNull
  private static double[] onStreets(@NonNull double[] line)
  {
    final Line key = new Line(line);
    synchronized (sCache)
    {
      final double[] known = sCache.get(key);
      if (known != null)
        return known;
    }
    if (new HvvGeo.Path(line).length() > MAX_LENGTH_M)
      return line;
    final double[] onStreets;
    try
    {
      final double[] roads = HvvRoads.nativeFind(line, HvvStreets.RADIUS_M);
      // A map that is missing now may be there the next time.
      if (roads == null || roads.length == 0)
        return line;
      onStreets = new HvvStreets(roads, line[0], line[1]).follow(line);
    }
    catch (RuntimeException e)
    {
      // The line does without the streets too.
      Logger.e(TAG, "Could not lay a line on the streets", e);
      return line;
    }
    synchronized (sCache)
    {
      sCache.put(key, onStreets);
    }
    return onStreets;
  }
}
