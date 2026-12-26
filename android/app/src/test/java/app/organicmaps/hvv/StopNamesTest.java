package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class StopNamesTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static GtiStation st(String name, int distance)
  {
    return new GtiStation("Master:" + name.hashCode(), name, "Hamburg", null, 53.5, 10.0, distance);
  }

  @Test
  public void matchesTheNamesOfStops()
  {
    check(HvvDepartures.normalize("Lübecker Straße").equals("lubecker strasse"), "umlaut and sharp s");
    check(HvvDepartures.normalize("  U-Bahn  Mundsburg (Nord) ").equals("u bahn mundsburg nord"),
          "punctuation to spaces");
    check(
        HvvDepartures.namesMatch(HvvDepartures.normalize("Lübecker Str."), HvvDepartures.normalize("Lübecker Straße")),
        "abbreviation matches");
    check(!HvvDepartures.namesMatch("", "altona"), "empty never matches");

    // Nearest wins when no name matches.
    GtiStation a = st("Wartenau", 120), b = st("Uhlandstraße", 60);
    check(HvvDepartures.pickStation(Arrays.asList(a, b), "Hamburg Hbf") == b, "nearest without name match");
    // A matching name wins against a station up to 150 m nearer...
    GtiStation near = st("Hauptbahnhof Nord", 90), named = st("Lübecker Straße", 200);
    check(HvvDepartures.pickStation(Arrays.asList(near, named), "Lübecker Straße") == named, "name match beats 110 m");
    // ...but not against a much nearer one.
    GtiStation veryNear = st("Hauptbahnhof Nord", 20), far = st("Lübecker Straße", 300);
    check(HvvDepartures.pickStation(Arrays.asList(veryNear, far), "Lübecker Straße") == veryNear,
          "name match loses to 280 m");
    // Nothing beyond 400 m, and a missing distance counts as the edge of the radius.
    check(HvvDepartures.pickStation(Arrays.asList(st("Altona", 401)), "Altona") == null, "beyond 400 m ignored");
    GtiStation unknown = st("Altona", GtiStation.UNKNOWN_DISTANCE);
    check(HvvDepartures.pickStation(Arrays.asList(unknown), "Altona") == unknown, "unknown distance still eligible");
    check(HvvDepartures.pickStation(Arrays.asList(), "Altona") == null, "no stations");

    check(HvvDepartures.isInArea(53.5530, 10.0067), "Hamburg Hbf in area");
    check(HvvDepartures.isInArea(53.2464, 10.4115), "Lüneburg in area");
    check(!HvvDepartures.isInArea(52.5200, 13.4050), "Berlin outside");
    check(!HvvDepartures.isInArea(48.8566, 2.3522), "Paris outside");
  }
}
