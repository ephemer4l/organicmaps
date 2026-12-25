package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Works out which exit of a station a walk leaves by, from the entrances that the downloaded maps know around the stop
 * where a ride ends. OpenStreetMap often names the entrances of Hamburg's underground stations after the street they
 * open onto, as the signs in the stations do.
 */
final class HvvExits
{
  /** How far around the stop the entrances are looked up; the large stations spread over a few hundred meters. */
  static final double SEARCH_RADIUS_M = 350;
  /** An entrance this close to where a walk comes up to the street is the one it comes up by. */
  private static final double SURFACE_MATCH_M = 60;
  /** A walk routed through the streets passes this close to the entrance it leaves by. */
  private static final double ON_PATH_M = 25;
  /** A walk that the source only gives as a straight line passes no closer to its exit than this. */
  private static final double NEAR_STRAIGHT_PATH_M = 80;
  /** A change between two platforms of one station stays within this distance and leaves by no exit. */
  static final double SAME_STATION_M = 200;

  private HvvExits() {}

  /** One station entrance from the map. */
  static final class Entrance
  {
    @NonNull
    final String mName;
    @NonNull
    final String mRef;
    final double mLat;
    final double mLon;

    Entrance(@NonNull String name, @NonNull String ref, double lat, double lon)
    {
      mName = name;
      mRef = ref;
      mLat = lat;
      mLon = lon;
    }

    /** What the entrance is called, by its name or else by its ref, or null if it has neither. */
    @Nullable
    String getLabel()
    {
      if (!mName.isEmpty())
        return mName;
      return mRef.isEmpty() ? null : mRef;
    }
  }

  /** Reads the strings that the map's entrance lookup returns, four for each entrance. */
  @NonNull
  static List<Entrance> parse(@NonNull String[] fields)
  {
    final List<Entrance> entrances = new ArrayList<>();
    for (int i = 0; i + 3 < fields.length; i += 4)
    {
      try
      {
        entrances.add(new Entrance(fields[i] == null ? "" : fields[i], fields[i + 1] == null ? "" : fields[i + 1],
                                   Double.parseDouble(fields[i + 2]), Double.parseDouble(fields[i + 3])));
      }
      catch (NumberFormatException | NullPointerException e)
      {
        // An entrance without a position can't be placed on the walk.
      }
    }
    return entrances;
  }

  /** The exit that {@link #find} finds by its name or ref, or null if the map has neither. */
  @Nullable
  static String pick(@NonNull List<Entrance> entrances, @NonNull GtiLeg ride, @NonNull GtiLeg walk,
                     @Nullable GtiLeg nextRide)
  {
    final Entrance exit = find(entrances, ride, walk, nextRide);
    return exit == null ? null : exit.getLabel();
  }

  /**
   * Finds the exit that a walk after a ride leaves the station by.
   *
   * @param ride the ride that ends where the walk begins.
   * @param walk the walk.
   * @param nextRide the ride the walk changes to, or null for the walk to the destination.
   * @return the exit, or null if the walk leaves by none that the map knows.
   */
  @Nullable
  static Entrance find(@NonNull List<Entrance> entrances, @NonNull GtiLeg ride, @NonNull GtiLeg walk,
                       @Nullable GtiLeg nextRide)
  {
    if (entrances.isEmpty() || "CHANGE_SAME_PLATFORM".equals(walk.getType()))
      return null;

    // A source that tells the levels of the walk says where it comes up, if it comes up at all.
    if (walk.knowsLevels())
    {
      final double[] surface = walk.getSurfacePoint();
      if (surface == null)
        return null;
      Entrance best = null;
      double bestDistance = SURFACE_MATCH_M;
      for (Entrance entrance : entrances)
      {
        final double distance = HvvDepartures.distanceMeters(surface[0], surface[1], entrance.mLat, entrance.mLon);
        if (distance <= bestDistance)
        {
          best = entrance;
          bestDistance = distance;
        }
      }
      return best;
    }

    // Otherwise only a train can end below or above the street, and only a walk to a bus, a ferry or the
    // destination, or a long one to another train, surely leaves its station.
    if (!"TRAIN".equals(ride.getType()))
      return null;
    final double[] path = walk.getPath();
    if (path.length < 4)
      return null;
    if (nextRide != null && "TRAIN".equals(nextRide.getType())
        && HvvDepartures.distanceMeters(path[0], path[1], path[path.length - 2], path[path.length - 1])
               < SAME_STATION_M)
      return null;

    final HvvGeo.Path line = new HvvGeo.Path(path);
    final boolean straight = line.size() < 3;
    Entrance best = null;
    double bestScore = Double.MAX_VALUE;
    for (Entrance entrance : entrances)
    {
      final HvvGeo.Projection projection = line.project(entrance.mLat, entrance.mLon, 0);
      if (projection == null)
        continue;
      if (straight)
      {
        // The entrance closest to the line, as the line points the way the walk goes.
        if (projection.mDistance <= NEAR_STRAIGHT_PATH_M && projection.mDistance < bestScore)
        {
          best = entrance;
          bestScore = projection.mDistance;
        }
      }
      else if (projection.mDistance <= ON_PATH_M && projection.mAlong < bestScore)
      {
        // The first entrance the walk passes, since it may pass more of them on the street.
        best = entrance;
        bestScore = projection.mAlong;
      }
    }
    return best;
  }
}
