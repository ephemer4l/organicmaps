package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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

  private HvvGeo() {}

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

    /**
     * Finds where a position comes closest to the part of the path from a distance along it on. Following a ride
     * from where it was seen last keeps a line that loops back past itself from jumping back.
     *
     * @return the projection, or null for a path without points.
     */
    Projection project(double lat, double lon, double minAlong)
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
      for (int i = 0; i + 1 < n; i++)
      {
        if (mAlong[i + 1] < from)
          continue;
        final Projection here = onSegment(i, px, py, from);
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
        final Projection here = onSegment(i, px, py, from);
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
     * Where a point of the plane comes closest to one segment, leaving out what lies before a distance along the path.
     */
    @NonNull
    private Projection onSegment(int i, double px, double py, double from)
    {
      final double dx = mX[i + 1] - mX[i];
      final double dy = mY[i + 1] - mY[i];
      final double segment = mAlong[i + 1] - mAlong[i];
      double t = segment == 0 ? 0 : ((px - mX[i]) * dx + (py - mY[i]) * dy) / (segment * segment);
      final double tMin = segment == 0 ? 0 : Math.max(0, (from - mAlong[i]) / segment);
      t = Math.max(tMin, Math.min(1, t));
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
