package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;

/**
 * Distances along a line of latitude and longitude pairs. The line is laid flat on a plane that touches the earth at
 * its first point. Within a city that is exact enough. On a train across the country the distances far from its start
 * come out up to a tenth off, and only distances of a few hundred meters are compared there.
 */
final class HvvGeo
{
  private static final double M_PER_DEGREE = 111_320;
  /** Two points closer than this, in degrees, are the same point. */
  private static final double SAME_POINT_DEG = 1e-6;

  /** A way to a station's point that is shorter than this can't be told from the way to the street. */
  private static final double MIN_WRONG_WAY_M = 5;
  /** The way back from there is no longer than this many times the wrong way. A bus can go around the block, too. */
  private static final double MAX_WAY_BACK = 1.5;
  /**
   * The line passes the stop if it comes this much closer to it than that point is, or closer at all right after it.
   */
  private static final double PASSES_AT = 0.7;
  private static final double PASSES_WITHIN = 0.75;

  private HvvGeo() {}

  /** Whether the line from a to b crosses the one from c to d. Both are given by the latitude and longitude of ends. */
  static boolean cross(double aLat, double aLon, double bLat, double bLon, double cLat, double cLon, double dLat,
                       double dLon)
  {
    final double a = side(cLat, cLon, dLat, dLon, aLat, aLon);
    final double b = side(cLat, cLon, dLat, dLon, bLat, bLon);
    final double c = side(aLat, aLon, bLat, bLon, cLat, cLon);
    final double d = side(aLat, aLon, bLat, bLon, dLat, dLon);
    return a * b < 0 && c * d < 0;
  }

  /** On which side of the line from a to b the point p is. */
  private static double side(double aLat, double aLon, double bLat, double bLon, double pLat, double pLon)
  {
    return (bLon - aLon) * (pLat - aLat) - (bLat - aLat) * (pLon - aLon);
  }

  /** One path followed by another that begins where the first one ends. The shared point comes once. */
  @NonNull
  static double[] join(@NonNull double[] first, @NonNull double[] second)
  {
    final int n = first.length;
    final boolean shared = n >= 2 && second.length >= 2 && Math.abs(first[n - 2] - second[0]) < SAME_POINT_DEG
                        && Math.abs(first[n - 1] - second[1]) < SAME_POINT_DEG;
    final int skip = shared ? 2 : 0;
    final double[] joined = new double[n + second.length - skip];
    System.arraycopy(first, 0, joined, 0, n);
    System.arraycopy(second, skip, joined, n, second.length - skip);
    return joined;
  }

  /**
   * The line of a ride without the wrong ways at its ends. HVV's lines share one point at each station, whatever way
   * they go and wherever their stops lie. So a ride's line begins at its stop, goes to that point and may well pass the
   * stop on its way from there, and the same happens where the ride ends.
   */
  @NonNull
  static double[] withoutWrongWays(@NonNull double[] line)
  {
    final double[] cut = withoutWrongStart(line);
    final double[] backward = reversed(cut);
    final double[] cutBackward = withoutWrongStart(backward);
    return cutBackward == backward ? cut : reversed(cutBackward);
  }

