package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Looks ahead at a real traffic light for bicycles, and rides to it. */
@RunWith(RobolectricTestRunner.class)
public class LightForecastTest
{
  /**
   * When it became green and stopped being green on a Tuesday afternoon, in seconds. Buses and long queues changed it
   * all the time. From Hamburg's traffic light data (Freie und Hansestadt Hamburg, dl-de/by-2-0).
   */
  private static final int[] GREEN = {28,   75,   121,  159,  214,  268,  309,  344,  388,  445,  491,  538,  579,
                                      609,  667,  704,  749,  795,  841,  879,  937,  969,  1024, 1087, 1128, 1149,
                                      1204, 1244, 1297, 1329, 1384, 1419, 1465, 1525, 1566, 1599, 1655, 1689, 1747,
                                      1779, 1839, 1874, 1919, 1972, 2013, 2068, 2109, 2144, 2188, 2229};
  /** Its first cycle began after so many seconds, and each of them takes so long. */
  private static final int FIRST = 89;
  private static final int LENGTH = 90;
  /** A change comes this many seconds late. */
  private static final int DELAY = 2;
  /** Before that, not enough is known. */
  private static final int START = 1_200;
  private static final int END = 2_000;

  @Test
  public void itIsMostlyRightAboutTheNextMinute()
  {
    int all = 0;
    int known = 0;
    int sure = 0;
    int right = 0;
    int count = 0;
    for (int now = START; now < END; now++)
    {
      final LightForecast.Outlook outlook = lookAhead(now, true);
      all++;
      if (outlook == null)
        continue;
      known++;
      for (int ahead : new int[] {10, 30, 60})
      {
        final double chance = outlook.getChance(ahead);
        count++;
        if (chance > 0.15 && chance < 0.85)
          continue;
        sure++;
        right += (chance > 0.5) == isGreen(now + ahead) ? 1 : 0;
      }
    }
    assertTrue("known: " + known + " of " + all, known > 0.9 * all);
    assertTrue("sure: " + sure + " of " + count, sure > 0.6 * count);
    assertTrue("right: " + right + " of " + sure, right > 0.93 * sure);
  }

  @Test
  public void theNextChangeComesBetweenTheMomentsThatItTells()
  {
    int between = 0;
    int count = 0;
    for (int now = START; now < END; now += 7)
    {
      final LightForecast.Outlook outlook = lookAhead(now, true);
      // What is on its way isn't known yet.
      if (outlook == null || outlook.isGreen() != isGreen(now))
        continue;
      int change = 0;
      while (isGreen(now + change) == outlook.isGreen())
        change++;
      count++;
      between += outlook.getChange(0.1) - 2 <= change && change <= outlook.getChange(0.9) + 2 ? 1 : 0;
      assertTrue(outlook.getChange(0.1) <= outlook.getChange(0.5) && outlook.getChange(0.5) <= outlook.getChange(0.9));
    }
    assertTrue(between + " of " + count, between > 0.75 * count);
  }

  @Test
  public void nobodyCanTellWithoutEnoughOfThePast()
  {
    assertNull(lookAhead(100, true));
    assertNull(new LightForecast(new long[0], new int[0], new long[0]).lookAhead(1_000, 60));
    // A light that is off or blinks says nothing.
    assertNull(new LightForecast(new long[] {0}, new int[] {5}, new long[0]).lookAhead(1_000, 60));
    assertNull(new LightForecast(new long[] {0}, new int[] {0}, new long[0]).lookAhead(1_000, 60));
  }

  @Test
  public void itAlsoWorksWithoutTheBeginningsOfTheCycles()
  {
    assertNotNull(lookAhead(START + 300, false));
    // Two minutes ago, another program has begun.
    final long[] cycles = {0, 90_000, 180_000, 270_000, 360_000, 450_000, 540_000, 630_000, 700_000, 770_000};
    final long[] times = new long[40];
    final int[] states = new int[40];
    for (int i = 0; i < times.length; i++)
    {
      times[i] = 45_000L * i / 2;
      states[i] = i % 2 == 0 ? 3 : 1;
    }
    assertNotNull(new LightForecast(times, states, cycles).lookAhead(820_000, 100));
  }

