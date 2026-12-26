package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;

/**
 * Notices that the user has left the way of a walk, so that another one can be searched for from where they are. That
 * includes turning round, as in front of a construction site. Whoever turns away from the way does so for a reason. So
 * it counts as closed right ahead of there, since the search would only send them back into it otherwise. Whoever just
 * goes straight on has missed a turn, and may well be sent back. If they don't follow that, they have a reason, too.
 * All of this is the same on a bicycle, only faster.
 */
final class HvvDetour
{
  /** Finds the way from a place to where the walk leads. */
  interface Finder
  {
    /**
     * @param closed lines across the ways that nobody gets through, as {@link app.organicmaps.sdk.hvv.HvvWalks} takes
     *     them.
     * @return latitude and longitude pairs along the way, or null or nothing if there is none.
     */
    @WorkerThread
    @Nullable
    double[] find(double lat, double lon, @NonNull double[] closed);
  }

  /** What is known when another way has to be searched for. */
  static final class Search
  {
    final double mLat;
    final double mLon;
    /** How far along the old way the user got, and how far they are from it. */
    final double mReached;
    final double mAside;
    /** Where the user is walking, as a direction to the east and the north, or null if that can't be told. */
    @Nullable
    private final double[] mHeading;
    /** What is closed on the old way, or null if the user has only missed a turn. */
    @Nullable
    private final double[] mClosed;
    /** What was closed before. */
    @NonNull
    private final List<double[]> mClosedBefore;
    /** How many of the last ways the user hasn't followed at all. */
    private final int mIgnored;
    @NonNull
    private final Limits mLimits;

    private Search(double lat, double lon, double reached, double aside, @Nullable double[] heading,
                   @Nullable double[] closed, @NonNull List<double[]> closedBefore, int ignored, @NonNull Limits limits)
    {
      mLat = lat;
      mLon = lon;
      mReached = reached;
      mAside = aside;
      mHeading = heading;
      mClosed = closed;
      mClosedBefore = new ArrayList<>(closedBefore);
      mIgnored = ignored;
      mLimits = limits;
    }

    /** Whether the user is really on their way, and doesn't just move about at home before it is time to leave. */
    boolean hasSetOff()
    {
      return mReached >= SET_OFF_M || mAside >= SET_OFF_ASIDE_M;
    }

    /** Whether something seems to be in the way, and the user hasn't only missed a turn. */
    boolean isOnPurpose()
    {
      return mClosed != null;
    }

    /** The line across the old way where the user doesn't get through, or null if they have only missed a turn. */
    @Nullable
    double[] getClosed()
    {
      return mClosed;
    }
  }

  /** Another way to walk. */
  static final class Way
  {
    /** Latitude and longitude pairs along it. */
    @NonNull
    final double[] mPath;
    /** The closed lines that it goes around, as a {@link Finder} takes them. */
    @NonNull
    final double[] mClosed;

    private Way(@NonNull double[] path, @NonNull double[] closed)
    {
      mPath = path;
      mClosed = closed;
    }
  }

  /** What depends on how the user gets around. */
  private enum Limits
  {
    ON_FOOT(18, 15, 40, 60, 12_000, 6, 8, 200, 1.3, 60),
    BY_BIKE(25, 25, 100, 150, 5_000, 8, 12, 500, 1.5, 300);

    /** Whoever is this far from the way has left it, or a bit further if the position is imprecise. */
    final double mOffM;
    /** Whoever goes back this far along the way has turned round. */
    final double mBackM;
    /** Whoever has got this far along a new way follows it. */
    final double mFollowsM;
    /**
     * Where the way comes past a place twice, the user is on the part that is no further than this from the last one.
     */
    final double mNearM;
    /** Where the user gets to is looked at over this long. */
    final long mProgressMs;
    /** How far a closed line reaches to both sides: over the way, but not over to the other side of the street. */
    final double mAsideM;
    /** How far behind the user it is closed if they shouldn't turn round. */
    final double mBehindM;
    /** Going on is worth this much on top of {@link #MAX_LONGER} times the shortest way. */
    final double mMaxLongerM;
    /** The same for somebody who has only missed a turn. */
    final double mMissedLonger;
    final double mMissedLongerM;

