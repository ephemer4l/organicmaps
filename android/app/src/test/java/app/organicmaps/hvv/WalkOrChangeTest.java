package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The user would rather walk a while from a line that goes there directly than change to one that stops next door. */
@RunWith(RobolectricTestRunner.class)
public class WalkOrChangeTest
{
  private static final long MINUTE = 60_000;
  private static final long NOW = 1_800_000_000_000L;

  /** A connection of some rides with a walk after them. Its times are in minutes from now, and it is named by them. */
  @NonNull
  private static GtiRoute route(int start, int end, int walk, int changes)
  {
    return route(start, end, walk, changes, false);
  }

  @NonNull
  private static GtiRoute route(int start, int end, int walk, int changes, boolean isCancelled)
  {
    final List<GtiLeg> legs = new ArrayList<>();
    final long riding = (end - walk - start) * MINUTE / (changes + 1);
    for (int i = 0; i <= changes; i++)
      legs.add(leg("TRAIN", "U" + (i + 1), NOW + start * MINUTE + i * riding, riding, isCancelled));
    legs.add(leg("FOOTPATH", null, NOW + (end - walk) * MINUTE, walk * MINUTE, false));
    return new GtiRoute(legs, end - start);
  }

  @NonNull
  private static GtiLeg leg(@NonNull String type, String line, long departure, long length, boolean isCancelled)
  {
    return new GtiLeg(type, line, "B", "A", "B", null, departure, departure + length, 0, 0, isCancelled,
                      new double[] {53.5, 10.0, 53.6, 10.0}, 0);
  }

  @NonNull
  private static String pick(int count, boolean arriveBy, @NonNull GtiRoute... routes)
  {
    final StringBuilder names = new StringBuilder();
    for (GtiRoute route : GtiRoute.pickBest(Arrays.asList(routes), count, arriveBy))
    {
      names.append((route.getStartMillis() - NOW) / MINUTE).append('-').append((route.getEndMillis() - NOW) / MINUTE);
      names.append('/').append(route.getChanges()).append(' ');
    }
    return names.toString().trim();
  }

  @Test
  public void theDirectLineWithALongerWalkIsTheBest()
  {
    final GtiRoute direct = route(2, 52, 18, 0);
    final GtiRoute oneChange = route(2, 47, 4, 1);
    final GtiRoute twoChanges = route(2, 43, 4, 2);
    final GtiRoute nextDirect = route(12, 62, 18, 0);
    assertEquals("2-52/0", pick(1, false, twoChanges, oneChange, nextDirect, direct));
    assertEquals("2-52/0 2-47/1 12-62/0", pick(3, false, twoChanges, oneChange, nextDirect, direct));
    assertSame(direct,
               HvvReplan.pickFromHere(Arrays.asList(twoChanges, oneChange, direct), Collections.emptyList(), NOW));
    assertSame(direct, RegularTripRun.firstThere(Arrays.asList(twoChanges, oneChange, direct), NOW));
    assertSame(direct, RegularTripRun.lastInTime(Arrays.asList(route(8, 50, 4, 1), direct), NOW, NOW + 55 * MINUTE));
  }

  @Test
  public void aChangeThatSavesALotIsWorthIt()
  {
    assertEquals("2-39/1", pick(1, false, route(2, 52, 18, 0), route(2, 39, 4, 1)));
    // The direct one isn't even shown then, as nobody would take it.
    assertEquals("2-39/1", pick(4, false, route(2, 52, 18, 0), route(2, 39, 4, 1)));
    assertEquals("20-52/1", pick(4, true, route(2, 52, 18, 0), route(20, 52, 4, 1)));
  }

  @Test
  public void nobodyWalksToABusThatTheTrainGetsToAsWell()
  {
    assertEquals("20-43/1", pick(4, false, route(3, 43, 0, 0), route(20, 43, 0, 1)));
    // Ten minutes at home aren't worth a change, though.
    assertEquals("3-43/0", pick(1, false, route(3, 43, 0, 0), route(13, 43, 0, 1)));
  }

  @Test
  public void oneOfTwoThatAreTheSameStays()
  {
    assertEquals("5-30/0", pick(4, false, route(5, 30, 3, 0), route(5, 30, 6, 0)));
  }

  @Test
  public void oneThatIsCanceledBeatsNone()
  {
    assertEquals("5-40/1", pick(1, false, route(5, 30, 3, 0, true), route(5, 40, 3, 1)));
    assertEquals(2, GtiRoute.pickBest(Arrays.asList(route(5, 30, 3, 0, true), route(5, 40, 3, 1)), 4, false).size());
  }
}
