package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.LocalDate;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** When the trains in the HVV area take bicycles. */
@RunWith(RobolectricTestRunner.class)
public class BikeRulesTest
{
  private static GtiRoute ride(String type, String line, String from, String to)
  {
    final double[] path = {53.6, 10, 53.55, 10};
    return new GtiRoute(Arrays.asList(new GtiLeg(type, line, null, "A", "B", null, OfflineSourceTest.at(from),
                                                 OfflineSourceTest.at(to), 0, 0, false, path, 0)),
                        -1);
  }

  @Test
  public void theHolidaysOfHamburg()
  {
    for (String day : new String[] {"2026-12-25", "2027-01-01", "2027-03-26", "2027-03-29", "2027-05-06", "2027-05-17",
                                    "2027-10-31", "2028-04-14", "2028-04-17", "2028-05-25", "2028-06-05"})
      assertTrue(day, BikeRules.isHoliday(LocalDate.parse(day)));
    for (String day : new String[] {"2026-12-24", "2027-01-06", "2027-03-28", "2027-05-27", "2027-11-01"})
      assertFalse(day, BikeRules.isHoliday(LocalDate.parse(day)));
  }

  @Test
  public void bicyclesStayOffTheCityTrainsAtRushHour()
  {
    // Monday, 11 January 2027.
    assertFalse("before 9", BikeRules.allows(ride("TRAIN", "U3", "2027-01-11T08:50", "2027-01-11T09:10")));
    assertTrue("from 9 on", BikeRules.allows(ride("TRAIN", "U3", "2027-01-11T09:00", "2027-01-11T09:20")));
    assertFalse("into the closed hours", BikeRules.allows(ride("TRAIN", "S1", "2027-01-11T15:40", "2027-01-11T16:20")));
    assertTrue("a few minutes don't matter",
               BikeRules.allows(ride("TRAIN", "S1", "2027-01-11T15:40", "2027-01-11T16:04")));
    assertFalse("nor on the AKN", BikeRules.allows(ride("TRAIN", "A1", "2027-01-11T17:00", "2027-01-11T17:20")));
    assertTrue("regional trains always do",
               BikeRules.allows(ride("TRAIN", "RE7", "2027-01-11T08:00", "2027-01-11T08:20")));
    assertTrue("and so do ferries", BikeRules.allows(ride("SHIP", "62", "2027-01-11T08:00", "2027-01-11T08:20")));
    assertFalse("a bus may be full", BikeRules.allows(ride("BUS", "25", "2027-01-11T12:00", "2027-01-11T12:20")));
    assertFalse("fast trains want a reservation",
                BikeRules.allows(ride("TRAIN", "ICE 703", "2027-01-11T12:00", "2027-01-11T14:20")));
    assertTrue("on a Saturday", BikeRules.allows(ride("TRAIN", "U3", "2027-01-16T08:00", "2027-01-16T08:20")));
    assertTrue("on a public holiday", BikeRules.allows(ride("TRAIN", "U3", "2027-03-26T08:00", "2027-03-26T08:20")));
    assertTrue("in the summer holidays", BikeRules.allows(ride("TRAIN", "U3", "2027-07-01T08:00", "2027-07-01T08:20")));
    assertFalse("but not a day before them",
                BikeRules.allows(ride("TRAIN", "U3", "2027-06-30T08:00", "2027-06-30T08:20")));
    assertEquals("two times on a working day", 2,
                 BikeRules.getClosedTimes((int) LocalDate.parse("2027-01-11").toEpochDay()).length);
  }
}
