package app.organicmaps.hvv;

import android.content.Context;
import android.widget.Toast;
import androidx.annotation.NonNull;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;

/** Reminds the user of the last good connection of the night, as of a regular trip that is only made once. */
final class HvvLastReminder
{
  /** There is only one of them, and it has a fixed place among the trips. */
  private static final String ID = "last";
  /** How many minutes before they have to leave the user hears about it. */
  private static final int NOTICE = 20;
  /** The connection can be late and still be the last one. */
  private static final long MAX_LATE_MS = 15 * 60_000;
  /** It has to get there this long before the next one, to be told from it. */
  private static final long BEFORE_NEXT_MS = 5 * 60_000;

  private HvvLastReminder() {}

  static boolean isSet(@NonNull Context context, @NonNull HvvNight.Last last)
  {
    final RegularTrip trip = RegularTrips.byId(context, ID);
    return trip != null && trip.mOnce != null && trip.mOnce.mArriveBy == arriveBy(last);
  }

  static void set(@NonNull Context context, @NonNull HvvNight.Last last, double fromLat, double fromLon,
                  @NonNull TransitSource.Destination goal)
  {
    final MyPlace from = new MyPlace(ID, "", MyPlace.Icon.STAR, fromLat, fromLon, "");
    final MyPlace to = new MyPlace(ID, goal.mName, MyPlace.Icon.STAR, goal.mLat, goal.mLon, "");
    final long next = last.mNext == null ? 0 : last.mNext.getEndMillis();
    RegularTrips.put(context, new RegularTrip(ID, new RegularTrip.Once(from, to, arriveBy(last), next), NOTICE));
    Toast.makeText(context, context.getString(R.string.hvv_last_will_remind, NOTICE), Toast.LENGTH_LONG).show();
    // Without the permission, there is no way to tell them.
    if (MwmApplication.from(context).getTopActivity() instanceof MwmActivity activity)
      activity.requestPostNotificationsPermission();
  }

  static void remove(@NonNull Context context)
  {
    RegularTrips.remove(context, ID);
  }

  private static long arriveBy(@NonNull HvvNight.Last last)
  {
    final long latest = last.mRoute.getEndMillis() + MAX_LATE_MS;
    return last.mNext == null ? latest : Math.min(latest, last.mNext.getEndMillis() - BEFORE_NEXT_MS);
  }
}
