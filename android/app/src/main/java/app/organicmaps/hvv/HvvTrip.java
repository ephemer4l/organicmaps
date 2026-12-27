package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Follows the user along one connection and tells when to do what: leave, get off, change lines, and that they have
 * arrived, or that something went wrong. It goes by the timetable, with the latest times of the rides as they come
 * in, and by the position wherever there is a good one. GPS doesn't reach into the U-Bahn tunnels, so there the
 * timetable decides.
 *
 * <p>The position counts in two ways. Each ride's stops are ticked off as the user passes close to them. That works
 * even where the source only gives a ride as a straight line. Where it gives the track, the position is also placed
 * along it.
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
    /** The vehicle is at the stop before the one to get off at. */
    GET_OFF,
    /** The user has got off and should go on to the next line. */
    CHANGE,
    /** The user has arrived. */
    ARRIVED,
    /** A ride has been canceled, a change won't work, or the user has missed a ride or won't catch it. */
    PROBLEM
  }

  enum Problem
  {
    NONE,
    CANCELLED,
    CHANGE_AT_RISK,
    /** The user is far from the ride they should be on; following this connection ends. */
    MISSED,
    /** The user is still at the stop although the ride has left, or should have by the timetable. */
    LEFT_BEHIND,
    /** The user is too far from the first stop to get there before the ride leaves. */
    TOO_LATE
  }

  /** What becomes of a stay at a stop on the way. */
  enum StayTurn
  {
    NONE,
    /** The user has set off, from a stay without a fixed end or well before it, and needs a connection from there. */
    SET_OFF,
    /** The user is still there although the ride they were to take has left. */
    OVERSTAYED
  }

  /** Where the user is in the connection, for the notification. */
  enum Phase
  {
    /** At a stop on the way, without a connection to go on with yet. */
    STAY,
    /** Not time to leave yet. */
    BEFORE,
    /** On the way to the first stop. */
    TO_STOP,
    /** At the stop of the next ride, waiting for it. */
    AT_STOP,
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

  /** Whether the user is in time with what they are doing now. */
  enum Urgency
  {
    /** No good position shows how far they still have to go. */
    UNKNOWN,
    IN_TIME,
    /** They have no time to lose. */
    TIGHT,
    /** They will be late, or something is wrong with the connection. */
    LATE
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
  static final long LEAVE_EARLY_MS = 120_000;
  /** Without the stops of a ride, the alert to get off comes this long before it arrives. */
  static final long GET_OFF_BEFORE_MS = 120_000;
  /** On a ride of one stop, the alert to get off comes this long after it has left. */
  static final long ONE_STOP_DELAY_MS = 30_000;
  /** A position older than this tells nothing about where the user is now. */
  static final long FRESH_MS = 30_000;
  /** A position this accurate can bring an alert forward or say that the user has arrived. */
  static final float USABLE_ACCURACY_M = 100;
  /** A position this accurate can say that the user missed a ride or is still on it. */
  static final float GOOD_ACCURACY_M = 50;
  /** Only a position this accurate and this recent holds back an alert that the timetable says is due. */
  static final float HOLD_ACCURACY_M = 30;
  static final long HOLD_FRESH_MS = 15_000;
  /** The timetable's alert to get off waits for a late vehicle at most this long. */
  static final long MAX_HOLD_MS = 120_000;
  /** A vehicle that the position shows short of its stop counts as still under way at most this long. */
  static final long MAX_LATE_ARRIVAL_MS = 10 * 60_000;
  /** Within this distance of a stop the user is at the stop. */
  static final double STOP_NEAR_M = 150;
  /** Whoever is there stays there for this many meters more. Otherwise a jittering position would send them away. */
  static final double STAYS_NEAR_M = 50;
  /** Ticking off a stop well before its time by the timetable is taking it for another stop with the same place. */
  static final long EARLY_STOP_MS = 3 * 60_000;
  /** Within this distance of the end of a ride's track the vehicle is at the stop. */
  static final double STOP_SLACK_M = 50;
  /** A position this far short of the end of a ride's track shows a vehicle that is still under way. */
  static final double BEHIND_M = 300;
  /** A position this close to a ride's path is on it. */
  static final double ON_PATH_M = 150;
  /** Further than this from a ride's path, after it has left, the user isn't on it. */
  static final double OFF_PATH_M = 400;
  /** Missing a ride takes this long after its departure and this long off its path. */
  static final long MISSED_GRACE_MS = 120_000;
  static final long OFF_PATH_FOR_MS = 60_000;
  /** Somebody whom good positions keep at the stop this long after the ride has left isn't on it. */
  static final long LEFT_BEHIND_MS = 75_000;
  /** The same where no live times tell whether the ride has left. It may just be late. */
  static final long LEFT_BEHIND_UNSURE_MS = 5 * 60_000;
  /** The positions have to show that for this long. */
  static final long LEFT_BEHIND_FOR_MS = 30_000;
  /** Live times that were asked for this long after a ride was to leave would tell if it hadn't. */
  static final long LEFT_FOR_SURE_MS = 20_000;
  /** A vehicle can be held up near the stop, so only this close to it is the user at the stop for sure. */
  static final double AT_STOP_M = 60;
  /** Platforms are long. Further away, the user hasn't got on if they have moved less than this since. */
  static final double STANDING_M = 40;
  /** The button to say that a ride has left without the user goes away this long after it has left. */
  static final long CAN_MISS_MS = 5 * 60_000;
  /** A vehicle that leaves this close to the time of the ride is the one that was planned. */
  static final long SAME_VEHICLE_MS = 2 * 60_000;
  /** It takes a vehicle about this long to get so far from a stop that somebody on it isn't at the stop any more. */
  static final long PULL_AWAY_MS = 20_000;
  /** Nobody gets this far along a line in this time on foot. */
  static final double RIDING_M = 250;
  static final long RIDING_WITHIN_MS = 75_000;
  /** One position may be wrong, so another one has to show the same this much later. */
  static final long RIDING_FOR_MS = 5_000;
  /** In a tunnel, a phone can repeat its last position. A real one always jitters by more than this. */
  static final double JITTER_M = 0.2;
  static final long JITTER_MS = 15_000;
  /** How much longer than the straight line the track between two stops can be. */
  static final double TRACK_DETOUR = 1.3;
  /** Somebody with less time to spare than this has none to lose. */
  static final long TIGHT_MS = 2 * 60_000;
  /** Within this distance of the destination the user has arrived. */
  static final double ARRIVE_M = 50;
  /** The same for a stop on the way. Shops can be big, and it does no harm to begin the stay at the door. */
  static final double ARRIVE_AT_STOP_M = 100;
  /** A station is reached by bicycle this close to its racks. The way there is still needed until then. */
  static final double ARRIVE_BY_BIKE_M = 35;
  /** Whoever is this far away from where they wanted to begin rides already. */
  static final double SET_OFF_BY_BIKE_M = 60;
  /** The end of a ride is worked out again after this many meters, or after that many in the wrong direction. */
  static final double BIKE_STEP_M = 15;
  static final double BIKE_BACK_M = 40;
  /** This long after the walk to a stop should have ended, somebody this close to it has got there. */
  static final long PROBABLY_MS = 2 * 60_000;
  static final double PROBABLY_M = 300;
  /** Somebody who has been at the destination for this long before their ride leaves has come there another way. */
  static final long THERE_EARLY_FOR_MS = 60_000;
  /** Nobody waits at a stop for this long after the ride has left. */
  static final long OVERSTAYED_MS = 3 * 60_000;
  /** A walk after the last ride that is shorter than this is no walk: the user has arrived at the stop. */
  static final double SHORT_WALK_M = 150;
  /** Following ends this long after the connection should have arrived, without an alert. */
  static final long GIVE_UP_MS = 20 * 60_000;
  /** How much longer the way to a stop is than the straight line. */
  static final double DETOUR = 1.2;
  /** A position this close to a walk's path is on it. */
  static final double ON_WALK_M = 40;
  /** This close to where a walk leads, the user sees it. */
  static final double WALK_ENDS_M = 35;
  /** A ride that is caught this long after it leaves by the timetable is still caught: vehicles wait a little. */
  static final long CATCH_SLACK_MS = 60_000;
  /** Positions jump, so being too late takes this long to be sure of. */
  static final long LATE_FOR_MS = 30_000;
  /** A position for searching another connection from may be this old. */
  static final long SEARCH_FIX_MS = 120_000;
  /** Being told to get off at a stop gives the user at least this long before the vehicle is there. */
  static final long REACT_MS = 60_000;
  /** Somebody who wants to get off as soon as they can is at the door already. In that time, a bus gets this far. */
  static final long EXIT_MS = 15_000;
  static final double EXIT_M = 100;
  /** The times are whole minutes, so a vehicle that is up to this much later or earlier than them is in time. */
  static final long MAX_LATE_IN_TIME_MS = 75_000;
  static final long MAX_EARLY_IN_TIME_MS = 60_000;
  /** Half of the minute that the times leave open. */
  static final long HALF_MINUTE_MS = 30_000;
  /** What the positions tell about how late the vehicle is counts for this long. */
  static final long LAG_FOR_MS = 2 * 60_000;
  /** Whoever hasn't moved further than this for that long has got off somewhere else, or nothing goes any more. */
  static final double STUCK_M = 200;
  static final long STUCK_MS = 20 * 60_000;
  /** Where a vehicle is only matters from this long before it leaves the stop where it is boarded. */
  static final long VEHICLE_EARLY_MS = 30 * 60_000;

  @NonNull
  private final List<GtiLeg> mLegs;
  /** The indices of the rides among the legs. */
  @NonNull
  private final int[] mRides;
  /** Each ride's path in meters, or null if it has too few points to place a position on. */
  @NonNull
  private final HvvGeo.Path[] mRidePaths;
  /** How far along each ride's path its stop before the last one lies, or NaN. */
  @NonNull
  private final double[] mPenultimateAlong;
  /** How far along each ride's path the user was last seen. */
  @NonNull
  private final double[] mSeenAlong;
  /**
   * The furthest point of each ride that the user has been seen at, or -1 before any. The stop where the ride is
   * boarded counts as 0, the stops on the way count from 1, and the stop where it is left comes last.
   */
  @NonNull
  private final int[] mReached;
  @NonNull
  private final String[] mExits;
  /** The part of the train to get on, by the number of the ride, or null where that isn't known. */
  @NonNull
  private final HvvPlatforms.Part[] mParts;
  private final double mDestLat;
  private final double mDestLon;
  @NonNull
  private final String mDestName;
  private final long mStartedAt;
  /** Whether positions count. Without them, the user arrives when the timetable says so. */
  private final boolean mUsesPosition;
  private double mArriveMeters = ARRIVE_M;
  /** Whether the way on from the last ride is still being looked for. */
  private boolean mIsOpen;
  /** The user's stay at the stop where this trip begins, until they have set off from there, or null. */
  @Nullable
  private HvvStay mStay;

  /** The ride the user is on or heading for, counted among the rides; past the last one after it. */
  private int mRide;
  private boolean mOnBoard;
  private final boolean[] mGetOffGiven;
  private final boolean[] mCancelGiven;
  private final boolean[] mChangeRiskGiven;
  private boolean mLeaveGiven;
  private boolean mTooLateGiven;
  private boolean mArrived;
  private boolean mEnded;
  @NonNull
  private Problem mEndProblem = Problem.NONE;
  private long mOffPathSince;
  private long mLateSince;
  private long mThereSince;

  // What the positions tell about getting on the current ride. Each ride begins with nothing.
  /** Whether the ride has left without the user, and whether that is sure. */
  private boolean mLeftBehind;
  private boolean mLeftForSure;
  /** Whether the user has said that they are on it. They know that better than any position. */
  private boolean mIsSaid;
  /** Until when they are on it for sure, because they have only just been told to get off at the next stop. */
  private long mOnUntil;
  /** Whether the user has got to the stop of the ride, and whether a position has shown them riding away from it. */
  private boolean mIsThere;
  private boolean mHasPulledAway;
  /** Where the user was when the ride left, or NaN. */
  private double mLeftLat = Double.NaN;
  private double mLeftLon = Double.NaN;
  private long mStandingSince;
  /** When the user was last seen at the stop where the ride is boarded, or 0. */
  private long mAtStopAt;
  /** How far along the ride's path the user was at a time, to tell whether they are on a vehicle. */
  private double mRidingFrom;
  private long mRidingFromAt;
  private long mRidingSince;

  /**
   * How much later than by its latest times the vehicle that the user is on runs, as their positions show. The source
   * may hear of it late or not at all.
   */
  private long mLag;
  /** When the position was taken that showed it, or 0. */
  private long mLagAt;
  /** Where the user hasn't moved away from on the ride, and since when. */
  private double mStuckLat = Double.NaN;
  private double mStuckLon = Double.NaN;
  private long mStuckSince;
  /** The way of a ride whose source hasn't told the way of its vehicle, and the ride. */
  @Nullable
  private HvvCourse mOwnCourse;
  @Nullable
  private GtiLeg mOwnCourseRide;

  /** How fast the user walks, and how fast whoever planned the connection took them to walk, in meters per second. */
  private double mPace = HvvPace.USUAL;
  private double mPlannedPace = HvvPace.USUAL;
  /** How fast they are walking right now, or NaN. */
  private double mPresentPace = Double.NaN;

  /** What is left of the ride on the bicycle when the user last got on, and when it ends from there, or 0. */
  private double mBikeLeft;
  private long mBikeEnd;
  /** The stop where the trip leads, or null if it is the goal. */
  @Nullable
  private HvvTour.Stop mNextStop;
  /** The walk that goes on along another way than planned, and how far along its path that begins. */
  private int mWay = -1;
  private double mWayFrom;

  private boolean mHasFix;
  private double mFixLat;
  private double mFixLon;
  private float mFixAccuracy;
  private long mFixTime;
  private long mJitteredAt;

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
    mReached = new int[mRides.length];
    for (int k = 0; k < mRides.length; k++)
    {
      mRidePaths[k] = pathOf(rideLeg(k));
      mReached[k] = -1;
      updatePenultimate(k);
    }
    if (isByBike())
    {
      // The app knows how fast this user rides, and it has reckoned with that.
      final double seconds = durationMillis(mLegs.get(0)) / 1000.0;
      final double meters = new HvvGeo.Path(mLegs.get(0).getPath()).length();
      mPace = seconds > 0 && meters > 0 ? meters / seconds : HvvPace.USUAL;
      mPlannedPace = mPace;
    }
    mExits = new String[mLegs.size()];
    mParts = new HvvPlatforms.Part[mRides.length];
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

  /**
   * The trip to the next place of a tour.
   *
   * @param route the connection there, or null as long as there is none to go on with from a stay.
   * @param stay the stay that it begins with, or null.
   */
  @NonNull
  static HvvTrip along(@NonNull HvvTour tour, @Nullable GtiRoute route, @Nullable HvvStay stay, long now,
                       boolean usesPosition)
  {
    final TransitSource.Destination next = tour.getNext();
    if (route == null && stay != null)
      return staying(next, stay, now);
    final HvvTrip trip = new HvvTrip(route, next.mLat, next.mLon, next.mName, now, usesPosition);
    if (tour.hasStops())
    {
      final HvvTour.Stop stop = tour.getStops().get(0);
      trip.mNextStop = stop;
      trip.mArriveMeters = trip.isByBike() && !stop.mKind.isWanted() ? ARRIVE_BY_BIKE_M : ARRIVE_AT_STOP_M;
    }
    trip.mStay = stay;
    return trip;
  }

  /** The user stays at a stop on the way, and there is no connection from there to the next place yet. */
  @NonNull
  static HvvTrip staying(@NonNull TransitSource.Destination next, @NonNull HvvStay stay, long now)
  {
    final HvvTrip trip = new HvvTrip(new GtiRoute(new ArrayList<>(), -1), next.mLat, next.mLon, next.mName, now, true);
    trip.mStay = stay;
    return trip;
  }

  /** Whether the user rides their own bicycle to where the trip leads. */
  boolean isByBike()
  {
    return mLegs.size() == 1 && BikeWays.isRide(mLegs.get(0));
  }

  /** Tells what comes at the place where the trip leads, or null if it is the goal. */
  void setNextStop(@Nullable HvvTour.Stop stop)
  {
    mNextStop = stop;
  }

  /** The stop where the trip leads, or null if it is the goal. */
  @Nullable
  HvvTour.Stop getNextStop()
  {
    return mNextStop;
  }

  /**
   * How long before the next train the user gets to its station by bicycle, with the time that they need there, or how
   * much too late if it is negative. It is {@link GtiLeg#UNKNOWN_TIME} if there is no such train.
   */
  long getSpareForTrain()
  {
    final GtiRoute train = mNextStop == null ? null : mNextStop.mOnward;
    if (!isByBike() || train == null || train.getRides().isEmpty())
      return GtiLeg.UNKNOWN_TIME;
    final long leave = train.getStartMillis();
    final long end = getEndMillis();
    return leave == GtiLeg.UNKNOWN_TIME || end == GtiLeg.UNKNOWN_TIME ? GtiLeg.UNKNOWN_TIME
                                                                      : leave - mNextStop.getReadyMillis(end);
  }

  /** Whether this is only a stay, without a connection to go on with. */
  boolean isOnlyStay()
  {
    return mLegs.isEmpty();
  }

  /** The stay at the stop where this trip begins, or null if there is none or the user has set off. */
  @Nullable
  HvvStay getStay()
  {
    return mStay;
  }

  /** Makes this trip begin with a stay. The alert to leave then comes even if the first ride leaves next door. */
  void setStay(@Nullable HvvStay stay)
  {
    mStay = stay;
  }

  /** The connection ends somewhere on the way, and what comes then is still being looked for. */
  void setOpen()
  {
    mIsOpen = true;
  }

  boolean isOpen()
  {
    return mIsOpen;
  }

  void setArriveMeters(double meters)
  {
    mArriveMeters = meters;
  }

  boolean usesPosition()
  {
    return mUsesPosition;
  }

  /** Looks what becomes of the stay that this trip begins with. */
  @NonNull
  StayTurn checkStay(long now)
  {
    if (mStay == null || mEnded)
      return StayTurn.NONE;
    if (isOnlyStay() || isStayingOn(now))
      return mStay.hasSetOff() || isThereEarly(now) ? StayTurn.SET_OFF : StayTurn.NONE;
    if (mStay.hasSetOff() || mRide > 0)
    {
      mStay = null;
      return StayTurn.NONE;
    }
    // Setting off can also mean to wait at a stop next door, so only the ride leaving without the user tells.
    final long departure = mRides.length == 0 ? GtiLeg.UNKNOWN_TIME : rideLeg(0).getDepartureMillis();
    final boolean hasLeft = departure != GtiLeg.UNKNOWN_TIME && now >= departure + OVERSTAYED_MS;
    return hasLeft && mStay.isStillHere(now) ? StayTurn.OVERSTAYED : StayTurn.NONE;
  }

  /**
   * Whether the time to leave the stop hasn't come yet, or the time to get on the bicycle. Where the next ride leaves
   * may be right there.
   */
  private boolean isStayingOn(long now)
  {
    if ((mStay == null && !isByBike()) || mLeaveGiven || mOnBoard || mRide > 0)
      return false;
    final long leaveAt = getLeaveMillis();
    return leaveAt != GtiLeg.UNKNOWN_TIME && now < leaveAt - LEAVE_EARLY_MS;
  }

  /**
   * Replaces a leg with its latest times.
   *
   * @return whether the leg came with another path, as a ride from the timetable does once it is found live. The user
   *     is followed on that one then.
   */
  boolean setLeg(int index, @NonNull GtiLeg leg)
  {
    if (index < 0 || index >= mLegs.size())
      return false;
    final boolean moved = !Arrays.equals(mLegs.set(index, leg).getPath(), leg.getPath());
    for (int k = 0; k < mRides.length; k++)
    {
      if (mRides[k] != index)
        continue;
      // How late the vehicle runs has to be compared with the new times.
      if (k == mRide)
        mLagAt = 0;
      if (moved)
      {
        mRidePaths[k] = pathOf(leg);
        mSeenAlong[k] = 0;
      }
      updatePenultimate(k);
    }
    return moved;
  }

  /** The path to follow a ride on, or null if it is none. */
  @Nullable
  private static HvvGeo.Path pathOf(@NonNull GtiLeg ride)
  {
    // Two points are just the ends of the ride, and a train can run far from the straight line between them.
    return ride.getPath().length >= 6 ? new HvvGeo.Path(ride.getPath()) : null;
  }

  /**
   * Lets a walk go on along another way from where the user is.
   *
   * @param reached how far they got on the old one.
   */
  void setWay(int index, @NonNull double[] way, double reached)
  {
    final GtiLeg walk = mLegs.get(index);
    final double[] path = HvvDetour.join(walk.getPath(), reached, way);
    final double length = new HvvGeo.Path(path).length();
    final double more = length - new HvvGeo.Path(walk.getPath()).length();
    final long planned = durationMillis(walk);
    // The first walk has to begin earlier if it is longer, and the others end later.
    final boolean fromBegin = index > 0 || mRides.length == 0;
    mLegs.set(index, planned <= 0 ? walk.withPath(path)
                                  : walk.withWay(path, Math.max(0, Math.round(planned / 1000.0 + more / mPlannedPace)),
                                                 fromBegin));
    mWay = index;
    mWayFrom = length - new HvvGeo.Path(way).length();
    mBikeEnd = 0;
  }

  /** How far along the path of a walk the part begins that still lies ahead since the last change of its way. */
  double getWayFrom(int index)
  {
    return index == mWay ? mWayFrom : 0;
  }

  /** How far along the path of a walk its street part ends. What comes after an entrance leads through the station. */
  double getWayTo(int index)
  {
    final HvvGeo.Path path = new HvvGeo.Path(mLegs.get(index).getPath());
    final GtiLeg next = getRideAfterWalk(index);
    final boolean isToTrain = next != null && "TRAIN".equals(next.getType());
    return isToTrain && path.size() > 2 ? path.alongAt(path.size() - 2) : path.length();
  }

  /**
   * The index of the walk that the user is on, or -1 if they are on none. Somebody who waits at the stop or is about to
   * get there is on none any more.
   */
  int getWalkIndex(long now)
  {
    if (!mUsesPosition || mOnBoard || mLeftBehind || mIsOpen || isOnlyStay() || !hasFix(now, USABLE_ACCURACY_M))
      return -1;
    final int index = getCurrentLegIndex();
    if (index < 0 || mLegs.get(index).isRide() || mLegs.get(index).getPath().length < 4 || isInStation(index)
        || getDistanceLeftMeters(now) <= WALK_ENDS_M)
      return -1;
    return index;
  }

  /** Whether a walk leads from one train to another in the same station. The map hardly knows the ways in there. */
  private boolean isInStation(int index)
  {
    final GtiLeg before = index == 0 ? null : mLegs.get(index - 1);
    final GtiLeg next = getRideAfterWalk(index);
    if (before == null || next == null || !"TRAIN".equals(before.getType()) || !"TRAIN".equals(next.getType()))
      return false;
    final double[] path = mLegs.get(index).getPath();
    final int n = path.length;
    return HvvDepartures.distanceMeters(path[0], path[1], path[n - 2], path[n - 1]) < HvvExits.SAME_STATION_M;
  }

  /** The ride that the walk at an index leads to, or null if it leads to the destination. */
  @Nullable
  GtiLeg getRideAfterWalk(int index)
  {
    for (int i = index + 1; i < mLegs.size(); i++)
    {
      if (mLegs.get(i).isRide())
        return mLegs.get(i);
    }
    return null;
  }

  @NonNull
  GtiLeg getLeg(int index)
  {
    return mLegs.get(index);
  }

  /** Remembers the exit that the walk at a leg index leaves its station by. */
  void setExit(int legIndex, @Nullable String exit)
  {
    if (legIndex >= 0 && legIndex < mExits.length)
      mExits[legIndex] = exit;
  }

  /** Remembers which part of the train to get on for a ride. */
  void setPart(int ride, @Nullable HvvPlatforms.Part part)
  {
    mParts[ride] = part;
  }

  /** The part of the train to get on, so that the way on is short at the end of the ride, or null. */
  @Nullable
  HvvPlatforms.Part getPart(int ride)
  {
    return mParts[ride];
  }

  /** Sets the pace that the times of the connection's walks were planned with. */
  void setPlannedPace(double pace)
  {
    if (!isByBike())
      mPlannedPace = pace;
  }

  /** @param present how fast the user is walking right now, or NaN if that can't be told. */
  void setPace(double pace, double present)
  {
    if (isByBike())
      return;
    mPace = pace;
    mPresentPace = present;
  }

  /** Whether the user would miss the next ride at their usual pace. */
  boolean isInHurry(long now)
  {
    final Phase phase = getPhase(now);
    if ((phase != Phase.TO_STOP && phase != Phase.CHANGE) || !hasFix(now, GOOD_ACCURACY_M))
      return false;
    final long departure = rideLeg(mRide).getDepartureMillis();
    final double meters = getWalkLeftMeters(now);
    return departure != GtiLeg.UNKNOWN_TIME && !Double.isNaN(meters)
 && mFixTime + Math.round(meters / mPace * 1000) > departure;
  }

  /** Whether the user should be walking now: to the first stop, from one ride to the next or to the destination. */
  boolean isWalking(long now)
  {
    if (!mUsesPosition)
      return false;
    final Phase phase = getPhase(now);
    return phase == Phase.TO_STOP || phase == Phase.CHANGE || phase == Phase.TO_DEST;
  }

  void onLocation(double lat, double lon, float accuracy, long now)
  {
    if (!mUsesPosition)
      return;
    if (!mHasFix || HvvDepartures.distanceMeters(lat, lon, mFixLat, mFixLon) > JITTER_M)
      mJitteredAt = now;
    mHasFix = true;
    mFixLat = lat;
    mFixLon = lon;
    mFixAccuracy = accuracy;
    mFixTime = now;
    if (mStay != null)
      mStay.onLocation(lat, lon, accuracy, now);
  }

  /** Takes the last position of the trip that this one replaces, so that it knows at once where the user is. */
  void copyPositionFrom(@NonNull HvvTrip other)
  {
    if (other.mHasFix)
      onLocation(other.mFixLat, other.mFixLon, other.mFixAccuracy, other.mFixTime);
    // It goes on from the same ride then.
    mIsSaid = other.mIsSaid && other.mOnBoard;
    mOnUntil = other.mOnBoard ? other.mOnUntil : 0;
  }

  /** The user has said that they are on the current ride. */
  void sayOnBoard()
  {
    mIsSaid = true;
  }

  /** The user wants to get off at the next stop. However close it is, they aren't off before they have read which. */
  void sayGettingOff(long now)
  {
    mIsSaid = true;
    mOnUntil = now + EXIT_MS;
  }

  /**
   * Where a search for the rest of the connection begins while the user is on a ride: the next stop of the ride that
   * the vehicle gets to late enough for the user to get off there, or else the stop where the ride is left.
   *
   * @return the stop, or null if the user is not on a ride.
   */
  @Nullable
  HvvReplan.Board findBoard(long now)
  {
    if (mRide >= mRides.length || !mOnBoard)
      return null;
    final GtiLeg leg = getExpectedRide(mRide);
    final List<GtiLeg.Stop> stops = leg.getStops();
    final int count = stops == null ? 0 : stops.size();
    for (int i = 0; i < count; i++)
    {
      final GtiLeg.Stop stop = stops.get(i);
      final long arrival = stop.getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stop.getArrivalMillis()
                                                                         : stop.getLeaveMillis();
      if (isStopPassed(mRide, i, now) || arrival == GtiLeg.UNKNOWN_TIME || arrival < now + REACT_MS)
        continue;
      return new HvvReplan.Board(mRide, i, stop, arrival, stop.getDepartureMillis());
    }
    final double[] end = endPoint(mRide);
    final long arrival = leg.getArrivalMillis();
    final GtiLeg.Stop last = new GtiLeg.Stop(leg.getToName(), leg.getToStopId(), end == null ? Double.NaN : end[0],
                                             end == null ? Double.NaN : end[1], arrival, GtiLeg.UNKNOWN_TIME);
    return new HvvReplan.Board(mRide, count, last, arrival == GtiLeg.UNKNOWN_TIME ? now : Math.max(arrival, now),
                               GtiLeg.UNKNOWN_TIME);
  }

  /** Whether the user is on a ride that goes on for longer than to the next stop. */
  boolean canGetOff(long now)
  {
    return mUsesPosition && getPhase(now) == Phase.RIDE;
  }

  /**
   * The next stop where the user can get off the ride that they are on, if they want to do that as soon as they can. A
   * position on its way tells which stops still lie ahead, and otherwise the times do.
   *
   * @return the stop, or null if the user is not on a ride.
   */
  @Nullable
  HvvReplan.Board findExit(long now)
  {
    if (mRide >= mRides.length || !mOnBoard)
      return null;
    final GtiLeg leg = getExpectedRide(mRide);
    final HvvGeo.Path path = mRidePaths[mRide];
    final Projection seen = seenOnRide(mRide, now);
    final List<GtiLeg.Stop> stops = leg.getStops();
    double along = 0;
    for (int i = 0; stops != null && i < stops.size(); i++)
    {
      final GtiLeg.Stop stop = stops.get(i);
      final long time =
          stop.getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stop.getArrivalMillis() : stop.getLeaveMillis();
      final HvvGeo.Projection place =
          path != null && stop.hasPosition() ? path.project(stop.getLat(), stop.getLon(), along) : null;
      if (place != null)
        along = place.mAlong;
      final boolean isAhead = seen != null && place != null ? place.mAlong > seen.mAlong + EXIT_M
                            : time == GtiLeg.UNKNOWN_TIME   ? !isStopPassed(mRide, i, now)
                                                            : time >= now + EXIT_MS;
      if (isAhead)
        return new HvvReplan.Board(mRide, i, stop,
                                   time == GtiLeg.UNKNOWN_TIME ? now + EXIT_MS : Math.max(time, now + EXIT_MS),
                                   GtiLeg.UNKNOWN_TIME);
    }
    return HvvReplan.endOf(leg, mRide, now + EXIT_MS);
  }

  /** What is left of the connection, from the ride that the user is on. */
  @NonNull
  GtiRoute getRest()
  {
    return new GtiRoute(mLegs.subList(Math.max(0, getCurrentLegIndex()), mLegs.size()), -1);
  }

  /** The ride that the user is on, up to where they get off. The vehicle isn't there before a while from now. */
  @NonNull
  GtiLeg rideTo(@NonNull HvvReplan.Board exit, long now)
  {
    final GtiLeg ride = getExpectedRide(exit.mRide);
    final int count = ride.getStops() == null ? 0 : ride.getStops().size();
    final int stop = Math.min(exit.mStop, count);
    final long time = stop < count ? ride.getStops().get(stop).getArrivalMillis() : ride.getArrivalMillis();
    final long late = time == GtiLeg.UNKNOWN_TIME ? 0 : Math.max(0, now + EXIT_MS - time);
    return ride.runningLater(late, stop).endingAt(stop);
  }

  /** Where the user is who has just got off: at their position, or else at the stop that the vehicle is closest to. */
  @Nullable
  double[] getPlaceNow(long now)
  {
    if (hasFix(now, USABLE_ACCURACY_M))
      return new double[] {mFixLat, mFixLon};
    if (mRide >= mRides.length)
      return null;
    final double[][] points = pointsOf(mRide);
    double[] closest = null;
    long least = Long.MAX_VALUE;
    for (int i = 0; i < points.length; i++)
    {
      final long time = timeOfPoint(mRide, i, points.length - 1);
      if (points[i] == null || time == GtiLeg.UNKNOWN_TIME || Math.abs(now - time) >= least)
        continue;
      least = Math.abs(now - time);
      closest = points[i];
    }
    return closest;
  }

  /** The rides from the one the user is on or heading for to the last. */
  @NonNull
  List<GtiLeg> getRidesLeft()
  {
    final List<GtiLeg> rides = new ArrayList<>();
    for (int k = mRide; k < mRides.length; k++)
      rides.add(rideLeg(k));
    return rides;
  }

  /** How long the rest of the ride on the bicycle should take in seconds, or NaN if that can't be told. */
  double getBikeSecondsLeft(long now)
  {
    if (!isByBike() || getPhase(now) != Phase.TO_DEST || !hasFix(now, GOOD_ACCURACY_M))
      return Double.NaN;
    return getWalkLeftMeters(now) / mPace;
  }

  /** Moves the trip on to the given time and returns the alerts that have become due, in order. */
  @NonNull
  List<Event> update(long now)
  {
    final List<Event> events = new ArrayList<>();
    if (mEnded || isOnlyStay())
      return events;

    checkProblems(events);

    // Whoever is on it has left.
    mLeaveGiven |= mIsSaid;
    if (!mLeaveGiven && (mRides.length > 0 || mStay != null || isByBike()) && !mOnBoard)
    {
      final long leaveAt = getLeaveMillis();
      // Whoever is at the stop already needs no telling to leave, and neither does whoever rides already.
      if (mStay == null && (isByBike() ? hasSetOffByBike(now) : isAtStop(0, 0, now)))
        mLeaveGiven = true;
      else if (leaveAt != GtiLeg.UNKNOWN_TIME && now >= leaveAt - LEAVE_EARLY_MS)
      {
        mLeaveGiven = true;
        // Whoever starts following later has seen the connection leave "now" already.
        if (mStay != null || mStartedAt < leaveAt - LEAVE_EARLY_MS)
          events.add(new Event(Alert.LEAVE, 0, Problem.NONE));
      }
    }
    measureBikeRide(now);

    if (isTooLate(now))
    {
      mTooLateGiven = true;
      events.add(new Event(Alert.PROBLEM, 0, Problem.TOO_LATE));
    }

    if (!mOnBoard && hasFix(now, USABLE_ACCURACY_M))
      mIsThere = isAtStop(mRide, mIsThere ? STAYS_NEAR_M : 0, now);
    while (mRide < mRides.length)
    {
      final long departure = rideLeg(mRide).getDepartureMillis();
      // A late vehicle gets later and later, so new live times can put off a departure that seemed to be past.
      if ((mOnBoard || mLeftBehind) && now < departure && !mIsSaid && !isUnderWay(now))
      {
        mOnBoard = false;
        forgetBoarding();
      }
      if (!mOnBoard && !hasBoarded(departure, now))
      {
        if (mLeftBehind && now > departure + GIVE_UP_MS)
        {
          mEnded = true;
          mEndProblem = Problem.MISSED;
          events.add(new Event(Alert.PROBLEM, mRide, Problem.MISSED));
          return events;
        }
        break;
      }
      if (isLeftBehind(departure, now))
      {
        events.addAll(missRide());
        break;
      }

      observeStops(mRide, now);
      mHasPulledAway |= isUnderWay(now);
      measureLag(now);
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
        mIsSaid = false;
        mOnUntil = 0;
        forgetBoarding();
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

    if (!mEnded && mLeaveGiven && !mOnBoard && mRide < mRides.length && isThereEarly(now))
      arrive(events);
    if (!mEnded && mRide >= mRides.length && !isStayingOn(now))
    {
      final long end = getEndMillis();
      if (isNearDestination(now) || (!mUsesPosition && end != GtiLeg.UNKNOWN_TIME && now >= end))
        arrive(events);
      else if (end != GtiLeg.UNKNOWN_TIME && now > end + GIVE_UP_MS)
        mEnded = true;
    }
    return events;
  }

  /** Whether the user has set off on their bicycle. */
  private boolean hasSetOffByBike(long now)
  {
    final double[] start = getStartPoint();
    if (start == null || !hasFix(now, GOOD_ACCURACY_M))
      return false;
    return HvvDepartures.distanceMeters(mFixLat, mFixLon, start[0], start[1]) > SET_OFF_BY_BIKE_M + mFixAccuracy;
  }

  /** Works out when a ride on the bicycle ends from where the user is. At a red light, it stays as it was. */
  private void measureBikeRide(long now)
  {
    if (!isByBike() || getPhase(now) != Phase.TO_DEST || !hasFix(now, GOOD_ACCURACY_M))
      return;
    final double left = getWalkLeftMeters(now);
    if (Double.isNaN(left) || (mBikeEnd != 0 && left > mBikeLeft - BIKE_STEP_M && left < mBikeLeft + BIKE_BACK_M))
      return;
    mBikeLeft = left;
    mBikeEnd = mFixTime + Math.round(left / mPace * 1000);
  }

  @NonNull
  Phase getPhase(long now)
  {
    if (mArrived)
      return Phase.ARRIVED;
    if (mEnded)
      return Phase.ENDED;
    if (isOnlyStay())
      return Phase.STAY;
    if (isStayingOn(now))
      return Phase.BEFORE;
    if (mRide >= mRides.length)
      return Phase.TO_DEST;
    if (mOnBoard)
      return mGetOffGiven[mRide] ? Phase.GET_OFF : Phase.RIDE;
    if (mLeftBehind || isAtStop(mRide, mIsThere ? STAYS_NEAR_M : 0, now))
      return Phase.AT_STOP;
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

  /**
   * Whether the user should have got to the end of the last walk by now although no position shows it, as happens
   * inside a building. Somebody whom a good position shows elsewhere isn't there yet.
   */
  boolean isProbablyThere(long now)
  {
    final long end = getEndMillis();
    if (!mUsesPosition || getPhase(now) != Phase.TO_DEST || end == GtiLeg.UNKNOWN_TIME || now < end + PROBABLY_MS)
      return false;
    return !hasFix(now, GOOD_ACCURACY_M)
        || HvvDepartures.distanceMeters(mFixLat, mFixLon, mDestLat, mDestLon) <= PROBABLY_M;
  }

  /** Whether the current ride has left without the user, as far as that is known. */
  boolean isLeftBehind()
  {
    return mLeftBehind;
  }

  /** Whether live times or the user have told that it has left. Otherwise it may only be late. */
  boolean hasLeftForSure()
  {
    return mLeftForSure;
  }

  /**
   * Whether the user can say that the ride they should be on has left without them. Below the ground, no position
   * tells that.
   */
  boolean canMissRide(long now)
  {
    return mUsesPosition && !mEnded && mOnBoard && !mIsSaid && !mHasPulledAway && !isUnderWay(now)
 && now <= rideLeg(mRide).getDepartureMillis() + CAN_MISS_MS;
  }

  /** The user says that the ride has left without them. */
  @NonNull
  List<Event> sayMissedRide(long now)
  {
    if (!canMissRide(now))
      return new ArrayList<>();
    mLeftForSure = true;
    return missRide();
  }

  @NonNull
  private List<Event> missRide()
  {
    mOnBoard = false;
    mLeftBehind = true;
    final List<Event> events = new ArrayList<>();
    events.add(new Event(Alert.PROBLEM, mRide, Problem.LEFT_BEHIND));
    return events;
  }

  /** Whether the user is on the current ride. */
  boolean isOnBoard()
  {
    return mOnBoard;
  }

  @NonNull
  GtiLeg rideLeg(int ride)
  {
    return mLegs.get(mRides[ride]);
  }

  /**
   * A ride with the times to expect. These are its latest ones, and for the ride that the user is on, their own
   * position tells how late it really is.
   */
  @NonNull
  GtiLeg getExpectedRide(int ride)
  {
    final GtiLeg leg = rideLeg(ride);
    return ride != mRide || !mOnBoard || mLag == 0 ? leg : leg.runningLater(mLag, Math.max(0, mReached[ride]));
  }

  /** The index among the legs of a ride. */
  int legIndexOf(int ride)
  {
    return mRides[ride];
  }

  /** The index among the legs of the step the user is at: the leg they are on or walking, or -1 once arrived. */
  int getCurrentLegIndex()
  {
    if (mArrived || mEnded)
      return -1;
    if (mRides.length == 0)
      return mLegs.isEmpty() ? -1 : 0;
    if (mRide >= mRides.length)
    {
      final int after = mRides[mRides.length - 1] + 1;
      return after < mLegs.size() ? after : -1;
    }
    if (mOnBoard)
      return mRides[mRide];
    // The walk before the ride, or the ride itself when there is none.
    final int before = mRide == 0 ? 0 : mRides[mRide - 1] + 1;
    return before < mRides[mRide] ? before : mRides[mRide];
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

  /** The exit that the walk at a leg index leaves its station by, or null. */
  @Nullable
  String getExitAt(int legIndex)
  {
    return legIndex >= 0 && legIndex < mExits.length ? mExits[legIndex] : null;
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

  /**
   * When the user sets off if they haven't yet: when their stay ends, or when a connection that hasn't begun does. It
   * is 0 if they are on their way.
   */
  long getSetOffMillis(long now)
  {
    if (mStay != null)
      return mStay.getUntil();
    final long leave = getPhase(now) == Phase.BEFORE ? getLeaveMillis() : 0;
    return Math.max(0, leave);
  }

  /** When the connection was planned to begin, or {@link GtiLeg#UNKNOWN_TIME}. */
  long getStartMillis()
  {
    return mLegs.isEmpty() ? GtiLeg.UNKNOWN_TIME : mLegs.get(0).getDepartureMillis();
  }

  /** Where the connection begins, or null if it doesn't say. */
  @Nullable
  double[] getStartPoint()
  {
    final double[] path = mLegs.isEmpty() ? new double[0] : mLegs.get(0).getPath();
    return path.length >= 2 ? new double[] {path[0], path[1]} : null;
  }

  /** Where the user should be now by the plan if they aren't on a ride, or null if it doesn't say. */
  @Nullable
  double[] getPlannedPosition(long now)
  {
    if (mStay != null)
      return new double[] {mStay.getPlace().mLat, mStay.getPlace().mLon};
    if (mRide > 0)
      return endPoint(mRide - 1);
    final double[] stop = mRides.length == 0 ? null : boardingPoint(0);
    final long leave = getLeaveMillis();
    if (stop == null || leave == GtiLeg.UNKNOWN_TIME)
      return getStartPoint();
    long walk = 0;
    for (int i = 0; i < mRides[0]; i++)
      walk += getWalkMillis(mLegs.get(i));
    return now < leave + walk ? getStartPoint() : stop;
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
      walk += getWalkMillis(mLegs.get(i));
    return departure - walk;
  }

  /** When the connection arrives, by the latest times, or {@link GtiLeg#UNKNOWN_TIME}. */
  long getEndMillis()
  {
    if (mIsOpen)
      return GtiLeg.UNKNOWN_TIME;
    if (mBikeEnd != 0)
      return mBikeEnd;
    if (mRides.length == 0)
      return mLegs.isEmpty() ? GtiLeg.UNKNOWN_TIME : mLegs.get(mLegs.size() - 1).getArrivalMillis();
    final long arrival = getExpectedRide(mRides.length - 1).getArrivalMillis();
    if (arrival == GtiLeg.UNKNOWN_TIME)
      return GtiLeg.UNKNOWN_TIME;
    long walk = 0;
    for (GtiLeg leg : legsAfter(mRides.length - 1))
      walk += getWalkMillis(leg);
    return arrival + walk;
  }

  /** How long a walk takes at the user's own pace, or 0 if the plan doesn't say how long it takes. */
  long getWalkMillis(@NonNull GtiLeg walk)
  {
    final long planned = durationMillis(walk);
    if (planned <= 0 || walk.isRide())
      return Math.max(0, planned);
    // Whatever else the plan reckoned with, such as the stairs of a station, stays as it is.
    final double meters = new HvvGeo.Path(walk.getPath()).length();
    return Math.max(0, planned + Math.round(meters * (1 / mPace - 1 / mPlannedPace) * 1000));
  }

  /** The same in minutes, or -1 if the plan doesn't say. */
  int getWalkMinutes(@NonNull GtiLeg walk)
  {
    return walk.getDurationMinutes() < 0 ? -1 : (int) Math.round(getWalkMillis(walk) / 60_000.0);
  }

  /**
   * When the next thing happens for a countdown: the moment to leave, the next ride's departure, the arrival at the
   * stop to get off at or the arrival at the destination. It is {@link GtiLeg#UNKNOWN_TIME} if the timetable doesn't
   * say.
   */
  long getNextEventMillis(long now)
  {
    switch (getPhase(now))
    {
    case STAY: return mStay == null || mStay.isOpen() ? GtiLeg.UNKNOWN_TIME : mStay.getUntil();
    case BEFORE: return getLeaveMillis();
    case TO_STOP:
    case AT_STOP:
    case CHANGE: return rideLeg(mRide).getDepartureMillis();
    case RIDE:
    case GET_OFF: return getExpectedRide(mRide).getArrivalMillis();
    case TO_DEST: return getEndMillis();
    default: return GtiLeg.UNKNOWN_TIME;
    }
  }

  /**
   * The next moment after now at which the timetable alone may bring an alert, or {@link GtiLeg#UNKNOWN_TIME}. In a
   * tunnel without positions the trip has to be moved on right then for the alert to come on time.
   */
  long getNextAlertMillis(long now)
  {
    long next = Long.MAX_VALUE;
    if (mEnded || isOnlyStay())
      return GtiLeg.UNKNOWN_TIME;
    if (!mLeaveGiven && (mRides.length > 0 || mStay != null))
    {
      final long leave = getLeaveMillis();
      next = earliest(next, leave == GtiLeg.UNKNOWN_TIME ? leave : leave - LEAVE_EARLY_MS, now);
    }
    if (mRide < mRides.length)
    {
      final GtiLeg ride = rideLeg(mRide);
      if (!mOnBoard)
        next = earliest(next, ride.getDepartureMillis(), now);
      if (!mGetOffGiven[mRide])
        next = earliest(next, getGetOffMillis(mRide), now);
      final long arrival = getExpectedRide(mRide).getArrivalMillis();
      next = earliest(next, arrival, now);
      if (arrival != GtiLeg.UNKNOWN_TIME)
        next = earliest(next, arrival + MAX_LATE_IN_TIME_MS, now);
    }
    else if (!mUsesPosition)
      next = earliest(next, getEndMillis(), now);
    return next == Long.MAX_VALUE ? GtiLeg.UNKNOWN_TIME : next;
  }

  private static long earliest(long current, long candidate, long now)
  {
    return candidate != GtiLeg.UNKNOWN_TIME && candidate > now && candidate < current ? candidate : current;
  }

  /**
   * How far the user still has to walk in a straight line to the next stop or to the destination. It is NaN while
   * riding or without a recent position.
   */
  double getDistanceLeftMeters(long now)
  {
    if (!hasFix(now, USABLE_ACCURACY_M) || mOnBoard || mEnded || mArrived)
      return Double.NaN;
    if (mRide >= mRides.length)
      return HvvDepartures.distanceMeters(mFixLat, mFixLon, mDestLat, mDestLon);
    final double[] stop = boardingPoint(mRide);
    return stop == null ? Double.NaN : HvvDepartures.distanceMeters(mFixLat, mFixLon, stop[0], stop[1]);
  }

  /**
   * How far the user still has to walk to the next stop or to the destination: along the planned walk while they are
   * on it, and otherwise about as far as streets lead there. It is NaN while riding or without a recent position.
   */
  double getWalkLeftMeters(long now)
  {
    final double line = getDistanceLeftMeters(now);
    if (Double.isNaN(line))
      return Double.NaN;
    final int index = getCurrentLegIndex();
    final GtiLeg walk = index < 0 ? null : mLegs.get(index);
    if (walk != null && !walk.isRide() && walk.getPath().length >= 6)
    {
      final HvvGeo.Path path = new HvvGeo.Path(walk.getPath());
      final HvvGeo.Projection at = path.project(mFixLat, mFixLon, getWayFrom(index));
      if (at.mDistance <= ON_WALK_M + mFixAccuracy)
        return Math.max(line, path.length() - at.mAlong);
    }
    return line * DETOUR;
  }

  /** Whether the user is in time with what they are doing now. */
  @NonNull
  Urgency getUrgency(long now)
  {
    final Phase phase = getPhase(now);
    if (mLeftBehind || phase == Phase.ENDED)
      return Urgency.LATE;
    for (int k = mRide; k < mRides.length; k++)
    {
      if (rideLeg(k).isCancelled())
        return Urgency.LATE;
    }
    // Trains that wait for each other leave no time to spare at all, so a change either works or it doesn't.
    if (mOnBoard && getChangeMarginMillis(mRide) < 0)
      return Urgency.LATE;
    final long spare;
    switch (phase)
    {
    case BEFORE: spare = getLeaveMillis() - now; break;
    case TO_STOP:
    case CHANGE: spare = getSpareMillis(now); break;
    case TO_DEST:
      spare = getSpareForTrain();
      if (spare == GtiLeg.UNKNOWN_TIME)
        return Urgency.IN_TIME;
      break;
    // Whoever doesn't get up now misses the stop.
    case GET_OFF: return Urgency.TIGHT;
    default: return Urgency.IN_TIME;
    }
    if (spare == GtiLeg.UNKNOWN_TIME)
      return Urgency.UNKNOWN;
    return spare < 0 ? Urgency.LATE : spare < TIGHT_MS ? Urgency.TIGHT : Urgency.IN_TIME;
  }

  /**
   * How many minutes are left of what the user is doing now: until they should leave, for the walk to the stop, until
   * the ride leaves that they wait for or change to, until they get off, or until they are there. It is -1 if nothing
   * tells.
   */
  int getMinutesLeft(long now)
  {
    final Phase phase = getPhase(now);
    if (phase == Phase.TO_STOP)
    {
      final double meters = getWalkLeftMeters(now);
      return Double.isNaN(meters) ? -1 : (int) Math.ceil(meters / mPace / 60);
    }
    final long next = getNextEventMillis(now);
    if (next == GtiLeg.UNKNOWN_TIME)
      return -1;
    final long left = Math.max(0, next - now);
    // Nobody should reckon with time that isn't there before something leaves.
    final boolean isDeadline = phase != Phase.RIDE && phase != Phase.GET_OFF && phase != Phase.TO_DEST;
    return (int) (isDeadline ? left / 60_000 : (left + 59_999) / 60_000);
  }

  /**
   * How long before the next ride leaves the user gets to its stop at the pace they walk, or how much too late if it
   * is negative. It is {@link GtiLeg#UNKNOWN_TIME} unless they are on their way there and a good position shows where.
   */
  long getSpareMillis(long now)
  {
    final Phase phase = getPhase(now);
    if ((phase != Phase.TO_STOP && phase != Phase.CHANGE) || !hasFix(now, GOOD_ACCURACY_M))
      return GtiLeg.UNKNOWN_TIME;
    final long departure = rideLeg(mRide).getDepartureMillis();
    final double meters = getWalkLeftMeters(now);
    if (departure == GtiLeg.UNKNOWN_TIME || Double.isNaN(meters))
      return GtiLeg.UNKNOWN_TIME;
    final double pace = Double.isNaN(mPresentPace) ? mPace : mPresentPace;
    return departure - now - Math.round(meters / pace * 1000);
  }

  /** The latest position if it is recent and good enough to search another connection from, or null. */
  @Nullable
  double[] getSearchPosition(long now)
  {
    if (!mHasFix || now - mFixTime > SEARCH_FIX_MS || mFixAccuracy > USABLE_ACCURACY_M)
      return null;
    return new double[] {mFixLat, mFixLon};
  }

  /**
   * How many stops a ride has left up to the one to get off at, counting that one, or -1 if the source doesn't list
   * its stops.
   */
  int getStopsLeft(int ride, long now)
  {
    final List<GtiLeg.Stop> stops = getExpectedRide(ride).getStops();
    if (stops == null)
      return -1;
    final Projection seen = seenOnRide(ride, now);
    final HvvGeo.Path path = mRidePaths[ride];
    int left = 1;
    for (int i = 0; i < stops.size(); i++)
    {
      final GtiLeg.Stop stop = stops.get(i);
      // The stops on the way count from 1 among the points of the ride.
      if (i + 1 <= mReached[ride])
        continue;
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

  /**
   * Whether the vehicle of a ride has passed one of its stops on the way. The position tells where there was one, and
   * the timetable tells otherwise.
   */
  boolean isStopPassed(int ride, int stop, long now)
  {
    if (ride < mRide)
      return true;
    if (ride > mRide)
      return false;
    if (stop + 1 <= mReached[ride])
      return true;
    final List<GtiLeg.Stop> stops = getExpectedRide(ride).getStops();
    if (stops == null || stop >= stops.size())
      return false;
    final long leave = stops.get(stop).getLeaveMillis();
    return mOnBoard && leave != GtiLeg.UNKNOWN_TIME && leave < now;
  }

  /** How long the change from a ride to the next one leaves, after walking, or {@link Long#MAX_VALUE}. */
  long getChangeMarginMillis(int ride)
  {
    if (ride + 1 >= mRides.length)
      return Long.MAX_VALUE;
    // Where the positions show a vehicle to be earlier than its live times, they may be the ones of another vehicle.
    final long arrival = (mLag < 0 ? getExpectedRide(ride) : rideLeg(ride)).getArrivalMillis();
    final long departure = rideLeg(ride + 1).getDepartureMillis();
    if (arrival == GtiLeg.UNKNOWN_TIME || departure == GtiLeg.UNKNOWN_TIME)
      return Long.MAX_VALUE;
    // Only a vehicle that is late for sure puts a change at risk, and not one that the user may still be waiting for.
    final boolean isUnderWay = ride == mRide && mOnBoard && (mReached[ride] > 0 || mSeenAlong[ride] > STOP_NEAR_M);
    final long late = isUnderWay ? Math.max(0, mLag - HALF_MINUTE_MS) : 0;
    long walk = 0;
    for (GtiLeg leg : legsAfter(ride))
    {
      if ("CHANGE_SAME_PLATFORM".equals(leg.getType()))
        continue;
      final long byLength = (long) (new HvvGeo.Path(leg.getPath()).length() / mPace * 1000);
      // Some plans count the wait for the next ride as part of the change. One that allows less time than the length
      // of the way seems to take knows the station better.
      final long byPlan = getWalkMillis(leg);
      walk += byPlan > 0 ? Math.min(byPlan, byLength) : byLength;
    }
    return departure - arrival - late - walk;
  }

  /**
   * Whether the map shows the vehicle of a ride: the one that the user waits for or walks to, and on a ride the one
   * that they change to. The vehicle that they are on is only shown while their own position doesn't show the same.
   */
  boolean isVehicleShown(int ride, long now)
  {
    if (mEnded || !mUsesPosition || ride < mRide || ride >= mRides.length || rideLeg(ride).isCancelled())
      return false;
    if (ride == mRide && mOnBoard)
      return !hasFix(now, USABLE_ACCURACY_M) || !isOnLine(ride, now);
    final long departure = rideLeg(ride).getDepartureMillis();
    return ride == (mOnBoard ? mRide + 1 : mRide) && departure != GtiLeg.UNKNOWN_TIME
        && now >= departure - VEHICLE_EARLY_MS;
  }

  /** The ride whose vehicle the user waits for or walks to, or on a ride the one that they change to, or -1. */
  int getAwaitedRide(long now)
  {
    final int ride = mOnBoard ? mRide + 1 : mRide;
    return isVehicleShown(ride, now) ? ride : -1;
  }

  /** Whether the problem of an event still stands and another connection is worth looking for. */
  boolean stands(@NonNull Event event)
  {
    switch (event.mProblem)
    {
    case CANCELLED: return event.mRide >= mRide && event.mRide < mRides.length && rideLeg(event.mRide).isCancelled();
    case CHANGE_AT_RISK: return event.mRide > mRide && getChangeMarginMillis(event.mRide - 1) < 0;
    case TOO_LATE: return mRide == event.mRide && !mOnBoard;
    case LEFT_BEHIND: return mRide == event.mRide && mLeftBehind;
    default: return mEnded;
    }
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

  /**
   * The timetable's moment for the alert to get off, or {@link GtiLeg#UNKNOWN_TIME}. It is when the vehicle gets to
   * the stop before the one to get off at, so that the stay there and the way on leave time to get ready.
   */
  long getGetOffMillis(int ride)
  {
    final GtiLeg leg = rideLeg(ride);
    final long departure = leg.getDepartureMillis();
    final List<GtiLeg.Stop> stops = leg.getStops();
    if (stops != null && !stops.isEmpty())
    {
      final GtiLeg.Stop stop = stops.get(stops.size() - 1);
      final long at = stop.getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stop.getArrivalMillis() : stop.getLeaveMillis();
      if (at != GtiLeg.UNKNOWN_TIME)
        return at;
    }
    else if (stops != null && departure != GtiLeg.UNKNOWN_TIME)
      return departure + ONE_STOP_DELAY_MS;

    final long arrival = leg.getArrivalMillis();
    if (arrival == GtiLeg.UNKNOWN_TIME)
      return GtiLeg.UNKNOWN_TIME;
    return departure == GtiLeg.UNKNOWN_TIME ? arrival - GET_OFF_BEFORE_MS
                                            : Math.max(departure, arrival - GET_OFF_BEFORE_MS);
  }

  /** Forgets what the positions have told about getting on a ride. */
  private void forgetBoarding()
  {
    mIsThere = false;
    mHasPulledAway = false;
    mLeftBehind = false;
    mLeftForSure = false;
    mLeftLat = Double.NaN;
    mLeftLon = Double.NaN;
    mStandingSince = 0;
    mAtStopAt = 0;
    mRidingFromAt = 0;
    mRidingSince = 0;
    mLag = 0;
    mLagAt = 0;
    mStuckLat = Double.NaN;
  }

  /** Finds out from the user's position how late the vehicle is that they are on. */
  private void measureLag(long now)
  {
    if (now - mLagAt > LAG_FOR_MS)
      mLag = 0;
    if (Double.isNaN(mStuckLat) || HvvDepartures.distanceMeters(mFixLat, mFixLon, mStuckLat, mStuckLon) > STUCK_M)
    {
      mStuckLat = mFixLat;
      mStuckLon = mFixLon;
      mStuckSince = mFixTime;
    }
    // Otherwise the vehicle would get later and later for as long as they stay there.
    else if (mFixTime - mStuckSince >= STUCK_MS)
    {
      mLag = 0;
      return;
    }
    // In a tunnel, the last position seems to show a vehicle that gets later and later.
    if (mFixTime == mLagAt || !hasFix(now, GOOD_ACCURACY_M) || mFixTime - mJitteredAt > JITTER_MS)
      return;
    final GtiLeg ride = rideLeg(mRide);
    HvvCourse course = ride.getCourse();
    if (course == null)
    {
      if (mOwnCourseRide != ride)
        mOwnCourse = HvvCourse.ofRide(ride);
      mOwnCourseRide = ride;
      course = mOwnCourse;
    }
    final Long late = course == null ? null
                                     : course.getLateness(mFixLat, mFixLon, mFixTime,
                                                          course.getBoard() + Math.max(0, mReached[mRide] - 1));
    if (late == null)
      return;
    // Small differences would only make the countdown jump.
    final long inTime = mLag > 0 ? MAX_LATE_IN_TIME_MS - HALF_MINUTE_MS : MAX_LATE_IN_TIME_MS;
    final long lag = late > inTime ? late - HALF_MINUTE_MS : late < -MAX_EARLY_IN_TIME_MS ? late : 0;
    if (lag == 0 || mLag == 0 || Math.abs(lag - mLag) >= HALF_MINUTE_MS)
      mLag = lag;
    mLagAt = mFixTime;
  }

  /**
   * Gets the user on board the current ride when it leaves, or as soon as they have said that they are on it. If the
   * positions show them on another vehicle of its line, an earlier one or a late one, that one becomes the ride.
   */
  private boolean hasBoarded(long departure, long now)
  {
    if (mIsSaid)
    {
      mOnBoard = true;
      mLeftBehind = false;
      mOffPathSince = 0;
      return true;
    }
    if (departure == GtiLeg.UNKNOWN_TIME)
      return false;
    if (isRiding(now))
    {
      final long shift = mAtStopAt - PULL_AWAY_MS - departure;
      if (Math.abs(shift) > SAME_VEHICLE_MS)
        setLeg(mRides[mRide], rideLeg(mRide).shiftedBy(shift));
    }
    else if (now < departure || mLeftBehind)
      return false;
    else if (hasFix(now, GOOD_ACCURACY_M))
    {
      mLeftLat = mFixLat;
      mLeftLon = mFixLon;
    }
    mOnBoard = true;
    mLeftBehind = false;
    mOffPathSince = 0;
    return true;
  }

  /**
   * Whether the user moves along the current ride's track as fast as only a vehicle does, after they have been at the
   * stop where it is boarded.
   */
  private boolean isRiding(long now)
  {
    if (!mLeaveGiven || !hasFix(now, GOOD_ACCURACY_M))
      return false;
    if (isAtStop(mRide, 0, now))
    {
      mAtStopAt = mFixTime;
      mRidingFrom = STOP_NEAR_M;
      mRidingFromAt = mFixTime;
      mRidingSince = 0;
      return false;
    }
    final double along = mAtStopAt == 0 ? Double.NaN : alongOf(mRide);
    if (Double.isNaN(along))
    {
      mRidingSince = 0;
      return false;
    }
    final double way = along - mRidingFrom;
    final long time = mFixTime - mRidingFromAt;
    if (way < RIDING_M || way * RIDING_WITHIN_MS < RIDING_M * time)
    {
      mRidingSince = 0;
      // A vehicle can stand in traffic for a while and move on then.
      if (time > RIDING_WITHIN_MS)
      {
        mRidingFrom = along;
        mRidingFromAt = mFixTime;
      }
      return false;
    }
    if (mRidingSince == 0)
      mRidingSince = mFixTime;
    return mFixTime - mRidingSince >= RIDING_FOR_MS;
  }

  /** Whether good positions keep the user at the stop although the ride they should be on has left. */
  private boolean isLeftBehind(long departure, long now)
  {
    final double[] stop = boardingPoint(mRide);
    // Somebody who is still at a shop next to the stop is staying there for longer.
    if (mIsSaid || stop == null || departure == GtiLeg.UNKNOWN_TIME || mReached[mRide] > 0
        || !hasFix(now, HOLD_ACCURACY_M) || mFixTime - mJitteredAt > JITTER_MS
        || (mStay != null && mStay.isStillHere(now)))
      return false;
    final double fromStop = HvvDepartures.distanceMeters(mFixLat, mFixLon, stop[0], stop[1]);
    final boolean isStanding = !Double.isNaN(mLeftLat) && fromStop <= STOP_NEAR_M
                            && HvvDepartures.distanceMeters(mFixLat, mFixLon, mLeftLat, mLeftLon) <= STANDING_M;
    if (fromStop > AT_STOP_M && !isStanding)
    {
      mStandingSince = 0;
      return false;
    }
    if (mStandingSince == 0)
      mStandingSince = mFixTime;
    final HvvCourse course = rideLeg(mRide).getCourse();
    final boolean isSure = course != null && course.isLiveSince(departure + LEFT_FOR_SURE_MS, now);
    if (mFixTime - mStandingSince < LEFT_BEHIND_FOR_MS
        || mFixTime < departure + (isSure ? LEFT_BEHIND_MS : LEFT_BEHIND_UNSURE_MS))
      return false;
    mLeftForSure = isSure;
    return true;
  }

  /** Whether the user has been seen on the way of the current ride, beyond the stop where it is boarded. */
  private boolean isUnderWay(long now)
  {
    if (mReached[mRide] > 0)
      return true;
    return hasFix(now, USABLE_ACCURACY_M)
 && (isOnLine(mRide, now) || (mOnBoard && alongOf(mRide) > STOP_NEAR_M + mFixAccuracy));
  }

  private boolean isGetOffDue(int ride, @Nullable Projection seen, long now)
  {
    // The position shows the vehicle at the stop before or past it.
    final int penultimate = penultimatePoint(ride);
    if (penultimate >= 0 && mReached[ride] >= penultimate)
      return true;
    final double penultimateAlong = mPenultimateAlong[ride];
    if (seen != null && !Double.isNaN(penultimateAlong) && seen.mAlong >= penultimateAlong - STOP_NEAR_M)
      return true;

    final long at = getGetOffMillis(ride);
    if (at == GtiLeg.UNKNOWN_TIME || now < at)
      return false;
    // A vehicle that a good position shows two stops or more behind the timetable runs late. The alert waits for it,
    // but a position can be wrong too, so it doesn't wait for long.
    return now - at >= MAX_HOLD_MS || !isWellBehind(ride, penultimate, now);
  }

  /** Whether a good, recent position shows the vehicle short of the stop before the stop before the last one. */
  private boolean isWellBehind(int ride, int penultimate, long now)
  {
    if (penultimate < 1 || !mHasFix || now - mFixTime > HOLD_FRESH_MS || mFixAccuracy > HOLD_ACCURACY_M)
      return false;
    final double[][] points = pointsOf(ride);
    final double[] before = points[penultimate - 1];
    final HvvGeo.Path path = mRidePaths[ride];
    if (path != null && before != null)
    {
      final HvvGeo.Projection fix = path.project(mFixLat, mFixLon, 0);
      final HvvGeo.Projection stop = path.project(before[0], before[1], 0);
      if (fix != null && stop != null && fix.mDistance <= ON_PATH_M + mFixAccuracy)
        return fix.mAlong < stop.mAlong - STOP_SLACK_M;
    }
    // Without the track: at a stop two or more before the one before the last.
    for (int i = 0; i <= penultimate - 2; i++)
    {
      if (isNear(points, ride, i, now))
        return true;
    }
    return false;
  }

  private boolean hasLeft(int ride, @Nullable Projection seen, long now)
  {
    if (now < mOnUntil)
      return false;
    final HvvGeo.Path path = mRidePaths[ride];
    final long arrival = getExpectedRide(ride).getArrivalMillis();
    // Arriving at the stop to get off at, once the alert has come, counts as having left the ride.
    if (mGetOffGiven[ride] && mReached[ride] >= pointsOf(ride).length - 1)
      return true;
    // Where the ride ends at the goal, nobody should read that they are there while the doors are still closed.
    final boolean isTheEnd = ride == mRides.length - 1 && !hasFinalWalk();
    final boolean late = arrival != GtiLeg.UNKNOWN_TIME && now - arrival >= MAX_LATE_ARRIVAL_MS;
    if (seen != null && path != null)
    {
      if (mGetOffGiven[ride] && seen.mAlong >= path.length() - STOP_SLACK_M)
        return true;
      final double behind = isTheEnd ? STOP_NEAR_M : BEHIND_M;
      if (seen.mGood && seen.mAlong < path.length() - behind && !late)
        return false;
    }
    // In a tunnel, a train that is a minute late seems to be there already.
    final boolean isUnseen = mUsesPosition && !hasFix(now, USABLE_ACCURACY_M);
    return arrival != GtiLeg.UNKNOWN_TIME && now >= arrival + (isTheEnd && isUnseen ? MAX_LATE_IN_TIME_MS : 0);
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
    if (projection == null || projection.mDistance <= OFF_PATH_M + mFixAccuracy || isBetweenStops(ride))
    {
      mOffPathSince = 0;
      return false;
    }
    if (mOffPathSince == 0)
      mOffPathSince = mFixTime;
    return mFixTime - mOffPathSince >= OFF_PATH_FOR_MS;
  }

  /**
   * Whether the position can be on the way between two stops that the path of a ride joins by a straight line, as the
   * paths from the timetable in the app do. The track between them can run far from that line.
   */
  private boolean isBetweenStops(int ride)
  {
    final double[] path = rideLeg(ride).getPath();
    final double[][] points = pointsOf(ride);
    for (int i = 0; i + 1 < points.length; i++)
    {
      final double[] a = points[i];
      final double[] b = points[i + 1];
      if (a == null || b == null || !HvvGeo.joins(path, a, b))
        continue;
      final double way = HvvDepartures.distanceMeters(a[0], a[1], mFixLat, mFixLon)
                       + HvvDepartures.distanceMeters(mFixLat, mFixLon, b[0], b[1]);
      final double line = HvvDepartures.distanceMeters(a[0], a[1], b[0], b[1]);
      if (way <= TRACK_DETOUR * line + 2 * (OFF_PATH_M + mFixAccuracy))
        return true;
    }
    return false;
  }

  /**
   * Whether the user can't get to the first stop before the ride leaves even in a hurry. Someone already on the line
   * is not late: an earlier vehicle may have taken them along, or they wait at another of its stops.
   */
  private boolean isTooLate(long now)
  {
    if (mTooLateGiven || mRide != 0 || mOnBoard || mIsSaid || mLeftBehind || mRides.length == 0)
      return false;
    final long departure = rideLeg(0).getDepartureMillis();
    final double[] stop = boardingPoint(0);
    if (departure == GtiLeg.UNKNOWN_TIME || stop == null || !hasFix(now, USABLE_ACCURACY_M) || isOnLine(0, now))
    {
      mLateSince = 0;
      return false;
    }
    final double distance = HvvDepartures.distanceMeters(mFixLat, mFixLon, stop[0], stop[1]) - mFixAccuracy;
    final long needed = (long) (Math.max(0, distance) * DETOUR / (mPace * HvvPace.HURRY) * 1000);
    if (distance <= STOP_NEAR_M || mFixTime + needed <= departure + CATCH_SLACK_MS)
    {
      mLateSince = 0;
      return false;
    }
    if (mLateSince == 0)
      mLateSince = mFixTime;
    return mFixTime - mLateSince >= LATE_FOR_MS;
  }

  /**
   * How far along a ride the position lies, in meters, or NaN if it isn't on its way. The paths from the timetable in
   * the app only join the stops, and the track can run elsewhere. What counts between the first two of them is
   * therefore how much nearer the second one has come.
   */
  private double alongOf(int ride)
  {
    final HvvGeo.Path path = mRidePaths[ride];
    final HvvGeo.Projection projection = path == null ? null : path.project(mFixLat, mFixLon, 0);
    if (projection != null && projection.mDistance <= ON_PATH_M)
      return projection.mAlong;
    final double[][] points = pointsOf(ride);
    final double[] from = points[0];
    final double[] to = points[1];
    if (from == null || to == null || !HvvGeo.joins(rideLeg(ride).getPath(), from, to))
      return Double.NaN;
    final double whole = HvvDepartures.distanceMeters(from[0], from[1], to[0], to[1]);
    final double left = HvvDepartures.distanceMeters(mFixLat, mFixLon, to[0], to[1]);
    final double way = HvvDepartures.distanceMeters(from[0], from[1], mFixLat, mFixLon);
    return way + left > TRACK_DETOUR * whole + 2 * OFF_PATH_M ? Double.NaN : whole - left;
  }

  /** Whether the position lies on a ride's line beyond where it is boarded: on its track or at one of its stops. */
  private boolean isOnLine(int ride, long now)
  {
    final HvvGeo.Path path = mRidePaths[ride];
    if (path != null)
    {
      final HvvGeo.Projection projection = path.project(mFixLat, mFixLon, 0);
      if (projection != null && projection.mDistance <= ON_PATH_M + mFixAccuracy && projection.mAlong > STOP_NEAR_M)
        return true;
    }
    final double[][] points = pointsOf(ride);
    for (int i = 1; i < points.length; i++)
    {
      if (isNear(points, ride, i, now))
        return true;
    }
    return false;
  }

  /**
   * Whether a recent position shows the user at the stop where a ride is boarded.
   *
   * @param moreMeters how much further away from it than usual they may be.
   */
  private boolean isAtStop(int ride, double moreMeters, long now)
  {
    if (ride >= mRides.length || !hasFix(now, USABLE_ACCURACY_M))
      return false;
    final double[] stop = boardingPoint(ride);
    return stop != null
 && HvvDepartures.distanceMeters(mFixLat, mFixLon, stop[0], stop[1])
        <= STOP_NEAR_M + moreMeters + Math.min(mFixAccuracy, GOOD_ACCURACY_M);
  }

  /**
   * Whether the user has been at the destination for a while although the connection hasn't brought them there: an
   * earlier vehicle may have, or it is next door to where they stay.
   */
  private boolean isThereEarly(long now)
  {
    if (!hasFix(now, GOOD_ACCURACY_M))
      return false;
    final double[] from = getPlannedPosition(now);
    final double left = HvvDepartures.distanceMeters(mFixLat, mFixLon, mDestLat, mDestLon);
    // Whoever is no nearer to it than to where the connection has them doesn't have to be there.
    if (left > Math.min(mArriveMeters, ARRIVE_M + mFixAccuracy)
        || (from != null && HvvDepartures.distanceMeters(mFixLat, mFixLon, from[0], from[1]) < left + ARRIVE_M))
    {
      mThereSince = 0;
      return false;
    }
    if (mThereSince == 0)
      mThereSince = mFixTime;
    return mFixTime - mThereSince >= THERE_EARLY_FOR_MS;
  }

  private boolean isNearDestination(long now)
  {
    if (!hasFix(now, USABLE_ACCURACY_M))
      return false;
    final double distance = HvvDepartures.distanceMeters(mFixLat, mFixLon, mDestLat, mDestLon);
    return distance <= mArriveMeters + Math.min(mFixAccuracy, ARRIVE_M);
  }

  /** Whether a walk of any length is left after the last ride. */
  private boolean hasFinalWalk()
  {
    if (mRides.length == 0 || mIsOpen)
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

  /** Ticks off the points of a ride that a recent position lies close to. */
  private void observeStops(int ride, long now)
  {
    if (!hasFix(now, USABLE_ACCURACY_M))
      return;
    final double[][] points = pointsOf(ride);
    for (int i = points.length - 1; i > mReached[ride]; i--)
    {
      if (isNear(points, ride, i, now))
      {
        mReached[ride] = i;
        return;
      }
    }
  }

  /**
   * Whether the position is close to a point of a ride. A line may pass the same place again later as a ring line
   * does, so a point whose time lies well ahead is not taken. Being at the stop to get off at means changing or
   * walking on, and town stops lie close together, so that stop has to be closer than the others.
   */
  private boolean isNear(@NonNull double[][] points, int ride, int index, long now)
  {
    final double[] point = points[index];
    if (point == null || !hasFix(now, USABLE_ACCURACY_M))
      return false;
    final int last = points.length - 1;
    final long time = timeOfPoint(ride, index, last);
    if (time != GtiLeg.UNKNOWN_TIME && time > now + EARLY_STOP_MS)
      return false;
    final double radius = index == last ? STOP_SLACK_M : STOP_NEAR_M;
    return HvvDepartures.distanceMeters(mFixLat, mFixLon, point[0], point[1])
        <= radius + Math.min(mFixAccuracy, GOOD_ACCURACY_M);
  }

  /**
   * When the vehicle is at a point of a ride by the timetable, or {@link GtiLeg#UNKNOWN_TIME}.
   *
   * @param last the index of the stop where the ride is left.
   */
  private long timeOfPoint(int ride, int index, int last)
  {
    final GtiLeg leg = rideLeg(ride);
    final List<GtiLeg.Stop> stops = leg.getStops();
    if (index == 0)
      return leg.getDepartureMillis();
    if (index == last)
      return leg.getArrivalMillis();
    if (stops == null || index - 1 >= stops.size())
      return GtiLeg.UNKNOWN_TIME;
    final GtiLeg.Stop stop = stops.get(index - 1);
    return stop.getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stop.getArrivalMillis() : stop.getLeaveMillis();
  }

  /**
   * The points of a ride in order: where it is boarded, the stops on the way, and where it is left. A point without
   * a position is null.
   */
  @NonNull
  private double[][] pointsOf(int ride)
  {
    final GtiLeg leg = rideLeg(ride);
    final List<GtiLeg.Stop> stops = leg.getStops();
    final int count = stops == null ? 0 : stops.size();
    final double[][] points = new double[count + 2][];
    points[0] = boardingPoint(ride);
    for (int i = 0; i < count; i++)
    {
      final GtiLeg.Stop stop = stops.get(i);
      points[i + 1] = stop.hasPosition() ? new double[] {stop.getLat(), stop.getLon()} : null;
    }
    final double[] path = leg.getPath();
    points[count + 1] = path.length >= 2 ? new double[] {path[path.length - 2], path[path.length - 1]} : null;
    return points;
  }

  /** The index among a ride's points of the stop before the one to get off at, or -1 if the stops are unknown. */
  private int penultimatePoint(int ride)
  {
    final List<GtiLeg.Stop> stops = rideLeg(ride).getStops();
    return stops == null ? -1 : stops.size();
  }

  /** Where a ride is boarded, or null. */
  @Nullable
  double[] boardingPoint(int ride)
  {
    final double[] path = rideLeg(ride).getPath();
    return path.length >= 2 ? new double[] {path[0], path[1]} : null;
  }

  /** Where a ride is left, or null. */
  @Nullable
  private double[] endPoint(int ride)
  {
    final double[] path = rideLeg(ride).getPath();
    final int n = path.length;
    return n >= 2 ? new double[] {path[n - 2], path[n - 1]} : null;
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
    /** Whether the position is accurate enough to say that the vehicle is still under way. */
    final boolean mGood;

    Projection(double along, boolean good)
    {
      mAlong = along;
      mGood = good;
    }
  }
}
