package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The places that a connection leads to: the stops that the user makes on the way, with how long they stay at each, and
 * then the goal. The followed trip only leads to the next of these places. The connections from the stops on wait here
 * until the user gets there.
 */
final class HvvTour
{
  /** While a connection is followed, there can be this many stops ahead. */
  static final int MAX_STOPS = 5;
  /** How long the user stays if they don't know that yet. */
  static final int OPEN = 0;
  /** A connection may leave this much before the user means to go on. The sources count in whole minutes. */
  static final long EARLY_MS = 60_000;
  /** With this much more time than thought, an earlier connection may do. */
  static final long SOONER_MS = 5 * 60_000;
  /** A place this close to a stop is the stop. */
  private static final double SAME_PLACE_M = 15;

  /** How the user gets from one place to the next. */
  enum Way
  {
    TRANSIT,
    /** With their bicycle on the train. */
    TRANSIT_WITH_BIKE,
    BY_BIKE
  }

  /** What a stop is for, and how the user goes on from it. */
  enum Kind
  {
    USUAL("usual", Way.TRANSIT),
    /** A station where they leave their bicycle. */
    LOCK_BIKE("lock", Way.TRANSIT),
    /** Where they get it back. */
    GET_BIKE("get", Way.BY_BIKE),
    /** A station where they take it onto a train. */
    BOARD_WITH_BIKE("board", Way.TRANSIT_WITH_BIKE),
    /** A station where they leave the train with it. */
    ALIGHT_WITH_BIKE("alight", Way.BY_BIKE),
    /** A place that they visit with it. */
    VISIT_BY_BIKE("visit", Way.BY_BIKE);

    @NonNull
    final String mKey;
    @NonNull
    final Way mOnward;

    Kind(@NonNull String key, @NonNull Way onward)
    {
      mKey = key;
      mOnward = onward;
    }

    /** Whether the user wants something at such a stop. The others are only there for the bicycle. */
    boolean isWanted()
    {
      return this == USUAL || this == VISIT_BY_BIKE;
    }

    @NonNull
    static Kind of(@Nullable String key)
    {
      for (Kind kind : values())
      {
        if (kind.mKey.equals(key))
          return kind;
      }
      return USUAL;
    }
  }

  static final class Stop
  {
    @NonNull
    final TransitSource.Destination mPlace;
    @NonNull
    final Kind mKind;
    /** How many minutes the user stays, or {@link #OPEN}. */
    final int mMinutes;
    /** The connection from here to the next place, or null if none is known. */
    @Nullable
    final GtiRoute mOnward;
    /** The id of the source that found it, or null. */
    @Nullable
    final String mSourceId;
    /** When the user means to go on, as far as that was known in the search for it. */
    final long mReadyMillis;

    Stop(@NonNull TransitSource.Destination place, int minutes)
    {
      this(place, Kind.USUAL, minutes);
    }

    Stop(@NonNull TransitSource.Destination place, @NonNull Kind kind, int minutes)
    {
      this(place, kind, minutes, null, null, GtiLeg.UNKNOWN_TIME);
    }

    private Stop(@NonNull TransitSource.Destination place, @NonNull Kind kind, int minutes, @Nullable GtiRoute onward,
                 @Nullable String sourceId, long readyMillis)
    {
      mPlace = place;
      mKind = kind;
      mMinutes = minutes;
      mOnward = onward;
      mSourceId = sourceId;
      mReadyMillis = readyMillis;
    }

    /** The same stop with the connection on from it that has been found for a time, or with none. */
    @NonNull
    Stop goingOn(@Nullable Found found, long readyMillis)
    {
      return new Stop(mPlace, mKind, mMinutes, found == null ? null : found.mRoute,
                      found == null ? null : found.mSourceId, readyMillis);
    }

    @NonNull
    private Stop as(@NonNull Kind kind)
    {
      return new Stop(mPlace, kind, mMinutes);
    }

    boolean isOpen()
    {
      return mMinutes == OPEN;
    }

