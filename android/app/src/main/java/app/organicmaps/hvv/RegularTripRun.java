package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.time.ZoneId;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What is known about the next time that the user makes a regular trip: which connection gets them there in time, and
 * what they have been told about it. It also says when to look again. Far ahead that is rarely, and closer to the time
 * to leave it is more often, because delays only show then.
 */
final class RegularTripRun
{
  private static final long MINUTE = 60_000;
  /** The first look that has to get the live times right is this long before the user is told. */
  private static final long AHEAD_MS = 45 * MINUTE;
  /** Looks don't come closer together than this. */
  private static final long MIN_GAP_MS = 4 * MINUTE;
  /** How long to wait if no connection was found, shortly before the trip and long before it. */
  private static final long RETRY_MS = 10 * MINUTE;
  private static final long RETRY_LATER_MS = 60 * MINUTE;
  /** How long a trip takes as long as no connection has told that. */
  private static final long USUAL_MS = 75 * MINUTE;
  /** An alarm can come a little early. */
  private static final long EARLY_MS = 30_000;
  /** Whoever hasn't left this long after the time to leave doesn't need to be told any more. */
  private static final long OVER_MS = 2 * MINUTE;
  /** The time to leave has to change this much to be worth a word. */
  private static final long NEWS_MS = 2 * MINUTE;

  /** What the user has to hear after a look at the connection. */
  enum News
  {
    NONE,
    /** It's time to get ready. */
    SOON,
    EARLIER,
    LATER,
    /** It's another connection, but the time to leave is about the same. */
    CHANGED
  }

  /** When to be there, or 0 if the trip isn't made on any day. */
  final long mArriveBy;
  /** When to leave, or 0 if no connection is known. */
  final long mLeave;
  /** The time to leave that the user has been told, or 0. */
  final long mTold;
  /** How long the trip takes. It stays from one time to the next. */
  private final long mUsual;
  /** Whether the user doesn't make the trip this time. */
  private final boolean mIsSkipped;
  @Nullable
  final HvvTripStore.Saved mFound;

  RegularTripRun(long arriveBy, long leave, long told, long usual, boolean isSkipped,
                 @Nullable HvvTripStore.Saved found)
  {
    mArriveBy = arriveBy;
    mLeave = leave;
    mTold = told;
    mUsual = usual;
    mIsSkipped = isSkipped;
    mFound = found;
  }

  /** Nothing is known yet. */
  @NonNull
  static RegularTripRun begin()
  {
    return new RegularTripRun(0, 0, 0, USUAL_MS, false, null);
  }

  /** This time if it is still to come, or else the next time that the trip is made. */
  @NonNull
  RegularTripRun at(@NonNull RegularTrip trip, long now, @NonNull ZoneId zone)
  {
    final boolean isOver = mIsSkipped || now > (mLeave == 0 ? mArriveBy : mLeave + OVER_MS - EARLY_MS);
    // This time can be tomorrow's already, while today's time to be there is still ahead. In another time zone, it's
    // none of the times of the trip any more.
    if (!isOver && trip.nextArrival(mArriveBy - 1, zone) == mArriveBy)
      return this;
    return new RegularTripRun(trip.nextArrival(Math.max(now, isOver ? mArriveBy : 0), zone), 0, 0, mUsual, false, null);
  }

  @NonNull
  RegularTripRun skipped()
  {
    return new RegularTripRun(mArriveBy, mLeave, mTold, mUsual, true, null);
  }

  /** The same time with the connection that a look has found. */
  @NonNull
  RegularTripRun with(@NonNull HvvTripStore.Saved found, long leave)
  {
    return new RegularTripRun(mArriveBy, leave, mTold, Math.max(MINUTE, mArriveBy - leave), false, found);
  }

  @NonNull
  RegularTripRun told()
  {
    return new RegularTripRun(mArriveBy, mLeave, mLeave, mUsual, mIsSkipped, mFound);
  }

