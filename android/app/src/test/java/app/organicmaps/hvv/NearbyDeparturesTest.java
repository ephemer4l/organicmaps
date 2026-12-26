package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;

import androidx.annotation.NonNull;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** What leaves near the user: from which stations, and which departures they can still catch. */
@RunWith(RobolectricTestRunner.class)
public class NearbyDeparturesTest
{
  private static final long MORNING = OfflineSourceTest.at("2026-12-14T08:00");

  @NonNull
  private static String pick(double lat, double lon, long now) throws Exception
  {
    final OfflineTimetable table;
    try (InputStream in = TestFiles.open("small.bin"))
    {
      table = OfflineTimetable.read(in);
    }
    final List<String> names = new ArrayList<>();
    for (GtiStation station : NearbyDepartures.pickStations(table, lat, lon, now))
      names.add(station.getName());
    return names.toString();
  }

  @NonNull
  private static GtiDeparture departure(@NonNull String line, @NonNull String direction, int minutes)
  {
    return new GtiDeparture(line, direction, "BUS", minutes, 0, false, null, null, 0);
  }

  @NonNull
  private static NearbyDepartures.Stop stop(@NonNull String name, int walkMinutes)
  {
    return new NearbyDepartures.Stop(new GtiStation(name, name, null, null, 53.55, 10, 100), walkMinutes);
  }

  @NonNull
  private static String describe(@NonNull List<NearbyDepartures.Row> rows)
  {
    final List<String> texts = new ArrayList<>();
    for (NearbyDepartures.Row row : rows)
      texts.add(row.mNext.getLine() + ">" + row.mNext.getDirection() + " " + row.mNext.getExpectedMinutes() + " "
                + row.mLater + " " + row.mStop.mStation.getName());
    return String.join("; ", texts);
  }

  @Test
  public void looksAtAnotherStationOnlyForOtherLines() throws Exception
  {
    // Beta and Delta are near enough too, but only the U1 stops there.
    assertEquals("[Central]", pick(53.56, 10.01, MORNING));
    // The bus 25 doesn't come to Delta.
    assertEquals("[Delta, Echo]", pick(53.566, 10.018, MORNING));
    assertEquals("[]", pick(53.40, 9.80, MORNING));
  }

  @Test
  public void leavesOutStationsWhereNothingLeavesSoon() throws Exception
  {
    assertEquals("[]", pick(53.56, 10.01, OfflineSourceTest.at("2026-12-14T03:00")));
  }

  @Test
  public void showsWhatTheUserCanStillCatch()
  {
    final List<NearbyDepartures.Stop> stops = Arrays.asList(stop("Near", 2), stop("Far", 6), stop("Silent", 7));
    final GtiDeparture cancelled = new GtiDeparture("M4", "Y", "BUS", 3, 0, true, null, null, 0);
    final GtiDeparture late = new GtiDeparture("U3", "Z", "TRAIN", 5, 240, false, null, null, 0);
    final List<List<GtiDeparture>> departures =
        Arrays.asList(Arrays.asList(departure("5", "X", 1), cancelled, departure("5", "X", 4), departure("M4", "Y", 8),
                                    departure("5", "X", 14), departure("5", "X", 24), departure("5", "X", 34)),
                      // The 5 stops nearer, so nobody goes to the other stop for it.
                      Arrays.asList(departure("5", "X", 7), departure("U3", "Q", 5), late), null);
    assertEquals("5>X 4 [14, 24] Near; M4>Y 8 [] Near; U3>Z 9 [] Far",
                 describe(NearbyDepartures.toRows(stops, departures)));
  }

  @Test
  public void showsOnlyTheNextFewLines()
  {
    final List<GtiDeparture> many = new ArrayList<>();
    for (int i = 10; i > 0; i--)
      many.add(departure("L" + i, "X", i + 1));
    final List<NearbyDepartures.Row> rows =
        NearbyDepartures.toRows(Arrays.asList(stop("Near", 2)), Arrays.asList(many));
    assertEquals(6, rows.size());
    assertEquals("L1", rows.get(0).mNext.getLine());
    assertEquals("L6", rows.get(5).mNext.getLine());
  }
}
