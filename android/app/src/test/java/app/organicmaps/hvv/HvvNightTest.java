package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class HvvNightTest
{
  private static final ZoneId HAMBURG = ZoneId.of("Europe/Berlin");
  private static final long MINUTE = 60_000;

  /** The connections of a night, and how often somebody has asked for some of them. */
  private static final class Night
  {
    private final List<GtiRoute> mRoutes = new ArrayList<>();
    private int mSearches;

    @NonNull
    Night every(int minutes, @NonNull String first, @NonNull String last, int duration)
    {
      for (long time = at(first); time <= at(last); time += minutes * MINUTE)
        mRoutes.add(route(time, duration));
      return this;
    }

    @Nullable
    HvvNight.Last find(@NonNull String from) throws GtiException
    {
      mSearches = 0;
      return HvvNight.find(time -> {
        mSearches++;
        final List<GtiRoute> found = new ArrayList<>();
        for (GtiRoute route : mRoutes)
        {
          if (route.getStartMillis() >= time)
            found.add(route);
        }
        found.sort((a, b) -> Long.compare(a.getStartMillis(), b.getStartMillis()));
        return found.subList(0, Math.min(4, found.size()));
      }, at(from), HAMBURG);
    }
  }

  @Test
  public void theLastTrainBeforeTheNightBuses() throws GtiException
  {
    final Night night = new Night()
                            .every(10, "2026-12-28T20:00", "2026-12-28T23:00", 30)
                            .every(20, "2026-12-28T23:20", "2026-12-29T00:40", 32)
                            .every(60, "2026-12-29T01:05", "2026-12-29T04:05", 65)
                            .every(10, "2026-12-29T04:20", "2026-12-29T09:00", 30);
    for (String from : new String[] {"2026-12-28T20:03", "2026-12-28T22:15", "2026-12-28T23:50", "2026-12-29T00:15"})
      assertLast("00:40", "01:05", night.find(from), from);
    assertTrue("searches: " + night.mSearches, night.mSearches <= 7);
  }

  @Test
  public void withoutNightBusesTheNextOneIsInTheMorning() throws GtiException
  {
    final Night night = new Night()
                            .every(20, "2026-12-28T19:00", "2026-12-29T00:00", 45)
                            .every(20, "2026-12-29T04:30", "2026-12-29T09:00", 45);
    assertLast("00:00", "04:30", night.find("2026-12-28T19:30"), "19:30");
    assertLast("00:00", "04:30", night.find("2026-12-28T23:55"), "23:55");
  }

  @Test
  public void theFirstTimeThatTheyGetWorseCounts() throws GtiException
  {
    // After 23:10, there is one every hour until 1:10, and then none.
    final Night night = new Night()
                            .every(10, "2026-12-28T20:00", "2026-12-28T23:10", 25)
                            .every(60, "2026-12-29T00:10", "2026-12-29T01:10", 25)
                            .every(10, "2026-12-29T04:20", "2026-12-29T09:00", 25);
    assertLast("23:10", "00:10", night.find("2026-12-28T20:30"), "20:30");
  }

  @Test
  public void inTheNightsBeforeWeekendsThereIsNoLastOne() throws GtiException
  {
    final Night night = new Night().every(20, "2026-12-26T19:00", "2026-12-27T09:00", 30);
    assertNull(night.find("2026-12-26T22:05"));
    // A little slower and a little less often doesn't matter either.
    assertNull(new Night()
                   .every(10, "2026-12-26T19:00", "2026-12-27T00:00", 30)
                   .every(30, "2026-12-27T00:30", "2026-12-27T09:00", 38)
                   .find("2026-12-26T22:05"));
  }

  @Test
  public void anHourlyBusInTheCountryIsAsGoodAsInTheEvening() throws GtiException
  {
    final Night night = new Night()
                            .every(60, "2026-12-28T19:10", "2026-12-28T22:10", 40)
                            .every(60, "2026-12-29T05:10", "2026-12-29T09:10", 40);
    assertLast("22:10", "05:10", night.find("2026-12-28T19:00"), "19:00");
  }

  /** Compares it with the end of the evening's timetable, for nights that are all different. */
  @Test
  public void itFindsTheEndOfAnyEvening() throws GtiException
  {
    final Random random = new Random(7);
    for (int i = 0; i < 2000; i++)
    {
      final int often = 5 + random.nextInt(35);
      final int minutes = 10 + random.nextInt(60);
      final long begin = at("2026-12-28T19:00") + random.nextInt(30) * MINUTE;
      final long end = at("2026-12-28T22:00") + random.nextInt(180) * MINUTE;
      final Night night = new Night();
      long last = begin;
      for (long time = begin; time <= end; time += often * MINUTE)
      {
        night.mRoutes.add(route(time, minutes + random.nextInt(4)));
        last = time;
      }
      final boolean hasBuses = random.nextBoolean();
      final int slow = minutes * 3 / 2 + 20;
      for (long time = last + (20 + random.nextInt(50)) * MINUTE; hasBuses && time < at("2026-12-29T04:00");
           time += 60 * MINUTE)
        night.mRoutes.add(route(time, slow));
      for (long time = at("2026-12-29T04:30"); time < at("2026-12-29T09:00"); time += often * MINUTE)
        night.mRoutes.add(route(time, minutes));

      final long from = begin + random.nextInt((int) ((last - begin) / MINUTE) + 1) * MINUTE;
      final HvvNight.Last found = night.find(LocalDateTime.ofInstant(Instant.ofEpochMilli(from), HAMBURG).toString());
      assertNotNull("night " + i, found);
      assertEquals("night " + i, clock(last), clock(found.mRoute.getStartMillis()));
      assertTrue("searches: " + night.mSearches, night.mSearches <= 10);
    }
  }

  @Test
  public void itOnlyMattersInTheEvening() throws GtiException
  {
    assertFalse(HvvNight.isEvening(at("2026-12-28T18:59"), HAMBURG));
    assertTrue(HvvNight.isEvening(at("2026-12-28T19:00"), HAMBURG));
    assertTrue(HvvNight.isEvening(at("2026-12-29T01:00"), HAMBURG));
    assertFalse(HvvNight.isEvening(at("2026-12-29T03:00"), HAMBURG));
    assertNull(new Night().find("2026-12-28T22:00"));
  }

  private static void assertLast(@NonNull String last, @NonNull String next, @Nullable HvvNight.Last found,
                                 @NonNull String from)
  {
    assertNotNull("from " + from, found);
    assertEquals("from " + from, last + " " + next,
                 clock(found.mRoute.getStartMillis()) + " " + clock(found.mNext.getStartMillis()));
  }

  @NonNull
  private static String clock(long millis)
  {
    return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), HAMBURG).toLocalTime().toString();
  }

  private static long at(@NonNull String time)
  {
    return LocalDateTime.parse(time).atZone(HAMBURG).toInstant().toEpochMilli();
  }

  @NonNull
  private static GtiRoute route(long leave, int minutes)
  {
    try
    {
      final JSONObject leg = new JSONObject()
                                 .put("type", "TRAIN")
                                 .put("line", "S1")
                                 .put("departure", leave)
                                 .put("arrival", leave + minutes * MINUTE)
                                 .put("path", new JSONArray());
      return GtiRoute.fromSaved(new JSONObject().put("legs", new JSONArray().put(leg)));
    }
    catch (JSONException e)
    {
      throw new AssertionError(e);
    }
  }
}
