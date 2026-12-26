package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What leaves soon near the user, so that they don't have to look for a stop on the map. The timetable on the phone
 * tells which stations are worth a look: the nearest one, and another one only for lines that don't stop any nearer.
 */
final class NearbyDepartures
{
  private static final double MAX_DISTANCE_M = 1_000;
  private static final int MAX_STATIONS = 3;
  private static final int MAX_ROWS = 6;
  /** How many of a line's departures after the next one are told. */
  private static final int MAX_LATER = 2;
  private static final int DEPARTURES = 40;
  private static final int LOOK_AHEAD_MINUTES = 60;

  /** A station that the user can walk to. */
  static final class Stop
  {
    @NonNull
    final GtiStation mStation;
    final int mWalkMinutes;

    Stop(@NonNull GtiStation station, int walkMinutes)
    {
      mStation = station;
      mWalkMinutes = walkMinutes;
    }
  }

  /** A line in one direction at the nearest station where it stops. */
  static final class Row
  {
    @NonNull
    final Stop mStop;
    /** The first one that the user can still catch. */
    @NonNull
    final GtiDeparture mNext;
    /** In how many minutes the ones after it leave. */
    final List<Integer> mLater = new ArrayList<>();

    private Row(@NonNull Stop stop, @NonNull GtiDeparture next)
    {
      mStop = stop;
      mNext = next;
    }
  }

  private NearbyDepartures() {}

  /** The stations to look at from a point. There are none where the timetable on the phone doesn't cover it. */
  @WorkerThread
  @NonNull
  static List<Stop> findStops(@NonNull Context context, double lat, double lon)
  {
    final List<Stop> stops = new ArrayList<>();
    if (!OfflineSource.hasDepartures(context, lat, lon))
      return stops;
    final long now = System.currentTimeMillis();
    final OfflineTimetable table = OfflineStore.get(context).timetable(now);
    if (table == null)
      return stops;
    for (GtiStation station : pickStations(table, lat, lon, now))
    {
      final int seconds =
          OfflineWalks.between(OfflineWalks.MAPS, lat, lon, station.getLat(), station.getLon()).mSeconds;
      if (seconds != OfflineWalks.NO_WAY)
        stops.add(new Stop(station, (seconds + 59) / 60));
    }
    return stops;
  }

  /** The nearest stations, each with a line in a direction that none before it has. */
  @VisibleForTesting
  @NonNull
  static List<GtiStation> pickStations(@NonNull OfflineTimetable table, double lat, double lon, long now)
  {
    final List<GtiStation> picked = new ArrayList<>();
    final Set<String> seen = new HashSet<>();
    for (GtiStation station : OfflineSource.stationsWithin(table, lat, lon, MAX_DISTANCE_M))
    {
      boolean isNew = false;
      for (GtiDeparture departure :
           OfflineSource.departures(table, station.getId(), DEPARTURES, LOOK_AHEAD_MINUTES, now, "en"))
        isNew |= seen.add(keyOf(departure));
      if (isNew)
        picked.add(station);
      if (picked.size() == MAX_STATIONS)
        break;
    }
    return picked;
  }

  /** What the timetable on the phone has for each of the stops. */
  @WorkerThread
  @NonNull
  static List<StopBoard> askTimetable(@NonNull Context context, @NonNull List<Stop> stops)
  {
    final TransitSource timetable = TransitSource.offline(context);
    final List<StopBoard> boards = new ArrayList<>();
    for (Stop stop : stops)
    {
      final GtiStation station = stop.mStation;
      boards.add(StopBoard.ask(timetable, keyOf(station), station.getLat(), station.getLon(), station.getName(),
                               DEPARTURES, LOOK_AHEAD_MINUTES));
    }
    return boards;
  }

  /** Asks a server for the departures at a stop. */
  @WorkerThread
  @NonNull
  static StopBoard askLive(@NonNull TransitSource source, @NonNull Stop stop)
  {
    final GtiStation station = stop.mStation;
    return StopBoard.askLive(source, keyOf(station), station.getLat(), station.getLon(), station.getName(), null, false,
                             DEPARTURES, LOOK_AHEAD_MINUTES);
  }

  /**
   * The departures to show, the next one first. Those that the user can't get to in time are left out.
   *
   * @param departures those at each of the stops, or null where no source has told any.
   */
  @NonNull
  static List<Row> toRows(@NonNull List<Stop> stops, @NonNull List<List<GtiDeparture>> departures)
  {
    final Map<String, Row> rows = new HashMap<>();
    // Where a line stops nearer to the user, it is the nearer stop that counts, even if nothing leaves there in time.
    final Set<String> nearer = new HashSet<>();
    for (int i = 0; i < stops.size(); i++)
    {
      final Stop stop = stops.get(i);
      if (departures.get(i) == null)
        continue;
      final Set<String> here = new HashSet<>();
      for (GtiDeparture departure : departures.get(i))
      {
        final String key = keyOf(departure);
        here.add(key);
        if (nearer.contains(key) || departure.isCancelled() || departure.getExpectedMinutes() < stop.mWalkMinutes)
          continue;
        final Row row = rows.get(key);
        if (row == null)
          rows.put(key, new Row(stop, departure));
        else if (row.mLater.size() < MAX_LATER)
          row.mLater.add(departure.getExpectedMinutes());
      }
      nearer.addAll(here);
    }
    final List<Row> sorted = new ArrayList<>(rows.values());
    sorted.sort((a, b) -> {
      final int byTime = Integer.compare(a.mNext.getExpectedMinutes(), b.mNext.getExpectedMinutes());
      return byTime != 0 ? byTime : keyOf(a.mNext).compareTo(keyOf(b.mNext));
    });
    return sorted.size() > MAX_ROWS ? sorted.subList(0, MAX_ROWS) : sorted;
  }

  @NonNull
  private static String keyOf(@NonNull GtiStation station)
  {
    return HvvDepartures.stopKey(station.getLat(), station.getLon());
  }

  @NonNull
  private static String keyOf(@NonNull GtiDeparture departure)
  {
    return departure.getLine() + '|' + departure.getDirection();
  }
}