    /** When the user goes on from here if they get here at the given time. */
    long getReadyMillis(long arrivalMillis)
    {
      return arrivalMillis + mMinutes * 60_000L;
    }
  }

  /** A connection and the source that found it. */
  static final class Found
  {
    @NonNull
    final GtiRoute mRoute;
    @NonNull
    final String mSourceId;

    Found(@NonNull GtiRoute route, @NonNull String sourceId)
    {
      mRoute = route;
      mSourceId = sourceId;
    }
  }

  /** Searches the way from a stop to the next place that leaves at a time or later. */
  interface Finder
  {
    @WorkerThread
    @Nullable
    Found find(@NonNull Stop from, @NonNull TransitSource.Destination to, long leaveMillis);
  }

  /** Finds the connection from the stop with an index to the next place that the user takes at a time or later. */
  interface OnwardFinder
  {
    @WorkerThread
    @Nullable
    Found find(int stop, long leaveMillis);
  }

  @NonNull
  private final List<Stop> mStops;
  @NonNull
  private final TransitSource.Destination mGoal;

  private HvvTour(@NonNull List<Stop> stops, @NonNull TransitSource.Destination goal)
  {
    mStops = Collections.unmodifiableList(stops);
    mGoal = goal;
  }

  /** The way to a place without stops. */
  @NonNull
  static HvvTour to(@NonNull TransitSource.Destination goal)
  {
    return new HvvTour(new ArrayList<>(), goal);
  }

  /** The way to a place through stops in their order. */
  @NonNull
  static HvvTour through(@NonNull List<Stop> stops, @NonNull TransitSource.Destination goal)
  {
    return new HvvTour(new ArrayList<>(stops), goal);
  }

  @NonNull
  List<Stop> getStops()
  {
    return mStops;
  }

  boolean hasStops()
  {
    return !mStops.isEmpty();
  }

  @NonNull
  TransitSource.Destination getGoal()
  {
    return mGoal;
  }

  /** Where the followed trip leads: the first stop, or the goal if there is none. */
  @NonNull
  TransitSource.Destination getNext()
  {
    return getPlaceAfter(-1);
  }

  /** The place that a stop's connection leads to. */
  @NonNull
  private TransitSource.Destination getPlaceAfter(int stop)
  {
    return stop + 1 < mStops.size() ? mStops.get(stop + 1).mPlace : mGoal;
  }

  /**
   * The tour with another stop, put where it makes the way the least longer. Its connections still have to be searched.
   *
   * @param lat where the user is now, with {@code lon}.
   * @param way how they get to the first place of the tour.
   */
  @NonNull
  HvvTour withStop(@NonNull TransitSource.Destination place, int minutes, double lat, double lon, @NonNull Way way)
  {
    final int best = findPlaceFor(place, lat, lon, way);
    final List<Stop> stops = new ArrayList<>(mStops);
    stops.add(best, new Stop(place, getWayTo(best, way) == Way.BY_BIKE ? Kind.VISIT_BY_BIKE : Kind.USUAL, minutes));
    return new HvvTour(stops, mGoal);
  }

  /** The tour on which the user gets back the bicycle that they have locked somewhere, and rides on with it. */
  @NonNull
  HvvTour withBike(@NonNull TransitSource.Destination bike, int minutes, double lat, double lon)
  {
    final int best = findPlaceFor(bike, lat, lon, Way.TRANSIT);
    final List<Stop> stops = new ArrayList<>(mStops.subList(0, best));
    stops.add(new Stop(bike, Kind.GET_BIKE, minutes));
    for (Stop stop : mStops.subList(best, mStops.size()))
      stops.add(stop.as(Kind.VISIT_BY_BIKE));
    return new HvvTour(stops, mGoal);
  }

  /** The tour with a stop in front that has a connection to its first place. */
  @NonNull
  HvvTour after(@NonNull Stop first)
  {
    final List<Stop> stops = new ArrayList<>(mStops);
    stops.add(0, first);
    return new HvvTour(stops, mGoal);
  }

