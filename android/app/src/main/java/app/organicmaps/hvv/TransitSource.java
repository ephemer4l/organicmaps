package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.BuildConfig;
import java.util.List;

/**
 * Where the HVV sections get their data: Hochbahn's GTI for a user with a Geofox login, and Transitous for everyone
 * else. Both answer in the same model classes.
 */
interface TransitSource
{
  /** A place that connections are searched to. */
  final class Destination
  {
    /** The place's key as {@link HvvDepartures#stopKey} makes it. */
    @NonNull
    final String mKey;
    final double mLat;
    final double mLon;
    @NonNull
    final String mName;
    /** Whether the place is a public transport stop, which a source may know as a station. */
    final boolean mIsStop;

    Destination(@NonNull String key, double lat, double lon, @NonNull String name, boolean isStop)
    {
      mKey = key;
      mLat = lat;
      mLon = lon;
      mName = name;
      mIsStop = isStop;
    }
  }

  /** The source that the saved credentials call for: GTI with a login, Transitous without one. */
  @NonNull
  static TransitSource current(@NonNull Context context)
  {
    final String language = HvvDepartures.gtiLanguage();
    final GtiCredentials credentials = GtiCredentials.load(context);
    if (credentials == null)
      return new TransitousSource(BuildConfig.VERSION_NAME, language);
    return new GtiSource(new GtiClient(credentials.getUser(), credentials.getPassword(), language));
  }

  /** Tells the sources apart in caches. */
  @NonNull
  String getId();

  /**
   * Finds the station that a stop on the map belongs to.
   *
   * @return the station, or null if the source knows none close enough.
   */
  @WorkerThread
  @Nullable
  GtiStation findStation(double lat, double lon, @NonNull String stopName) throws GtiException;

  @WorkerThread
  @NonNull
  List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int lookAheadMinutes)
      throws GtiException;

  /** The next connections from a position to a place, in the order they leave. */
  @WorkerThread
  @NonNull
  List<GtiRoute> getRoutes(double fromLat, double fromLon, @NonNull Destination to, int count) throws GtiException;

  /**
   * Asks again about a ride of a connection that this source found, for its live times while the connection is
   * followed.
   *
   * @return the ride with the latest times, or null if the source can't tell.
   */
  @WorkerThread
  @Nullable
  GtiLeg refreshRide(@NonNull GtiLeg ride) throws GtiException;

  /**
   * Whether the connections are made up, as the mock's are. They lie nowhere near where the user really goes, so
   * following one goes by the timetable alone.
   */
  default boolean isMadeUp()
  {
    return false;
  }

  /** How often a departure board from this source is refreshed while it is on screen. */
  long getRefreshIntervalMs();

  /** Who the data comes from, for the credit under the sections. */
  @NonNull
  String getCreditName();

  /** The page that the credit links to. */
  @NonNull
  String getCreditUrl();
}
