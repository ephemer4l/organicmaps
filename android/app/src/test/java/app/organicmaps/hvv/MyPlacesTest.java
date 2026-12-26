package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class MyPlacesTest
{
  @Test
  public void placesAreReadAsTheyWereStored() throws JSONException
  {
    final MyPlace home = new MyPlace("1", "Home", MyPlace.Icon.HOME, 53.55, 9.99, "Jungfernstieg 1");
    final MyPlace gym = new MyPlace("2", "Gym “Süd” \\ \"2\"", MyPlace.Icon.GYM, -53.5512345, -9.9912345, "");
    final List<MyPlace> read = MyPlaces.parse(new JSONArray().put(home.toJson()).put(gym.toJson()).toString());

    assertEquals(2, read.size());
    assertSamePlace(home, read.get(0));
    assertSamePlace(gym, read.get(1));
  }

  @Test
  public void unreadableOnesAreLeftOut() throws JSONException
  {
    final MyPlace home = new MyPlace("1", "Home", MyPlace.Icon.HOME, 53.55, 9.99, "");
    final JSONObject withoutPosition = home.toJson();
    withoutPosition.remove("lat");
    final JSONArray stored = new JSONArray().put(withoutPosition).put("no place").put(home.toJson());

    assertEquals(1, MyPlaces.parse(stored.toString()).size());
    assertTrue(MyPlaces.parse("{broken").isEmpty());
    assertTrue(MyPlaces.parse(null).isEmpty());
  }

  @Test
  public void anIconThatIsGoneBecomesAStar() throws JSONException
  {
    final JSONObject json = new MyPlace("1", "Kiosk", MyPlace.Icon.MARKET, 53.55, 9.99, "").toJson();
    json.put("icon", "kiosk");
    assertSame(MyPlace.Icon.STAR, MyPlace.fromJson(json).mIcon);
  }

  @Test
  public void everyIconHasItsOwnKey()
  {
    final Set<String> keys = new HashSet<>();
    for (MyPlace.Icon icon : MyPlace.Icon.values())
    {
      assertTrue(icon.mKey, keys.add(icon.mKey));
      assertSame(icon, MyPlace.Icon.of(icon.mKey));
    }
  }

  private static void assertSamePlace(@NonNull MyPlace expected, @NonNull MyPlace actual)
  {
    assertEquals(expected.mId, actual.mId);
    assertEquals(expected.mName, actual.mName);
    assertSame(expected.mIcon, actual.mIcon);
    assertEquals(expected.mLat, actual.mLat, 0);
    assertEquals(expected.mLon, actual.mLon, 0);
    assertEquals(expected.mDetail, actual.mDetail);
  }
}
