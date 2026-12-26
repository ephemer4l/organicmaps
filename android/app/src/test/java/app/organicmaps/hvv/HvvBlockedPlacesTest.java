package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.Random;
import org.json.JSONException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The way leads to the north, and it is blocked at the point that all places are given from, in meters. */
@RunWith(RobolectricTestRunner.class)
public class HvvBlockedPlacesTest
{
  private static final double LAT = 53.57;
  private static final double LON = 10.06;
  private static final long MINUTE = 60_000;
  private static final long DAY = 24 * 60 * MINUTE;
  private static final double[] SIDEWALK = line(0, 6);
  private static final double[] STREET = line(0, 25);

  private final HvvBlockedPlaces mPlaces = new HvvBlockedPlaces();

  @Test
  public void whoeverSaysSoIsBelievedAtOnce()
  {
    mPlaces.report(SIDEWALK, 0, "Hammer Straße 1");
    assertEquals(1, mPlaces.getSure().size());
    assertEquals("Hammer Straße 1", mPlaces.getSure().get(0).mName);
    for (HvvMeans means : HvvMeans.values())
    {
      assertTrue(mPlaces.isNear(lat(-10), LON, means));
      assertFalse(mPlaces.isNear(lat(-40), LON, means));
    }
  }

  @Test
  public void turningAwayCountsOnTheSecondWalk()
  {
    assertFalse(mPlaces.suspect(SIDEWALK, 0, HvvMeans.ON_FOOT, ""));
    assertFalse(mPlaces.suspect(line(5, 6), 5 * MINUTE, HvvMeans.ON_FOOT, ""));
    assertTrue(mPlaces.getSure().isEmpty());
    assertTrue(mPlaces.suspect(line(-5, 6), DAY, HvvMeans.ON_FOOT, ""));
    assertEquals(1, mPlaces.getSure().size());
    assertFalse(mPlaces.suspect(SIDEWALK, 2 * DAY, HvvMeans.ON_FOOT, ""));
    // Somewhere else, it's the first time again.
    assertFalse(mPlaces.suspect(line(200, 6), 2 * DAY, HvvMeans.ON_FOOT, ""));
    assertEquals(1, mPlaces.getSure().size());
  }

  @Test
  public void turningAwayOnlyCountsForHowTheUserGetsAround()
  {
    assertFalse(mPlaces.suspect(SIDEWALK, 0, HvvMeans.ON_FOOT, ""));
    assertFalse(mPlaces.suspect(SIDEWALK, DAY, HvvMeans.BY_BIKE, ""));
    assertTrue(mPlaces.getSure().isEmpty());
    assertTrue(mPlaces.suspect(SIDEWALK, 2 * DAY, HvvMeans.BY_BIKE, ""));
    assertEquals(1, mPlaces.getSure().size());
    assertTrue(mPlaces.getSure().get(0).isFor(HvvMeans.BY_BIKE));
    assertFalse(mPlaces.getSure().get(0).isFor(HvvMeans.ON_FOOT));
    assertTrue(mPlaces.isNear(lat(-10), LON, HvvMeans.BY_BIKE));
    assertFalse(mPlaces.isNear(lat(-10), LON, HvvMeans.ON_FOOT));
    // Walking through there doesn't tell anything about riding.
    walk(-40, 0, 40, 0, 0);
    assertEquals(1, mPlaces.getSure().size());
    // Whoever says so doesn't get through with anything.
    mPlaces.report(SIDEWALK, 3 * DAY, "");
    assertEquals(1, mPlaces.getSure().size());
    assertTrue(mPlaces.isNear(lat(-10), LON, HvvMeans.ON_FOOT));
  }

  @Test
  public void theWholeStreetStaysBlocked()
  {
    mPlaces.report(SIDEWALK, 0, "");
    mPlaces.report(STREET, MINUTE, "");
    mPlaces.report(SIDEWALK, DAY, "");
    assertEquals(1, mPlaces.getSure().size());
    assertEquals(STREET[1], mPlaces.getSure().get(0).mLine[1], 0);
    assertEquals(DAY, mPlaces.getSure().get(0).mSince);
  }

  @Test
  public void itIsOverAfterTwoWeeks()
  {
    mPlaces.report(SIDEWALK, 0, "");
    assertFalse(mPlaces.expire(13 * DAY));
    assertTrue(mPlaces.expire(15 * DAY));
    assertTrue(mPlaces.getSure().isEmpty());
  }

