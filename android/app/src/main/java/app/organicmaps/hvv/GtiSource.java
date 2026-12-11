package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import java.util.List;
import org.json.JSONException;

/** Hochbahn's GTI for a user with a Geofox login, or its mock for the username "mock". */
final class GtiSource implements TransitSource
{
  static final String ID = "gti";
  private static final int MAX_STATION_RESULTS = 10;
  private static final long REFRESH_INTERVAL_MS = 30_000;

  @NonNull
  private final GtiClient mClient;

  GtiSource(@NonNull GtiClient client)
  {
    mClient = client;
  }

  @NonNull
  @Override
  public String getId()
  {
    return ID;
  }

  @WorkerThread
  @Nullable
  @Override
  public GtiStation findStation(double lat, double lon, @NonNull String stopName) throws GtiException
  {
    return HvvDepartures.pickStation(
        mClient.findStationsNear(lat, lon, HvvDepartures.MAX_STATION_DISTANCE_M, MAX_STATION_RESULTS), stopName);
  }

  @WorkerThread
  @NonNull
  @Override
  public List<GtiDeparture> getDepartures(@NonNull GtiStation station, int maxDepartures, int lookAheadMinutes)
      throws GtiException
  {
    return mClient.getDepartures(station, maxDepartures, lookAheadMinutes);
  }

  /**
   * GTI wants both ends as it knows them, so a position becomes the nearest address that checkName finds, and a stop
   * becomes its station. A stop of one of GTI's own rides is passed on as the station it is.
   */
  @WorkerThread
  @NonNull
  @Override
  public List<GtiRoute> getRoutes(@NonNull Start from, @NonNull Destination to, int count, @NonNull Options options)
      throws GtiException
  {
    try
    {
      final GtiPlace start = from.mStopId != null && from.mStopName != null
                               ? GtiPlace.fromStation(new GtiStation(from.mStopId, from.mStopName, null, null,
                                                                     from.mLat, from.mLon, 0))
                               : placeAt(from.mLat, from.mLon);
      final GtiStation station =
          to.mIsStop ? HvvDepartures.findStation(this, to.mKey, to.mLat, to.mLon, to.mName) : null;
      final GtiPlace dest = station != null ? GtiPlace.fromStation(station) : placeAt(to.mLat, to.mLon);
      return mClient.getRoutes(start, dest, count, options);
    }
    catch (JSONException e)
    {
      throw new GtiException(GtiException.Kind.SERVER, "Could not describe a place to GTI", e);
    }
  }

  @Override
  public boolean isMadeUp()
  {
    return mClient.isMock();
  }

  /** Asks departureCourse. The mock's rides are made up, and GTI knows nothing of them. */
  @WorkerThread
  @Nullable
  @Override
  public GtiLeg refreshRide(@NonNull GtiLeg ride) throws GtiException
  {
    return mClient.isMock() ? null : mClient.getCourse(ride);
  }

  /** The address that GTI knows at a point, or the bare point if it knows none. */
  @WorkerThread
  @NonNull
  private GtiPlace placeAt(double lat, double lon) throws GtiException, JSONException
  {
    final GtiPlace place = mClient.findPlaceAt(lat, lon);
    return place != null ? place : GtiPlace.atCoordinate(lat, lon);
  }

  @Override
  public long getRefreshIntervalMs()
  {
    return REFRESH_INTERVAL_MS;
  }

  @NonNull
  @Override
  public String getCreditName()
  {
    return "HVV";
  }

  @NonNull
  @Override
  public String getCreditUrl()
  {
    return "https://www.hvv.de";
  }
}
