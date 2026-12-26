package app.organicmaps.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.List;

/**
 * Leads the user through the stops on the way of a followed connection. It notices when they get to one, lets them stay
 * there for as long as they want, and has the way on searched. The service that follows the connection carries out what
 * it decides.
 */
@MainThread
final class HvvTourGuide
{
  /** The connections from the stops on are searched again at most this often. */
  static final long AHEAD_INTERVAL_MS = 2 * 60_000;
  /** For somebody who has set off without a connection, the search is repeated this soon. */
  static final long SET_OFF_INTERVAL_MS = 20_000;
  /** Where there is no connection, both get longer with every search up to this. */
  static final long MAX_INTERVAL_MS = 5 * 60_000;
  /** How much longer the user stays at a stop when they ask for it. */
  static final int LONGER_MIN = 10;

  /** Something that the user asks for about the stops on the way. */
  static final class Wish
  {
    enum Kind
    {
      ADD,
      REMOVE,
      /** Leaving the stop where they are now. */
      GO_ON,
      STAY_LONGER
    }

    @NonNull
    final Kind mKind;
    /** The stop that it is about. */
    @NonNull
    final TransitSource.Destination mPlace;
    /** How many minutes the user stays at a new stop, or {@link HvvTour#OPEN}. */
    final int mMinutes;

    private Wish(@NonNull Kind kind, @NonNull TransitSource.Destination place, int minutes)
    {
      mKind = kind;
      mPlace = place;
      mMinutes = minutes;
    }

    @NonNull
    static Wish add(@NonNull TransitSource.Destination place, int minutes)
    {
      return new Wish(Kind.ADD, place, minutes);
    }

    @NonNull
    static Wish remove(@NonNull TransitSource.Destination place)
    {
      return new Wish(Kind.REMOVE, place, 0);
    }

    @NonNull
    static Wish goOn(@NonNull TransitSource.Destination from)
    {
      return new Wish(Kind.GO_ON, from, 0);
    }

    @NonNull
    static Wish stayLonger(@NonNull TransitSource.Destination at)
    {
      return new Wish(Kind.STAY_LONGER, at, 0);
    }
  }

  /** What to search. */
  static final class Request
  {
    @NonNull
    final HvvTour mTour;
    /** The stay that goes on until the connection found leaves, or null if the user sets off. */
    @Nullable
    final HvvStay mStay;
    /** Whether the followed connection stays, so that only the ones from the stops on are searched. */
    final boolean mKeepsTrip;
    /** What the user has asked for, or null if they don't wait for an answer. */
    @Nullable
    final Wish mWish;

    private Request(@NonNull HvvTour tour, @Nullable HvvStay stay, boolean keepsTrip, @Nullable Wish wish)
    {
      mTour = tour;
      mStay = stay;
      mKeepsTrip = keepsTrip;
      mWish = wish;
    }
  }

  /** What a search has found. */
  static final class Answer
  {
    /** The connection to the next place, or null if there is none or none was searched. */
    @Nullable
    final GtiRoute mRoute;
    @Nullable
    final TransitSource mSource;
    /** Whether there was no network. */
    final boolean mIsOffline;
    /** The tour with the connections from its stops on. */
    @NonNull
    final HvvTour mTour;

    Answer(@Nullable GtiRoute route, @Nullable TransitSource source, boolean isOffline, @NonNull HvvTour tour)
    {
      mRoute = route;
      mSource = source;
      mIsOffline = isOffline;
      mTour = tour;
    }
  }

  /** Follows what the guide decides on. */
  interface Host
  {
    @Nullable
    HvvTrip getFollowedTrip();

    @NonNull
    HvvTour getFollowedTour();

    /** Takes another tour. The followed connection still leads to its next place. */
    void setTour(@NonNull HvvTour tour);

    /**
     * Follows another connection to the next place of the tour.
     *
     * @param route the connection, or null while the user stays at a stop without one.
     * @param stay the stay that the connection begins with, or null.
     * @param source the source that found the connection, or null for the one of the connection before.
     */
    void follow(@Nullable GtiRoute route, @Nullable HvvStay stay, @Nullable TransitSource source, long now);

    @Nullable
    TransitSource sourceById(@NonNull String id);

    /** Tells the user what the followed trip has told. */
    void onEvent(@NonNull HvvTrip trip, @NonNull HvvTrip.Event event, long now);

