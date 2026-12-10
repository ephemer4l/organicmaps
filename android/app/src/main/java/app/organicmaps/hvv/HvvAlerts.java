package app.organicmaps.hvv;

import static android.Manifest.permission.POST_NOTIFICATIONS;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;

import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationChannelCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import java.util.ArrayList;
import java.util.List;

/**
 * The notifications of following a connection: a silent one that shows the next step for as long as the connection
 * is followed, and an alert for each moment to act. Every kind of alert has its own channel with its own sound and
 * vibration, so that they can be told apart with the phone in a pocket. Android lets the user change each channel's
 * sound in its settings.
 */
final class HvvAlerts
{
  /**
   * The channel of the notification that stays. It is of default importance without a sound, so that it sits with
   * the notifications that matter instead of folding away among the silent ones.
   */
  static final String TRIP_CHANNEL = "HVV_TRIP_2";
  /** The notification used this channel first and folded away there. */
  private static final String OLD_TRIP_CHANNEL = "HVV_TRIP";
  static final int TRIP_NOTIFICATION_ID = 54400;
  /** All alerts share one notification, so that only the latest one is in the shade. */
  private static final int ALERT_NOTIFICATION_ID = 54401;
  /** Android keeps a channel's sound and vibration once it exists, so changing them takes new channel IDs. */
  private static final String CHANNEL_VERSION = "_1";
  /** The alerts to act on go away on their own after a while; arriving and problems stay until swiped away. */
  private static final long ACT_ALERT_TIMEOUT_MS = 10 * 60_000;

  /** One long buzz. */
  private static final long[] VIBRATE_LEAVE = {0, 800};
  /** Three short buzzes, twice. */
  private static final long[] VIBRATE_GET_OFF = {0, 120, 100, 120, 100, 120, 400, 120, 100, 120, 100, 120};
  /** Two medium buzzes. */
  private static final long[] VIBRATE_CHANGE = {0, 350, 200, 350};
  /** One short buzz. */
  private static final long[] VIBRATE_ARRIVED = {0, 150};
  /** Long, short, long. */
  private static final long[] VIBRATE_PROBLEM = {0, 700, 200, 200, 200, 700};

  private HvvAlerts() {}

