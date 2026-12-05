package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Follows the user along one connection and tells when to do what: leave, get off, change lines, and that they have
 * arrived, or that something went wrong. It goes by the timetable, with the latest times of the rides as they come
 * in, and by the position wherever there is a good one. GPS doesn't reach into the U-Bahn tunnels, so there the
 * timetable decides.
 *
 * <p>It is plain Java, fed with positions and the time, so that it can be tested without a phone. Everything runs on
 * one thread.
 */
final class HvvTrip
{
  /** The moments that get their own sound and vibration. */
  enum Alert
  {
    /** Time to set off for the first stop. */
    LEAVE,
    /** The next stop is the one to get off at. */
    GET_OFF,
    /** The user has got off and should go on to the next line. */
    CHANGE,
    /** The user has arrived. */
    ARRIVED,
    /** A ride has been cancelled, a change won't work, or the user has missed a ride. */
    PROBLEM
  }

  enum Problem
  {
    NONE,
    CANCELLED,
    CHANGE_AT_RISK,
    /** The user is far from the ride they should be on; following ends. */
    MISSED
  }

  /** Where the user is in the connection, for the notification. */
  enum Phase
  {
    /** Not time to leave yet. */
    BEFORE,
    /** On the way to the first stop, or waiting there. */
    TO_STOP,
    RIDE,
    /** On a ride whose next stop is the one to get off at. */
    GET_OFF,
    /** Between two rides. */
    CHANGE,
    /** On the way from the last stop to the destination. */
    TO_DEST,
    ARRIVED,
    /** Following ended without arriving. */
    ENDED
  }

  /** One alert that is due. */
  static final class Event
  {
    @NonNull
    final Alert mAlert;
    /** The ride it is about, counted among the rides, or -1. */
    final int mRide;
    @NonNull
    final Problem mProblem;

    Event(@NonNull Alert alert, int ride, @NonNull Problem problem)
    {
      mAlert = alert;
      mRide = ride;
      mProblem = problem;
    }
  }

  /** The alert to leave comes this long before the walk to the first stop has to begin. */
  static final long LEAVE_EARLY_MS = 60_000;
  /** Without the stops of a ride, the alert to get off comes this long before it arrives. */
  static final long GET_OFF_BEFORE_MS = 120_000;
  /** On a ride of one stop, the alert to get off comes this long after it has left. */
  static final long ONE_STOP_DELAY_MS = 30_000;
  /** A position older than this tells nothing about where the user is now. */
  static final long FRESH_MS = 30_000;
  /** A position this accurate can bring an alert forward or say that the user has arrived. */
  static final float USABLE_ACCURACY_M = 100;
  /** A position this accurate can hold an alert back or say that the user missed a ride. */
  static final float GOOD_ACCURACY_M = 50;
  /** Within this distance before the stop before the last one, the ride counts as there. */
  static final double STOP_SLACK_M = 50;
  /** A position this far from its stop by the timetable shows a vehicle that runs late. */
  static final double BEHIND_M = 300;
  /** A position this close to a ride's path is on it. */
  static final double ON_PATH_M = 150;
  /** Further than this from a ride's path, after it has left, the user isn't on it. */
  static final double OFF_PATH_M = 400;
  /** Missing a ride takes this long after its departure and this long off its path. */
  static final long MISSED_GRACE_MS = 120_000;
  static final long OFF_PATH_FOR_MS = 60_000;
  /** Within this distance of the destination the user has arrived. */
  static final double ARRIVE_M = 50;
  /** A walk after the last ride that is shorter than this is no walk: the user has arrived at the stop. */
  static final double SHORT_WALK_M = 150;
  /** Following ends this long after the connection should have arrived, without an alert. */
  static final long GIVE_UP_MS = 20 * 60_000;
  /** How fast a change is walked, in metres per second. */
  static final double WALK_SPEED = 1.2;