    /** Where the user is as latitude and longitude, or where they most likely are if no position tells. */
    @NonNull
    double[] whereabouts(long now);

    /** Whether a search is under way. Another one has to wait for it. */
    boolean isSearching();

    /** Searches, and passes the answer to {@link #onAnswer}. */
    void search(@NonNull Request request, @NonNull HvvTrip trip, long now);

    /** Tells the user that they are at a stop, and when to go on. */
    void onStopReached(long now);

    /** Tells the user the way that was found after they had set off. */
    void onWayFound(long now);

    void onFulfilled(@NonNull Wish wish, long goalBefore, long goalNow);

    /** Tells the user that nothing has come of what they asked for. */
    void onNothingFound(@NonNull TransitSource.Destination place, boolean isOffline);

    /** Tells the user, who wants to go on or has set off, that no way on has been found yet. */
    void onNoWay(@NonNull TransitSource.Destination place, boolean isOffline);

    /** Ends following. */
    void end();
  }

  /**
   * How the user gets to the next place of a tour: on from a stay as its stop says, or as the followed trip leads them.
   *
   * @param stay the stay that the way begins with, or null if they are on their way.
   */
  @NonNull
  static HvvTour.Way wayTo(@NonNull HvvTour tour, @NonNull HvvTrip trip, @Nullable HvvStay stay)
  {
    if (stay != null)
      return stay.getKind().mOnward;
    if (trip.isByBike())
      return HvvTour.Way.BY_BIKE;
    final boolean isWithBike = tour.hasStops() && tour.getStops().get(0).mKind == HvvTour.Kind.ALIGHT_WITH_BIKE;
    return isWithBike ? HvvTour.Way.TRANSIT_WITH_BIKE : HvvTour.Way.TRANSIT;
  }

  @NonNull
  private final Host mHost;
  private final ArrayDeque<Wish> mWishes = new ArrayDeque<>();
  /** Whether the followed trip has told that the user won't get the ride after a stay. */
  private boolean mOverstayed;
  private long mLastSearchAt;
  private long mLastAheadAt;
  /** How many searches in a row found nothing although there was a network. */
  private int mFailures;
  private boolean mWasOffline;
  private boolean mToldNoWay;

  HvvTourGuide(@NonNull Host host)
  {
    mHost = host;
  }

  /** Remembers what the user asks for until {@link #step} gets to it. */
  void wish(@NonNull Wish wish)
  {
    mWishes.add(wish);
  }

  /** Passes on what the followed trip tells, except for what is different at a stop. */
  void onEvents(@NonNull HvvTrip trip, @NonNull List<HvvTrip.Event> events, long now)
  {
    for (HvvTrip.Event event : events)
    {
      // Somebody who stays at a stop for longer hasn't missed the ride by accident.
      if (trip.getStay() != null
          && (event.mProblem == HvvTrip.Problem.TOO_LATE || event.mProblem == HvvTrip.Problem.MISSED))
        mOverstayed = true;
      // Getting to a stop has an alert of its own.
      else if (event.mAlert != HvvTrip.Alert.ARRIVED || !mHost.getFollowedTour().hasStops())
        mHost.onEvent(trip, event, now);
    }
  }

  /**
   * Moves the tour on. Call after the followed trip has been updated.
   *
   * @return whether the host follows another trip now, or none.
   */
  boolean step(long now)
  {
    final boolean overstayed = mOverstayed;
    mOverstayed = false;
    final HvvTrip trip = mHost.getFollowedTrip();
    if (trip == null)
      return true;
    final HvvTour tour = mHost.getFollowedTour();
    final HvvStay stay = trip.getStay();
    final HvvTrip.StayTurn turn = trip.checkStay(now);
    if (stay != null && (overstayed || turn == HvvTrip.StayTurn.OVERSTAYED))
    {
      // They stay for as long as they like now.
      mHost.follow(null, stay.until(0), null, now);
      return true;
    }
    if (stay != null && trip.isOnlyStay() && stay.isOver(now))
    {
      mHost.end();
      return true;
    }
    if (tour.hasStops() && hasReachedStop(trip, now))
      return true;
    if (mHost.isSearching())
      return false;

    if (!mWishes.isEmpty())
      fulfill(mWishes.remove(), trip, tour, now);
    else if (trip.isEnded())
      return false;
    else if (turn == HvvTrip.StayTurn.SET_OFF)
    {
      if (now - mLastSearchAt >= intervalFrom(SET_OFF_INTERVAL_MS))
        search(new Request(tour, null, false, null), trip, now);
    }
    else if (now - mLastAheadAt >= intervalFrom(AHEAD_INTERVAL_MS))
      lookAhead(trip, tour, now);
    // The time to go on has come, and there is nothing to tell them where to.
    if (stay != null && trip.isOnlyStay() && !stay.isOpen() && now >= stay.getUntil() && !mHost.isSearching())
      tellNoWay(tour);
    return mHost.getFollowedTrip() != trip;
  }