    Limits(double offM, double backM, double followsM, double nearM, long progressMs, double asideM, double behindM,
           double maxLongerM, double missedLonger, double missedLongerM)
    {
      mOffM = offM;
      mBackM = backM;
      mFollowsM = followsM;
      mNearM = nearM;
      mProgressMs = progressMs;
      mAsideM = asideM;
      mBehindM = behindM;
      mMaxLongerM = maxLongerM;
      mMissedLonger = missedLonger;
      mMissedLongerM = missedLongerM;
    }
  }

  private static final double OFF_ACCURACIES = 2.2;
  /** The same for somebody who walks away from it. */
  private static final double LEAVING_M = 10;
  private static final double LEAVING_ACCURACIES = 1.2;
  /** At least this part of what they walk leads away from it, and at most that part along it. */
  private static final double LEAVING_AWAY = 0.6;
  private static final double LEAVING_ALONG = 0.4;
  private static final double BACK_ACCURACIES = 2;
  /** The other side of the street can look like that, so only a position this accurate counts. */
  static final float MAX_ACCURACY_M = 25;
  /** Whoever has got this far on the first walk, or this far away from it, has set off even if it isn't time yet. */
  private static final double SET_OFF_M = 25;
  private static final double SET_OFF_ASIDE_M = 60;
  /** Whoever is this close to the end of the way has got there. */
  private static final double THERE_M = 20;
  /** A single position can be wrong. */
  private static final int COUNT = 2;
  private static final int MAX_IGNORED = 5;
  /** A way isn't searched for more often than this. */
  private static final long INTERVAL_MS = 3_000;

  /** The heading comes from the positions of this long at most. They have to be so far apart. */
  private static final long HEADING_MS = 25_000;
  private static final double HEADING_M = 12;
  private static final double HEADING_ACCURACIES = 2;
  /** Whoever has turned further than this from where they walked before has turned away on purpose. */
  private static final double TURN_COS = 0.7;
  private static final double BEFORE_TURN_M = 25;
  private static final double TURN_M = 10;
  /** A way turns round if it leads this much against the heading over its first meters. */
  private static final double ROUND_COS = -0.5;
  private static final double ROUND_M = 15;
  /** What blocks the way is about this far ahead of where the user has turned away from it. */
  private static final double AHEAD_M = 8;
  /** How far a closed line reaches to both sides if it is across the whole street. */
  private static final double STREET_M = 25;
  private static final double BEHIND_ASIDE_M = 15;
  /** Going on is worth it up to this many times the shortest way, and more after ignored ways. */
  private static final double MAX_LONGER = 2.5;
  private static final double M_PER_DEGREE = 111_320;

  private static final class Fix
  {
    final double mLat;
    final double mLon;
    final long mTime;
    /** How far from the way that was. */
    final double mAside;
    /** How far along it, or NaN on an earlier way. */
    double mAlong;

    Fix(double lat, double lon, long time, @NonNull HvvGeo.Projection at)
    {
      mLat = lat;
      mLon = lon;
      mTime = time;
      mAside = at.mDistance;
      mAlong = at.mAlong;
    }
  }

  @NonNull
  private final Limits mLimits;
  /** The way that is being watched, or null. */
  @Nullable
  private double[] mPath;
  private double mAlong;
  /** The furthest that the user has got on the way, and where it began for them. */
  private double mFurthest;
  private double mFrom;
  /** Whether it is one that was found after the user had left another one. */
  private boolean mIsFound;
  /** Whether the next way is such a one. */
  private boolean mHasFound;
  private int mCount;
  private int mIgnored;
  private long mSearchedAt = Long.MIN_VALUE;
  private final Deque<Fix> mFixes = new ArrayDeque<>();
  /** The closed lines on this walk, each as the latitude and longitude of both ends. */
  private final List<double[]> mClosed = new ArrayList<>();

  HvvDetour(@NonNull HvvMeans means)
  {
    mLimits = means == HvvMeans.BY_BIKE ? Limits.BY_BIKE : Limits.ON_FOOT;
  }

  /** Forgets everything. The user is on another walk, or on none. */
  void reset()
  {
    mPath = null;
    mHasFound = false;
    mIgnored = 0;
    mClosed.clear();
    mFixes.clear();
  }

