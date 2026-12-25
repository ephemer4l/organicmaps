package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.hvv.HvvRoads;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.hvv.HvvWalks;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Lets the walks of a connection begin and end where its buses stop, and at the entrances of its underground stations.
 * The sources take a stop to be in the middle of its street, or even on the other side. So some of their walks go to
 * the next crossing and back, although the destination is right behind the stop.
 *
 * <p>The downloaded maps know where the pole of a stop is. Without a pole, the walk begins next to the lanes, on the
 * side that the direction of the bus tells. An underground station mostly has entrances on both sides of its street, so
 * the right one saves crossing it.
 */
@WorkerThread
final class HvvCurbs
{
  /** What the maps know about the streets. */
  interface Streets
  {
    /** The best way on foot from one of some places to one of others, as {@link HvvWalks#nativeFind} finds it. */
    @Nullable
    double[] findWay(@NonNull double[] from, @NonNull double[] to);

    boolean isDrivingOnLeft(double lat, double lon);

    /**
     * The bus stops around a place.
     *
     * @return the name, the latitude and the longitude of each in turn, or null if that can't be told.
     */
    @Nullable
    String[] findStops(double lat, double lon, double radiusMeters);

    /** The entrances of underground stations around a place. */
    @NonNull
    List<HvvExits.Entrance> findEntrances(double lat, double lon, double radiusMeters);

    /** Whether a way leads through a place where the user doesn't get through. */
    boolean isBlocked(@NonNull double[] path);
  }

  private static final Streets MAPS = new Streets() {
    @Nullable
    @Override
    public double[] findWay(@NonNull double[] from, @NonNull double[] to)
    {
      return OfflineWalks.findOnMaps(from, to);
    }

    @Override
    public boolean isDrivingOnLeft(double lat, double lon)
    {
      return HvvWalks.nativeIsDrivingOnLeft(lat, lon);
    }

    @Nullable
    @Override
    public String[] findStops(double lat, double lon, double radiusMeters)
    {
      return HvvRoads.nativeFindStops(lat, lon, radiusMeters);
    }

    @NonNull
    @Override
    public List<HvvExits.Entrance> findEntrances(double lat, double lon, double radiusMeters)
    {
      return HvvExits.parse(HvvRouteLayer.nativeGetStationEntrances(lat, lon, radiusMeters));
    }

    @Override
    public boolean isBlocked(@NonNull double[] path)
    {
      return HvvBlocked.isOn(path);
    }
  };

  private static final double M_PER_DEGREE = 111_320;
  private static final Pattern CITY_TRAIN = Pattern.compile("[US] ?[0-9]+[a-z]?");
  /** The pole of a stop is this close to where the source has the stop. */
  private static final double MAX_POLE_M = 60;
  /**
   * The nearest pole is the right one, but a pole of another name counts as if it were this much further away, and one
   * without a name a bit less so.
   */
  private static final double OTHER_NAME_M = 25;
  private static final double NO_NAME_M = 10;
  /** A pole closer to the middle of the lanes than this only marks that there is a stop, but not on which side. */
  private static final double MIN_POLE_ASIDE_M = 2.5;
  /** Without a pole, people are taken to wait this far from the middle of the lanes. */
  private static final double CURB_M = 5;
  /** A stop or a pole this far from the line of the bus isn't next to the street but at a station of its own. */
  private static final double MAX_FROM_STREET_M = 30;
  /** A stop this far on the wrong side of the line isn't just imprecise either. */
  private static final double MAX_WRONG_SIDE_M = 15;
  /** The direction of a bus at a stop is that of its line over this distance. */
  private static final double DIRECTION_M = 20;
  /**
   * A walk from a pole is right even if it is longer than the source's, which may cross a main road on the way. If it
   * is this much longer, the map lacks something.
   */
  private static final double MAX_LONGER_M = 200;
  /** A walk that begins at a guessed place has to be this much shorter than the source's. */
  private static final double MIN_GAIN_M = 10;
  /**
   * A station of the underground or the S-Bahn has an entrance this close to the middle of its platforms. Entrances
   * further away than that belong to another station if there is none.
   */
  private static final double NEAREST_ENTRANCE_M = 110;
  private static final double MAX_ENTRANCE_M = 250;
  /** The way through a station is this much longer than the straight line, with its corners and stairs. */
  private static final double STATION_DETOUR = 1.3;

  /** Where a walk begins or ends. */
  static final class Place
  {
    final double mLat;
    final double mLon;
    /** How far it is from there to where the vehicle stops, through the station. */
    final double mMeters;
    /** Whether the place is known, as the user's own is and that of a pole, and not guessed. */
    final boolean mIsKnown;