  @NonNull
  private final List<GtiLeg> mLegs;
  /** The indices of the rides among the legs. */
  @NonNull
  private final int[] mRides;
  /** Each ride's path in metres, or null if it has too few points to place a position on. */
  @NonNull
  private final HvvGeo.Path[] mRidePaths;
  /** How far along each ride's path its stop before the last one lies, or NaN. */
  @NonNull
  private final double[] mPenultimateAlong;
  /** How far along each ride's path the user was last seen. */
  @NonNull
  private final double[] mSeenAlong;
  @NonNull
  private final String[] mExits;
  private final double mDestLat;
  private final double mDestLon;
  @NonNull
  private final String mDestName;
  private final long mStartedAt;
  /** Whether positions count. Without them, the user arrives when the timetable says so. */
  private final boolean mUsesPosition;

  /** The ride the user is on or heading for, counted among the rides; past the last one after it. */
  private int mRide;
  private boolean mOnBoard;
  private final boolean[] mGetOffGiven;
  private final boolean[] mCancelGiven;
  private final boolean[] mChangeRiskGiven;
  private boolean mLeaveGiven;
  private boolean mArrived;
  private boolean mEnded;
  @NonNull
  private Problem mEndProblem = Problem.NONE;
  private long mOffPathSince;

  private boolean mHasFix;
  private double mFixLat;
  private double mFixLon;
  private float mFixAccuracy;
  private long mFixTime;

  /**
   * @param destLat where the connection ends, for knowing when the user is there.
   * @param now when following starts. What the connection should have done before is taken as done, without alerts.
   * @param usesPosition whether positions count, which they don't for made-up connections.
   */
  HvvTrip(@NonNull GtiRoute route, double destLat, double destLon, @NonNull String destName, long now,
          boolean usesPosition)
  {
    mLegs = new ArrayList<>(route.getLegs());
    final List<Integer> rides = new ArrayList<>();
    for (int i = 0; i < mLegs.size(); i++)
    {
      if (mLegs.get(i).isRide())
        rides.add(i);
    }
    mRides = new int[rides.size()];
    for (int k = 0; k < mRides.length; k++)
      mRides[k] = rides.get(k);

    mRidePaths = new HvvGeo.Path[mRides.length];
    mPenultimateAlong = new double[mRides.length];
    mSeenAlong = new double[mRides.length];
    for (int k = 0; k < mRides.length; k++)
    {
      final double[] path = rideLeg(k).getPath();
      // Two points are just the ends of the ride, and a train can run far from the straight line between them.
      mRidePaths[k] = path.length >= 6 ? new HvvGeo.Path(path) : null;
      updatePenultimate(k);
    }
    mExits = new String[mLegs.size()];
    mGetOffGiven = new boolean[mRides.length];
    mCancelGiven = new boolean[mRides.length];
    mChangeRiskGiven = new boolean[mRides.length];
    mDestLat = destLat;
    mDestLon = destLon;
    mDestName = destName;
    mStartedAt = now;
    mUsesPosition = usesPosition;

    // Rides that are over already are skipped.
    for (int k = 0; k < mRides.length; k++)
    {
      final long arrival = rideLeg(k).getArrivalMillis();
      if (arrival == GtiLeg.UNKNOWN_TIME || arrival > now)
        break;
      mGetOffGiven[k] = true;
      mRide = k + 1;
    }
    mLeaveGiven = mRide > 0;
  }

  /** Replaces a leg with its latest times. The path it is drawn and followed with stays the same. */
  void setLeg(int index, @NonNull GtiLeg leg)
  {
    if (index < 0 || index >= mLegs.size())
      return;
    mLegs.set(index, leg);
    for (int k = 0; k < mRides.length; k++)
    {
      if (mRides[k] == index)
        updatePenultimate(k);
    }
  }

  /** Remembers the exit that the walk at a leg index leaves its station by. */
  void setExit(int legIndex, @Nullable String exit)
  {
    if (legIndex >= 0 && legIndex < mExits.length)
      mExits[legIndex] = exit;
  }

