package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.Random;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class HvvBikePaceTest
{
  private final HvvBikePace.Meter mMeter = new HvvBikePace.Meter();
  private long mTime;

  @Test
  public void theFirstRideGoesByTheGuessOfTheApp()
  {
    assertEquals(1, mMeter.getPace(), 0);
  }

  @Test
  public void thePaceComesNearTheRealOneAfterSomeRides()
  {
    for (double real : new double[] {0.8, 1.0, 1.3})
    {
      final HvvBikePace.Meter meter = new HvvBikePace.Meter();
      for (int i = 0; i < 5; i++)
        ride(meter, 1500, real, 0);
      assertEquals(real, meter.getPace(), 0.05);
    }
  }

  @Test
  public void redLightsCountButBreaksDoNot()
  {
    final HvvBikePace.Meter lights = new HvvBikePace.Meter();
    final HvvBikePace.Meter breaks = new HvvBikePace.Meter();
    for (int i = 0; i < 5; i++)
    {
      // Every fifth minute, the user stands for a while.
      ride(lights, 1500, 1.2, 60);
      ride(breaks, 1500, 1.2, 900);
    }
    assertEquals(1500 / (1500 / 1.2 + 5 * 60), lights.getPace(), 0.06);
    assertEquals(1.2, breaks.getPace(), 0.12);
  }

  @Test
  public void standingBeforeTheRideDoesNotCount()
  {
    for (int i = 0; i < 100; i++)
      mMeter.onRiding(600, mTime += 1000);
    ride(mMeter, 600, 1.2, 0);
    assertTrue(mMeter.getPace() > 1.05);
  }

  @Test
  public void anotherWayAndGapsAreNoRide()
  {
    ride(mMeter, 600, 1, 0);
    final double before = mMeter.getPace();
    // The new way is much shorter.
    mMeter.onRiding(300, mTime += 1000);
    mMeter.onRiding(299, mTime += 1000);
    // Nobody knows what happened in these ten minutes.
    mMeter.onRiding(100, mTime += 600_000);
    mMeter.onRiding(99, mTime += 1000);
    assertEquals(before, mMeter.getPace(), 0);
  }

  @Test
  public void whatWasLearnedIsKept()
  {
    ride(mMeter, 1500, 1.3, 0);
    final HvvBikePace.Meter copy = new HvvBikePace.Meter();
    copy.restore(mMeter.getReckoned(), mMeter.getSeconds());
    assertEquals(mMeter.getPace(), copy.getPace(), 0);
    copy.restore(0, 0);
    copy.restore(10, 1);
    assertEquals(mMeter.getPace(), copy.getPace(), 0);
  }

  /**
   * Rides along a way.
   *
   * @param length how many seconds it should take.
   * @param pace how many times as fast the user is.
   * @param standing for how many seconds they stand after every 300 seconds of the way.
   */
  private void ride(@NonNull HvvBikePace.Meter meter, double length, double pace, int standing)
  {
    final Random random = new Random(1);
    double at = 0;
    int stops = 0;
    while (at < length)
    {
      if (at >= 300 * (stops + 1))
      {
        stops++;
        for (int i = 0; i < standing; i++)
          meter.onRiding(Math.round(length - at + random.nextGaussian()), mTime += 1000);
      }
      at += pace * (1 + 0.3 * random.nextGaussian());
      meter.onRiding(Math.round(length - at), mTime += 1000);
    }
    meter.pause();
    mTime += 3_600_000;
  }
}