    Place(double lat, double lon, boolean isKnown)
    {
      this(lat, lon, 0, isKnown);
    }

    Place(double lat, double lon, double meters, boolean isKnown)
    {
      mLat = lat;
      mLon = lon;
      mMeters = meters;
      mIsKnown = isKnown;
    }
  }

  private HvvCurbs() {}

  /** The connections that a source found, with better walks where the downloaded maps have them. */
  @NonNull
  static List<GtiRoute> apply(@NonNull List<GtiRoute> routes, @NonNull TransitSource.Start from,
                              @NonNull TransitSource.Destination to, @NonNull TransitSource source)
  {
    // The mock's connections lie nowhere near the user.
    return source.isMadeUp() ? routes : apply(routes, from, to, source.getPlanningPace(), MAPS);
  }

  /**
   * Finds ways from anywhere to where a walk leads.
   *
   * @param next the ride that the walk leads to, or null if it leads to the destination.
   */
  @NonNull
  static HvvDetour.Finder finderTo(@NonNull GtiLeg walk, @Nullable GtiLeg next)
  {
    final double[] path = walk.getPath();
    final double[] end = {path[path.length - 2], path[path.length - 1]};
    return (lat, lon, closed) -> {
      final List<Place> stop = next == null ? null : placesAt(next, true, MAPS);
      final double[] goals = toArray(stop == null ? placeOf(end[0], end[1]) : stop);
      final double[] way = HvvWalks.nativeFind(new double[] {lat, lon, 0}, goals, closed);
      return way == null || way.length < 4 ? way : HvvGeo.join(way, end);
    };
  }

  /**
   * @param from where the connections begin.
   * @param to where they lead.
   * @param pace how fast the source of the connections takes the user to walk, in meters per second.
   */
  @VisibleForTesting
  @NonNull
  static List<GtiRoute> apply(@NonNull List<GtiRoute> routes, @NonNull TransitSource.Start from,
                              @NonNull TransitSource.Destination to, double pace, @NonNull Streets streets)
  {
    final List<GtiRoute> result = new ArrayList<>();
    for (GtiRoute route : routes)
    {
      final List<GtiLeg> legs = new ArrayList<>(route.getLegs());
      for (int i = 0; i < legs.size(); i++)
      {
        final GtiLeg before = i == 0 ? null : legs.get(i - 1);
        final GtiLeg after = i + 1 == legs.size() ? null : legs.get(i + 1);
        final boolean isBesideRide = before != null || after != null;
        // A search from a stop begins at its platforms, and only the source knows those.
        if (!isBesideRide || !isOnStreet(legs.get(i)) || (before == null && from.mStopId != null))
          continue;
        final List<Place> begin = before == null ? placeOf(from.mLat, from.mLon) : placesAt(before, false, streets);
        final List<Place> end = after == null ? placeOf(to.mLat, to.mLon) : placesAt(after, true, streets);
        // From one train to another, the way may well stay inside the station.
        if (begin != null && end != null && !(isTrain(before) && isTrain(after)))
          legs.set(i, betterWalk(legs.get(i), before, begin, after, end, pace, streets));
      }
      result.add(route.withLegs(legs));
    }
    return result;
  }

  /** Whether a leg is a walk on the street, as far as the source knows, and not just the way along a platform. */
  private static boolean isOnStreet(@NonNull GtiLeg leg)
  {
    return !leg.isRide() && !"CHANGE_SAME_PLATFORM".equals(leg.getType()) && !leg.knowsLevels()
        && leg.getPath().length >= 4;
  }

  /**
   * The walk between the places where the buses at its ends stop, or the given one if that is better.
   *
   * @param before the ride that ends where the walk begins, or null if it begins where the user is.
   * @param after the ride that begins where the walk ends, or null if it ends at the destination.
   */
  @NonNull
  private static GtiLeg betterWalk(@NonNull GtiLeg walk, @Nullable GtiLeg before, @NonNull List<Place> begin,
                                   @Nullable GtiLeg after, @NonNull List<Place> end, double pace,
                                   @NonNull Streets streets)
  {
    final double[] way = streets.findWay(toArray(begin), toArray(end));
    if (way == null || way.length < 4)
      return walk;
    // The rides end and begin at the stops themselves.
    final double[] path = betweenRides(before, way, after);
    final double length = new HvvGeo.Path(path).length();
    final double known = new HvvGeo.Path(walk.getPath()).length();
    if (length > known + (begin.get(0).mIsKnown && end.get(0).mIsKnown ? MAX_LONGER_M : -MIN_GAIN_M)
        && !streets.isBlocked(walk.getPath()))
      return walk;
    // A change takes the time that the source gives it. Who gets there sooner has some more of it to spare.
    final GtiLeg better = before != null && after != null
                            ? walk.withPath(path)
                            : walk.withWay(path, Math.round(length / pace), before != null);
    // The walk comes up to the street at the entrance that it was found from.
    return isTrain(before) ? better.withWalk(walk.getStreetName(), new double[] {way[0], way[1]}, true) : better;
  }