  void onLocation(double lat, double lon, float accuracy, long now)
  {
    if (!mUsesPosition)
      return;
    mHasFix = true;
    mFixLat = lat;
    mFixLon = lon;
    mFixAccuracy = accuracy;
    mFixTime = now;
  }

  /** Moves the trip on to the given time and returns the alerts that have become due, in order. */
  @NonNull
  List<Event> update(long now)
  {
    final List<Event> events = new ArrayList<>();
    if (mEnded)
      return events;

    checkProblems(events);

    if (!mLeaveGiven && mRides.length > 0 && !mOnBoard)
    {
      final long leaveAt = getLeaveMillis();
      if (leaveAt != GtiLeg.UNKNOWN_TIME && now >= leaveAt - LEAVE_EARLY_MS)
      {
        mLeaveGiven = true;
        // Whoever starts following later has seen the connection leave "now" already.
        if (mStartedAt < leaveAt - LEAVE_EARLY_MS)
          events.add(new Event(Alert.LEAVE, 0, Problem.NONE));
      }
    }

    while (mRide < mRides.length)
    {
      final GtiLeg ride = rideLeg(mRide);
      if (!mOnBoard)
      {
        final long departure = ride.getDepartureMillis();
        if (departure == GtiLeg.UNKNOWN_TIME || now < departure)
          break;
        mOnBoard = true;
        mOffPathSince = 0;
      }

      final Projection seen = seenOnRide(mRide, now);
      if (!mGetOffGiven[mRide] && isGetOffDue(mRide, seen, now))
      {
        mGetOffGiven[mRide] = true;
        events.add(new Event(Alert.GET_OFF, mRide, Problem.NONE));
      }

      if (hasLeft(mRide, seen, now))
      {
        mGetOffGiven[mRide] = true;
        mRide++;
        mOnBoard = false;
        if (mRide < mRides.length)
        {
          events.add(new Event(Alert.CHANGE, mRide, Problem.NONE));
          checkProblems(events);
          continue;
        }
        if (!hasFinalWalk())
          arrive(events);
        break;
      }

      if (hasMissed(mRide, now))
      {
        mEnded = true;
        mEndProblem = Problem.MISSED;
        events.add(new Event(Alert.PROBLEM, mRide, Problem.MISSED));
        return events;
      }
      break;
    }

    if (!mEnded && mRide >= mRides.length)
    {
      final long end = getEndMillis();
      if (isNearDestination(now) || (!mUsesPosition && end != GtiLeg.UNKNOWN_TIME && now >= end))
        arrive(events);
      else if (end != GtiLeg.UNKNOWN_TIME && now > end + GIVE_UP_MS)
        mEnded = true;
    }
    return events;
  }

  @NonNull
  Phase getPhase(long now)
  {
    if (mArrived)
      return Phase.ARRIVED;
    if (mEnded)
      return Phase.ENDED;
    if (mRide >= mRides.length)
      return Phase.TO_DEST;
    if (mOnBoard)
      return mGetOffGiven[mRide] ? Phase.GET_OFF : Phase.RIDE;
    if (mRide > 0)
      return Phase.CHANGE;
    final long leaveAt = getLeaveMillis();
    if (!mLeaveGiven && leaveAt != GtiLeg.UNKNOWN_TIME && now < leaveAt - LEAVE_EARLY_MS)
      return Phase.BEFORE;
    return Phase.TO_STOP;
  }

  boolean isEnded()
  {
    return mEnded;
  }

  /** Why following ended, if it ended with a problem. */
  @NonNull
  Problem getEndProblem()
  {
    return mEndProblem;
  }

  int getRideCount()
  {
    return mRides.length;
  }

  /** The ride the user is on or heading for, counted among the rides; the ride count once all are done. */
  int getCurrentRide()
  {
    return mRide;
  }

