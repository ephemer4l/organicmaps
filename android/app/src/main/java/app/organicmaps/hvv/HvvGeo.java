package app.organicmaps.hvv;

import androidx.annotation.NonNull;

/**
 * Distances along a line of latitude and longitude pairs. A connection stays within a city, so the line is laid flat
 * on a plane that touches the earth at its first point.
 */
final class HvvGeo
{
  private static final double M_PER_DEGREE = 111_320;

  private HvvGeo() {}

  /** Where a position comes closest to a path. */
  static final class Projection
  {
    /** How far the position is from the path, in metres. */
    final double mDistance;
    /** How far along the path the closest point lies, in metres from its start. */
    final double mAlong;

    Projection(double distance, double along)
    {
      mDistance = distance;
      mAlong = along;
    }
  }

  /** A path in metres. */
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

    /** @param latLons latitude and longitude pairs; a path without any has no length and projects nothing. */
    Path(@NonNull double[] latLons)
    {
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
        final double dx = mX[i + 1] - mX[i];
        final double dy = mY[i + 1] - mY[i];
        final double segment = mAlong[i + 1] - mAlong[i];
        double t = segment == 0 ? 0 : ((px - mX[i]) * dx + (py - mY[i]) * dy) / (segment * segment);
        // The part of the first segment that lies before the start is left out.
        final double tMin = segment == 0 ? 0 : Math.max(0, (from - mAlong[i]) / segment);
        t = Math.max(tMin, Math.min(1, t));
        final double distance = Math.hypot(px - (mX[i] + t * dx), py - (mY[i] + t * dy));
        if (best == null || distance < best.mDistance)
          best = new Projection(distance, mAlong[i] + t * segment);
      }
      return best;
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
