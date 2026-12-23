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
 * Connects stops on the map with the data sources. It decides where GTI's data applies, finds the station that
 * belongs to a stop, and runs all requests one after another on a single background thread, which also keeps us far
 * below GTI's limit of one call per second.
 */
public final class HvvDepartures
{
  // A box around Hamburg and the eight districts that are wholly in HVV. The parts of it where GTI knows only the
  // regional trains and not the local buses are cut out below.
  private static final double MIN_LAT = 53.10;
  private static final double MAX_LAT = 54.15;
  private static final double MIN_LON = 9.0;
  private static final double MAX_LON = 11.0;

  /** A station further away than this from the tapped stop is not the same place. */
  static final int MAX_STATION_DISTANCE_M = 400;
  /** A station whose name matches the stop's wins against a nearer one, up to this many metres. */
  @VisibleForTesting
  static final int NAME_MATCH_BONUS_M = 150;
  private static final int STATION_CACHE_SIZE = 64;
  private static final double EARTH_RADIUS_M = 6_371_000;

  private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

  /** Maps a source and a stop key to the station. A null value records that the source has no station there. */
  private static final Map<String, GtiStation> sStationCache = new LinkedHashMap<>(16, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, GtiStation> eldest)
    {
      return size() > STATION_CACHE_SIZE;
    }
  };

  private HvvDepartures() {}

  /**
   * Whether a place lies in the HVV area. GTI knows every bus and train there, and elsewhere Transitous has the data.
   * The border is rough, and a search that GTI can't answer goes to Transitous as well.
   */
  public static boolean isInArea(double lat, double lon)
  {
    if (lat < MIN_LAT || lat > MAX_LAT || lon < MIN_LON || lon > MAX_LON)
      return false;
    // Cuxhaven to the west of Stade, and Dithmarschen to the west of Steinburg.
    if (lon < 9.15 || (lon < 9.28 && lat >= 53.84))
      return false;
    // Neumünster.
    if (lat >= 54.02 && lon >= 9.90 && lon <= 10.06)
      return false;
    // Lübeck and Ostholstein.
    if (lat >= 53.80 && lon >= 10.55)
      return false;
    // Rotenburg (Wümme).
    return !(lat < 53.36 && lon < 9.58);
  }

  /** Identifies a stop by its position, which stays the same when the place page is refreshed. */
  @NonNull
  public static String stopKey(@NonNull MapObject stop)
  {
    return stopKey(stop.getLat(), stop.getLon());
  }

  @NonNull
  static String stopKey(double lat, double lon)
  {
    return String.format(Locale.ROOT, "%.5f,%.5f", lat, lon);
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
   * Finds a source's station for a stop, asking the source only the first time the stop is seen.
   *
   * @return the station, or null if the source has none close enough.
   */
  @WorkerThread
  @Nullable
  static GtiStation findStation(@NonNull TransitSource source, @NonNull String stopKey, double lat, double lon,
                                @NonNull String stopName) throws GtiException
  {
    final String key = source.getId() + '|' + stopKey;
    synchronized (sStationCache)
    {
      if (sStationCache.containsKey(key))
        return sStationCache.get(key);
    }
    final GtiStation station = source.findStation(lat, lon, stopName);
    synchronized (sStationCache)
    {
      sStationCache.put(key, station);
    }
    return station;
  }

  /**
   * Picks the station that belongs to the stop: the nearest one, except that a station with a matching name wins
   * against one up to {@link #NAME_MATCH_BONUS_M} metres nearer. This matters at big interchanges, where the map's
   * stop for one platform can lie closer to a neighbouring station's entrance.
   */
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

  /** The distance between two points along the earth's surface. */
  static double distanceMeters(double lat1, double lon1, double lat2, double lon2)
  {
    final double dLat = Math.toRadians(lat2 - lat1);
    final double dLon = Math.toRadians(lon2 - lon1);
    final double a = Math.pow(Math.sin(dLat / 2), 2)
                   + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
    return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a)));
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
