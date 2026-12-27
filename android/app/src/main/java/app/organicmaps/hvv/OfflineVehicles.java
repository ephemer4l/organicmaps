package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the buses and trains in the timetable that the user may be on. The timetable doesn't know where the tracks run,
 * so a vehicle between two stops can be some way off the straight line, and many lines share a street. What tells them
 * apart is how far the user has moved along a line lately, and how late its vehicle would be then.
 */
final class OfflineVehicles
{
  /** A less accurate position than this would fit to every line around. */
  static final float MAX_ACCURACY_M = 250;
  /** The positions before the last one have to be better than this. */
  private static final float TRACK_ACCURACY_M = 100;
  private static final long TRACK_MS = 4 * 60_000;
  private static final long TRACK_GAP_MS = 10_000;
  private static final int MAX_FIXES = 16;
  /** A vehicle is no earlier than this and no later than that. */
  private static final int MAX_EARLY_S = 90;
  private static final int MAX_LATE_S = 15 * 60;
  /** While somebody rides, how late the vehicle is changes by no more than this within a few minutes. */
  private static final int MAX_SPREAD_S = 90;
  /**
   * Between two stops, a vehicle is within so many meters of the straight line and this part of its length. The tracks
   * of trains that don't stop for long run straighter.
   */
  private static final double ASIDE_M = 80;
  private static final double ASIDE_PART = 0.3;
  private static final double LONG_ASIDE_PART = 0.1;
  /** The same for most of them. */
  private static final double USUAL_ASIDE_M = 60;
  private static final double USUAL_ASIDE_PART = 0.1;
  private static final double USUAL_LONG_ASIDE_PART = 0.04;
  private static final double LONG_M = 2400;
  /** A position can seem to be this much further back than the one before it. */
  private static final double BACK_M = 30;
  /** How many positions of a ride may be wrong. */
  private static final int MAX_MISSES = 1;
  /** So many stops lie between two positions at most. */
  private static final int MAX_STOPS_BACK = 6;
  /** Whoever moves this fast, in meters per second, moves in the direction of their vehicle. */
  private static final double MOVING_MPS = 3;
  /** The timetable lets no vehicle stay between two stops for longer than this. */
  private static final int LONGEST_S = 60 * 60;
  /**
   * What counts against a vehicle by one: so many seconds that it is late or early or that this changes by, and so many
   * meters that the user has moved in another way than it has.
   */
  private static final double LATE_S = 180;
  private static final double EARLY_S = 45;
  private static final double SPREAD_S = 60;
  private static final double MOVED_M = 200;
  private static final double MAX_MOVED_M = 800;
  private static final double WRONG_DIRECTION = 3;
  /** A vehicle with more against it than the best one has by this isn't worth telling, or not without being asked. */
  private static final double MAX_BEHIND = 2.5;
  private static final double MAX_BEHIND_UNASKED = 1.5;
  private static final int MAX_VEHICLES = 8;
  /** Whoever has moved this far along a line, in meters, may well be on one of its vehicles. */
  private static final double LIKELY_M = 150;
  /** A position older than this doesn't tell where the user is, but where they have boarded a train. */
  private static final long OLD_MS = 60_000;
  /** The platforms of a station lie within so many meters of its entrances. */
  private static final double STATION_M = 400;
  /** Nobody gets to a platform faster than this, in meters per second. The times of the timetable are whole minutes. */
  private static final double FASTEST_MPS = 2.5;
  private static final int MINUTE_S = 60;
  private static final int MAX_TRAINS = 16;

  /** A vehicle that the user may be on. */
  static final class Vehicle
  {
    @NonNull
    private final OfflineTimetable mTable;
    @NonNull
    private final OfflineTimetable.DayView mView;
    private final int mPattern;
    private final int mInstance;
    /** How much later than by the timetable it runs, in seconds. */
    final int mLate;
    /** When the user's position has told how late it is, or 0 if none has. */
    final long mSeenAt;
    /** How far the user has moved along its line lately, in meters. */
    final double mMoved;
    /** What counts against it. */
    final double mPenalty;
    /** The position in the pattern of the stop where the user has got on, or -1 if that isn't known. */
    private final int mBoarded;