  /** How the user gets to the place with an index, where the goal comes after the last stop. */
  @NonNull
  private Way getWayTo(int place, @NonNull Way first)
  {
    return place == 0 ? first : mStops.get(place - 1).mKind.mOnward;
  }

  /** The index at which another stop makes the way the least longer. A train that takes the bicycle makes none. */
  private int findPlaceFor(@NonNull TransitSource.Destination place, double lat, double lon, @NonNull Way first)
  {
    int best = mStops.size();
    double least = Double.MAX_VALUE;
    for (int i = 0; i <= mStops.size(); i++)
    {
      if (getWayTo(i, first) == Way.TRANSIT_WITH_BIKE)
        continue;
      final double fromLat = i == 0 ? lat : mStops.get(i - 1).mPlace.mLat;
      final double fromLon = i == 0 ? lon : mStops.get(i - 1).mPlace.mLon;
      final TransitSource.Destination next = getPlaceAfter(i - 1);
      final double longer = HvvDepartures.distanceMeters(fromLat, fromLon, place.mLat, place.mLon)
                          + HvvDepartures.distanceMeters(place.mLat, place.mLon, next.mLat, next.mLon)
                          - HvvDepartures.distanceMeters(fromLat, fromLon, next.mLat, next.mLon);
      if (longer < least)
      {
        least = longer;
        best = i;
      }
    }
    return best;
  }

  /** The tour without one of its stops. */
  @NonNull
  HvvTour withoutStop(int index)
  {
    final List<Stop> stops = new ArrayList<>(mStops);
    stops.remove(index);
    return new HvvTour(stops, mGoal);
  }

  /** The tour without a stop that the user doesn't want any more. Without their bicycle, they can't ride on. */
  @NonNull
  HvvTour withoutUnwanted(int index)
  {
    final List<Stop> stops = new ArrayList<>(withoutStop(index).mStops);
    if (mStops.get(index).mKind == Kind.GET_BIKE)
    {
      for (int i = index; i < stops.size(); i++)
        stops.set(i, stops.get(i).as(Kind.USUAL));
    }
    return new HvvTour(stops, mGoal);
  }

  /** The index of the stop at a place, or -1. */
  int indexOf(double lat, double lon)
  {
    for (int i = 0; i < mStops.size(); i++)
    {
      final TransitSource.Destination place = mStops.get(i).mPlace;
      if (HvvDepartures.distanceMeters(lat, lon, place.mLat, place.mLon) <= SAME_PLACE_M)
        return i;
    }
    return -1;
  }

  /**
   * Searches the connections from every stop on, one after another, since each begins when the stay before it ends.
   * After an open stay, nobody knows when that is, so it goes no further.
   *
   * @param arrivalMillis when the user gets to the first stop, or {@link GtiLeg#UNKNOWN_TIME}.
   */
  @WorkerThread
  @NonNull
  HvvTour planOnward(@NonNull Finder finder, long arrivalMillis)
  {
    return planOnward(
        (stop, leaveMillis) -> finder.find(mStops.get(stop), getPlaceAfter(stop), leaveMillis), arrivalMillis);
  }

  @WorkerThread
  @NonNull
  HvvTour planOnward(@NonNull OnwardFinder finder, long arrivalMillis)
  {
    final List<Stop> stops = new ArrayList<>();
    long arrival = arrivalMillis;
    for (int i = 0; i < mStops.size(); i++)
    {
      final Stop stop = mStops.get(i);
      if (arrival == GtiLeg.UNKNOWN_TIME || stop.isOpen())
      {
        arrival = GtiLeg.UNKNOWN_TIME;
        stops.add(stop.goingOn(null, GtiLeg.UNKNOWN_TIME));
        continue;
      }
      final long ready = stop.getReadyMillis(arrival);
      final Found found = finder.find(i, ready);
      arrival = found == null ? GtiLeg.UNKNOWN_TIME : found.mRoute.getEndMillis();
      stops.add(stop.goingOn(found, ready));
    }
    return new HvvTour(stops, mGoal);
  }

