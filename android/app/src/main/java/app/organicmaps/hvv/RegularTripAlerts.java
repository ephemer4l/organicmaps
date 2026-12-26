package app.organicmaps.hvv;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.core.app.NotificationChannelCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import java.util.List;

/** The notifications that say when to leave for a regular trip. Each trip has one of its own. */
final class RegularTripAlerts
{
  /** Opens the app and follows the connection of a trip. */
  static final String ACTION_FOLLOW = "app.organicmaps.hvv.FOLLOW_TRIP";

  private static final String CHANNEL = "HVV_REGULAR_TRIPS";
  private static final int NOTIFICATION_ID = 54403;
  /** It goes away by itself this long after the time to leave. */
  private static final long STAY_MS = 10 * 60_000;

  private RegularTripAlerts() {}

  static void show(@NonNull Context context, @NonNull RegularTrip trip, @NonNull MyPlace to,
                   @NonNull RegularTripRun run, @NonNull RegularTripRun.News news)
  {
    if (!HvvAlerts.canPost(context) || run.mFound == null || run.mFound.mRoute == null)
      return;
    final NotificationManagerCompat manager = NotificationManagerCompat.from(context);
    manager.createNotificationChannel(
        new NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName(context.getString(R.string.regular_trips))
            .setDescription(context.getString(R.string.regular_trips_channel_description))
            .setVibrationEnabled(true)
            .build());

    // Only what calls for something makes a sound.
    final boolean isUrgent = news == RegularTripRun.News.SOON || news == RegularTripRun.News.EARLIER;
    if (isUrgent)
      cancel(context, trip.mId);
    final String text = textOf(context, trip, run, to);
    final PendingIntent follow = followIntent(context, trip.mId);
    manager.notify(
        trip.mId, NOTIFICATION_ID,
        new NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(app.organicmaps.branding.R.drawable.ic_splash)
            .setColor(ContextCompat.getColor(context, R.color.notification))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentTitle(context.getString(titleOf(trip, news), HvvUi.formatTime(context, run.mLeave), to.mName))
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(follow)
            .addAction(0, context.getString(R.string.regular_trip_follow), follow)
            .addAction(0, context.getString(R.string.regular_trip_skip),
                       RegularTripReceiver.skipIntent(context, trip.mId))
            .setOnlyAlertOnce(!isUrgent)
            .setTimeoutAfter(Math.max(0, run.mLeave - System.currentTimeMillis()) + STAY_MS)
            .setAutoCancel(true)
            .build());
  }

  static void cancel(@NonNull Context context, @NonNull String tripId)
  {
    NotificationManagerCompat.from(context).cancel(tripId, NOTIFICATION_ID);
  }

  @StringRes
  private static int titleOf(@NonNull RegularTrip trip, @NonNull RegularTripRun.News news)
  {
    if (TripReminder.isLast(trip) && (news == RegularTripRun.News.SOON || news == RegularTripRun.News.CHANGED))
      return R.string.regular_trip_leave_last;
    return switch (news)
    {
      case EARLIER -> R.string.regular_trip_leave_earlier;
      case LATER -> R.string.regular_trip_leave_later;
      default -> R.string.regular_trip_leave;
    };
  }

  /** The first ride and when the user gets there, for example "S1 toward Airport leaves Wandsbek at 8:20". */
  @NonNull
  private static String textOf(@NonNull Context context, @NonNull RegularTrip trip, @NonNull RegularTripRun run,
                               @NonNull MyPlace to)
  {
    final GtiRoute route = run.mFound.mRoute;
    final List<GtiLeg> rides = route.getRides();
    final StringBuilder text = new StringBuilder();
    if (!rides.isEmpty())
    {
      final GtiLeg first = rides.get(0);
      text.append(HvvTripText.lineLeavesText(context, first));
      if (first.getFromName() != null)
        text.append('\n').append(first.getFromName());
      text.append('\n');
    }
    final String arrival = HvvUi.formatTime(context, route.getEndMillis());
    text.append(context.getString(
        route.getEndMillis() > run.mArriveBy + 60_000 ? R.string.regular_trip_late : R.string.regular_trip_arrives,
        to.mName, arrival));
    if (trip.mOnce != null && trip.mOnce.mNextArrival > route.getEndMillis())
      text.append('\n').append(
          context.getString(R.string.regular_trip_after_last, HvvUi.formatTime(context, trip.mOnce.mNextArrival)));
    if (run.mFound.mSourceId.equals(OfflineSource.ID))
      text.append('\n').append(context.getString(R.string.regular_trip_offline));
    return text.toString();
  }

  @NonNull
  private static PendingIntent followIntent(@NonNull Context context, @NonNull String tripId)
  {
    final int immutable = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ? 0 : PendingIntent.FLAG_IMMUTABLE;
    final Intent intent = new Intent(context, MwmActivity.class)
                              .setAction(ACTION_FOLLOW)
                              .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                              .putExtra(RegularTripReceiver.EXTRA_TRIP_ID, tripId);
    return PendingIntent.getActivity(context, tripId.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable);
  }
}
