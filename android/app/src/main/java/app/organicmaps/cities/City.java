package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.json.JSONException;

/**
 * A city or a region whose public transport the app gets from an API of its own. docs/ADDING_A_CITY.md tells how to add
 * one: extend this class, and put the new city on the list in {@link Cities}.
 *
 * <p>Override the methods that the API has an answer for. Whatever a city leaves out comes from Transitous, and so does
 * everything while the API fails. The app adds the walks, draws the rides on the map, and asks for new times.
 *
 * <p>The methods run in the background, one at a time, and they can throw what goes wrong.
 */
public abstract class City
{
  @NonNull
  private final String mId;
  @NonNull
  private final String mCreditName;
  @NonNull
  private final String mCreditUrl;

  /**
   * @param id a short name in small letters, such as "berlin". It has to stay the same, since trips are saved with it.
   * @param creditName who the data comes from. The app shows it next to the data.
   * @param creditUrl the page that the credit links to.
   */
  protected City(@NonNull String id, @NonNull String creditName, @NonNull String creditUrl)
  {
    if (!id.matches("[a-z0-9-]+"))
      throw new IllegalArgumentException("The id \"" + id + "\" may only have small letters, digits, and hyphens");
    mId = id;
    mCreditName = creditName;
    mCreditUrl = creditUrl;
  }

  @NonNull
  public final String getId()
  {
    return mId;
  }

  @NonNull
  public final String getCreditName()
  {
    return mCreditName;
  }

  @NonNull
  public final String getCreditUrl()
  {
    return mCreditUrl;
  }

  /**
   * Whether the API knows the public transport at a place. It is asked for connections if both of their ends are
   * covered. {@link #isWithin} is enough for most cities.
   */
  public abstract boolean covers(double lat, double lon);

  /**
   * The stops within a few hundred meters of a place. The app picks the one that belongs to the stop on the map.
   *
   * @return the stops in any order, or null to leave departures to Transitous.
   */
  @Nullable
  public List<Stop> findStops(@NonNull Api api, double lat, double lon) throws IOException, JSONException
  {
    return null;
  }

  /**
   * What leaves from a stop.
   *
   * @param stop one that {@link #findStops} has found.
   * @param minutes how far to look ahead.
   * @return the departures in any order, or null to leave them to Transitous.
   */
  @Nullable
  public List<Departure> findDepartures(@NonNull Api api, @NonNull Stop stop, int minutes)
      throws IOException, JSONException
  {
    return null;
  }

  /**
   * The connections between two places, each of them as its rides in order. Walks don't belong there, since the app
   * finds them on its own maps.
   *
   * @return the connections in any order, or null to leave them to Transitous.
   */
  @Nullable
  public List<List<Ride>> findConnections(@NonNull Api api, @NonNull Search search) throws IOException, JSONException
  {
    return null;
  }

  /**
   * The whole trip of a ride, from its first stop to its last one, with the latest times. While somebody follows a
   * connection, the app asks for it once or twice a minute, and it shows the vehicle on the map by its times.
   *
   * @param tripId the name that {@link Ride#withTrip} gave the trip.
   * @return the trip, or null if the API can't tell. The app then gets the latest times from {@link #findConnections}.
   */
  @Nullable
  public Ride findTrip(@NonNull Api api, @NonNull String tripId) throws IOException, JSONException
  {
    return null;
  }

  /**
   * What the user has to enter before the API answers, such as "API key", or "User" and "Password". The app stores it
   * encrypted, and {@link Api#getKey} returns it. Until it is there, everything comes from Transitous.
   */
  @NonNull
  public List<String> getKeys()
  {
    return Collections.emptyList();
  }

  /** The page where users get the keys. */
  @NonNull
  public String getKeysUrl()
  {
    return mCreditUrl;
  }

  /** Whether a place is within some kilometers of a center. */
  protected static boolean isWithin(double kilometers, double lat, double lon, double centerLat, double centerLon)
  {
    final double north = (lat - centerLat) * 111.32;
    final double east = (lon - centerLon) * 111.32 * Math.cos(Math.toRadians(centerLat));
    return Math.hypot(north, east) <= kilometers;
  }
}
