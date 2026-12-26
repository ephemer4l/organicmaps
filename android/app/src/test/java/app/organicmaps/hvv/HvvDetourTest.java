package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** A way to the north through a town with a street every 100 m in both directions. All places are in meters. */
@RunWith(RobolectricTestRunner.class)
public class HvvDetourTest
{
  private static final double LAT = 53.57;
  private static final double LON = 10.06;
  private static final int BLOCK = 100;
  private static final int SIZE = 9;
  /** From (400, 100) to (400, 700), given by east and north. */
  private static final double[] WAY = {lat(100), lon(400), lat(700), lon(400)};

  private HvvDetour mDetour = new HvvDetour(HvvMeans.ON_FOOT);
  /** In meters per second. */
  private double mSpeed = 1.3;
  private final Random mRandom = new Random(1);
  private long mTime;
  private double mEast = 400;
  private double mNorth = 100;

  @Test
  public void whoeverStaysOnTheWayIsLeftAlone()
  {
    assertNull(goTo(400, 690));
  }

  @Test
  public void whoeverRidesOnTheOtherSideOfTheStreetIsLeftAlone()
  {
    ride();
    mEast = 382;
    assertNull(goTo(382, 690));
  }

  @Test
  public void whoeverRidesAwayGetsAnotherWayAfterSomeSeconds()
  {
    ride();
    assertNull(goTo(400, 300));
    final long before = mTime;
    final HvvDetour.Search search = goTo(480, 300);
    assertNotNull(search);
    assertTrue(search.hasSetOff() && search.isOnPurpose());
    assertTrue("noticed after " + (mTime - before) + " ms", mTime - before <= 7_000);
    final HvvDetour.Way way = HvvDetour.find(search, HvvDetourTest::find);
    assertNotNull(way);
    assertFalse(leadsAlong(way.mPath, 400, 350));
    assertTrue(leadsAlong(way.mPath, 500, 350));
  }

  @Test
  public void whoeverTurnsAwayGetsAnotherWayAtOnce()
  {
    assertNull(goTo(400, 300));
    final HvvDetour.Search search = goTo(480, 300);
    assertNotNull(search);
    assertTrue(search.hasSetOff() && search.isOnPurpose());
    assertTrue("noticed after " + (mEast - 400) + " m", mEast - 400 < 30);

    // It doesn't lead back to where they turned away.
    final HvvDetour.Way way = HvvDetour.find(search, HvvDetourTest::find);
    assertNotNull(way);
    assertFalse(leadsAlong(way.mPath, 400, 350));
    assertTrue(leadsAlong(way.mPath, 500, 350));
  }

  @Test
  public void whoeverMissesATurnIsNotSentAroundTheBlock()
  {
    // The way turns to the east at 400 m, but the user goes on to the north.
    final double[] way = {lat(100), lon(400), lat(400), lon(400), lat(400), lon(700)};
    HvvDetour.Search search = null;
    for (; mNorth < 480 && search == null; mNorth += 1.3)
      search = onPosition(way);
    assertNotNull(search);
    assertFalse(search.isOnPurpose());
    assertNull(search.getClosed());
  }

  @Test
  public void aBlockedWayIsLeftAsSoonAsTheUserSaysSo()
  {
    assertNull(goTo(400, 340));
    final HvvDetour.Search search = mDetour.onBlocked(WAY, 0, lat(mNorth), lon(mEast), false);
    final double[] closed = search.getClosed();
    assertNotNull(closed);
    assertEquals(348, north((closed[0] + closed[2]) / 2), 2);
    assertEquals(12, HvvDepartures.distanceMeters(closed[0], closed[1], closed[2], closed[3]), 0.5);
    final HvvDetour.Way way = HvvDetour.find(search, HvvDetourTest::find);
    assertNotNull(way);
    assertFalse(leadsAlong(way.mPath, 400, 360));
    mDetour.onFound(search);
    assertEquals(4, mDetour.getClosed().length);

    // Saying so again right there closes the whole street, and so does a way that was blocked on another day.
    final double[] street = mDetour.onBlocked(WAY, 0, lat(mNorth), lon(mEast), false).getClosed();
    assertEquals(50, HvvDepartures.distanceMeters(street[0], street[1], street[2], street[3]), 0.5);
    final double[] known = new HvvDetour(HvvMeans.ON_FOOT).onBlocked(WAY, 0, lat(mNorth), lon(mEast), true).getClosed();
    assertEquals(50, HvvDepartures.distanceMeters(known[0], known[1], known[2], known[3]), 0.5);
  }

