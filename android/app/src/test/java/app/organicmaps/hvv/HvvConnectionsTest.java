package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** Which of the connections that were found is the best one, and how a reminder finds it again. */
public class HvvConnectionsTest
{
  private static final long MINUTE = 60_000;
  /** Something past eight in the evening. All times here are minutes after it. */
  private static final long NOW = 1_798_000_000_000L;

  /** A connection with a ride and as many more as it has changes, each of them on the line of its name. */
  @NonNull
  private static HvvPlan plan(@NonNull String name, int start, int end, int changes)
  {
    final List<GtiLeg> legs = new ArrayList<>();
    final long length = (end - start) * MINUTE / (changes + 1);
    for (int i = 0; i <= changes; i++)
    {
      final long departure = NOW + start * MINUTE + i * length;
      legs.add(new GtiLeg("TRAIN", name, "B", "A", "B", null, departure, departure + length, 0, 0, false,
                          new double[] {53.5, 10.0, 53.6, 10.0}, 0));
    }
    final TransitSource.Destination home = new TransitSource.Destination("home", 53.6, 10.0, "Home", false);
    return new HvvPlan(new GtiRoute(legs, end - start), HvvTour.to(home), TransitSource.transitous());
  }

  @NonNull
  private static String order(boolean arriveBy, @NonNull HvvPlan... plans)
  {
    final StringBuilder names = new StringBuilder();
    for (HvvPlan plan : HvvConnections.bestFirst(Arrays.asList(plans), arriveBy, NOW))
      names.append(plan.getWhole().getRides().get(0).getLine());
    return names.toString();
  }

  @Test
  public void theOneThatGetsThereFirstComesFirst()
  {
    assertEquals("BCA", order(false, plan("A", 0, 40, 0), plan("B", 5, 35, 0), plan("C", 3, 37, 0)));
  }

  @Test
  public void aChangeHasToSaveSomeMinutes()
  {
    assertEquals("AB", order(false, plan("B", 5, 33, 1), plan("A", 5, 42, 0)));
    assertEquals("BA", order(false, plan("A", 5, 47, 0), plan("B", 5, 33, 1)));
    assertEquals("AB", order(false, plan("B", 5, 30, 2), plan("A", 5, 48, 0)));
  }

  @Test
  public void nobodyLeavesEarlierForTheSameArrival()
  {
    assertEquals("BA", order(false, plan("A", 2, 35, 0), plan("B", 9, 35, 0)));
  }

  @Test
  public void whoHasToBeThereByATimeLeavesAsLateAsTheyCan()
  {
    assertEquals("CBA", order(true, plan("A", 10, 40, 0), plan("B", 20, 58, 0), plan("C", 25, 55, 0)));
    assertEquals("AB", order(true, plan("B", 28, 58, 1), plan("A", 20, 50, 0)));
  }

  @Test
  public void oneThatHasLeftComesLast()
  {
    assertEquals("BA", order(false, plan("A", -3, 20, 0), plan("B", 6, 40, 0)));
    assertEquals("AB", order(false, plan("B", 6, 40, 0), plan("A", 0, 20, 0)));
  }

  @Test
  public void oneWithoutTimesIsTheWorst()
  {
    final GtiLeg leg = new GtiLeg("TRAIN", "B", "B", "A", "B", null, GtiLeg.UNKNOWN_TIME, GtiLeg.UNKNOWN_TIME, 0, 0,
                                  false, new double[] {53.5, 10.0, 53.6, 10.0}, 0);
    final HvvPlan known = plan("A", 6, 40, 1);
    final HvvPlan unknown = new HvvPlan(new GtiRoute(Arrays.asList(leg), 30), known.mTour, TransitSource.transitous());
    assertEquals("AB", order(false, unknown, known));
    assertEquals("AB", order(true, unknown, known));
  }

  @Test
  public void aReminderDoesNotTakeTheNextConnectionForThePickedOne()
  {
    final HvvPlan picked = plan("A", 180, 220, 0);
    final HvvPlan soonAfter = plan("B", 185, 225, 0);
    final HvvPlan longAfter = plan("C", 240, 280, 0);
    final GtiRoute route = picked.getWhole();
    final long end = NOW + 220 * MINUTE;
    assertEquals(end, route.getEndMillis());
    assertEquals(end + 4 * MINUTE, TripReminder.latestArrival(route, Arrays.asList(soonAfter, picked, longAfter)));
    assertEquals(end + 15 * MINUTE, TripReminder.latestArrival(route, Arrays.asList(picked, longAfter)));
    assertEquals(end + 15 * MINUTE, TripReminder.latestArrival(route, Arrays.asList(picked, plan("D", 170, 220, 1))));
  }
}