  @NonNull
  GtiLeg rideLeg(int ride)
  {
    return mLegs.get(mRides[ride]);
  }

  /** The index among the legs of a ride. */
  int legIndexOf(int ride)
  {
    return mRides[ride];
  }

  /** The legs between a ride and the next one, or after the last ride; walks and changes of platform. */
  @NonNull
  List<GtiLeg> legsAfter(int ride)
  {
    final int end = ride + 1 < mRides.length ? mRides[ride + 1] : mLegs.size();
    return new ArrayList<>(mLegs.subList(mRides[ride] + 1, end));
  }

  /** The first leg after a ride if it is a walk, or null. */
  @Nullable
  GtiLeg walkAfter(int ride)
  {
    final int index = mRides[ride] + 1;
    if (index >= mLegs.size() || mLegs.get(index).isRide())
      return null;
    return mLegs.get(index);
  }

  /** The exit that the walk after a ride leaves its station by, or null. */
  @Nullable
  String getExitAfter(int ride)
  {
    final int index = mRides[ride] + 1;
    return index < mExits.length ? mExits[index] : null;
  }

  /** The index among the legs of the walk after a ride, or -1. */
  int walkIndexAfter(int ride)
  {
    return walkAfter(ride) == null ? -1 : mRides[ride] + 1;
  }

  @NonNull
  List<GtiLeg> getLegs()
  {
    return new ArrayList<>(mLegs);
  }

  @NonNull
  String getDestName()
  {
    return mDestName;
  }

  /** When the walk to the first stop has to begin, by the first ride's latest time, or {@link GtiLeg#UNKNOWN_TIME}. */
  long getLeaveMillis()
  {
    if (mRides.length == 0)
      return mLegs.isEmpty() ? GtiLeg.UNKNOWN_TIME : mLegs.get(0).getDepartureMillis();
    final long departure = rideLeg(0).getDepartureMillis();
    if (departure == GtiLeg.UNKNOWN_TIME)
      return GtiLeg.UNKNOWN_TIME;
    long walk = 0;
    for (int i = 0; i < mRides[0]; i++)
      walk += Math.max(0, durationMillis(mLegs.get(i)));
    return departure - walk;
  }

  /** When the connection arrives, by the latest times, or {@link GtiLeg#UNKNOWN_TIME}. */
  long getEndMillis()
  {
    if (mRides.length == 0)
      return mLegs.isEmpty() ? GtiLeg.UNKNOWN_TIME : mLegs.get(mLegs.size() - 1).getArrivalMillis();
    final long arrival = rideLeg(mRides.length - 1).getArrivalMillis();
    if (arrival == GtiLeg.UNKNOWN_TIME)
      return GtiLeg.UNKNOWN_TIME;
    long walk = 0;
    for (GtiLeg leg : legsAfter(mRides.length - 1))
      walk += Math.max(0, durationMillis(leg));
    return arrival + walk;
  }

  /**
   * How many stops a ride has left up to the one to get off at, counting that one, or -1 if the source doesn't list
   * its stops.
   */
  int getStopsLeft(int ride, long now)
  {
    final List<GtiLeg.Stop> stops = rideLeg(ride).getStops();
    if (stops == null)
      return -1;
    final Projection seen = seenOnRide(ride, now);
    final HvvGeo.Path path = mRidePaths[ride];
    int left = 1;
    for (GtiLeg.Stop stop : stops)
    {
      if (seen != null && path != null && stop.hasPosition())
      {
        final HvvGeo.Projection at = path.project(stop.getLat(), stop.getLon(), 0);
        if (at != null && at.mAlong > seen.mAlong + STOP_SLACK_M)
          left++;
      }
      else if (stop.getLeaveMillis() == GtiLeg.UNKNOWN_TIME || stop.getLeaveMillis() > now)
        left++;
    }
    return left;
  }