  private long intervalFrom(long first)
  {
    return Math.min(first << Math.min(mFailures, 10), MAX_INTERVAL_MS);
  }

  /** Tells the user once at each stop that no way on has been found. */
  private void tellNoWay(@NonNull HvvTour tour)
  {
    if (mToldNoWay)
      return;
    mToldNoWay = true;
    mHost.onNoWay(tour.getNext(), mWasOffline);
  }

  /** Searches the way on from a stay that has none, or the ways after the next stop if they no longer fit. */
  private void lookAhead(@NonNull HvvTrip trip, @NonNull HvvTour tour, long now)
  {
    final HvvStay stay = trip.getStay();
    final boolean isStale =
        trip.isOnlyStay() ? stay != null && !stay.isOpen() : tour.isOnwardStale(trip.getEndMillis());
    if (!isStale)
      return;
    mLastAheadAt = now;
    search(new Request(tour, stay, !trip.isOnlyStay(), null), trip, now);
  }

  /** Begins the stay at the next stop if the user is there. */
  private boolean hasReachedStop(@NonNull HvvTrip trip, long now)
  {
    if (trip.getPhase(now) == HvvTrip.Phase.ARRIVED)
    {
      // Somebody who is going to leave later can live next door to the stop.
      final boolean isLater = trip.getRideCount() == 0 && !trip.isByBike();
      reachStop(isLater ? Math.max(now, trip.getStartMillis()) : now, now);
    }
    // Inside a building, no position may show them there. They came when they were expected to then.
    else if (trip.isProbablyThere(now))
      reachStop(trip.getEndMillis(), now);
    // They haven't come near it for a long time, so nobody knows how long they stay.
    else if (trip.isEnded() && trip.getEndProblem() == HvvTrip.Problem.NONE)
      reachStop(GtiLeg.UNKNOWN_TIME, now);
    else
      return false;
    return true;
  }

  /** @param arrivalMillis when the user got to the next stop, or {@link GtiLeg#UNKNOWN_TIME}. */
  private void reachStop(long arrivalMillis, long now)
  {
    final HvvTour tour = mHost.getFollowedTour();
    final HvvTour.Stop stop = tour.getStops().get(0);
    final long until =
        stop.isOpen() || arrivalMillis == GtiLeg.UNKNOWN_TIME ? 0 : Math.max(now, stop.getReadyMillis(arrivalMillis));
    // The connection found before is taken unless it leaves too early, or so late that another one may do.
    final boolean fits =
        until != 0 && HvvTour.leavesAfter(stop.mOnward, until) && until >= stop.mReadyMillis - HvvTour.SOONER_MS;
    mLastAheadAt = 0;
    mFailures = 0;
    mToldNoWay = false;
    mHost.setTour(tour.withoutStop(0));
    mHost.follow(fits ? stop.mOnward : null, new HvvStay(stop.mPlace, stop.mKind, until, now),
                 stop.mSourceId == null ? null : mHost.sourceById(stop.mSourceId), now);
    mHost.onStopReached(now);
  }

