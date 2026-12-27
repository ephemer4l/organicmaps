package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import java.util.Arrays;

/**
 * The stops of a timetable, sorted into cells by where they lie. That way, the stops around another one that the
 * timetable has no footpath to are found without measuring the distance to all of them.
 */
final class StopGrid
{
  /** Some stops, and how far away each of them is in a straight line, in meters. */
  static final class Around
  {
    @NonNull
    final int[] mStops;
    @NonNull
    final float[] mMeters;

    Around(@NonNull int[] stops, @NonNull float[] meters)
    {
      mStops = stops;
      mMeters = meters;
    }
  }

  private static final double M_PER_DEGREE = 111_320;

  @NonNull
  private final OfflineTimetable mTable;
  private final float mNear;
  private final float mReach;
  // Where each stop lies, in meters east and north of the corner of the grid.
  private final float[] mX;
  private final float[] mY;
  private final int mColumns;
  private final int mRows;
  private final int[] mCellStart;
  private final int[] mCellStops;
  /** What was found around each stop so far. Several threads may fill it, and they all find the same. */
  private final Around[] mAround;

  /**
   * @param near how far away the stops around another one are at least, in meters.
   * @param reach how far away they are at most.
   */
  StopGrid(@NonNull OfflineTimetable table, double near, double reach)
  {
    final int count = table.stopCount();
    mTable = table;
    mNear = (float) near;
    mReach = (float) reach;
    mX = new float[count];
    mY = new float[count];
    mAround = new Around[count];
    double south = Double.POSITIVE_INFINITY;
    double north = Double.NEGATIVE_INFINITY;
    double west = Double.POSITIVE_INFINITY;
    for (int s = 0; s < count; s++)
    {
      south = Math.min(south, table.stopLat(s));
      north = Math.max(north, table.stopLat(s));
      west = Math.min(west, table.stopLon(s));
    }
    // The area is small enough for one scale of longitudes.
    final double perLon = M_PER_DEGREE * Math.cos(Math.toRadians(count == 0 ? 0 : (south + north) / 2));
    float width = 0;
    float height = 0;
    for (int s = 0; s < count; s++)
    {
      mX[s] = (float) ((table.stopLon(s) - west) * perLon);
      mY[s] = (float) ((table.stopLat(s) - south) * M_PER_DEGREE);
      width = Math.max(width, mX[s]);
      height = Math.max(height, mY[s]);
    }
    mColumns = (int) (width / mReach) + 1;
    mRows = (int) (height / mReach) + 1;
    mCellStart = new int[mColumns * mRows + 1];
    for (int s = 0; s < count; s++)
      mCellStart[cellOf(s) + 1]++;
    for (int c = 0; c < mColumns * mRows; c++)
      mCellStart[c + 1] += mCellStart[c];
    final int[] fill = Arrays.copyOf(mCellStart, mColumns * mRows);
    mCellStops = new int[count];
    for (int s = 0; s < count; s++)
      mCellStops[fill[cellOf(s)]++] = s;
  }

  private int cellOf(int stop)
  {
    return (int) (mY[stop] / mReach) * mColumns + (int) (mX[stop] / mReach);
  }

  /** The stops around a stop that belong to other stations and have no footpath from it. */
  @NonNull
  Around around(int stop)
  {
    Around around = mAround[stop];
    if (around == null)
    {
      around = measure(stop);
      mAround[stop] = around;
    }
    return around;
  }

  @NonNull
  private Around measure(int stop)
  {
    final int column = (int) (mX[stop] / mReach);
    final int row = (int) (mY[stop] / mReach);
    int[] stops = new int[64];
    float[] meters = new float[64];
    int count = 0;
    for (int r = Math.max(0, row - 1); r <= Math.min(mRows - 1, row + 1); r++)
    {
      for (int c = Math.max(0, column - 1); c <= Math.min(mColumns - 1, column + 1); c++)
      {
        for (int i = mCellStart[r * mColumns + c]; i < mCellStart[r * mColumns + c + 1]; i++)
        {
          final int other = mCellStops[i];
          final float x = mX[other] - mX[stop];
          final float y = mY[other] - mY[stop];
          final float square = x * x + y * y;
          if (square > mReach * mReach || square < mNear * mNear || isLinked(stop, other))
            continue;
          if (count == stops.length)
          {
            stops = Arrays.copyOf(stops, 2 * count);
            meters = Arrays.copyOf(meters, 2 * count);
          }
          stops[count] = other;
          meters[count++] = (float) Math.sqrt(square);
        }
      }
    }
    return new Around(Arrays.copyOf(stops, count), Arrays.copyOf(meters, count));
  }

  /** Whether the timetable knows how long it takes from one stop to the other, or that there is no way. */
  private boolean isLinked(int stop, int other)
  {
    if (mTable.mStopStation[stop] == mTable.mStopStation[other])
      return true;
    for (int f = mTable.mFootStart[stop]; f < mTable.mFootStart[stop + 1]; f++)
    {
      if (mTable.mFootTo[f] == other)
        return true;
    }
    return false;
  }
}
