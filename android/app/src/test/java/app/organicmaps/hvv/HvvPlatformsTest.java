package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** All places are given in meters east and north of the stop where the ride ends. The train comes from the west. */
@RunWith(RobolectricTestRunner.class)
public class HvvPlatformsTest
{
  private static final double LAT = 53.55;
  private static final double LON = 10.0;

  /** An island platform south of the track, 120 m long, whose middle is 10 m behind the stop. */
  private static final List<double[]> PLATFORM =
      Collections.singletonList(line(-70, -2, 50, -2, 50, -12, -70, -2, 50, -12, -70, -12));

  @Test
  public void anExitAroundAnEndIsReachedFromThere()
  {
    assertEquals(HvvPlatforms.Part.FRONT, part("U1", PLATFORM, 65, 20, true));
    assertEquals(HvvPlatforms.Part.FRONT, part("S1", PLATFORM, 25, -30, true));
    assertEquals(HvvPlatforms.Part.BACK, part("U 3", PLATFORM, -90, 5, true));
  }

  @Test
  public void onlyAnExitNextToTheMiddleBelongsToIt()
  {
    assertEquals(HvvPlatforms.Part.MIDDLE, part("U1", PLATFORM, -8, 10, true));
    assertNull(part("U1", PLATFORM, -8, 60, true));
    assertNull(part("U1", PLATFORM, 12, 5, true));
  }

  @Test
  public void theNextTrainHasToBeBeyondTheEnd()
  {
    assertEquals(HvvPlatforms.Part.BACK, part("U1", PLATFORM, -80, 0, false));
    assertNull(part("U1", PLATFORM, 25, -30, false));
    assertNull(part("U1", PLATFORM, -8, -10, false));
  }

  @Test
  public void withoutThePlatformOnlyFarExitsCount()
  {
    final List<double[]> none = Collections.emptyList();
    assertEquals(HvvPlatforms.Part.FRONT, part("U1", none, 130, 0, true));
    assertNull(part("U1", none, 70, 0, true));
    // A platform across the line is another train's, and one far to the side as well.
    final double[] across = line(-5, -80, 5, -80, 5, 80, -5, -80, 5, 80, -5, 80);
    final double[] aside = line(-60, 60, 60, 60, 60, 70, -60, 60, 60, 70, -60, 70);
    assertNull(part("U1", Arrays.asList(across, aside), 70, 0, true));
  }

  @Test
  public void otherTrainsAndBusesAreLeftOut()
  {
    assertNull(part("RE 7", PLATFORM, 65, 20, true));
    assertNull(part("M25", PLATFORM, 65, 20, true));
  }

  @Test
  public void aTrainThatTurnsAroundOnTheWayHasItsFrontAtTheOtherEnd()
  {
    // It goes west to a stop 900 m away first and comes back from there.
    final double[] there = line(-300, 10, -900, 10, -300, 0, 0, 0);
    final double[] stop = line(-900, 10);
    assertEquals(HvvPlatforms.Part.BACK, HvvPlatforms.partFor(ride("S1", there, stop), PLATFORM, line(65, 20), true));
    assertEquals(HvvPlatforms.Part.FRONT, HvvPlatforms.partFor(ride("S1", there, null), PLATFORM, line(65, 20), true));
    assertEquals(HvvPlatforms.Part.MIDDLE, HvvPlatforms.partFor(ride("S1", there, stop), PLATFORM, line(-8, 10), true));
  }

  @Test
  public void platformsAreReadFromTheMapsNumbers()
  {
    final List<double[]> read = HvvPlatforms.parse(new double[] {2, 53, 10, 54, 11, 1, 55, 12});
    assertEquals(2, read.size());
    assertEquals("[53.0, 10.0, 54.0, 11.0]", Arrays.toString(read.get(0)));
    assertEquals("[55.0, 12.0]", Arrays.toString(read.get(1)));
    assertEquals(0, HvvPlatforms.parse(null).size());
    assertEquals(0, HvvPlatforms.parse(new double[] {3, 53, 10}).size());
  }

  @Nullable
  private static HvvPlatforms.Part part(@NonNull String train, @NonNull List<double[]> platforms, double east,
                                        double north, boolean isExit)
  {
    return HvvPlatforms.partFor(ride(train, line(-800, 0, -400, 0, 0, 0), null), platforms, line(east, north), isExit);
  }

  /** Latitude and longitude pairs for pairs of meters to the east and to the north. */
  @NonNull
  private static double[] line(double... meters)
  {
    final double[] latLons = new double[meters.length];
    for (int i = 0; i < meters.length; i += 2)
    {
      latLons[i] = LAT + meters[i + 1] / 111_320;
      latLons[i + 1] = LON + meters[i] / 111_320 / Math.cos(Math.toRadians(LAT));
    }
    return latLons;
  }

  @NonNull
  private static GtiLeg ride(@NonNull String train, @NonNull double[] path, @Nullable double[] stop)
  {
    try
    {
      final JSONArray points = new JSONArray();
      for (double number : path)
        points.put(number);
      final JSONObject json = new JSONObject()
                                  .put("type", "TRAIN")
                                  .put("line", train)
                                  .put("departure", 0)
                                  .put("arrival", 600_000)
                                  .put("path", points);
      if (stop != null)
        json.put("stops", new JSONArray().put(new JSONObject()
                                                  .put("name", "Blankenese")
                                                  .put("lat", stop[0])
                                                  .put("lon", stop[1])
                                                  .put("arrival", 300_000)
                                                  .put("departure", 330_000)));
      return GtiLeg.fromSaved(json);
    }
    catch (JSONException e)
    {
      throw new AssertionError(e);
    }
  }
}