  /** Does what the user has asked for, or starts the search that it takes. */
  private void fulfill(@NonNull Wish wish, @NonNull HvvTrip trip, @NonNull HvvTour tour, long now)
  {
    final HvvStay stay = trip.getStay();
    // A button tapped twice must not send them on from the next stop too.
    final boolean isHere = stay != null && stay.getPlace().isSamePlace(wish.mPlace);
    final int index = tour.indexOf(wish.mPlace.mLat, wish.mPlace.mLon);
    switch (wish.mKind)
    {
    case ADD:
    {
      final double[] here = mHost.whereabouts(now);
      final HvvTour rest = index >= 0 ? tour.withoutStop(index) : tour;
      final HvvTour longer =
          rest.withStop(wish.mPlace, wish.mMinutes, here[0], here[1], wayTo(tour, trip, trip.getStay()));
      final double away = HvvDepartures.distanceMeters(here[0], here[1], wish.mPlace.mLat, wish.mPlace.mLon);
      if (away <= HvvTrip.ARRIVE_AT_STOP_M && wish.mPlace.isSamePlace(longer.getNext()) && stay == null
          && !trip.isOnBoard() && trip.getSetOffMillis(now) <= now)
      {
        // They are there already.
        mHost.setTour(longer);
        reachStop(now, now);
      }
      else
        change(longer, wish, trip, now);
      break;
    }
    case REMOVE:
      if (index >= 0)
        change(tour.withoutUnwanted(index), wish, trip, now);
      break;
    case GO_ON:
      if (isHere)
        search(new Request(tour, null, false, wish), trip, now);
      break;
    case STAY_LONGER:
      if (isHere && !stay.isOpen())
      {
        final long until = Math.max(now, trip.isOnlyStay() ? stay.getUntil() : trip.getLeaveMillis());
        search(new Request(tour, stay.until(until + LONGER_MIN * 60_000L), false, wish), trip, now);
      }
      break;
    }
  }

  /** Searches the way through another tour, unless nobody knows when the user goes on. */
  private void change(@NonNull HvvTour tour, @NonNull Wish wish, @NonNull HvvTrip trip, long now)
  {
    final HvvStay stay = trip.getStay();
    if (trip.isOnlyStay() && stay != null && stay.isOpen())
    {
      mHost.setTour(tour);
      mHost.follow(null, stay, null, now);
      mHost.onFulfilled(wish, GtiLeg.UNKNOWN_TIME, GtiLeg.UNKNOWN_TIME);
      return;
    }
    final boolean keepsTrip = !trip.isOnlyStay() && tour.getNext().isSamePlace(mHost.getFollowedTour().getNext());
    search(new Request(tour, stay, keepsTrip, wish), trip, now);
  }

  private void search(@NonNull Request request, @NonNull HvvTrip trip, long now)
  {
    mLastSearchAt = now;
    mHost.search(request, trip, now);
  }

  /** @param trip the trip that was followed when the search began. */
  void onAnswer(@NonNull Request request, @NonNull HvvTrip trip, @NonNull Answer answer, long now)
  {
    final Wish wish = request.mWish;
    if (mHost.getFollowedTrip() != trip)
    {
      // They have got to a stop or been put on another connection meanwhile, so it takes another search from there.
      if (wish != null)
        mWishes.addFirst(wish);
      return;
    }
    if (!request.mKeepsTrip && answer.mRoute == null)
    {
      mWasOffline = answer.mIsOffline;
      if (wish == null && !answer.mIsOffline)
        mFailures++;
      // They stay longer all the same, and the way on is searched again.
      if (wish != null && wish.mKind == Wish.Kind.STAY_LONGER)
        mHost.follow(null, request.mStay, null, now);
      else if (wish != null)
        mHost.onNothingFound(request.mTour.getNext(), answer.mIsOffline);
      else if (request.mStay == null)
        tellNoWay(request.mTour);
      return;
    }
    final HvvTour tour = mHost.getFollowedTour();
    final long end = request.mKeepsTrip ? trip.getEndMillis() : answer.mRoute.getEndMillis();
    mFailures = answer.mTour.isOnwardStale(end) ? mFailures + 1 : 0;
    // Without a network, nothing takes the place of a connection that still works.
    if (wish == null && request.mKeepsTrip && tour.goesOn(end) && !answer.mTour.goesOn(end))
      return;

    final long goalBefore = tour.getGoalMillis(trip.getEndMillis());
    mHost.setTour(answer.mTour);
    if (!request.mKeepsTrip)
    {
      mToldNoWay = false;
      mHost.follow(answer.mRoute, request.mStay, answer.mSource, now);
    }
    final HvvTrip followed = mHost.getFollowedTrip();
    if (followed == null)
      return;
    if (wish != null && wish.mKind != Wish.Kind.GO_ON)
      mHost.onFulfilled(wish, goalBefore, answer.mTour.getGoalMillis(followed.getEndMillis()));
    else if (!request.mKeepsTrip && request.mStay == null)
      mHost.onWayFound(now);
  }
}