  @Test
  public void whoeverFollowsTheAdviceSeldomHasToStop()
  {
    int stops = 0;
    int stopsWithout = 0;
    int seconds = 0;
    int secondsWithout = 0;
    int count = 0;
    for (int start = START; start < END - 200; start += 7)
    {
      final int[] ride = ride(start, 350, true);
      final int[] without = ride(start, 350, false);
      count++;
      seconds += ride[0];
      secondsWithout += without[0];
      stops += ride[1];
      stopsWithout += without[1];
    }
    assertTrue("stops: " + stops + " and " + stopsWithout + " without advice", 3 * stops < stopsWithout);
    assertTrue("seconds: " + seconds / count + " and " + secondsWithout / count, seconds <= secondsWithout);
  }

  @Test
  public void withoutALightInSightTheUsualSpeedIsBest()
  {
    // It is green all the time.
    final long[] times = {0};
    final long[] cycles = new long[30];
    for (int i = 0; i < cycles.length; i++)
      cycles[i] = i * 90_000L;
    final LightForecast.Outlook outlook =
        new LightForecast(times, new int[] {3}, cycles).lookAhead(29 * 90_000L + 5_000, 200);
    assertNotNull(outlook);
    final LightAdvice advice = LightAdvice.find(outlook, 300, 5, 0);
    assertEquals(5, advice.mSpeed, 0.11);
    assertEquals(1, advice.mChance, 0.001);
  }

  /**
   * Rides to the light and on until 80 m after it, at 5 m/s or as advised.
   *
   * @return how many seconds that takes, and 1 if the user had to stop.
   */
  @NonNull
  private static int[] ride(int start, double meters, boolean isAdvised)
  {
    double left = meters;
    double speed = 5;
    double advised = 0;
    int stopped = 0;
    int now = start;
    for (; left > -80; now++)
    {
      double wanted = 5;
      final LightForecast.Outlook outlook = isAdvised && left > 0 ? lookAhead(now, true) : null;
      if (outlook != null)
      {
        advised = LightAdvice.find(outlook, left, 5, advised).mSpeed;
        wanted = advised;
      }
      speed += Math.max(-1, Math.min(0.8, wanted - speed));
      if (left > 0 && !isGreen(now))
      {
        speed = Math.min(speed, Math.sqrt(3 * Math.max(0, left - 0.5)));
        if (speed < 0.6 || speed >= left)
        {
          speed = 0;
          stopped = 1;
        }
      }
      left -= speed;
    }
    return new int[] {now - start, stopped};
  }

  private static boolean isGreen(int second)
  {
    for (int i = 0; i < GREEN.length; i += 2)
    {
      if (second >= GREEN[i] && second < GREEN[i + 1])
        return true;
    }
    return false;
  }

  /** What the forecast says with what is known at that moment. */
  @Nullable
  private static LightForecast.Outlook lookAhead(int now, boolean withCycles)
  {
    int count = 0;
    while (count < GREEN.length && GREEN[count] + DELAY <= now)
      count++;
    final long[] times = new long[count];
    final int[] states = new int[count];
    for (int i = 0; i < count; i++)
    {
      times[i] = GREEN[i] * 1000L;
      states[i] = i % 2 == 0 ? 3 : 2;
    }
    final long[] cycles = new long[withCycles ? Math.max(0, (now - DELAY - FIRST) / LENGTH + 1) : 0];
    for (int i = 0; i < cycles.length; i++)
      cycles[i] = (FIRST + i * LENGTH) * 1000L;
    return new LightForecast(times, states, cycles).lookAhead(now * 1000L, 200);
  }
}
