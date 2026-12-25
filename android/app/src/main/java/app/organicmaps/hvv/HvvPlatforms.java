package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Works out where on an underground or S-Bahn train to get on, so that the way out or to the next train is short where
 * the user gets off. The maps know the platforms and the entrances of the stations, but seldom the stairs in between.
 * An exit around one end of the platform is reached from there, and one next to its middle from the middle. For all
 * others, it can't be told.
 */
final class HvvPlatforms
{
  /** A part of the train, as seen in the direction that it leaves in. */
  enum Part
  {
    FRONT,
    MIDDLE,
    BACK
  }

  /** How far around the place where a ride ends its platform is looked up. */
  static final double SEARCH_RADIUS_M = 120;

  /** Other trains stop somewhere along platforms that are much longer than they are. */
  private static final Pattern CITY_TRAIN = Pattern.compile("[US] ?[0-9]+[a-z]?");
  /** The way a train goes at a stop is that of its line over this distance. */
  private static final double DIRECTION_M = 100;
  private static final double MIN_LENGTH_M = 50;
  private static final double MAX_LENGTH_M = 300;
  /** A platform between two tracks is some meters wide, and the line of a ride lies next to it or on it. */
  private static final double MAX_WIDTH_M = 40;
  private static final double MAX_ASIDE_M = 20;
  /** From this part of the way between the middle of the platform and its end on, an exit belongs to the end. */
  private static final double END = 0.5;
  /** Up to this part of that way, an exit right next to the platform belongs to the middle. */
  private static final double MIDDLE = 0.25;
  private static final double MIDDLE_ASIDE_M = 25;
  /** The next train is on a platform of its own, and only one beyond this end is surely reached from there. */
  private static final double OTHER_PLATFORM = 0.8;
  /** Without the platform, only what is this far beyond the place where the ride ends is surely at an end of it. */
  private static final double UNKNOWN_PLATFORM_M = 100;
  /** A train that turns around comes back the way it went in, more or less. */
  private static final double TURNED = -0.7;

  private HvvPlatforms() {}

  /** Reads what the maps have, the number of points of each platform and then their latitudes and longitudes. */
  @NonNull
  static List<double[]> parse(@Nullable double[] numbers)
  {
    if (numbers == null)
      return Collections.emptyList();
    final List<double[]> platforms = new ArrayList<>();
    int at = 0;
    while (at < numbers.length)
    {
      final int end = at + 1 + 2 * (int) numbers[at];
      if (end > numbers.length)
        break;
      platforms.add(Arrays.copyOfRange(numbers, at + 1, end));
      at = end;
    }
    return platforms;
  }

  static boolean isCityTrain(@NonNull GtiLeg ride)
  {
    return ride.getLine() != null && CITY_TRAIN.matcher(ride.getLine()).matches();
  }

  /**
   * The part of the train to get on for a short way to a place.
   *
   * @param platforms the platforms around the place where the ride ends, each as latitude and longitude pairs.
   * @param to where the user goes there, the exit of the station or the next train.
   * @param isExit whether that is an exit.
   * @return the part, or null if it can't be told.
   */
  @Nullable
  static Part partFor(@NonNull GtiLeg ride, @NonNull List<double[]> platforms, @NonNull double[] to, boolean isExit)
  {
    if (!isCityTrain(ride) || ride.getPath().length < 4)
      return null;
    final HvvGeo.Path path = new HvvGeo.Path(ride.getPath());
    final Frame end = Frame.before(path, path.length());
    if (end == null)
      return null;

    // How far the place is ahead of the middle of the platform, where half of its length is 1.
    double ahead = end.aheadOf(to[0], to[1]);
    double aside = end.asideOf(to[0], to[1]);
    final double[] platform = findPlatform(end, platforms);
    if (platform != null)
    {
      ahead = (ahead - platform[0]) / platform[1];
      aside -= platform[2];
    }
    else if (Math.abs(ahead) >= UNKNOWN_PLATFORM_M)
      ahead = Math.signum(ahead);
    else
      return null;

    final Part part;
    if (Math.abs(ahead) >= (isExit ? END : OTHER_PLATFORM))
      part = ahead > 0 ? Part.FRONT : Part.BACK;
    else if (isExit && Math.abs(ahead) <= MIDDLE && Math.abs(aside) <= MIDDLE_ASIDE_M)
      part = Part.MIDDLE;
    else
      return null;
    if (part == Part.MIDDLE || !turnsAround(ride, path))
      return part;
    return part == Part.FRONT ? Part.BACK : Part.FRONT;
  }