  /**
   * Takes a position on a walk.
   *
   * @param path the way of the walk.
   * @param from how far along it the part begins that lies ahead. What comes before is where the user has been.
   * @param to how far along it the part ends that leads over the street.
   * @return what to search with if another way is needed now, or null.
   */
  @Nullable
  Search onPosition(@NonNull double[] path, double from, double to, double lat, double lon, float accuracy, long time)
  {
    if (accuracy > MAX_ACCURACY_M || path.length < 4)
      return null;
    watch(path, from);
    openWhereThrough(lat, lon);

    final HvvGeo.Path way = new HvvGeo.Path(path);
    final double off = Math.max(mLimits.mOffM, OFF_ACCURACIES * accuracy);
    final double leaving = Math.max(LEAVING_M, LEAVING_ACCURACIES * accuracy);
    final HvvGeo.Projection at = project(way, from, lat, lon, off);
    if (at.mDistance <= off)
      mAlong = at.mAlong;
    if (at.mDistance <= leaving)
      mFurthest = Math.max(mFurthest, at.mAlong);
    while (!mFixes.isEmpty() && time - mFixes.getFirst().mTime > HEADING_MS)
      mFixes.removeFirst();
    mFixes.addLast(new Fix(lat, lon, time, at));

    final Fix before = getFixBefore();
    final double walked = HvvDepartures.distanceMeters(before.mLat, before.mLon, lat, lon);
    final double progress = at.mAlong - before.mAlong;
    final boolean isBack =
        progress <= -leaving && mFurthest - at.mAlong >= Math.max(mLimits.mBackM, BACK_ACCURACIES * accuracy);
    final boolean isLeaving = at.mDistance > leaving && walked >= leaving && progress < LEAVING_ALONG * walked
                           && at.mDistance - before.mAside >= LEAVING_AWAY * walked;
    // Whoever has got to the end may walk up and down there.
    if ((at.mDistance <= off && !isBack && !isLeaving) || mFurthest >= to - THERE_M)
    {
      mCount = 0;
      return null;
    }
    mCount++;
    if (mCount < COUNT || (mSearchedAt != Long.MIN_VALUE && time - mSearchedAt < INTERVAL_MS))
      return null;
    mSearchedAt = time;
    final double[] heading = getHeading(accuracy);
    final boolean ignores = mIsFound && mFurthest - mFrom < mLimits.mFollowsM;
    mIgnored = ignores ? mIgnored + 1 : 0;
    // Then the other side of the street is closed as well.
    if (ignores)
      closeStreets();
    final boolean isOnPurpose = heading != null && (ignores || hasTurnedAway(way, heading));
    final double[] closed = isOnPurpose ? lineAcross(way, mFurthest + AHEAD_M, mLimits.mAsideM) : null;
    return new Search(lat, lon, mFurthest, at.mDistance, heading, closed, mClosed, mIgnored, mLimits);
  }

  /**
   * The user says that they don't get through right ahead.
   *
   * @param path the way of the walk, and from where on it lies ahead, as for a position.
   * @param isKnown whether they have said so right there on an earlier walk.
   */
  @NonNull
  Search onBlocked(@NonNull double[] path, double from, double lat, double lon, boolean isKnown)
  {
    watch(path, from);
    final HvvGeo.Path way = new HvvGeo.Path(path);
    final double along = project(way, from, lat, lon, mLimits.mOffM).mAlong;
    // Whoever says so again right there doesn't get through on the other side of the street either.
    boolean isAgain = isKnown;
    for (double[] line : mClosed)
      isAgain |= HvvDepartures.distanceMeters((line[0] + line[2]) / 2, (line[1] + line[3]) / 2, lat, lon) <= STREET_M;
    if (isAgain)
      closeStreets();
    final double[] closed = lineAcross(way, along + AHEAD_M, isAgain ? STREET_M : mLimits.mAsideM);
    return new Search(lat, lon, along, 0, null, closed, mClosed, 0, mLimits);
  }

  /** Closes the whole street wherever only a sidewalk was closed. */
  private void closeStreets()
  {
    for (int i = 0; i < mClosed.size(); i++)
      mClosed.set(i, acrossStreet(mClosed.get(i)));
  }

  /** Remembers what a search has closed once its way is the one to follow. */
  void onFound(@NonNull Search search)
  {
    mHasFound = true;
    if (search.mClosed != null)
      mClosed.add(search.mClosed);
  }

  /** What is closed on this walk as far as the user has shown, as a {@link Finder} takes it. */
  @NonNull
  double[] getClosed()
  {
    return join(mClosed, 1);
  }