  private static boolean isTrain(@Nullable GtiLeg leg)
  {
    return leg != null && "TRAIN".equals(leg.getType());
  }

  @NonNull
  private static List<Place> placeOf(double lat, double lon)
  {
    return Collections.singletonList(new Place(lat, lon, true));
  }

  /** The places as {@link HvvWalks#nativeFind} takes them. */
  @NonNull
  private static double[] toArray(@NonNull List<Place> places)
  {
    final double[] result = new double[places.size() * 3];
    for (int i = 0; i < places.size(); i++)
    {
      result[3 * i] = places.get(i).mLat;
      result[3 * i + 1] = places.get(i).mLon;
      result[3 * i + 2] = places.get(i).mMeters;
    }
    return result;
  }

  @NonNull
  private static double[] betweenRides(@Nullable GtiLeg before, @NonNull double[] way, @Nullable GtiLeg after)
  {
    double[] path = way;
    if (before != null)
    {
      final double[] line = before.getPath();
      path = HvvGeo.join(new double[] {line[line.length - 2], line[line.length - 1]}, path);
    }
    if (after != null)
      path = HvvGeo.join(path, new double[] {after.getPath()[0], after.getPath()[1]});
    return path;
  }

  /** The street at a stop, as the bus drives along it, with the stop's place on it. */
  private static final class Street
  {
    private final double mLat;
    private final double mLon;
    private final double mCos;
    /** The direction of the bus. */
    private final double mEast;
    private final double mNorth;
    /** 1 if the doors are on the right, or -1 if they are on the left. */
    private final int mSide;

    Street(double lat, double lon, double east, double north, int side)
    {
      mLat = lat;
      mLon = lon;
      mCos = Math.cos(Math.toRadians(lat));
      mEast = east;
      mNorth = north;
      mSide = side;
    }

    /** How far ahead a place is, in meters. */
    double aheadOf(double lat, double lon)
    {
      return x(lon) * mEast + y(lat) * mNorth;
    }

    /** How far a place is to the side of the doors, in meters. It is negative on the other side. */
    double asideOf(double lat, double lon)
    {
      return (x(lon) * mNorth - y(lat) * mEast) * mSide;
    }

    @NonNull
    double[] at(double ahead, double aside)
    {
      final double out = aside * mSide;
      return new double[] {mLat + (ahead * mNorth - out * mEast) / M_PER_DEGREE,
                           mLon + (ahead * mEast + out * mNorth) / (mCos * M_PER_DEGREE)};
    }

    private double x(double lon)
    {
      return (lon - mLon) * mCos * M_PER_DEGREE;
    }

    private double y(double lat)
    {
      return (lat - mLat) * M_PER_DEGREE;
    }
  }

  /**
   * Where people get into a ride from the street, or where they get back to it at its end: at the pole of its stop, or
   * at any entrance of its station.
   *
   * @return the places, or null if the maps can't tell.
   */
  @Nullable
  private static List<Place> placesAt(@NonNull GtiLeg ride, boolean atBegin, @NonNull Streets streets)
  {
    if (isTrain(ride))
      return entrancesAt(ride, atBegin, streets);
    final Place place = placeAt(ride, atBegin, streets);
    return place == null ? null : Collections.singletonList(place);
  }

  /** The entrances of an underground or S-Bahn station. Other stations have doors, and the source may know them. */
  @Nullable
  private static List<Place> entrancesAt(@NonNull GtiLeg ride, boolean atBegin, @NonNull Streets streets)
  {
    final double[] line = ride.getPath();
    if (line.length < 2 || ride.getLine() == null || !CITY_TRAIN.matcher(ride.getLine()).matches())
      return null;
    final double lat = line[atBegin ? 0 : line.length - 2];
    final double lon = line[atBegin ? 1 : line.length - 1];
    final List<Place> places = new ArrayList<>();
    double nearest = Double.MAX_VALUE;
    for (HvvExits.Entrance entrance : streets.findEntrances(lat, lon, MAX_ENTRANCE_M))
    {
      final double meters = HvvDepartures.distanceMeters(lat, lon, entrance.mLat, entrance.mLon);
      nearest = Math.min(nearest, meters);
      if (meters <= MAX_ENTRANCE_M)
        places.add(new Place(entrance.mLat, entrance.mLon, meters * STATION_DETOUR, true));
    }
    return nearest <= NEAREST_ENTRANCE_M ? places : null;
  }