  /** Creates the channels if they don't exist yet; Android leaves existing ones as the user has set them. */
  static void createChannels(@NonNull Context context)
  {
    final NotificationManagerCompat manager = NotificationManagerCompat.from(context);
    manager.deleteNotificationChannel(OLD_TRIP_CHANNEL);
    final List<NotificationChannelCompat> channels = new ArrayList<>();
    channels.add(new NotificationChannelCompat.Builder(TRIP_CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                     .setName(context.getString(R.string.hvv_follow_channel))
                     .setDescription(context.getString(R.string.hvv_follow_channel_description))
                     .setSound(null, null)
                     .setLightsEnabled(false)
                     .setVibrationEnabled(false)
                     .setShowBadge(false)
                     .build());
    final AudioAttributes audio = new AudioAttributes.Builder()
                                      .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                                      .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                      .build();
    for (HvvTrip.Alert alert : HvvTrip.Alert.values())
    {
      channels.add(new NotificationChannelCompat.Builder(channelId(alert), NotificationManagerCompat.IMPORTANCE_HIGH)
                       .setName(context.getString(nameOf(alert)))
                       .setDescription(context.getString(descriptionOf(alert)))
                       .setSound(soundOf(context, alert), audio)
                       .setVibrationEnabled(true)
                       .setVibrationPattern(vibrationOf(alert))
                       .setLightsEnabled(false)
                       .build());
    }
    manager.createNotificationChannelsCompat(channels);
  }

  static boolean canPost(@NonNull Context context)
  {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        || ActivityCompat.checkSelfPermission(context, POST_NOTIFICATIONS) == PERMISSION_GRANTED;
  }

  /** Shows an alert in place of the one before, with its kind's sound and vibration. */
  static void post(@NonNull Context context, @NonNull HvvTrip.Alert alert, @NonNull String title, @NonNull String text,
                   @NonNull PendingIntent contentIntent)
  {
    if (!canPost(context))
      return;
    // Without its contents, as on a locked screen that hides them, an alert still says what to do.
    final String kind = context.getString(nameOf(alert));
    final NotificationCompat.Builder publicVersion = builder(context, alert).setContentTitle(kind);
    final NotificationCompat.Builder builder = builder(context, alert)
                                                   .setContentTitle(title)
                                                   .setContentText(text)
                                                   .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                                                   .setPublicVersion(publicVersion.build())
                                                   .setContentIntent(contentIntent)
                                                   .setAutoCancel(true);
    if (alert != HvvTrip.Alert.ARRIVED && alert != HvvTrip.Alert.PROBLEM)
      builder.setTimeoutAfter(ACT_ALERT_TIMEOUT_MS);

    final NotificationManagerCompat manager = NotificationManagerCompat.from(context);
    // A new notification rather than an update, so that it sounds and pops up like the first one.
    manager.cancel(ALERT_NOTIFICATION_ID);
    manager.notify(ALERT_NOTIFICATION_ID, builder.build());
  }

  @NonNull
  private static NotificationCompat.Builder builder(@NonNull Context context, @NonNull HvvTrip.Alert alert)
  {
    // The sound, vibration and priority only count before Android 8, which has no channels.
    return new NotificationCompat.Builder(context, channelId(alert))
        .setSmallIcon(app.organicmaps.branding.R.drawable.ic_splash)
        .setColor(ContextCompat.getColor(context, R.color.notification))
        .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setSound(soundOf(context, alert), AudioManager.STREAM_NOTIFICATION)
        .setVibrate(vibrationOf(alert))
        .setShowWhen(true);
  }

  @NonNull
  private static String channelId(@NonNull HvvTrip.Alert alert)
  {
    return "HVV_" + alert.name() + CHANNEL_VERSION;
  }

  /** The sound by its name, since the number of a resource can change from one build to the next. */
  @NonNull
  private static Uri soundOf(@NonNull Context context, @NonNull HvvTrip.Alert alert)
  {
    final String name = switch (alert)
    {
      case LEAVE -> "hvv_leave";
      case GET_OFF -> "hvv_get_off";
      case CHANGE -> "hvv_change";
      case ARRIVED -> "hvv_arrived";
      case PROBLEM -> "hvv_problem";
    };
    return Uri.parse(ContentResolver.SCHEME_ANDROID_RESOURCE + "://" + context.getPackageName() + "/raw/" + name);
  }

  @NonNull
  private static long[] vibrationOf(@NonNull HvvTrip.Alert alert)
  {
    return switch (alert)
    {
      case LEAVE -> VIBRATE_LEAVE;
      case GET_OFF -> VIBRATE_GET_OFF;
      case CHANGE -> VIBRATE_CHANGE;
      case ARRIVED -> VIBRATE_ARRIVED;
      case PROBLEM -> VIBRATE_PROBLEM;
    };
  }

  @StringRes
  private static int nameOf(@NonNull HvvTrip.Alert alert)
  {
    return switch (alert)
    {
      case LEAVE -> R.string.hvv_alert_leave;
      case GET_OFF -> R.string.hvv_alert_get_off;
      case CHANGE -> R.string.hvv_alert_change;
      case ARRIVED -> R.string.hvv_alert_arrived;
      case PROBLEM -> R.string.hvv_alert_problem;
    };
  }

  @StringRes
  private static int descriptionOf(@NonNull HvvTrip.Alert alert)
  {
    return switch (alert)
    {
      case LEAVE -> R.string.hvv_alert_leave_description;
      case GET_OFF -> R.string.hvv_alert_get_off_description;
      case CHANGE -> R.string.hvv_alert_change_description;
      case ARRIVED -> R.string.hvv_alert_arrived_description;
      case PROBLEM -> R.string.hvv_alert_problem_description;
    };
  }
}
