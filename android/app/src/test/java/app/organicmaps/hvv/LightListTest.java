package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * Two lights of a junction in Hamburg, as the city describes them (Freie und Hansestadt Hamburg, dl-de/by-2-0). One
 * leads to the north-west, the other one to the west.
 */
@RunWith(RobolectricTestRunner.class)
public class LightListTest
{
  private static final String NORTH_WEST =
      "{\"@iot.id\":42,\"Locations\":[{\"location\":{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":"
      + "\"MultiLineString\",\"coordinates\":[[[9.9195959,53.5638347],[9.9196623,53.5637397],[9.9197232,53.5636552],"
      + "[9.9198149,53.5635437],[9.9200529,53.5632863],[9.9202183,53.5631436],[9.9203871,53.5630311]],[[9.9196626,"
      + "53.5637398],[9.9195962,53.5638347],[9.9194429,53.5641444],[9.9193871,53.5642782],[9.9193818,53.5642924]],"
      + "[[9.9193929,53.5642616],[9.9193813,53.5642929],[9.91937,53.5643218]]]}}}],\"Datastreams\":[{\"@iot.id\":54,"
      + "\"properties\":{\"layerName\":\"signal_program\"}},{\"@iot.id\":155,\"properties\":{\"layerName\":\"cycle_"
        + "second\"}"
      + "},{\"@iot.id\":270,\"properties\":{\"layerName\":\"primary_signal\"}}]}";
  private static final String WEST =
      "{\"@iot.id\":48,\"Locations\":[{\"location\":{\"type\":\"Feature\",\"geometry\":{\"type\":\"MultiLineString\","
      + "\"coordinates\":[[[9.9196585,53.5640936],[9.9198495,53.5640833],[9.9201913,53.5640637],[9.9218092,53.5639716],"
      + "[9.9242991,53.5638346]],[[9.9198495,53.5640831],[9.9196588,53.5640933],[9.9192394,53.5641236],[9.918912,"
      + "53.5641903]],[[9.919087,53.5641421],[9.9189109,53.5641906],[9.9188724,53.564201]]]}}}],\"Datastreams\":["
      + "{\"@iot.id\":71,\"properties\":{\"layerName\":\"detector_cyclists\"}},{\"@iot.id\":201,\"properties\":{"
        + "\"layerName\":"
      + "\"primary_signal\"}}]}";

  @Test
  public void lightsAreReadWithWherePeopleWait() throws JSONException
  {
    final List<LightList.Light> lights = new ArrayList<>();
    assertEquals("https://example.org/2",
                 LightList.addPage(page("\"@iot.nextLink\":\"https://example.org/2\",", NORTH_WEST), lights));
    assertNull(LightList.addPage(page("", WEST), lights));
    assertEquals(2, lights.size());
    final LightList.Light light = lights.get(0);
    assertEquals(270, light.mChanges);
    assertEquals(155, light.mCycles);
    assertEquals(53.5638347, light.mStop[0], 1e-7);
    assertEquals(9.9195959, light.mStop[1], 1e-7);
    assertEquals(53.5642616, light.mTo[0], 1e-7);
    // People come from the south.
    assertTrue(light.mFrom[0] < light.mStop[0]);
    assertEquals(15, HvvDepartures.distanceMeters(light.mFrom[0], light.mFrom[1], light.mStop[0], light.mStop[1]), 1);
    assertEquals(0, lights.get(1).mCycles);
  }

  @Test
  public void lightsWithoutWhatIsNeededAreLeftOut() throws JSONException
  {
    final List<LightList.Light> lights = new ArrayList<>();
    LightList.addPage(
        page("", NORTH_WEST.replace("primary_signal", "bus_checkout"), WEST.replace("[[9.919087,", "[[]],[[")), lights);
    assertTrue(lights.isEmpty());
  }

  @Test
  public void onlyTheLightForTheWayCounts() throws JSONException
  {
    final LightList list = getList();
    // Along the lane to the north-west, some meters next to it.
    final double[] way = {53.56245, 9.92120,  53.56304, 9.92034,  53.56384,
                          9.91955,  53.56427, 9.91935,  53.56510, 9.91900};
    final List<LightList.OnWay> on = list.findOn(way);
    assertEquals(1, on.size());
    assertEquals(270, on.get(0).mLight.mChanges);
    final double[] at = new HvvGeo.Path(way).pointAt(on.get(0).mAlong);
    assertTrue(HvvDepartures.distanceMeters(at[0], at[1], 53.5638347, 9.9195959) < 6);

    // The other way round, neither light counts, and somebody who turns off in the junction doesn't follow it either.
    assertTrue(list.findOn(new double[] {53.56510, 9.91900, 53.56427, 9.91935, 53.56384, 9.91955, 53.56245, 9.92120})
                   .isEmpty());
    assertTrue(list.findOn(new double[] {53.56304, 9.92034, 53.56384, 9.91955, 53.56390, 9.92100}).isEmpty());
    // Nor does a street that is 40 m away.
    assertTrue(list.findOn(new double[] {53.56304, 9.92100, 53.56384, 9.92021, 53.56427, 9.92001}).isEmpty());
  }

  @Test
  public void aWayCanLeadPastALightTwice() throws JSONException
  {
    final double[] once = {53.56304, 9.92034, 53.56384, 9.91955, 53.56427, 9.91935, 53.56510, 9.91900};
    final double[] back = {53.56500, 9.92400, 53.56250, 9.92300};
    assertEquals(2, getList().findOn(HvvGeo.join(HvvGeo.join(once, back), once)).size());
  }

  @Test
  public void theListIsReadAsItWasStored() throws JSONException, IOException
  {
    final File file = File.createTempFile("lights", null);
    try
    {
      getList().write(file);
      final LightList read = LightList.read(file);
      assertEquals(2, read.size());
      assertEquals(1, read.findOn(new double[] {53.56304, 9.92034, 53.56384, 9.91955, 53.56427, 9.91935}).size());
    }
    finally
    {
      assertTrue(file.delete());
    }
  }

  @NonNull
  private static LightList getList() throws JSONException
  {
    final List<LightList.Light> lights = new ArrayList<>();
    LightList.addPage(page("", NORTH_WEST, WEST), lights);
    return new LightList(lights);
  }

  @NonNull
  private static JSONObject page(@NonNull String before, @NonNull String... things) throws JSONException
  {
    return new JSONObject("{" + before + "\"value\":[" + String.join(",", things) + "]}");
  }
}