  /** What is new for the user since the run before this look. */
  @NonNull
  News since(@NonNull RegularTripRun before, long now, long notice)
  {
    if (mLeave == 0)
      return News.NONE;
    if (mTold == 0)
      return now >= mLeave - notice - EARLY_MS ? News.SOON : News.NONE;
    if (mLeave <= mTold - NEWS_MS)
      return News.EARLIER;
    if (mLeave >= mTold + NEWS_MS)
      return News.LATER;
    return ridesOf(this).equals(ridesOf(before)) ? News.NONE : News.CHANGED;
  }

  /** When to look the next time, or 0 for never. */
  long nextLook(long now, long notice)
  {
    if (mArriveBy == 0)
      return 0;
    if (mLeave == 0)
    {
      final long first = mArriveBy - mUsual - notice - AHEAD_MS;
      return now >= first ? now + RETRY_MS : Math.min(first, now + RETRY_LATER_MS);
    }
    if (mTold != 0)
      return mLeave - now > MIN_GAP_MS ? now + MIN_GAP_MS : Math.max(now, mLeave) + OVER_MS;
    final long tell = mLeave - notice;
    // They should know by now, but they are still on another way.
    if (now >= tell)
      return now + MIN_GAP_MS;
    if (tell - now > AHEAD_MS)
      return tell - AHEAD_MS;
    final long half = (tell - now) / 2;
    return half < MIN_GAP_MS ? Math.max(tell, now + EARLY_MS) : now + half;
  }

  /**
   * The connection that gets the user there in time and leaves last, or null.
   *
   * @param routes the connections to choose from.
   */
  @Nullable
  static GtiRoute lastInTime(@NonNull List<GtiRoute> routes, long now, long arriveBy)
  {
    GtiRoute best = null;
    for (GtiRoute route : routes)
    {
      final long start = route.getStartMillis();
      final long end = route.getEndMillis();
      if (!canTake(route, now) || end > arriveBy + EARLY_MS)
        continue;
      if (best == null || start > best.getStartMillis()
          || (start == best.getStartMillis() && route.getChanges() < best.getChanges()))
        best = route;
    }
    return best;
  }

  /** The connection that gets the user there first, or null. */
  @Nullable
  static GtiRoute firstThere(@NonNull List<GtiRoute> routes, long now)
  {
    GtiRoute best = null;
    for (GtiRoute route : routes)
    {
      if (canTake(route, now) && (best == null || route.getEndMillis() < best.getEndMillis()))
        best = route;
    }
    return best;
  }

  private static boolean canTake(@NonNull GtiRoute route, long now)
  {
    final long start = route.getStartMillis();
    return start != GtiLeg.UNKNOWN_TIME && route.getEndMillis() != GtiLeg.UNKNOWN_TIME && !route.isCancelled()
        && start >= now - MINUTE;
  }

  /** The lines of the rides with the times that the timetable has for them. */
  @NonNull
  private static String ridesOf(@NonNull RegularTripRun run)
  {
    final StringBuilder rides = new StringBuilder();
    if (run.mFound == null || run.mFound.mRoute == null)
      return "";
    for (GtiLeg ride : run.mFound.mRoute.getRides())
    {
      final long planned = ride.getDepartureMillis() - ride.getDepartureDelayMinutes() * MINUTE;
      rides.append(ride.getLine()).append(' ').append(planned / MINUTE).append(';');
    }
    return rides.toString();
  }

  @NonNull
  JSONObject toJson() throws JSONException
  {
    final JSONObject json = new JSONObject()
                                .put("arrive", mArriveBy)
                                .put("leave", mLeave)
                                .put("told", mTold)
                                .put("usual", mUsual)
                                .put("skipped", mIsSkipped);
    if (mFound != null)
      json.put("found", HvvTripStore.toJson(mFound));
    return json;
  }

  @NonNull
  static RegularTripRun fromJson(@NonNull JSONObject json) throws JSONException
  {
    final JSONObject found = json.optJSONObject("found");
    return new RegularTripRun(json.optLong("arrive"), json.optLong("leave"), json.optLong("told"),
                              json.optLong("usual", USUAL_MS), json.optBoolean("skipped"),
                              found == null ? null : HvvTripStore.fromJson(found));
  }
}
