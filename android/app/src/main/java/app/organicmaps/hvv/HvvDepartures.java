package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Connects stops on the map with GTI. It decides where the departures section applies, finds the GTI station that
 * belongs to a stop, and runs all GTI calls one after another on a single background thread, which also keeps us
 * far below GTI's limit of one call per second.
 */
public final class HvvDepartures
{
  // A generous box around the HVV network. GTI itself decides what it covers; the box only keeps the section and
  // its requests away from stops elsewhere in the world.
  private static final double MIN_LAT = 52.9;
  private static final double MAX_LAT = 54.3;
  private static final double MIN_LON = 8.4;
  private static final double MAX_LON = 11.2;

  /** A GTI station further away than this from the tapped stop is not the same place. */
  @VisibleForTesting
  static final int MAX_STATION_DISTANCE_M = 400;
  /** A station whose name matches the stop's wins against a nearer one, up to this many metres. */
  @VisibleForTesting
  static final int NAME_MATCH_BONUS_M = 150;
  private static final int MAX_STATION_RESULTS = 10;
  private static final int STATION_CACHE_SIZE = 64;

  private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

  /** Maps a stop key to its GTI station. A null value records that GTI has no station there. */
  private static final Map<String, GtiStation> sStationCache = new LinkedHashMap<>(16, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, GtiStation> eldest)
    {
      return size() > STATION_CACHE_SIZE;
    }
  };

  private HvvDepartures() {}

  public static boolean isInArea(double lat, double lon)
  {
    return lat >= MIN_LAT && lat <= MAX_LAT && lon >= MIN_LON && lon <= MAX_LON;
  }

  /** Identifies a stop by its position, which stays the same when the place page is refreshed. */
  @NonNull
  public static String stopKey(@NonNull MapObject stop)
  {
    return String.format(Locale.ROOT, "%.5f,%.5f", stop.getLat(), stop.getLon());
  }

  /** GTI only speaks German and English. */
  @NonNull
  public static String gtiLanguage()
  {
    return "de".equals(Locale.getDefault().getLanguage()) ? "de" : "en";
  }

  public static void execute(@NonNull Runnable task)
  {
    sExecutor.execute(task);
  }

  /**
   * Forgets the stations found so far, for example the made-up ones of the mock. The cache is cleared behind the
   * calls already queued, since those may still add stations found with the old credentials.
   */
  public static void forgetStations()
  {
    sExecutor.execute(() -> {
      synchronized (sStationCache)
      {
        sStationCache.clear();
      }
    });
  }

  /**
   * Finds the GTI station for a stop, asking GTI only the first time a stop is seen.
   *
   * @return the station, or null if GTI has none close enough.
   */
  @WorkerThread
  @Nullable
  public static GtiStation findStation(@NonNull GtiClient client, @NonNull String stopKey, double lat, double lon,
                                       @NonNull String stopName) throws GtiException
  {
    synchronized (sStationCache)
    {
      if (sStationCache.containsKey(stopKey))
        return sStationCache.get(stopKey);
    }
    final GtiStation station =
        pickStation(client.findStationsNear(lat, lon, MAX_STATION_DISTANCE_M, MAX_STATION_RESULTS), stopName);
    synchronized (sStationCache)
    {
      sStationCache.put(stopKey, station);
    }
    return station;
  }

  /**
   * Picks the station that belongs to the stop: the nearest one, except that a station with a matching name wins
   * against one up to {@link #NAME_MATCH_BONUS_M} metres nearer. This matters at big interchanges, where the map's
   * stop for one platform can lie closer to a neighbouring station's entrance.
   */
  @VisibleForTesting
  @Nullable
  static GtiStation pickStation(@NonNull List<GtiStation> stations, @NonNull String stopName)
  {
    final String wanted = normalize(stopName);
    GtiStation best = null;
    int bestScore = Integer.MAX_VALUE;
    for (GtiStation station : stations)
    {
      // GTI only returns stations inside the search radius, so a missing distance still means "within it".
      final int distance = station.getDistanceMeters() == GtiStation.UNKNOWN_DISTANCE ? MAX_STATION_DISTANCE_M
                                                                                       : station.getDistanceMeters();
      if (distance > MAX_STATION_DISTANCE_M)
        continue;
      int score = distance;
      if (namesMatch(wanted, normalize(station.getName())))
        score -= NAME_MATCH_BONUS_M;
      if (score < bestScore)
      {
        best = station;
        bestScore = score;
      }
    }
    return best;
  }

  /** True if one normalised name contains the other, as in "lubecker str" and "lubecker strasse". */
  @VisibleForTesting
  static boolean namesMatch(@NonNull String a, @NonNull String b)
  {
    return !a.isEmpty() && !b.isEmpty() && (a.contains(b) || b.contains(a));
  }

  /** Lower case, "ß" spelled "ss", accents and umlaut dots dropped, punctuation turned into single spaces. */
  @VisibleForTesting
  @NonNull
  static String normalize(@NonNull String name)
  {
    String result = name.toLowerCase(Locale.ROOT).replace("ß", "ss");
    result = Normalizer.normalize(result, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    return result.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
  }
}
