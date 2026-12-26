package app.organicmaps.hvv;

import android.content.Context;
import android.widget.Toast;
import androidx.annotation.NonNull;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import java.util.List;

/**
 * Reminds the user of a connection that they picked for later, or of the last good one of the night, as of a regular
 * trip that is only made once.
 */
final class TripReminder
{
  /** There is only one last connection of the night, and it has a fixed place among the trips. */
  private static final String LAST_ID = "last";
  /** The times of a connection that the user picked follow, so that there can be several of them. */
  private static final String PICKED_ID = "picked_";
  /** How many minutes before they have to leave the user hears about it. */
  private static final int NOTICE = 20;
  private static final long MINUTE = 60_000;
  /** The connection can be late and still be the one that is meant. */
  private static final long MAX_LATE_MS = 15 * MINUTE;
  /** The last one of the night has to get there this long before the next one, to be told from it. */
  private static final long BEFORE_NEXT_MS = 5 * MINUTE;

  private TripReminder() {}

  /** Whether a trip is the last good connection of the night. */
  static boolean isLast(@NonNull RegularTrip trip)
  {
    return trip.mId.equals(LAST_ID);
  }

  static boolean isSet(@NonNull Context context, @NonNull HvvNight.Last last)
  {
    final RegularTrip trip = RegularTrips.byId(context, LAST_ID);
    return trip != null && trip.mOnce != null && trip.mOnce.mArriveBy == arriveBy(last);
  }

  static void set(@NonNull Context context, @NonNull HvvNight.Last last, double fromLat, double fromLon,
                  @NonNull TransitSource.Destination goal)
  {
    put(context, LAST_ID, fromLat, fromLon, goal, arriveBy(last), last.mNext == null ? 0 : last.mNext.getEndMillis());
  }

  static void removeLast(@NonNull Context context)
  {
    RegularTrips.remove(context, LAST_ID);
  }

  static boolean isSet(@NonNull Context context, @NonNull GtiRoute picked)
  {
    return RegularTrips.byId(context, idOf(picked)) != null;
  }

  /** @param arriveBy when the user has to be there, see {@link #latestArrival}. */
  static void set(@NonNull Context context, @NonNull GtiRoute picked, long arriveBy, double fromLat, double fromLon,
                  @NonNull TransitSource.Destination goal)
  {
    put(context, idOf(picked), fromLat, fromLon, goal, arriveBy, 0);
  }

  static void remove(@NonNull Context context, @NonNull GtiRoute picked)
  {
    RegularTrips.remove(context, idOf(picked));
  }

  /**
   * The latest time at which a picked connection may get there. A later look finds it again even if it is late, and
   * doesn't take the next one for it.
   *
   * @param plans the connections it was picked from.
   */
  static long latestArrival(@NonNull GtiRoute picked, @NonNull List<HvvPlan> plans)
  {
    final long end = picked.getEndMillis();
    long latest = end + MAX_LATE_MS;
    for (HvvPlan plan : plans)
    {
      final long other = plan.getWhole().getEndMillis();
      if (other > end)
        latest = Math.min(latest, Math.max(end, other - MINUTE));
    }
    return latest;
  }

  private static void put(@NonNull Context context, @NonNull String id, double fromLat, double fromLon,
                          @NonNull TransitSource.Destination goal, long arriveBy, long nextArrival)
  {
    final MyPlace from = new MyPlace(id, "", MyPlace.Icon.STAR, fromLat, fromLon, "");
    final MyPlace to = new MyPlace(id, goal.mName, MyPlace.Icon.STAR, goal.mLat, goal.mLon, "");
    RegularTrips.put(context, new RegularTrip(id, new RegularTrip.Once(from, to, arriveBy, nextArrival), NOTICE));
    Toast.makeText(context, context.getString(R.string.hvv_last_will_remind, NOTICE), Toast.LENGTH_LONG).show();
    // Without the permission, there is no way to tell them.
    if (MwmApplication.from(context).getTopActivity() instanceof MwmActivity activity)
      activity.requestPostNotificationsPermission();
  }

  @NonNull
  private static String idOf(@NonNull GtiRoute picked)
  {
    return PICKED_ID + picked.getStartMillis() + "_" + picked.getEndMillis();
  }

  private static long arriveBy(@NonNull HvvNight.Last last)
  {
    final long latest = last.mRoute.getEndMillis() + MAX_LATE_MS;
    return last.mNext == null ? latest : Math.min(latest, last.mNext.getEndMillis() - BEFORE_NEXT_MS);
  }
}
