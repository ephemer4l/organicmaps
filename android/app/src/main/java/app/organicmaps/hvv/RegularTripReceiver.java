package app.organicmaps.hvv;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.AlarmManagerCompat;
import androidx.core.content.ContextCompat;
import java.time.ZoneId;
import java.util.Objects;

/** Looks at the regular trips when it's time, also after the phone was restarted or its clock was set. */
public final class RegularTripReceiver extends BroadcastReceiver
{
  private static final String ACTION_LOOK = "app.organicmaps.hvv.LOOK_AT_TRIP";
  private static final String ACTION_SKIP = "app.organicmaps.hvv.SKIP_TRIP";
  static final String EXTRA_TRIP_ID = "trip";

  @Override
  public void onReceive(@NonNull Context context, @Nullable Intent intent)
  {
    if (intent == null || intent.getAction() == null)
      return;
    final String id = intent.getStringExtra(EXTRA_TRIP_ID);
    switch (intent.getAction())
    {
    case ACTION_LOOK:
      if (id != null)
        RegularTripWork.look(context, id);
      break;
    case ACTION_SKIP:
      if (id != null)
        skip(context, id);
      break;
    default:
      // Android forgets the alarms when the phone is turned off, and they go by the clock as it was.
      for (RegularTrip trip : RegularTrips.get(context))
        schedule(context, trip, RegularTrips.getRun(context, trip.mId));
    }
  }

  private static void skip(@NonNull Context context, @NonNull String id)
  {
    RegularTripAlerts.cancel(context, id);
    final RegularTrip trip = RegularTrips.byId(context, id);
    if (trip == null)
      return;
    RegularTrips.putRun(context, trip, RegularTrips.getRun(context, id).skipped());
    RegularTripWork.look(context, id);
  }

  /** Sets the alarm for the next look at a trip. */
  static void schedule(@NonNull Context context, @NonNull RegularTrip trip, @NonNull RegularTripRun run)
  {
    final long now = System.currentTimeMillis();
    final long at = trip.mIsOn ? run.at(trip, now, ZoneId.systemDefault()).nextLook(now, trip.getNoticeMillis()) : 0;
    if (at == 0)
    {
      cancel(context, trip.mId);
      return;
    }
    final AlarmManager alarms = alarms(context);
    // An alarm that isn't exact can come much later while the phone lies still, but it's better than none.
    if (AlarmManagerCompat.canScheduleExactAlarms(alarms))
      AlarmManagerCompat.setExactAndAllowWhileIdle(alarms, AlarmManager.RTC_WAKEUP, at,
                                                   intent(context, ACTION_LOOK, trip.mId));
    else
      AlarmManagerCompat.setAndAllowWhileIdle(alarms, AlarmManager.RTC_WAKEUP, at,
                                              intent(context, ACTION_LOOK, trip.mId));
  }

  static void cancel(@NonNull Context context, @NonNull String id)
  {
    alarms(context).cancel(intent(context, ACTION_LOOK, id));
  }

  /** What the button of the notification does that leaves out the trip this time. */
  @NonNull
  static PendingIntent skipIntent(@NonNull Context context, @NonNull String id)
  {
    return intent(context, ACTION_SKIP, id);
  }

  @NonNull
  private static PendingIntent intent(@NonNull Context context, @NonNull String action, @NonNull String id)
  {
    final int immutable = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ? 0 : PendingIntent.FLAG_IMMUTABLE;
    return PendingIntent.getBroadcast(
        context, id.hashCode(),
        new Intent(context, RegularTripReceiver.class).setAction(action).putExtra(EXTRA_TRIP_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT | immutable);
  }

  @NonNull
  private static AlarmManager alarms(@NonNull Context context)
  {
    return Objects.requireNonNull(ContextCompat.getSystemService(context, AlarmManager.class));
  }
}
