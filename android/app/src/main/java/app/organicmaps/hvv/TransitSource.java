package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.BuildConfig;
import app.organicmaps.cities.Cities;
import app.organicmaps.cities.City;
import app.organicmaps.cities.HttpApi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Where the app gets its public transport from: Hochbahn's GTI in the HVV area for a user with a Geofox login, the API
 * of a {@link City} that covers the place, and Transitous everywhere else. Without internet, HVV's timetable in the app
 * plans connections inside the HVV area. They all answer in the same model classes.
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
    /**
     * The lines that the user doesn't want to take. The timetable on the phone searches without them. No server does,
     * so the connections that take one of them are left out of its answer.
     */
    @NonNull
    final Set<String> mWithoutLines;

    Options(long timeMillis, boolean arriveBy, boolean regionalOnly)
    {
      this(timeMillis, arriveBy, regionalOnly, Collections.emptySet());
    }

    private Options(long timeMillis, boolean arriveBy, boolean regionalOnly, @NonNull Set<String> withoutLines)
    {
      mTimeMillis = timeMillis;
      mArriveBy = arriveBy && timeMillis != 0;
      mRegionalOnly = regionalOnly;
      mWithoutLines = withoutLines;
    }

    /** The same options for leaving at the given moment. */
    @NonNull
    Options leavingAt(long timeMillis)
    {
      return new Options(timeMillis, false, mRegionalOnly, mWithoutLines);
    }

    /** The same options for somebody who doesn't want to take some lines. */
    @NonNull
    Options withoutLines(@NonNull Set<String> lines)
    {
      return new Options(mTimeMillis, mArriveBy, mRegionalOnly, Collections.unmodifiableSet(new HashSet<>(lines)));
    }

    /** The connections that don't take any of the lines that the user doesn't want to take. */
    @NonNull
    List<GtiRoute> leaveOut(@NonNull List<GtiRoute> routes)
    {
      if (mWithoutLines.isEmpty())
        return routes;
      final List<GtiRoute> others = new ArrayList<>();
      for (GtiRoute route : routes)
      {
        boolean isWanted = true;
        for (GtiLeg ride : route.getRides())
        {
          for (String line : mWithoutLines)
            isWanted &= ride.getLine() == null || !OfflineRide.isSameLine(line, ride.getLine());
        }
        if (isWanted)
          others.add(route);
      }
      return others;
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

  /** The API of a city on the list that covers all of the given places, or null if there is none with its keys. */
  @Nullable
  static TransitSource city(@NonNull Context context, @NonNull double... latLons)
  {
    for (City city : Cities.getAll())
    {
      boolean covers = true;
      for (int i = 0; covers && i + 1 < latLons.length; i += 2)
        covers = city.covers(latLons[i], latLons[i + 1]);
      final TransitSource source = covers ? of(context, city) : null;
      if (source != null)
        return source;
    }
    return null;
  }

  /** The source for a city, or null while one of its keys is missing. */
  @Nullable
  static TransitSource of(@NonNull Context context, @NonNull City city)
  {
    final Map<String, String> keys = CityKeys.load(context, city);
    if (keys == null)
      return null;
    return new CitySource(city, new HttpApi(BuildConfig.VERSION_NAME, Locale.getDefault().getLanguage(), keys));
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

  /** The source for a stop: GTI in the HVV area with a login, else the city that covers it, and else Transitous. */
  @NonNull
  static TransitSource forPlace(@NonNull Context context, double lat, double lon)
  {
    return forPlaces(context, lat, lon);
  }

  /** The source for a search. It has to know both ends, so Transitous is asked for anything longer. */
  @NonNull
  static TransitSource forTrip(@NonNull Context context, double fromLat, double fromLon, double toLat, double toLon)
  {
    return forPlaces(context, fromLat, fromLon, toLat, toLon);
  }

  @NonNull
  static TransitSource forPlaces(@NonNull Context context, @NonNull double... latLons)
  {
    boolean isInArea = true;
    for (int i = 0; i + 1 < latLons.length; i += 2)
      isInArea &= HvvDepartures.isInArea(latLons[i], latLons[i + 1]);
    final TransitSource current = isInArea ? current(context) : transitous();
    if (!current.getId().equals(TransitousSource.ID))
      return current;
    final TransitSource city = city(context, latLons);
    return city == null ? current : city;
  }

  /**
   * The source with the given id, so that a followed connection keeps asking the source that found it.
   *
   * @return the source, or null if it can't be had any more. GTI and a city can't be had once their login is removed,
   *     and the timetable can't be had on a phone without one.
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
    final String cityId = CitySource.cityOf(id);
    final City city = cityId == null ? null : Cities.byId(cityId);
    return city == null ? null : of(context, city);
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
    if (trip.startsWith(OfflineSource.TRIP_PREFIX))
      return OfflineSource.ID;
    final String city = CitySource.idOfTrip(trip);
    return city == null ? TransitousSource.ID : city;
  }

  /** The source to ask when this one finds no connection. Transitous comes after those that only know one area. */
  @Nullable
  static TransitSource fallbackFor(@NonNull TransitSource source)
  {
    final boolean isLocal = source.getId().equals(GtiSource.ID) || isCity(source);
    return isLocal && !source.isMadeUp() ? transitous() : null;
  }

  static boolean isCity(@NonNull TransitSource source)
  {
    return CitySource.cityOf(source.getId()) != null;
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

  /** Whether the source can leave out the long-distance trains, as {@link Options#mRegionalOnly} asks it to. */
  default boolean canLeaveOutLongDistance()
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
