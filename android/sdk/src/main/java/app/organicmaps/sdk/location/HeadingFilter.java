package app.organicmaps.sdk.location;

import android.view.Surface;
import androidx.annotation.NonNull;

/**
 * Works out which way the phone faces from the gyroscope and the magnetic field.
 *
 * <p>The gyroscope follows every turn at once, but it doesn't know where north is, and its idea of the directions
 * drifts by some degrees a minute. The magnetometer knows north, but steel and currents nearby pull it away. So the
 * direction comes from the gyroscope, and the field only tells how far the gyroscope's directions are turned against
 * north. That is averaged over some time. A sample counts less the less the field looks like the earth's field at this
 * place in its strength and its dip, and the further it is from what a good field said before.
 *
 * <p>Orientations come as Android's rotation vectors. They turn the phone's axes into the world's: east, north and up.
 * For the game rotation vector, the first two are turned by an unknown angle. Angles are in radians and grow clockwise,
 * and times are in nanoseconds.
 */
final class HeadingFilter
{
  /** Samples of the field count for about this long. */
  private static final double MEMORY_S = 20;
  /** With this much good field behind it, the average begins to doubt samples that are far from it. */
  private static final double CONFIDENT_S = 5;
  /** How far the field may be from the earth's own in strength, as a share, and in dip, to count for a third. */
  private static final double STRENGTH_TOLERANCE = 0.2;
  private static final double DIP_TOLERANCE = Math.toRadians(8);
  /** A sample this far from a confident average counts half. */
  private static final double DOUBTFUL = Math.toRadians(12);
  /** At this many radians a second, the two sensors no longer belong to the same moment, and a sample counts half. */
  private static final double FAST_TURN = Math.toRadians(60);
  /** Turning the phone this far within a few seconds calibrates the magnetometer, so the average starts over. */
  private static final double CALIBRATION_TURN = Math.toRadians(720);
  private static final double CALIBRATION_WINDOW_S = 6;
  /** What is left of the average then, in seconds of good field. */
  private static final double RESTART_S = 0.5;
  /** Even a field that is far off counts a little. Where there is no better one for minutes, it is all there is. */
  private static final double MIN_QUALITY = 0.002;
  /** The earth's field is between these strengths in microtesla, wherever the phone may be. */
  private static final double MIN_STRENGTH = 22;
  private static final double MAX_STRENGTH = 67;
  /** The sine of the tilt where the back of the phone begins to tell the direction, and where the top edge stops. */
  private static final double TILT_FROM = 0.6;
  private static final double TILT_TO = 0.9;
  private static final double MAX_STEP_S = 0.5;

  private double mDeclination;
  private double mDip = Double.NaN;
  private double mStrength = Double.NaN;
  private int mScreenRotation = Surface.ROTATION_0;

  /** The last orientation as a quaternion and as a matrix, row by row. */
  private final double[] mOrientation = new double[4];
  private final double[] mMatrix = new double[9];
  private boolean mHasOrientation;
  private long mOrientationTime;
  private double mTurnRate;
  private double mTurned;

  /** Where the gyroscope's directions have magnetic north, and how many seconds of good field say so. */
  private double mNorth;
  private double mWeight;
  private long mFieldTime;
  private double mHeading = Double.NaN;

  /** Forgets the sensors. The gyroscope's directions begin anew each time it is switched on. */
  void reset()
  {
    mHasOrientation = false;
    mTurnRate = 0;
    mTurned = 0;
    mWeight = 0;
    mHeading = Double.NaN;
  }

  /**
   * Sets what the earth's field is like at this place.
   *
   * @param declination how far magnetic north lies east of true north.
   * @param dip how steeply the field points into the ground.
   * @param strength the strength in microtesla.
   */
  void setEarthField(double declination, double dip, double strength)
  {
    mDeclination = declination;
    mDip = dip;
    mStrength = strength;
  }

  /** Sets how the screen is turned in the phone, as one of the constants of {@link Surface}. */
  void setScreenRotation(int rotation)
  {
    mScreenRotation = rotation;
  }

  /**
   * Takes a game rotation vector.
   *
   * @return the direction from true north, or NaN before the first sample of the field.
   */
  double onGyroscope(@NonNull float[] rotationVector, long time)
  {
    final double x = mOrientation[0];
    final double y = mOrientation[1];
    final double z = mOrientation[2];
    final double w = mOrientation[3];
    readOrientation(rotationVector);
    final double seconds = (time - mOrientationTime) / 1e9;
    if (mHasOrientation && seconds > 0)
    {
      final double dot = x * mOrientation[0] + y * mOrientation[1] + z * mOrientation[2] + w * mOrientation[3];
      final double turn = 2 * Math.acos(Math.min(1, Math.abs(dot)));
      mTurnRate += Math.min(1, seconds / 0.1) * (turn / seconds - mTurnRate);
      mTurned = mTurned * Math.exp(-seconds / CALIBRATION_WINDOW_S) + turn;
      if (mTurned > CALIBRATION_TURN)
        mWeight = Math.min(mWeight, RESTART_S);
    }
    mHasOrientation = true;
    mOrientationTime = time;
    if (mWeight > 0)
      mHeading = facing(mNorth);
    return mHeading;
  }