  /**
   * Where people wait for the bus of a ride at its beginning, or where they get off at its end.
   *
   * @return the place, or null for other vehicles.
   */
  @VisibleForTesting
  @Nullable
  static Place placeAt(@NonNull GtiLeg ride, boolean atBegin, @NonNull Streets streets)
  {
    final double[] line = ride.getPath();
    final int n = line.length / 2;
    if (!ride.isRide() || !"BUS".equals(ride.getType()) || n < 2)
      return null;
    final double lat = line[atBegin ? 0 : 2 * n - 2];
    final double lon = line[atBegin ? 1 : 2 * n - 1];
    final Street street = streetAt(line, atBegin, streets.isDrivingOnLeft(lat, lon) ? -1 : 1);
    if (street == null)
      return null;

    final double[] pole = findPole(street, lat, lon, atBegin ? ride.getFromName() : ride.getToName(), streets);
    if (pole != null)
      return new Place(pole[0], pole[1], true);
    final double ahead = street.aheadOf(lat, lon);
    final double aside = street.asideOf(lat, lon);
    if (aside < -MAX_WRONG_SIDE_M || aside > MAX_FROM_STREET_M)
      return new Place(lat, lon, false);
    final double[] curb = street.at(ahead, Math.max(aside, CURB_M));
    return new Place(curb[0], curb[1], false);
  }

  /** The street at one end of a ride's line, or null if the line goes nowhere. */
  @Nullable
  private static Street streetAt(@NonNull double[] line, boolean atBegin, int side)
  {
    final int n = line.length / 2;
    final HvvGeo.Path path = new HvvGeo.Path(line);
    final int first = atBegin ? 0 : n - 1;
    final int next = atBegin ? 1 : n - 2;
    // The line of a ride can lead from the stop to the street and back.
    final boolean isStep = n > 2 && Math.abs(path.alongAt(first) - path.alongAt(next)) <= MAX_FROM_STREET_M;
    final double at = path.alongAt(isStep ? next : first);
    final double[] a = path.pointAt(atBegin ? at : Math.max(0, at - DIRECTION_M));
    final double[] b = path.pointAt(atBegin ? Math.min(path.length(), at + DIRECTION_M) : at);
    final double east = (b[1] - a[1]) * Math.cos(Math.toRadians(a[0]));
    final double north = b[0] - a[0];
    final double length = Math.hypot(east, north);
    if (length == 0)
      return null;
    final double[] on = atBegin ? a : b;
    return new Street(on[0], on[1], east / length, north / length, side);
  }

  /**
   * The pole of a stop, which is on the side of the doors. The name helps to find it, but some stops have another one
   * on the map, or none.
   */
  @Nullable
  private static double[] findPole(@NonNull Street street, double lat, double lon, @Nullable String name,
                                   @NonNull Streets streets)
  {
    final String[] fields = streets.findStops(lat, lon, MAX_POLE_M);
    final String wanted = name == null ? "" : HvvDepartures.normalize(name);
    double[] best = null;
    double bestDistance = MAX_POLE_M;
    for (int i = 0; fields != null && i + 2 < fields.length; i += 3)
    {
      final double poleLat = Double.parseDouble(fields[i + 1]);
      final double poleLon = Double.parseDouble(fields[i + 2]);
      final double aside = street.asideOf(poleLat, poleLon);
      if (aside < MIN_POLE_ASIDE_M || aside > MAX_FROM_STREET_M)
        continue;
      final String poleName = HvvDepartures.normalize(fields[i]);
      final double penalty = poleName.isEmpty()                         ? NO_NAME_M
                           : HvvDepartures.namesMatch(wanted, poleName) ? 0
                                                                        : OTHER_NAME_M;
      final double distance = Math.abs(street.aheadOf(poleLat, poleLon) - street.aheadOf(lat, lon)) + penalty;
      if (distance < bestDistance)
      {
        best = new double[] {poleLat, poleLon};
        bestDistance = distance;
      }
    }
    return best;
  }
}
