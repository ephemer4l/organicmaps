package app.organicmaps.sdk.location;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.view.Surface;
import org.junit.Before;
import org.junit.Test;

public class HeadingFilterTest
{
  // The earth's field in Hamburg.
  private static final double DECLINATION = Math.toRadians(4.34);
  private static final double DIP = Math.toRadians(68.7);
  private static final double STRENGTH = 50.15;
  // How far the gyroscope's directions are turned against the real ones.
  private static final double GYROSCOPE_TURN = Math.toRadians(-130);
  private static final long STEP_NANOS = 60_000_000;

  private HeadingFilter mFilter;
  private long mTime;

  @Before
  public void setUp()
  {
    mFilter = new HeadingFilter();
    mFilter.setEarthField(DECLINATION, DIP, STRENGTH);
    mTime = STEP_NANOS;
  }

  @Test
  public void hasNoDirectionBeforeTheField()
  {
    assertTrue(Double.isNaN(mFilter.onGyroscope(orientation(40, 0, GYROSCOPE_TURN), mTime)));
  }

  @Test
  public void countsFromTrueNorth()
  {
    assertEquals(40, hold(40, 30, 1, 0), 0.1);
    assertEquals(310, hold(310, 0, 1, 0), 0.1);
  }

  @Test
  public void goesByTheBackOfThePhoneWhenItStandsUpright()
  {
    for (int tilt = 0; tilt <= 110; tilt += 10)
      assertEquals("At " + tilt, 200, hold(200, tilt, 1, 0), 0.1);
  }

  @Test
  public void keepsTheDirectionNextToSteel()
  {
    hold(90, 30, 20, 0);
    assertEquals(90, hold(90, 30, 15, 30), 3);
    assertEquals(150, hold(150, 30, 1, 30), 3);
  }

  @Test
  public void takesTheFieldThatThereIsAfterMinutes()
  {
    hold(90, 30, 20, 0);
    final double off = Math.toDegrees(Math.atan2(30, STRENGTH * Math.cos(DIP)));
    assertTrue(Math.abs(hold(90, 30, 600, 30) - 90) > off / 2);
  }

  @Test
  public void findsNorthSoonAfterStartingNextToSteel()
  {
    hold(90, 30, 60, -40);
    assertEquals(90, hold(90, 30, 5, 0), 3);
  }

  @Test
  public void turnsWithTheScreen()
  {
    // With the phone's top edge to the north, its right edge points east.
    final float[] flat = orientation(0, 0, 0);
    mFilter.setEarthField(0, DIP, STRENGTH);
    mFilter.setScreenRotation(Surface.ROTATION_90);
    assertEquals(90, Math.toDegrees(mFilter.onCompass(flat)), 0.1);
    mFilter.setScreenRotation(Surface.ROTATION_180);
    assertEquals(180, Math.toDegrees(mFilter.onCompass(flat)), 0.1);
    mFilter.setScreenRotation(Surface.ROTATION_270);
    assertEquals(270, Math.toDegrees(mFilter.onCompass(flat)), 0.1);
  }

  /**
   * Holds the phone still for some seconds.
   *
   * @param steel what steel nearby adds to the field towards the east, in microtesla.
   * @return the direction at the end, in degrees.
   */
  private double hold(double heading, double tilt, double seconds, double steel)
  {
    final double level = STRENGTH * Math.cos(DIP);
    final double[] field = {level * Math.sin(DECLINATION) + steel, level * Math.cos(DECLINATION),
                            -STRENGTH * Math.sin(DIP)};
    double direction = Double.NaN;
    for (double t = 0; t < seconds; t += STEP_NANOS / 1e9)
    {
      direction = mFilter.onGyroscope(orientation(heading, tilt, GYROSCOPE_TURN), mTime);
      mFilter.onField(alongThePhone(field, heading, tilt), true, mTime);
      mTime += STEP_NANOS;
    }
    return Math.toDegrees(direction);
  }

  /** The rotation vector of a phone whose top edge points towards a direction and up by the tilt, in degrees. */
  private static float[] orientation(double heading, double tilt, double turn)
  {
    final double yaw = (turn - Math.toRadians(heading)) / 2;
    final double pitch = Math.toRadians(tilt) / 2;
    return new float[] {(float) (Math.cos(yaw) * Math.sin(pitch)), (float) (Math.sin(yaw) * Math.sin(pitch)),
                        (float) (Math.sin(yaw) * Math.cos(pitch)), (float) (Math.cos(yaw) * Math.cos(pitch))};
  }

  /** A field given towards the east, the north and up, along the axes of such a phone. */
  private static float[] alongThePhone(double[] field, double heading, double tilt)
  {
    final double h = Math.toRadians(heading);
    final double t = Math.toRadians(tilt);
    final double right = field[0] * Math.cos(h) - field[1] * Math.sin(h);
    final double ahead = field[0] * Math.sin(h) + field[1] * Math.cos(h);
    return new float[] {(float) right, (float) (ahead * Math.cos(t) + field[2] * Math.sin(t)),
                        (float) (field[2] * Math.cos(t) - ahead * Math.sin(t))};
  }
}
