package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.BuildConfig;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Where the HVV sections get their data: Hochbahn's GTI for a user with a Geofox login, and Transitous for everyone
 * else. Outside the HVV area Transitous is the only source. Without internet, HVV's timetable in the app plans
 * connections inside the area. They all answer in the same model classes.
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

    boolean isSamePlace(@NonNull Destination other)
    {
      return mKey.equals(other.mKey);
    }

    @NonNull
    JSONObject toJson() throws JSONException
    {
      final JSONObject json = new JSONObject();
      json.put("key", mKey);
      json.put("lat", mLat);
      json.put("lon", mLon);
      json.put("name", mName);
      json.put("isStop", mIsStop);
      return json;
    }

    @NonNull
    static Destination fromJson(@NonNull JSONObject json) throws JSONException
    {
      return new Destination(json.getString("key"), json.getDouble("lat"), json.getDouble("lon"),
                             json.getString("name"), json.optBoolean("isStop", false));
    }
  }

  /**
   * Where a search for connections begins: a point, or a stop that the source named itself. A search from a stop
   * starts right at its platforms, so it can also keep the user on the vehicle that brings them there.
   */
  final class Start
  {
    final double mLat;
    final double mLon;
    /** The source's id for the stop, or null for a point. */
    @Nullable
    final String mStopId;
    @Nullable
    final String mStopName;

    private Start(double lat, double lon, @Nullable String stopId, @Nullable String stopName)
    {
      mLat = lat;
      mLon = lon;
      mStopId = stopId;
      mStopName = stopName;
    }

    @NonNull
    static Start atPoint(double lat, double lon)
    {
      return new Start(lat, lon, null, null);
    }

    /** A stop of a ride from this source. Without an id it is the point where it lies. */
    @NonNull
    static Start atStop(@NonNull GtiLeg.Stop stop)
    {
      return new Start(stop.getLat(), stop.getLon(), stop.getId(), stop.getName());
    }
  }

  /** When to travel and on what. */
  final class Options
  {
    static final Options NOW = new Options(0, false, false);

    /** The moment to leave at, or to arrive by, or 0 for leaving now. */
    final long mTimeMillis;
    final boolean mArriveBy;
    /** Whether only the trains that the Deutschlandticket covers count. That leaves out the long-distance ones. */
    final boolean mRegionalOnly;

    Options(long timeMillis, boolean arriveBy, boolean regionalOnly)
    {
      mTimeMillis = timeMillis;
      mArriveBy = arriveBy && timeMillis != 0;
      mRegionalOnly = regionalOnly;
    }

    /** The same options for leaving at the given moment. */
    @NonNull
    Options leavingAt(long timeMillis)
    {
      return new Options(timeMillis, false, mRegionalOnly);
    }
  }

  /** The source that the saved credentials call for: GTI with a login, Transitous without one. */
  @NonNull
  static TransitSource current(@NonNull Context context)
  {
    final GtiCredentials credentials = GtiCredentials.load(context);
    if (credentials == null)
      return transitous();
    return new GtiSource(new GtiClient(credentials.getUser(), credentials.getPassword(), HvvDepartures.gtiLanguage()));
  }

  @NonNull
  static TransitSource transitous()
  {
    return new TransitousSource(BuildConfig.VERSION_NAME, HvvDepartures.gtiLanguage());
  }

  /** The timetable on the phone, for planning without internet. */
  @NonNull
  static TransitSource offline(@NonNull Context context)
  {
    return new OfflineSource(context, HvvDepartures.gtiLanguage());
  }

  /** The source for a stop: the current one inside the HVV area, and Transitous elsewhere. */
  @NonNull
  static TransitSource forPlace(@NonNull Context context, double lat, double lon)
  {
    return HvvDepartures.isInArea(lat, lon) ? current(context) : transitous();
  }

  /** The source for a search: the current one when both ends lie in the HVV area, and Transitous otherwise. */
  @NonNull
  static TransitSource forTrip(@NonNull Context context, double fromLat, double fromLon, double toLat, double toLon)
  {
    return HvvDepartures.isInArea(fromLat, fromLon) && HvvDepartures.isInArea(toLat, toLon) ? current(context)
                                                                                            : transitous();
  }

  /**
   * The source with the given id, so that a followed connection keeps asking the source that found it.
   *
   * @return the source, or null if it can't be had any more. GTI can't be had once the login is removed, and the
   *     timetable can't be had on a phone without one.
   */
  @Nullable
  static TransitSource byId(@NonNull Context context, @NonNull String id)
  {
    if (id.equals(TransitousSource.ID))
      return transitous();
    if (id.equals(OfflineSource.ID))
      return OfflineStore.get(context).headers().isEmpty() ? null : offline(context);
    if (id.equals(GtiSource.ID))
    {
      final TransitSource current = current(context);
      return current.getId().equals(id) ? current : null;
    }
    return null;
  }

  /**
   * The source that found a ride of a followed connection. The form of the name that a source gives a trip tells.
   *
   * @param planned the source of the connection, for a ride without such a name.
   * @return the source, or null if it can't be had any more.
   */
  @Nullable
  static TransitSource ofRide(@NonNull Context context, @NonNull GtiLeg ride, @NonNull TransitSource planned)
  {
    final String id = idOfRide(ride);
    return id == null || id.equals(planned.getId()) ? planned : byId(context, id);
  }

  /** The id of the source that found a ride, or null if the ride has no name for its trip. */
  @Nullable
  static String idOfRide(@NonNull GtiLeg ride)
  {
    final String trip = ride.getTripId();
    if (trip == null)
      return null;
    // GTI's rides keep a key in JSON.
    if (trip.startsWith("{"))
      return GtiSource.ID;
    return trip.startsWith(OfflineSource.TRIP_PREFIX) ? OfflineSource.ID : TransitousSource.ID;
  }

  /** The source to ask when this one finds no connection. GTI only knows the HVV area, so Transitous comes after it. */
  @Nullable
  static TransitSource fallbackFor(@NonNull TransitSource source)
  {
    return source.getId().equals(GtiSource.ID) && !source.isMadeUp() ? transitous() : null;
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

  /**
   * The connections to a place, in the order they leave. They leave from now on, or from the time the options name,
   * or arrive by that time.
   */
  @WorkerThread
  @NonNull
  List<GtiRoute> getRoutes(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options)
      throws GtiException;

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

  /** How fast the source takes the user to walk when it times the walks of a connection, in meters per second. */
  default double getPlanningPace()
  {
    return HvvPace.get();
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