  /** The tour with a connection for every stop, for somebody who gets to the first one at a time. */
  @NonNull
  HvvTour withOnward(@NonNull List<Found> onward, long arrivalMillis)
  {
    return planOnward((stop, leaveMillis) -> onward.get(stop), arrivalMillis);
  }

  /** Whether every stop has a connection on from it, up to one where the user stays for an unknown time. */
  boolean isPlanned()
  {
    for (Stop stop : mStops)
    {
      if (stop.isOpen())
        return true;
      if (stop.mOnward == null)
        return false;
    }
    return true;
  }

  /**
   * Whether the connections from the stops on have to be searched again for when the user gets to the first one now.
   * They do if there is none yet, if they would miss it, or if they get there so much earlier that another may do.
   */
  boolean isOnwardStale(long arrivalMillis)
  {
    if (mStops.isEmpty() || mStops.get(0).isOpen() || arrivalMillis == GtiLeg.UNKNOWN_TIME)
      return false;
    final Stop first = mStops.get(0);
    return !goesOn(arrivalMillis) || first.getReadyMillis(arrivalMillis) < first.mReadyMillis - SOONER_MS;
  }

  /** Whether there is a connection from the first stop on for somebody who gets there at a time. */
  boolean goesOn(long arrivalMillis)
  {
    return !mStops.isEmpty() && arrivalMillis != GtiLeg.UNKNOWN_TIME
        && leavesAfter(mStops.get(0).mOnward, mStops.get(0).getReadyMillis(arrivalMillis));
  }

  /** Whether a connection is there and doesn't leave before the user is ready for it. */
  static boolean leavesAfter(@Nullable GtiRoute route, long readyMillis)
  {
    if (route == null || route.isCancelled())
      return false;
    final long start = route.getStartMillis();
    return start == GtiLeg.UNKNOWN_TIME || start >= readyMillis - EARLY_MS;
  }

  /**
   * When the user gets to the goal, or {@link GtiLeg#UNKNOWN_TIME} as long as the way there isn't known.
   *
   * @param tripEndMillis when the followed trip gets to the next place.
   */
  long getGoalMillis(long tripEndMillis)
  {
    if (mStops.isEmpty())
      return tripEndMillis;
    for (Stop stop : mStops)
    {
      if (stop.mOnward == null)
        return GtiLeg.UNKNOWN_TIME;
    }
    return mStops.get(mStops.size() - 1).mOnward.getEndMillis();
  }

  @NonNull
  JSONObject toJson() throws JSONException
  {
    final JSONArray stops = new JSONArray();
    for (Stop stop : mStops)
    {
      final JSONObject json = new JSONObject();
      json.put("place", stop.mPlace.toJson());
      json.put("kind", stop.mKind.mKey);
      json.put("minutes", stop.mMinutes);
      if (stop.mOnward != null)
        json.put("onward", stop.mOnward.toJson());
      if (stop.mSourceId != null)
        json.put("source", stop.mSourceId);
      json.put("ready", stop.mReadyMillis);
      stops.put(json);
    }
    return new JSONObject().put("stops", stops).put("goal", mGoal.toJson());
  }

  @NonNull
  static HvvTour fromJson(@NonNull JSONObject json) throws JSONException
  {
    final JSONArray saved = json.getJSONArray("stops");
    final List<Stop> stops = new ArrayList<>();
    for (int i = 0; i < saved.length(); i++)
    {
      final JSONObject stop = saved.getJSONObject(i);
      final JSONObject onward = stop.optJSONObject("onward");
      stops.add(new Stop(TransitSource.Destination.fromJson(stop.getJSONObject("place")),
                         Kind.of(GtiClient.optString(stop, "kind")), stop.getInt("minutes"),
                         onward == null ? null : GtiRoute.fromSaved(onward), GtiClient.optString(stop, "source"),
                         stop.getLong("ready")));
    }
    return new HvvTour(stops, TransitSource.Destination.fromJson(json.getJSONObject("goal")));
  }
}