  /**
   * The platform at the end of a ride.
   *
   * @return how far its middle is ahead of that end, half of its length, and how far it is to the side, or null.
   */
  @Nullable
  private static double[] findPlatform(@NonNull Frame end, @NonNull List<double[]> platforms)
  {
    double[] best = null;
    for (double[] points : platforms)
    {
      double back = Double.MAX_VALUE;
      double front = -Double.MAX_VALUE;
      double left = Double.MAX_VALUE;
      double right = -Double.MAX_VALUE;
      for (int i = 0; i + 1 < points.length; i += 2)
      {
        final double ahead = end.aheadOf(points[i], points[i + 1]);
        final double aside = end.asideOf(points[i], points[i + 1]);
        back = Math.min(back, ahead);
        front = Math.max(front, ahead);
        left = Math.min(left, aside);
        right = Math.max(right, aside);
      }
      final double length = front - back;
      // One across the line belongs to other trains, and the ride ends somewhere along its own.
      if (length < MIN_LENGTH_M || length > MAX_LENGTH_M || right - left > MAX_WIDTH_M || back > 0 || front < 0)
        continue;
      final double toLine = Math.max(0, Math.max(left, -right));
      final double aside = (left + right) / 2;
      if (toLine <= MAX_ASIDE_M && (best == null || Math.abs(aside) < Math.abs(best[2])))
        best = new double[] {(back + front) / 2, length / 2, aside};
    }
    return best;
  }

  /** Whether the front of the train is its back by the end of the ride, as on the S1 in Blankenese. */
  private static boolean turnsAround(@NonNull GtiLeg ride, @NonNull HvvGeo.Path path)
  {
    final List<GtiLeg.Stop> stops = ride.getStops();
    boolean turned = false;
    double along = 0;
    for (int i = 0; stops != null && i < stops.size(); i++)
    {
      if (!stops.get(i).hasPosition())
        continue;
      final HvvGeo.Projection stop = path.project(stops.get(i).getLat(), stops.get(i).getLon(), along);
      // A train doesn't turn around where the user gets on or off.
      if (stop == null || stop.mAlong < DIRECTION_M || stop.mAlong > path.length() - DIRECTION_M)
        continue;
      along = stop.mAlong;
      final Frame before = Frame.before(path, along);
      final Frame after = Frame.before(path, along + DIRECTION_M);
      if (before != null && after != null && before.mNorth * after.mNorth + before.mEast * after.mEast < TURNED)
        turned = !turned;
    }
    return turned;
  }

  /** A point on the line of a ride and the way the line goes there. */
  private static final class Frame
  {
    private static final double M_PER_DEGREE = 111_320;

    private final double mLat;
    private final double mLon;
    private final double mCos;
    final double mNorth;
    final double mEast;

    private Frame(double lat, double lon, double north, double east)
    {
      mLat = lat;
      mLon = lon;
      mCos = Math.cos(Math.toRadians(lat));
      mNorth = north;
      mEast = east;
    }

    /** A point that is so many meters along the line, and how the line gets there, or null if it doesn't move. */
    @Nullable
    static Frame before(@NonNull HvvGeo.Path path, double along)
    {
      final double[] a = path.pointAt(Math.max(0, along - DIRECTION_M));
      final double[] b = path.pointAt(along);
      final double north = b[0] - a[0];
      final double east = (b[1] - a[1]) * Math.cos(Math.toRadians(b[0]));
      final double length = Math.hypot(north, east);
      return length * M_PER_DEGREE < 1 ? null : new Frame(b[0], b[1], north / length, east / length);
    }

    double aheadOf(double lat, double lon)
    {
      return ((lat - mLat) * mNorth + (lon - mLon) * mCos * mEast) * M_PER_DEGREE;
    }

    /** How far a place is to the right. */
    double asideOf(double lat, double lon)
    {
      return ((lon - mLon) * mCos * mNorth - (lat - mLat) * mEast) * M_PER_DEGREE;
    }
  }
}