  /**
   * Takes a rotation vector that knows magnetic north by itself, for phones without a gyroscope.
   *
   * @return the direction from true north.
   */
  double onCompass(@NonNull float[] rotationVector)
  {
    readOrientation(rotationVector);
    mHeading = facing(0);
    return mHeading;
  }

  /**
   * Takes a sample of the magnetic field in microtesla along the phone's axes.
   *
   * @param isCalibrated whether the sensor trusts its own calibration.
   */
  void onField(@NonNull float[] field, boolean isCalibrated, long time)
  {
    if (!mHasOrientation)
      return;
    final double east = mMatrix[0] * field[0] + mMatrix[1] * field[1] + mMatrix[2] * field[2];
    final double north = mMatrix[3] * field[0] + mMatrix[4] * field[1] + mMatrix[5] * field[2];
    final double up = mMatrix[6] * field[0] + mMatrix[7] * field[1] + mMatrix[8] * field[2];
    final double level = Math.hypot(east, north);
    if (!(level > 1))
      return;
    final double seconds = Math.max(0.001, Math.min(MAX_STEP_S, (time - mFieldTime) / 1e9));
    mFieldTime = time;

    double quality = Math.max(MIN_QUALITY, quality(Math.hypot(level, up), Math.atan2(-up, level)));
    if (!isCalibrated)
      quality *= 0.1;
    quality /= 1 + square(mTurnRate / FAST_TURN);
    final double off = wrap(Math.atan2(east, north) - mNorth);
    final double confidence = mWeight / (mWeight + CONFIDENT_S);
    quality *= 1 - confidence + confidence / (1 + square(off / DOUBTFUL));

    mWeight = mWeight * Math.exp(-seconds / MEMORY_S) + quality * seconds;
    mNorth = wrap(mNorth + quality * seconds / mWeight * off);
  }

  /** How much a field looks like the earth's own, from 0 to 1. */
  private double quality(double strength, double dip)
  {
    if (Double.isNaN(mStrength))
      return strength >= MIN_STRENGTH && strength <= MAX_STRENGTH ? 1 : 0;
    return Math.exp(-square((strength / mStrength - 1) / STRENGTH_TOLERANCE) - square((dip - mDip) / DIP_TOLERANCE));
  }

  /**
   * The direction in which the user holds the phone. That is where the top of the screen points while the phone lies
   * flat, and where its back points while it stands upright. In between, both count.
   *
   * @param north where the last orientation has magnetic north.
   */
  private double facing(double north)
  {
    final int axis = mScreenRotation == Surface.ROTATION_0 || mScreenRotation == Surface.ROTATION_180 ? 1 : 0;
    final int sign = mScreenRotation == Surface.ROTATION_0 || mScreenRotation == Surface.ROTATION_90 ? 1 : -1;
    final double topEast = sign * mMatrix[axis];
    final double topNorth = sign * mMatrix[3 + axis];
    final double topUp = sign * mMatrix[6 + axis];
    final double backEast = -mMatrix[2];
    final double backNorth = -mMatrix[5];

    final double t = Math.max(0, Math.min(1, (topUp - TILT_FROM) / (TILT_TO - TILT_FROM)));
    final double byBack = t * t * (3 - 2 * t);
    final double top = (1 - byBack) / Math.max(1e-9, Math.hypot(topEast, topNorth));
    final double back = byBack / Math.max(1e-9, Math.hypot(backEast, backNorth));
    final double facingEast = top * topEast + back * backEast;
    final double facingNorth = top * topNorth + back * backNorth;
    // Leaning back over the head, the two point in opposite directions, and the last one stays.
    if (Math.hypot(facingEast, facingNorth) < 0.3 && !Double.isNaN(mHeading))
      return mHeading;
    final double heading = wrap(Math.atan2(facingEast, facingNorth) - north + mDeclination);
    return heading < 0 ? heading + 2 * Math.PI : heading;
  }

  private void readOrientation(@NonNull float[] rotationVector)
  {
    final double x = rotationVector[0];
    final double y = rotationVector[1];
    final double z = rotationVector[2];
    // Older sensors leave out the fourth part, which follows from the others.
    final double w = rotationVector.length > 3 ? rotationVector[3]
                                               : Math.sqrt(Math.max(0, 1 - x * x - y * y - z * z));
    mOrientation[0] = x;
    mOrientation[1] = y;
    mOrientation[2] = z;
    mOrientation[3] = w;
    mMatrix[0] = 1 - 2 * (y * y + z * z);
    mMatrix[1] = 2 * (x * y - z * w);
    mMatrix[2] = 2 * (x * z + y * w);
    mMatrix[3] = 2 * (x * y + z * w);
    mMatrix[4] = 1 - 2 * (x * x + z * z);
    mMatrix[5] = 2 * (y * z - x * w);
    mMatrix[6] = 2 * (x * z - y * w);
    mMatrix[7] = 2 * (y * z + x * w);
    mMatrix[8] = 1 - 2 * (x * x + y * y);
  }

  private static double square(double value)
  {
    return value * value;
  }

  /** The same angle between -180 and 180 degrees. */
  private static double wrap(double angle)
  {
    return Math.IEEEremainder(angle, 2 * Math.PI);
  }
}