  /** Lets the line go straight to where it passes its first point, if that comes soon. */
  @NonNull
  private static double[] withoutWrongStart(@NonNull double[] line)
  {
    if (line.length < 6)
      return line;
    final Path path = new Path(line);
    final double wrongWay = path.alongAt(1);
    if (wrongWay < MIN_WRONG_WAY_M)
      return line;
    final double wayBack = wrongWay * (1 + MAX_WAY_BACK);
    Projection pass = null;
    int segment = 0;
    for (int i = 1; i + 1 < path.size() && path.alongAt(i) <= wayBack; i++)
    {
      final Projection here = path.onSegment(i, path.mX[0], path.mY[0], 0, wayBack);
      if (pass != null && here.mDistance >= pass.mDistance)
        continue;
      pass = here;
      segment = i;
    }
    // Many lines only lead away from there.
    if (pass == null || pass.mAlong < wrongWay + 1
        || (pass.mDistance > PASSES_AT * wrongWay && pass.mAlong > wrongWay * (1 + PASSES_WITHIN)))
      return line;
    final double[] at = path.pointAt(pass.mAlong);
    final double[] result = new double[line.length - 2 * segment + 2];
    System.arraycopy(line, 0, result, 0, 2);
    System.arraycopy(at, 0, result, 2, 2);
    System.arraycopy(line, 2 * segment + 2, result, 4, line.length - 2 * segment - 2);
    return result;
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

  /** Whether a path leads from one point straight to another. */
  static boolean joins(@NonNull double[] path, @NonNull double[] from, @NonNull double[] to)
  {
    for (int i = 0; i + 3 < path.length; i += 2)
    {
      if (isSamePoint(path, i, from) && isSamePoint(path, i + 2, to))
        return true;
    }
    return false;
  }

  private static boolean isSamePoint(@NonNull double[] path, int at, @NonNull double[] point)
  {
    return Math.abs(path[at] - point[0]) < SAME_POINT_DEG && Math.abs(path[at + 1] - point[1]) < SAME_POINT_DEG;
  }

  /** Where a position comes closest to a path. */
  static final class Projection
  {
    /** How far the position is from the path, in meters. */
    final double mDistance;
    /** How far along the path the closest point lies, in meters from its start. */
    final double mAlong;

    Projection(double distance, double along)
    {
      mDistance = distance;
      mAlong = along;
    }
  }

  /** A path in meters. */
  static final class Path
  {
    private final double mRefLat;
    private final double mRefLon;
    private final double mCos;
    @NonNull
    private final double[] mX;
    @NonNull
    private final double[] mY;
    /** The distance along the path to each of its points. */
    @NonNull
    private final double[] mAlong;
    @NonNull
    private final double[] mLatLons;

    /** @param latLons latitude and longitude pairs; a path without any has no length and projects nothing. */
    Path(@NonNull double[] latLons)
    {
      mLatLons = latLons;
      final int n = latLons.length / 2;
      mRefLat = n > 0 ? latLons[0] : 0;
      mRefLon = n > 0 ? latLons[1] : 0;
      mCos = Math.cos(Math.toRadians(mRefLat));
      mX = new double[n];
      mY = new double[n];
      mAlong = new double[n];
      for (int i = 0; i < n; i++)
      {
        mX[i] = x(latLons[2 * i + 1]);
        mY[i] = y(latLons[2 * i]);
        if (i > 0)
          mAlong[i] = mAlong[i - 1] + Math.hypot(mX[i] - mX[i - 1], mY[i] - mY[i - 1]);
      }
    }

    int size()
    {
      return mX.length;
    }

    double length()
    {
      return mX.length == 0 ? 0 : mAlong[mX.length - 1];
    }

    /** How far along the path one of its points lies. */
    double alongAt(int point)
    {
      return mAlong[point];
    }

    /**
     * Finds where a position comes closest to the part of the path from a distance along it on. Following a ride
     * from where it was seen last keeps a line that loops back past itself from jumping back.
     *
     * @return the projection, or null for a path without points.
     */
    Projection project(double lat, double lon, double minAlong)
    {
      return project(lat, lon, minAlong, Double.MAX_VALUE);
    }

    /** The same for the part of the path between two distances along it. */
    @Nullable
    Projection project(double lat, double lon, double minAlong, double maxAlong)
    {
      final int n = mX.length;
      if (n == 0)
        return null;
      final double px = x(lon);
      final double py = y(lat);
      if (n == 1)
        return new Projection(Math.hypot(px - mX[0], py - mY[0]), 0);

      final double from = Math.max(0, Math.min(minAlong, length()));
      Projection best = null;
      for (int i = 0; i + 1 < n && (best == null || mAlong[i] < maxAlong); i++)
      {
        if (mAlong[i + 1] < from)
          continue;
        final Projection here = onSegment(i, px, py, from, maxAlong);
        if (best == null || here.mDistance < best.mDistance)
          best = here;
      }
      return best;
    }

    /**
     * Finds where the path first comes about as close to a position as it ever does from a distance along it on. A
     * line that passes the same station twice is taken at its first pass, even if the second one comes a bit closer.
     *
     * @param slack how much further from the position than the closest pass the first one may be, in meters.
     * @return the projection, or null for a path without points.
     */
    @Nullable
    Projection projectFirst(double lat, double lon, double minAlong, double slack)
    {
      final Projection closest = project(lat, lon, minAlong);
      if (closest == null || mX.length < 2)
        return closest;
      final double px = x(lon);
      final double py = y(lat);
      final double from = Math.max(0, Math.min(minAlong, length()));
      Projection first = null;
      for (int i = 0; i + 1 < mX.length; i++)
      {
        if (mAlong[i + 1] < from)
          continue;
        final Projection here = onSegment(i, px, py, from, Double.MAX_VALUE);
        if (first == null ? here.mDistance <= closest.mDistance + slack : here.mDistance < first.mDistance)
          first = here;
        // Once the path leads away again, its first pass is over.
        else if (first != null && here.mDistance > first.mDistance + slack)
          break;
      }
      return first == null ? closest : first;
    }

    /** The point a distance along the path as latitude and longitude, or null for a path without points. */
    @Nullable
    double[] pointAt(double along)
    {
      final int n = mX.length;
      if (n == 0)
        return null;
      int i = 0;
      while (i + 2 < n && mAlong[i + 1] < along)
        i++;
      if (n == 1)
        return new double[] {mLatLons[0], mLatLons[1]};
      final double segment = mAlong[i + 1] - mAlong[i];
      final double t = segment == 0 ? 0 : Math.max(0, Math.min(1, (along - mAlong[i]) / segment));
      return new double[] {mLatLons[2 * i] + t * (mLatLons[2 * i + 2] - mLatLons[2 * i]),
                           mLatLons[2 * i + 1] + t * (mLatLons[2 * i + 3] - mLatLons[2 * i + 1])};
    }

    /** The part of the path between two distances along it. */
    @NonNull
    double[] between(double from, double to)
    {
      int first = 0;
      while (first < size() && mAlong[first] <= from)
        first++;
      int end = first;
      while (end < size() && mAlong[end] < to)
        end++;
      final double[] begin = pointAt(from);
      return begin == null ? new double[0]
                           : join(join(begin, Arrays.copyOfRange(mLatLons, 2 * first, 2 * end)), pointAt(to));
    }

    /**
     * The part of the path from its start to the point that comes closest to a position, ending at that point. A
     * path of fewer than two points is returned whole.
     */
    @NonNull
    double[] upTo(double lat, double lon)
    {
      final int n = mX.length;
      if (n < 2)
        return mLatLons.clone();
      final double px = x(lon);
      final double py = y(lat);
      int bestSegment = 0;
      double bestT = 0;
      double bestDistance = Double.MAX_VALUE;
      for (int i = 0; i + 1 < n; i++)
      {
        final double dx = mX[i + 1] - mX[i];
        final double dy = mY[i + 1] - mY[i];
        final double squared = dx * dx + dy * dy;
        final double along = squared == 0 ? 0 : ((px - mX[i]) * dx + (py - mY[i]) * dy) / squared;
        final double t = Math.max(0, Math.min(1, along));
        final double distance = Math.hypot(px - (mX[i] + t * dx), py - (mY[i] + t * dy));
        if (distance < bestDistance)
        {
          bestDistance = distance;
          bestSegment = i;
          bestT = t;
        }
      }
      // The flat plane is a linear map of latitude and longitude, so the point is found the same way in degrees.
      final double[] result = new double[(bestSegment + 2) * 2];
      System.arraycopy(mLatLons, 0, result, 0, (bestSegment + 1) * 2);
      final int a = 2 * bestSegment;
      result[a + 2] = mLatLons[a] + bestT * (mLatLons[a + 2] - mLatLons[a]);
      result[a + 3] = mLatLons[a + 1] + bestT * (mLatLons[a + 3] - mLatLons[a + 1]);
      return result;
    }

    /**
     * Where a point of the plane comes closest to the part of a segment that lies between two distances along the
     * path.
     */
    @NonNull
    private Projection onSegment(int i, double px, double py, double from, double to)
    {
      final double dx = mX[i + 1] - mX[i];
      final double dy = mY[i + 1] - mY[i];
      final double segment = mAlong[i + 1] - mAlong[i];
      double t = segment == 0 ? 0 : ((px - mX[i]) * dx + (py - mY[i]) * dy) / (segment * segment);
      final double tMin = segment == 0 ? 0 : Math.max(0, (from - mAlong[i]) / segment);
      final double tMax = segment == 0 ? 1 : Math.max(tMin, Math.min(1, (to - mAlong[i]) / segment));
      t = Math.max(tMin, Math.min(tMax, t));
      return new Projection(Math.hypot(px - (mX[i] + t * dx), py - (mY[i] + t * dy)), mAlong[i] + t * segment);
    }

    private double x(double lon)
    {
      return (lon - mRefLon) * M_PER_DEGREE * mCos;
    }

    private double y(double lat)
    {
      return (lat - mRefLat) * M_PER_DEGREE;
    }
  }
}