  @Test
  public void walkingThroughOpensTheWayAgain()
  {
    assertNull(goTo(400, 340));
    mDetour.onFound(mDetour.onBlocked(WAY, 0, lat(mNorth), lon(mEast), false));
    assertEquals(4, mDetour.getClosed().length);
    goTo(400, 380);
    assertEquals(0, mDetour.getClosed().length);
  }

  /** Takes a bicycle for the whole way. */
  private void ride()
  {
    mDetour = new HvvDetour(HvvMeans.BY_BIKE);
    mSpeed = 5;
  }

  /** Goes somewhere, and stops as soon as another way is needed. */
  @Nullable
  private HvvDetour.Search goTo(double east, double north)
  {
    while (true)
    {
      final double meters = Math.hypot(east - mEast, north - mNorth);
      if (meters < mSpeed)
        return null;
      mEast += (east - mEast) * mSpeed / meters;
      mNorth += (north - mNorth) * mSpeed / meters;
      final HvvDetour.Search search = onPosition(WAY);
      if (search != null)
        return search;
    }
  }

  @Nullable
  private HvvDetour.Search onPosition(@NonNull double[] way)
  {
    mTime += 1000;
    final double[] noise = {1.5 * mRandom.nextGaussian(), 1.5 * mRandom.nextGaussian()};
    return mDetour.onPosition(way, 0, new HvvGeo.Path(way).length(), lat(mNorth + noise[0]), lon(mEast + noise[1]), 5,
                              mTime);
  }

  /** The shortest way along the streets to the end of the walk, where a closed line costs a kilometer. */
  @NonNull
  private static double[] find(double lat, double lon, @NonNull double[] closed)
  {
    final int count = SIZE * SIZE;
    final double[] price = new double[count];
    final int[] next = new int[count];
    Arrays.fill(price, Double.MAX_VALUE);
    Arrays.fill(next, -1);
    price[7 * SIZE + 4] = 0;
    // A few rounds are enough for a town this small.
    for (int round = 0; round < count; round++)
    {
      for (int i = 0; i < count; i++)
      {
        for (int[] step : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
        {
          final int east = i % SIZE + step[0];
          final int north = i / SIZE + step[1];
          final int k = north * SIZE + east;
          if (east < 0 || north < 0 || east >= SIZE || north >= SIZE || price[k] == Double.MAX_VALUE)
            continue;
          final double cost = price[k] + priceOf(cornerOf(i), cornerOf(k), closed);
          if (cost < price[i])
          {
            price[i] = cost;
            next[i] = k;
          }
        }
      }
    }
    int best = -1;
    double cheapest = Double.MAX_VALUE;
    final double[] from = {lat, lon};
    for (int i = 0; i < count; i++)
    {
      final double[] corner = cornerOf(i);
      final boolean isOnStreet =
          Math.abs(north(lat) - north(corner[0])) < 15 || Math.abs(east(lon) - east(corner[1])) < 15;
      final double cost = price[i] + priceOf(from, corner, closed);
      if (isOnStreet && HvvDepartures.distanceMeters(lat, lon, corner[0], corner[1]) < BLOCK && cost < cheapest)
      {
        best = i;
        cheapest = cost;
      }
    }
    double[] way = from;
    for (int i = best; i >= 0; i = next[i])
      way = HvvGeo.join(way, cornerOf(i));
    return way;
  }

  private static double priceOf(@NonNull double[] a, @NonNull double[] b, @NonNull double[] closed)
  {
    double price = HvvDepartures.distanceMeters(a[0], a[1], b[0], b[1]);
    for (int i = 0; i < closed.length; i += 4)
    {
      if (HvvGeo.cross(a[0], a[1], b[0], b[1], closed[i], closed[i + 1], closed[i + 2], closed[i + 3]))
        price += 1000;
    }
    return price;
  }

  @NonNull
  private static double[] cornerOf(int i)
  {
    return new double[] {lat(i / SIZE * BLOCK), lon(i % SIZE * BLOCK)};
  }

  private static boolean leadsAlong(@NonNull double[] way, double east, double north)
  {
    return new HvvGeo.Path(way).project(lat(north), lon(east), 0).mDistance < 5;
  }

  private static double lat(double north)
  {
    return LAT + north / 111_320;
  }

  private static double lon(double east)
  {
    return LON + east / 111_320 / Math.cos(Math.toRadians(LAT));
  }

  private static double north(double lat)
  {
    return (lat - LAT) * 111_320;
  }

  private static double east(double lon)
  {
    return (lon - LON) * 111_320 * Math.cos(Math.toRadians(LAT));
  }
}