  @Test
  public void whoeverWalksThroughOpensIt()
  {
    mPlaces.report(SIDEWALK, 0, "");
    assertEquals(1, walk(-40, 0, 40, 0, 0));
    assertTrue(mPlaces.getSure().isEmpty());
  }

  @Test
  public void whoeverWaitsInFrontOfItOrGoesAroundDoesNot()
  {
    mPlaces.report(SIDEWALK, 0, "");
    final Random random = new Random(1);
    for (int i = 0; i < 300; i++)
      assertFalse(
          mPlaces.onPosition(lat(-8 + 5 * random.nextGaussian()), lon(5 * random.nextGaussian()), 8, HvvMeans.ON_FOOT));
    // Up to it, over to the parallel street, and on beyond it.
    assertEquals(0, walk(-40, 0, -9, 0, 0) + walk(-9, 0, -9, 80, 0) + walk(-9, 80, 45, 80, 0) + walk(45, 80, 45, 0, 0));
    // Along the other sidewalk.
    assertEquals(0, walk(-50, 18, 50, 18, 0));
    assertEquals(1, mPlaces.getSure().size());
  }

  @Test
  public void impreciseWalksOpenItMostOfTheTimeAndOtherWaysAlmostNever()
  {
    int through = 0;
    int aside = 0;
    for (int seed = 1; seed <= 200; seed++)
    {
      final HvvBlockedPlaces places = new HvvBlockedPlaces();
      places.report(SIDEWALK, 0, "");
      through += walk(places, -50, 0, 50, 0, 4, seed);
      aside += walk(places, -50, 20, 50, 20, 4, seed);
    }
    assertTrue("through: " + through, through >= 160);
    assertTrue("aside: " + aside, aside <= 6);
  }

  @Test
  public void placesAreReadAsTheyWereStored() throws JSONException
  {
    mPlaces.report(SIDEWALK, 5, "Hammer Straße \"1\"");
    mPlaces.suspect(line(300, 6), 7, HvvMeans.BY_BIKE, "");
    final String stored = mPlaces.toJson().toString();
    final HvvBlockedPlaces read = HvvBlockedPlaces.fromJson(stored);
    assertEquals(stored, read.toJson().toString());
    assertEquals(1, read.getSure().size());
    assertTrue(read.suspect(line(300, 6), DAY, HvvMeans.BY_BIKE, ""));
    assertTrue(HvvBlockedPlaces.fromJson("[{}]").getSure().isEmpty());
    assertTrue(HvvBlockedPlaces.fromJson(null).getSure().isEmpty());
  }

  private int walk(double fromNorth, double fromEast, double toNorth, double toEast, double noise)
  {
    return walk(mPlaces, fromNorth, fromEast, toNorth, toEast, noise, 1);
  }

  /** @return how often a way was opened. The noise of positions changes slowly. */
  private static int walk(@NonNull HvvBlockedPlaces places, double fromNorth, double fromEast, double toNorth,
                          double toEast, double noise, int seed)
  {
    final Random random = new Random(seed);
    final double meters = Math.hypot(toNorth - fromNorth, toEast - fromEast);
    double north = noise * random.nextGaussian();
    double east = noise * random.nextGaussian();
    int opened = 0;
    for (double at = 0; at <= meters; at += 1.3)
    {
      north = 0.9 * north + 0.44 * noise * random.nextGaussian();
      east = 0.9 * east + 0.44 * noise * random.nextGaussian();
      final double part = at / meters;
      if (places.onPosition(lat(fromNorth + part * (toNorth - fromNorth) + north),
                            lon(fromEast + part * (toEast - fromEast) + east), (float) (2 * noise + 3),
                            HvvMeans.ON_FOOT))
        opened++;
    }
    return opened;
  }

  /** A line across the way so far to the north, with half of its width on each side. */
  @NonNull
  private static double[] line(double north, double half)
  {
    return new double[] {lat(north), lon(-half), lat(north), lon(half)};
  }

  private static double lat(double north)
  {
    return LAT + north / 111_320;
  }

  private static double lon(double east)
  {
    return LON + east / 111_320 / Math.cos(Math.toRadians(LAT));
  }
}