  /** How long the change from a ride to the next one leaves, after walking, or {@link Long#MAX_VALUE}. */
  long getChangeMarginMillis(int ride)
  {
    if (ride + 1 >= mRides.length)
      return Long.MAX_VALUE;
    final long arrival = rideLeg(ride).getArrivalMillis();
    final long departure = rideLeg(ride + 1).getDepartureMillis();
    if (arrival == GtiLeg.UNKNOWN_TIME || departure == GtiLeg.UNKNOWN_TIME)
      return Long.MAX_VALUE;
    long walk = 0;
    for (GtiLeg leg : legsAfter(ride))
    {
      if (!"CHANGE_SAME_PLATFORM".equals(leg.getType()))
        walk += (long) (new HvvGeo.Path(leg.getPath()).length() / WALK_SPEED * 1000);
    }
    return departure - arrival - walk;
  }

  private void checkProblems(@NonNull List<Event> events)
  {
    for (int k = mRide; k < mRides.length; k++)
    {
      if (!mCancelGiven[k] && rideLeg(k).isCancelled())
      {
        mCancelGiven[k] = true;
        events.add(new Event(Alert.PROBLEM, k, Problem.CANCELLED));
      }
    }
    // A change that is under way already is past warning about.
    for (int k = mRide; k + 1 < mRides.length; k++)
    {
      if (!mChangeRiskGiven[k] && getChangeMarginMillis(k) < 0)
      {
        mChangeRiskGiven[k] = true;
        events.add(new Event(Alert.PROBLEM, k + 1, Problem.CHANGE_AT_RISK));
      }
    }
  }

  /** The timetable's moment to get off at the next stop, or {@link GtiLeg#UNKNOWN_TIME}. */
  long getGetOffMillis(int ride)
  {
    final GtiLeg leg = rideLeg(ride);
    final long departure = leg.getDepartureMillis();
    final List<GtiLeg.Stop> stops = leg.getStops();
    if (stops != null && !stops.isEmpty())
    {
      final long leave = stops.get(stops.size() - 1).getLeaveMillis();
      if (leave != GtiLeg.UNKNOWN_TIME)
        return leave;
    }
    else if (stops != null && departure != GtiLeg.UNKNOWN_TIME)
      return departure + ONE_STOP_DELAY_MS;

    final long arrival = leg.getArrivalMillis();
    if (arrival == GtiLeg.UNKNOWN_TIME)
      return GtiLeg.UNKNOWN_TIME;
    return departure == GtiLeg.UNKNOWN_TIME ? arrival - GET_OFF_BEFORE_MS
                                            : Math.max(departure, arrival - GET_OFF_BEFORE_MS);
  }

  private boolean isGetOffDue(int ride, @Nullable Projection seen, long now)
  {
    final double penultimate = mPenultimateAlong[ride];
    final boolean timeSays = getGetOffMillis(ride) != GtiLeg.UNKNOWN_TIME && now >= getGetOffMillis(ride);
    if (seen == null || Double.isNaN(penultimate))
      return timeSays;
    if (seen.mAlong >= penultimate - STOP_SLACK_M)
      return true;
    // A vehicle well short of the stop by a good position runs late, whatever the timetable says.
    return timeSays && !(seen.mGood && seen.mAlong < penultimate - BEHIND_M);
  }

  private boolean hasLeft(int ride, @Nullable Projection seen, long now)
  {
    final HvvGeo.Path path = mRidePaths[ride];
    final long arrival = rideLeg(ride).getArrivalMillis();
    if (seen != null && path != null)
    {
      // Arriving at the stop to get off at, once the alert has come, counts as having left the ride.
      if (mGetOffGiven[ride] && seen.mAlong >= path.length() - STOP_SLACK_M)
        return true;
      if (seen.mGood && seen.mAlong < path.length() - BEHIND_M)
        return false;
    }
    return arrival != GtiLeg.UNKNOWN_TIME && now >= arrival;
  }