    Vehicle(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view, int pattern, int instance,
            int late, long seenAt, double moved, double penalty, int boarded)
    {
      mTable = table;
      mView = view;
      mPattern = pattern;
      mInstance = instance;
      mLate = late;
      mSeenAt = seenAt;
      mMoved = moved;
      mPenalty = penalty;
      mBoarded = boarded;
    }

    /** The same one if it is this many seconds late. */
    @NonNull
    Vehicle runningLate(int seconds, long seenAt)
    {
      return new Vehicle(mTable, mView, mPattern, mInstance, seconds, seenAt, mMoved, mPenalty, mBoarded);
    }

    /** The same one with how late the user's last position shows it to be, if that is on its way. */
    @NonNull
    Vehicle seenAt(@NonNull List<RecentTrack.Fix> track)
    {
      final List<RecentTrack.Fix> fixes = newestFirst(track);
      if (fixes.isEmpty() || fixes.get(0).mTime <= mSeenAt)
        return this;
      final RecentTrack.Fix fix = fixes.get(0);
      final int time = OfflineSource.seconds(mView, fix.mTime);
      Place closest = null;
      int late = 0;
      for (int stop = 0; stop + 1 < mTable.patternLength(mPattern); stop++)
      {
        final Place place = placeOn(mTable, mPattern, stop, fix);
        if (place == null || (closest != null && place.mAside >= closest.mAside))
          continue;
        final int seconds = latenessAt(mTable, mView, mInstance, place, time);
        if (seconds < -MAX_EARLY_S || seconds > MAX_LATE_S)
          continue;
        closest = place;
        late = seconds;
      }
      return closest == null ? this : runningLate(late, fix.mTime);
    }

    boolean isSame(@NonNull Vehicle other)
    {
      return getName().equals(other.getName()) && mInstance == other.mInstance;
    }

    /** Whether the user has moved along its line for a while. */
    boolean isLikely()
    {
      return mMoved >= LIKELY_M;
    }

    /** The line and where the vehicle goes. The user can't tell two vehicles apart that have both in common. */
    @NonNull
    private String getName()
    {
      return OfflineSource.lineName(mTable, mTable.mPatternRoute[mPattern]) + '\n'
    + OfflineSource.direction(mTable, mPattern, mView.mTrip[mInstance]);
    }

    /** The name of the stop where the user has got on, or null if that isn't known. */
    @Nullable
    String getBoardedAt()
    {
      return mBoarded < 0 ? null : mTable.string(mTable.mStopName[mTable.patternStop(mPattern, mBoarded)]);
    }

    /** When it has left that stop by the timetable. */
    long getBoardedMillis()
    {
      return OfflineSource.millis(mView, mTable.departure(mView, mInstance, Math.max(0, mBoarded)));
    }

    /** The ride from the stop that it has left last to its last one, or null once it is there. */
    @Nullable
    GtiLeg getRide(long now, @NonNull String language)
    {
      final int time = OfflineSource.seconds(mView, now) - mLate;
      final int last = mTable.patternLength(mPattern) - 1;
      if (time >= mTable.arrival(mView, mInstance, last))
        return null;
      int from = 0;
      while (from + 1 < last && mTable.departure(mView, mInstance, from + 1) <= time)
        from++;
      return OfflineSource.rideOf(mTable, mView, mPattern, mInstance, from, last, language)
          .runningLater(mLate * 1000L, 0);
    }
  }

  /** How far along the line between two stops a position lies, from 0 to 1, and how far off it is, in meters. */
  private static final class Place
  {
    final int mStop;
    final double mPart;
    final double mAside;
    final double mLength;

    Place(int stop, double part, double aside, double length)
    {
      mStop = stop;
      mPart = part;
      mAside = aside;
      mLength = length;
    }
  }

  private OfflineVehicles() {}

  /**
   * All vehicles that the user may be on. Without a position from the last minute they are probably below the ground,
   * so then the trains count too that have left since from the station where they were.
   *
   * @param track where the user has been, the oldest position first.
   */
  @NonNull
  static List<Vehicle> findAll(@NonNull OfflineTimetable table, @NonNull List<RecentTrack.Fix> track, long now)
  {
    final List<RecentTrack.Fix> fixes = newestFirst(track);
    final List<Vehicle> vehicles = find(table, track, now);
    if (fixes.isEmpty() || now - fixes.get(0).mTime <= OLD_MS)
      return vehicles;
    vehicles.removeIf(vehicle -> !vehicle.isLikely());
    for (Vehicle train : findTrains(table, fixes.get(0), now))
    {
      boolean isNew = true;
      for (Vehicle vehicle : vehicles)
        isNew &= !vehicle.getName().equals(train.getName());
      if (isNew)
        vehicles.add(train);
    }
    return vehicles;
  }

