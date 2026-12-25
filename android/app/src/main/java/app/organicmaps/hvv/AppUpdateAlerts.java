package app.organicmaps.hvv;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationChannelCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;

/** The notifications about updates of the app. There is only one of them at a time, and it makes no sound. */
final class AppUpdateAlerts
{
  private static final String CHANNEL = "HVV_UPDATE";
  private static final int NOTIFICATION_ID = 54402;

  private AppUpdateAlerts() {}

  /** The app has been updated. The text says what is new. */
  static void showInstalled(@NonNull Context context, @NonNull AppUpdate update)
  {
    show(context, context.getString(R.string.hvv_update_installed, update.mVersionName),
         TextUtils.join("\n", update.mNews), new Intent(context, MwmActivity.class));
  }

  /** An update is there, and Android asks before it installs it. */
  static void showReady(@NonNull Context context, @NonNull Intent confirm)
  {
    show(context, context.getString(R.string.hvv_update_ready), context.getString(R.string.hvv_update_ready_text),
         confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  }

  /** An update is there, but the user hasn't allowed the app to install it yet. */
  static void showNotAllowed(@NonNull Context context, @NonNull AppUpdate update)
  {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
      show(context, context.getString(R.string.hvv_update_ready),
           context.getString(R.string.hvv_update_allow_text, update.mVersionName), allowIntent(context));
  }

  static void showOtherKey(@NonNull Context context)
  {
    show(context, context.getString(R.string.hvv_update_failed), context.getString(R.string.hvv_update_other_key),
         new Intent(context, MwmActivity.class));
  }

  static void showFailure(@NonNull Context context, @NonNull String reason)
  {
    show(context, context.getString(R.string.hvv_update_failed), reason, new Intent(context, MwmActivity.class));
  }

  /** The screen of the settings where the user allows this app to install apps. */
  @RequiresApi(Build.VERSION_CODES.O)
  @NonNull
  static Intent allowIntent(@NonNull Context context)
  {
    return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.getPackageName()));
  }

  private static void show(@NonNull Context context, @NonNull String title, @NonNull String text, @NonNull Intent onTap)
  {
    if (!HvvAlerts.canPost(context))
      return;
    final NotificationManagerCompat manager = NotificationManagerCompat.from(context);
    manager.createNotificationChannel(
        new NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(context.getString(R.string.hvv_update_channel))
            .setShowBadge(false)
            .build());
    final int immutable = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ? 0 : PendingIntent.FLAG_IMMUTABLE;
    final PendingIntent intent =
        PendingIntent.getActivity(context, NOTIFICATION_ID, onTap, PendingIntent.FLAG_CANCEL_CURRENT | immutable);
    manager.notify(NOTIFICATION_ID, new NotificationCompat.Builder(context, CHANNEL)
                                        .setSmallIcon(app.organicmaps.branding.R.drawable.ic_splash)
                                        .setColor(ContextCompat.getColor(context, R.color.notification))
                                        .setPriority(NotificationCompat.PRIORITY_LOW)
                                        .setContentTitle(title)
                                        .setContentText(text)
                                        .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                                        .setContentIntent(intent)
                                        .setAutoCancel(true)
                                        .build());
  }
}