  private boolean hasMissed(int ride, long now)
  {
    final HvvGeo.Path path = mRidePaths[ride];
    final long departure = rideLeg(ride).getDepartureMillis();
    if (path == null || departure == GtiLeg.UNKNOWN_TIME || now < departure + MISSED_GRACE_MS)
    {
      mOffPathSince = 0;
      return false;
    }
    if (!hasFix(now, GOOD_ACCURACY_M))
      return false;
    final HvvGeo.Projection projection = path.project(mFixLat, mFixLon, 0);
    if (projection == null || projection.mDistance <= OFF_PATH_M + mFixAccuracy)
    {
      mOffPathSince = 0;
      return false;
    }
    if (mOffPathSince == 0)
      mOffPathSince = mFixTime;
    return mFixTime - mOffPathSince >= OFF_PATH_FOR_MS;
  }

  private boolean isNearDestination(long now)
  {
    if (!hasFix(now, USABLE_ACCURACY_M))
      return false;
    final double distance = HvvDepartures.distanceMeters(mFixLat, mFixLon, mDestLat, mDestLon);
    return distance <= ARRIVE_M + Math.min(mFixAccuracy, ARRIVE_M);
  }

  /** Whether a walk of any length is left after the last ride. */
  private boolean hasFinalWalk()
  {
    if (mRides.length == 0)
      return true;
    double length = 0;
    for (GtiLeg leg : legsAfter(mRides.length - 1))
      length += new HvvGeo.Path(leg.getPath()).length();
    return length >= SHORT_WALK_M;
  }

  private void arrive(@NonNull List<Event> events)
  {
    mArrived = true;
    mEnded = true;
    events.add(new Event(Alert.ARRIVED, -1, Problem.NONE));
  }

  private boolean hasFix(long now, float maxAccuracy)
  {
    return mHasFix && now - mFixTime <= FRESH_MS && mFixAccuracy <= maxAccuracy;
  }

  /** Where the current position lies on a ride, if it is fresh, good enough and on the ride's path. */
  @Nullable
  private Projection seenOnRide(int ride, long now)
  {
    final HvvGeo.Path path = mRidePaths[ride];
    if (path == null || !hasFix(now, USABLE_ACCURACY_M))
      return null;
    // Small steps back are allowed, since positions jitter.
    final HvvGeo.Projection projection = path.project(mFixLat, mFixLon, mSeenAlong[ride] - BEHIND_M);
    if (projection == null || projection.mDistance > ON_PATH_M + mFixAccuracy)
      return null;
    mSeenAlong[ride] = Math.max(mSeenAlong[ride], projection.mAlong);
    return new Projection(projection.mAlong, mFixAccuracy <= GOOD_ACCURACY_M);
  }

  private void updatePenultimate(int ride)
  {
    mPenultimateAlong[ride] = Double.NaN;
    final HvvGeo.Path path = mRidePaths[ride];
    final List<GtiLeg.Stop> stops = rideLeg(ride).getStops();
    if (path == null || stops == null || stops.isEmpty())
      return;
    final GtiLeg.Stop stop = stops.get(stops.size() - 1);
    if (!stop.hasPosition())
      return;
    final HvvGeo.Projection projection = path.project(stop.getLat(), stop.getLon(), 0);
    if (projection != null && projection.mDistance <= ON_PATH_M)
      mPenultimateAlong[ride] = projection.mAlong;
  }

  private static long durationMillis(@NonNull GtiLeg leg)
  {
    final long departure = leg.getDepartureMillis();
    final long arrival = leg.getArrivalMillis();
    if (departure == GtiLeg.UNKNOWN_TIME || arrival == GtiLeg.UNKNOWN_TIME)
      return 0;
    return arrival - departure;
  }

  /** A position on a ride's path. */
  private static final class Projection
  {
    final double mAlong;
    /** Whether the position is accurate enough to hold an alert back. */
    final boolean mGood;

    Projection(double along, boolean good)
    {
      mAlong = along;
      mGood = good;
    }
  }
}