  private void watch(@NonNull double[] path, double from)
  {
    if (mPath == path)
      return;
    mPath = path;
    // On a walk of a connection, the way before belongs to it, so that it begins further on.
    mIsFound = mHasFound || from > 0;
    mHasFound = false;
    mAlong = from;
    mFrom = from;
    mFurthest = from;
    mCount = 0;
    for (Fix fix : mFixes)
      fix.mAlong = Double.NaN;
  }

  /** Where the user is on the way: close to where they were last, or anywhere if they are nowhere near there. */
  @NonNull
  private HvvGeo.Projection project(@NonNull HvvGeo.Path way, double from, double lat, double lon, double off)
  {
    final HvvGeo.Projection near =
        way.project(lat, lon, Math.max(from, mAlong - mLimits.mNearM), mAlong + mLimits.mNearM);
    return near.mDistance <= off ? near : way.project(lat, lon, from);
  }

  /** A line that the user has just walked over isn't closed after all. */
  private void openWhereThrough(double lat, double lon)
  {
    final Fix last = mFixes.peekLast();
    if (last == null)
      return;
    final Iterator<double[]> lines = mClosed.iterator();
    while (lines.hasNext())
    {
      final double[] line = lines.next();
      if (HvvGeo.cross(last.mLat, last.mLon, lat, lon, line[0], line[1], line[2], line[3]))
        lines.remove();
    }
  }

  /** The first position of the last seconds since the user follows this way. */
  @NonNull
  private Fix getFixBefore()
  {
    final Fix last = mFixes.getLast();
    for (Fix fix : mFixes)
    {
      if (!Double.isNaN(fix.mAlong) && last.mTime - fix.mTime <= mLimits.mProgressMs)
        return fix;
    }
    return last;
  }

  /** Where the user has been walking for the last seconds, or null if that can't be told from noise. */
  @Nullable
  private double[] getHeading(float accuracy)
  {
    final Fix last = mFixes.getLast();
    final Iterator<Fix> fixes = mFixes.descendingIterator();
    while (fixes.hasNext())
    {
      final Fix fix = fixes.next();
      final double[] heading =
          direction(fix.mLat, fix.mLon, last.mLat, last.mLon, Math.max(HEADING_M, HEADING_ACCURACIES * accuracy));
      if (heading != null)
        return heading;
    }
    return null;
  }

  /** Whether the user walks somewhere else than they did when they were still on the way. */
  private boolean hasTurnedAway(@NonNull HvvGeo.Path way, @NonNull double[] heading)
  {
    if (mFurthest < BEFORE_TURN_M)
      return false;
    final double[] a = way.pointAt(mFurthest - BEFORE_TURN_M);
    final double[] b = way.pointAt(mFurthest - TURN_M);
    final double[] before = direction(a[0], a[1], b[0], b[1], 1);
    return before != null && before[0] * heading[0] + before[1] * heading[1] < TURN_COS;
  }

  /** Searches for another way. It returns null if there is none. */
  @WorkerThread
  @Nullable
  static Way find(@NonNull Search search, @NonNull Finder finder)
  {
    final List<double[]> closed = new ArrayList<>(search.mClosedBefore);
    final Way shortest = find(search, finder, closed);
    if (shortest == null)
      return null;
    Way best = shortest;
    if (search.mClosed != null)
    {
      closed.add(search.mClosed);
      best = find(search, finder, closed);
      if (best == null)
        best = shortest;
    }
    // Nobody likes to turn round, least of all somebody who has just turned away from there.
    if (turnsRound(best.mPath, search.mHeading))
    {
      closed.add(lineBehind(search));
      final Way onward = find(search, finder, closed);
      final double factor = search.isOnPurpose() ? MAX_LONGER * (1 + search.mIgnored) : search.mLimits.mMissedLonger;
      final double more =
          search.isOnPurpose() ? search.mLimits.mMaxLongerM * (1 + search.mIgnored) : search.mLimits.mMissedLongerM;
      if (onward != null && !turnsRound(onward.mPath, search.mHeading)
          && lengthOf(onward.mPath) <= factor * lengthOf(best.mPath) + more)
        best = onward;
    }
    return best;
  }

  @WorkerThread
  @Nullable
  private static Way find(@NonNull Search search, @NonNull Finder finder, @NonNull List<double[]> closed)
  {
    // Each line makes a way through it longer by a kilometer. The way around may be even longer than that, so the lines
    // count more often after ignored ways.
    final double[] lines = join(closed, 1 + Math.min(search.mIgnored, MAX_IGNORED));
    final double[] path = finder.find(search.mLat, search.mLon, lines);
    return path == null || path.length < 4 ? null : new Way(path, lines);
  }