  /** The vehicles that the user has moved along with for a while, or none if they haven't been as fast as one. */
  @NonNull
  static List<Vehicle> findLikely(@NonNull OfflineTimetable table, @NonNull List<RecentTrack.Fix> track, long now)
  {
    if (!RecentTrack.isRiding(track))
      return new ArrayList<>();
    final List<Vehicle> vehicles = find(table, track, now);
    final double most = vehicles.isEmpty() ? 0 : vehicles.get(0).mPenalty + MAX_BEHIND_UNASKED;
    vehicles.removeIf(vehicle -> !vehicle.isLikely() || vehicle.mPenalty > most);
    return vehicles;
  }

  /**
   * The trains that have left a station since the user was there and that are still under way, the first one that they
   * could catch before the others. Of those of a line in one direction, only one counts.
   */
  @NonNull
  private static List<Vehicle> findTrains(@NonNull OfflineTimetable table, @NonNull RecentTrack.Fix last, long now)
  {
    final List<Vehicle> trains = new ArrayList<>();
    if (!table.covers(last.mTime))
      return trains;
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(last.mTime));
    final int time = OfflineSource.seconds(view, now);
    final Map<String, Vehicle> first = new HashMap<>();
    for (int stop = 0; stop < table.stopCount(); stop++)
    {
      final double meters =
          HvvDepartures.distanceMeters(last.mLat, last.mLon, table.stopLat(stop), table.stopLon(stop));
      if (meters > STATION_M)
        continue;
      final int there = OfflineSource.seconds(view, last.mTime) + (int) (meters / FASTEST_MPS) - MINUTE_S;
      for (int at = table.mStopPatternStart[stop]; at < table.mStopPatternStart[stop + 1]; at++)
      {
        final int pattern = table.mStopPatterns[at];
        final int position = table.mStopPatternPos[at];
        final int end = view.mPatternStart[pattern + 1];
        if (position + 1 == table.patternLength(pattern)
            || !"TRAIN".equals(OfflineSource.simpleType(table.mRouteType[table.mPatternRoute[pattern]])))
          continue;
        for (int i = OfflineSource.firstLeaving(table, view, pattern, position, there);
             i < end && table.departure(view, i, position) <= time; i++)
        {
          final Vehicle train =
              new Vehicle(table, view, pattern, i, 0, 0, 0, table.departure(view, i, position), position);
          if (train.getRide(now, "en") == null)
            continue;
          final Vehicle other = first.get(train.getName());
          if (other == null || train.mPenalty < other.mPenalty)
            first.put(train.getName(), train);
        }
      }
    }
    trains.addAll(first.values());
    Collections.sort(trains, (a, b) -> Double.compare(a.mPenalty, b.mPenalty));
    return new ArrayList<>(trains.subList(0, Math.min(MAX_TRAINS, trains.size())));
  }

  /**
   * The vehicles that the user's positions fit to, the most likely one first. Of those of a line in one direction, only
   * one counts.
   *
   * @param track where the user has been, the oldest position first.
   */
  @NonNull
  static List<Vehicle> find(@NonNull OfflineTimetable table, @NonNull List<RecentTrack.Fix> track, long now)
  {
    final List<RecentTrack.Fix> fixes = newestFirst(track);
    if (fixes.isEmpty() || !table.covers(fixes.get(0).mTime))
      return new ArrayList<>();
    final RecentTrack.Fix last = fixes.get(0);
    final OfflineTimetable.DayView view = table.dayView(OfflineTimetable.dayOf(last.mTime));
    final int time = OfflineSource.seconds(view, last.mTime);
    final double moved = movedMeters(fixes);
    final Map<String, Vehicle> best = new HashMap<>();
    for (int pattern = 0; pattern < table.patternCount(); pattern++)
    {
      for (int stop = 0; stop + 1 < table.patternLength(pattern); stop++)
      {
        final Place place = placeOn(table, pattern, stop, last);
        if (place == null)
          continue;
        final int end = view.mPatternStart[pattern + 1];
        for (int i = OfflineSource.firstLeaving(table, view, pattern, stop, time - MAX_LATE_S - LONGEST_S);
             i < end && table.departure(view, i, stop) <= time + MAX_EARLY_S; i++)
        {
          final int late = latenessAt(table, view, i, place, time);
          if (late < -MAX_EARLY_S || late > MAX_LATE_S)
            continue;
          final Vehicle vehicle = follow(table, view, pattern, i, place, fixes, moved);
          if (vehicle.getRide(now, "en") == null)
            continue;
          final Vehicle other = best.get(vehicle.getName());
          if (other == null || vehicle.mPenalty < other.mPenalty)
            best.put(vehicle.getName(), vehicle);
        }
      }
    }
    final List<Vehicle> vehicles = new ArrayList<>(best.values());
    Collections.sort(vehicles, (a, b) -> Double.compare(a.mPenalty, b.mPenalty));
    int count = 0;
    while (count < Math.min(MAX_VEHICLES, vehicles.size())
           && vehicles.get(count).mPenalty <= vehicles.get(0).mPenalty + MAX_BEHIND)
      count++;
    return new ArrayList<>(vehicles.subList(0, count));
  }

  /** The good positions of the last minutes, the last one first, with some time between each two. */
  @NonNull
  private static List<RecentTrack.Fix> newestFirst(@NonNull List<RecentTrack.Fix> track)
  {
    final List<RecentTrack.Fix> fixes = new ArrayList<>();
    for (int i = track.size() - 1; i >= 0 && fixes.size() < MAX_FIXES; i--)
    {
      final RecentTrack.Fix fix = track.get(i);
      if (fixes.isEmpty())
      {
        if (fix.mAccuracy <= MAX_ACCURACY_M)
          fixes.add(fix);
        continue;
      }
      if (fix.mTime < fixes.get(0).mTime - TRACK_MS)
        break;
      if (fix.mAccuracy <= TRACK_ACCURACY_M && fix.mTime <= fixes.get(fixes.size() - 1).mTime - TRACK_GAP_MS)
        fixes.add(fix);
    }
    return fixes;
  }

  /** Where a position lies between a stop of a line and the next one, or null if it is too far away from there. */
  @Nullable
  private static Place placeOn(@NonNull OfflineTimetable table, int pattern, int stop, @NonNull RecentTrack.Fix fix)
  {
    final int from = table.patternStop(pattern, stop);
    final int to = table.patternStop(pattern, stop + 1);
    final double metersPerLon = HvvGeo.M_PER_DEGREE * Math.cos(Math.toRadians(fix.mLat));
    final double ax = (table.stopLon(from) - fix.mLon) * metersPerLon;
    final double ay = (table.stopLat(from) - fix.mLat) * HvvGeo.M_PER_DEGREE;
    final double dx = (table.stopLon(to) - fix.mLon) * metersPerLon - ax;
    final double dy = (table.stopLat(to) - fix.mLat) * HvvGeo.M_PER_DEGREE - ay;
    final double square = dx * dx + dy * dy;
    final double part = square == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / square));
    final double aside = Math.hypot(ax + part * dx, ay + part * dy);
    final double length = Math.sqrt(square);
    return aside > asideOver(length, ASIDE_M, ASIDE_PART, LONG_ASIDE_PART) + fix.mAccuracy
      ? null
      : new Place(stop, part, aside, length);
  }

  private static double asideOver(double length, double meters, double part, double longPart)
  {
    return meters + part * Math.min(length, LONG_M) + longPart * Math.max(0, length - LONG_M);
  }

  /** How far away the user was within the last minutes from where they are, up to what tells enough. */
  private static double movedMeters(@NonNull List<RecentTrack.Fix> fixes)
  {
    final RecentTrack.Fix last = fixes.get(0);
    double moved = 0;
    for (RecentTrack.Fix fix : fixes)
      moved = Math.max(moved, HvvDepartures.distanceMeters(last.mLat, last.mLon, fix.mLat, fix.mLon) - fix.mAccuracy);
    return Math.min(moved, MAX_MOVED_M);
  }

  private static int latenessAt(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view, int instance,
                                @NonNull Place place, int time)
  {
    final int departure = table.departure(view, instance, place.mStop);
    final int arrival = table.arrival(view, instance, place.mStop + 1);
    return time - departure - (int) Math.round(place.mPart * (arrival - departure));
  }

  /**
   * Goes back along the user's track for as long as they can have been on a vehicle, and weighs what it tells.
   *
   * @param usersWay how far the user has moved in the time of the track.
   */
  @NonNull
  private static Vehicle follow(@NonNull OfflineTimetable table, @NonNull OfflineTimetable.DayView view, int pattern,
                                int instance, @NonNull Place last, @NonNull List<RecentTrack.Fix> fixes,
                                double usersWay)
  {
    Place place = last;
    double sum = latenessAt(table, view, instance, last, OfflineSource.seconds(view, fixes.get(0).mTime));
    double aside = asideOf(last, fixes.get(0));
    double lowest = sum;
    double highest = sum;
    double moved = 0;
    int count = 1;
    int misses = 0;
    for (int k = 1; k < fixes.size() && misses <= MAX_MISSES; k++)
    {
      final RecentTrack.Fix fix = fixes.get(k);
      final int time = OfflineSource.seconds(view, fix.mTime);
      Place before = null;
      double off = MAX_SPREAD_S;
      double way = 0;
      double wayBefore = 0;
      for (int stop = place.mStop; stop >= Math.max(0, place.mStop - MAX_STOPS_BACK); stop--)
      {
        final Place here = placeOn(table, pattern, stop, fix);
        if (here != null)
        {
          final double back =
              stop == place.mStop ? (place.mPart - here.mPart) * here.mLength : way + (1 - here.mPart) * here.mLength;
          final double difference = Math.abs(latenessAt(table, view, instance, here, time) - sum / count);
          if (back >= -BACK_M - fix.mAccuracy && difference <= off)
          {
            before = here;
            off = difference;
            wayBefore = back;
          }
        }
        way += stop == place.mStop ? place.mPart * place.mLength : lengthOf(table, pattern, stop);
      }
      if (before == null)
      {
        misses++;
        continue;
      }
      final double late = latenessAt(table, view, instance, before, time);
      sum += late;
      count++;
      lowest = Math.min(lowest, late);
      highest = Math.max(highest, late);
      aside += asideOf(before, fix);
      moved += Math.max(0, wayBefore);
      place = before;
    }
    final double late = sum / count;
    double penalty = (late < 0 ? -late / EARLY_S : late / LATE_S) + aside / count + (highest - lowest) / SPREAD_S
                   + Math.max(0, usersWay - moved) / MOVED_M;
    if (isOtherWay(table, pattern, last, fixes.get(0)))
      penalty += WRONG_DIRECTION;
    return new Vehicle(table, view, pattern, instance,
                       latenessAt(table, view, instance, last, OfflineSource.seconds(view, fixes.get(0).mTime)),
                       fixes.get(0).mTime, moved, penalty, -1);
  }

  /** How far off the line between two stops a position is, where 1 is usual for the track there. */
  private static double asideOf(@NonNull Place place, @NonNull RecentTrack.Fix fix)
  {
    return place.mAside
  / (asideOver(place.mLength, USUAL_ASIDE_M, USUAL_ASIDE_PART, USUAL_LONG_ASIDE_PART) + fix.mAccuracy / 2);
  }

  /** Whether the user moves against the direction of a line. */
  private static boolean isOtherWay(@NonNull OfflineTimetable table, int pattern, @NonNull Place place,
                                    @NonNull RecentTrack.Fix fix)
  {
    if (Float.isNaN(fix.mBearing) || !(fix.mSpeed >= MOVING_MPS))
      return false;
    final int from = table.patternStop(pattern, place.mStop);
    final int to = table.patternStop(pattern, place.mStop + 1);
    final double x = (table.stopLon(to) - table.stopLon(from)) * Math.cos(Math.toRadians(fix.mLat));
    final double y = table.stopLat(to) - table.stopLat(from);
    final double bearing = Math.toRadians(fix.mBearing);
    return x * Math.sin(bearing) + y * Math.cos(bearing) < 0;
  }

  private static double lengthOf(@NonNull OfflineTimetable table, int pattern, int stop)
  {
    final int from = table.patternStop(pattern, stop);
    final int to = table.patternStop(pattern, stop + 1);
    return HvvDepartures.distanceMeters(table.stopLat(from), table.stopLon(from), table.stopLat(to), table.stopLon(to));
  }
}
