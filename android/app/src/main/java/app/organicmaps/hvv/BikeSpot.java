package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayDeque;

/**
 * Finds out where the user leaves their bicycle at a station. That is where they stand still for the first time after
 * they have last been riding. From there they walk, and where they wait for the train doesn't matter.
 */
final class BikeSpot
{
  /** Nobody walks as fast as this, in meters per second. */
  static final double RIDING_MPS = 2.8;
  /** Locking a bicycle takes longer than this. */
  private static final long STILL_MS = 15_000;
  /** The positions of somebody who stands still are this close together. */
  private static final double STILL_M = 12;
  private static final float GOOD_ACCURACY_M = 25;
  /** Whoever is further away than this from the station leaves nothing there. */
  private static final double AT_STATION_M = 300;
  /** Without a speed from the phone, it comes from two positions that are this far apart in time. */
  private static final long SPEED_MS = 6_000;

  private final double mStationLat;
  private final double mStationLon;
  /** The latest positions since the user got off, each with its latitude, its longitude and its time. */
  private final ArrayDeque<double[]> mPositions = new ArrayDeque<>();
  private boolean mIsFound;
  @Nullable
  private double[] mSpot;

  BikeSpot(double stationLat, double stationLon)
  {
    mStationLat = stationLat;
    mStationLon = stationLon;
  }

  /** The place where the bicycle is, as latitude and longitude, or null as long as nobody knows. */
  @Nullable
  double[] get()
  {
    return mSpot;
  }

  /**
   * Takes a position.
   *
   * @param speed how fast the user moves in meters per second, or NaN if the phone doesn't tell.
   * @return whether the place is known now, or is another one than thought.
   */
  boolean onLocation(double lat, double lon, float accuracy, double speed, long time)
  {
    if (accuracy > GOOD_ACCURACY_M || HvvDepartures.distanceMeters(lat, lon, mStationLat, mStationLon) > AT_STATION_M)
      return false;
    mPositions.addLast(new double[] {lat, lon, time});
    if (isRiding(speed))
    {
      mPositions.clear();
      mPositions.addLast(new double[] {lat, lon, time});
      mIsFound = false;
      return false;
    }
    if (mIsFound)
      return false;
    while (mPositions.size() > 2 && time - secondOf() >= STILL_MS)
      mPositions.removeFirst();
    final double[] middle = getMiddle();
    if (time - mPositions.getFirst()[2] < STILL_MS || !isStill(middle))
      return false;
    mIsFound = true;
    mSpot = middle;
    return true;
  }

  private boolean isRiding(double speed)
  {
    if (!Double.isNaN(speed))
      return speed > RIDING_MPS;
    final double[] last = mPositions.getLast();
    for (double[] position : mPositions)
    {
      final double seconds = (last[2] - position[2]) / 1000;
      // The first one that isn't older than it has to be.
      if (seconds <= 2 * SPEED_MS / 1000.0 && seconds >= SPEED_MS / 1000.0)
        return HvvDepartures.distanceMeters(position[0], position[1], last[0], last[1]) / seconds > RIDING_MPS;
    }
    return false;
  }

  /** The time of the second position. If it is long enough ago, the first one isn't needed any more. */
  private double secondOf()
  {
    int i = 0;
    for (double[] position : mPositions)
    {
      if (i++ == 1)
        return position[2];
    }
    return Double.MAX_VALUE;
  }

  @NonNull
  private double[] getMiddle()
  {
    double lat = 0;
    double lon = 0;
    for (double[] position : mPositions)
    {
      lat += position[0] / mPositions.size();
      lon += position[1] / mPositions.size();
    }
    return new double[] {lat, lon};
  }

  private boolean isStill(@NonNull double[] middle)
  {
    for (double[] position : mPositions)
    {
      if (HvvDepartures.distanceMeters(position[0], position[1], middle[0], middle[1]) > STILL_M)
        return false;
    }
    return true;
  }
}