  /** All lines in one array, the given number of times. */
  @NonNull
  private static double[] join(@NonNull List<double[]> lines, int times)
  {
    final double[] result = new double[lines.size() * times * 4];
    for (int i = 0; i < lines.size() * times; i++)
      System.arraycopy(lines.get(i % lines.size()), 0, result, i * 4, 4);
    return result;
  }

  private static boolean turnsRound(@NonNull double[] way, @Nullable double[] heading)
  {
    if (heading == null)
      return false;
    final double[] to = new HvvGeo.Path(way).pointAt(ROUND_M);
    final double[] direction = direction(way[0], way[1], to[0], to[1], 1);
    return direction != null && direction[0] * heading[0] + direction[1] * heading[1] <= ROUND_COS;
  }

  /** The direction from one place to another to the east and the north, or null if they are too close to each other. */
  @Nullable
  private static double[] direction(double fromLat, double fromLon, double toLat, double toLon, double minMeters)
  {
    final double east = (toLon - fromLon) * M_PER_DEGREE * Math.cos(Math.toRadians(fromLat));
    final double north = (toLat - fromLat) * M_PER_DEGREE;
    final double length = Math.hypot(east, north);
    return length < minMeters ? null : new double[] {east / length, north / length};
  }

  /** A line across a way at a distance along it, or null if the way ends before. */
  @Nullable
  private static double[] lineAcross(@NonNull HvvGeo.Path way, double along, double aside)
  {
    if (along >= way.length())
      return null;
    final double[] a = way.pointAt(Math.max(0, along - 1));
    final double[] b = way.pointAt(Math.min(way.length(), along + 1));
    final double[] at = way.pointAt(along);
    final double[] ahead = direction(a[0], a[1], b[0], b[1], 0.1);
    return ahead == null ? null : line(at[0], at[1], ahead, aside);
  }

  /** A line behind the user, across where they come from. */
  @NonNull
  private static double[] lineBehind(@NonNull Search search)
  {
    final double lat = search.mLat - search.mHeading[1] * search.mLimits.mBehindM / M_PER_DEGREE;
    final double lon =
        search.mLon
        - search.mHeading[0] * search.mLimits.mBehindM / M_PER_DEGREE / Math.cos(Math.toRadians(search.mLat));
    return line(lat, lon, search.mHeading, BEHIND_ASIDE_M);
  }

  /** The same line, but across the whole street. */
  @NonNull
  private static double[] acrossStreet(@NonNull double[] line)
  {
    final double factor = 2 * STREET_M / HvvDepartures.distanceMeters(line[0], line[1], line[2], line[3]);
    final double lat = (line[0] + line[2]) / 2;
    final double lon = (line[1] + line[3]) / 2;
    return new double[] {lat + (line[0] - lat) * factor, lon + (line[1] - lon) * factor, lat + (line[2] - lat) * factor,
                         lon + (line[3] - lon) * factor};
  }

  /** The line through a place that is at a right angle to a direction. */
  @NonNull
  private static double[] line(double lat, double lon, @NonNull double[] direction, double aside)
  {
    final double dLat = direction[0] * aside / M_PER_DEGREE;
    final double dLon = direction[1] * aside / M_PER_DEGREE / Math.cos(Math.toRadians(lat));
    return new double[] {lat + dLat, lon - dLon, lat - dLat, lon + dLon};
  }

  private static double lengthOf(@NonNull double[] way)
  {
    return new HvvGeo.Path(way).length();
  }

  /**
   * The way of a walk on which the user has been to a point and goes on another way from where they are.
   *
   * @param reached how far they got on the old way.
   */
  @NonNull
  static double[] join(@NonNull double[] path, double reached, @NonNull double[] way)
  {
    final HvvGeo.Path old = new HvvGeo.Path(path);
    int count = 0;
    while (count < old.size() && old.alongAt(count) < reached)
      count++;
    final double[] end = old.pointAt(reached);
    final double[] been = Arrays.copyOf(path, 2 * count + 2);
    been[2 * count] = end[0];
    been[2 * count + 1] = end[1];
    return HvvGeo.join(been, way);
  }
}
