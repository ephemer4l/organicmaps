package app.organicmaps.hvv;

import android.content.Context;
import android.location.Location;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;

/** Asks what the user does with their bicycle on a way by public transport, and where they have locked it. */
@MainThread
final class BikeOptions
{
  /** The bicycle isn't where the phone was longer ago than this. */
  private static final long MAX_AGE_NS = 60_000_000_000L;

  private BikeOptions() {}

  /** Asks what to do with the bicycle on the way that is planned. */
  static void choose(@NonNull Context context, @NonNull Runnable onChosen)
  {
    final LockedBike bike = LockedBike.get(context);
    final HvvTour tour = HvvConnections.getTour();
    final List<BikeUse> uses = new ArrayList<>();
    final List<CharSequence> names = new ArrayList<>();
    uses.add(BikeUse.NONE);
    names.add(context.getString(R.string.hvv_bike_none));
    uses.add(BikeUse.LOCK);
    names.add(context.getString(R.string.hvv_bike_lock));
    if (tour == null || !tour.hasStops())
    {
      uses.add(BikeUse.TAKE);
      names.add(context.getString(R.string.hvv_bike_take));
    }
    if (bike != null)
    {
      uses.add(BikeUse.PICK_UP);
      names.add(bike.mNear.isEmpty() ? context.getString(R.string.hvv_bike_pick_up_there)
                                     : context.getString(R.string.hvv_bike_pick_up, bike.mNear));
    }
    new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
        .setTitle(R.string.hvv_bike_title)
        .setSingleChoiceItems(names.toArray(new CharSequence[0]), uses.indexOf(HvvConnections.getBikeUse()),
                              (dialog, which) -> {
                                dialog.dismiss();
                                HvvConnections.setBikeUse(uses.get(which));
                                onChosen.run();
                              })
        .setNeutralButton(bike == null ? R.string.hvv_bike_here : R.string.hvv_bike_back,
                          (dialog, which) -> {
                            if (bike == null)
                              lockHere(context);
                            else
                              forget(context);
                            onChosen.run();
                          })
        .show();
  }

  /** What is chosen, or where the bicycle is that the user could pick up, or null. */
  @Nullable
  static String describe(@NonNull Context context)
  {
    final LockedBike bike = LockedBike.get(context);
    switch (HvvConnections.getBikeUse())
    {
    case LOCK: return context.getString(R.string.hvv_bike_locks);
    case TAKE:
    {
      final String text = context.getString(R.string.hvv_bike_takes);
      final long time = HvvConnections.getTravelMillis();
      final HvvTour tour = HvvConnections.getTour();
      final boolean isInArea = tour != null && HvvDepartures.isInArea(tour.getGoal().mLat, tour.getGoal().mLon);
      return isInArea && BikeRules.isClosedBetween(time, time + 60 * 60_000L)
        ? text + "\n" + context.getString(R.string.hvv_bike_closed_hours)
        : text;
    }
    case PICK_UP:
      return bike == null || bike.mNear.isEmpty() ? context.getString(R.string.hvv_bike_pick_up_there)
                                                  : context.getString(R.string.hvv_bike_pick_up, bike.mNear);
    default: return bike == null ? null : context.getString(R.string.hvv_bike_waits, bike.getTitle(context));
    }
  }

  /** Shows since when the bicycle is where it is, and lets the user correct that. */
  static void show(@NonNull Context context, @NonNull LockedBike bike, @NonNull Runnable onChanged)
  {
    new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
        .setTitle(bike.getTitle(context))
        .setMessage(context.getString(R.string.hvv_bike_since, HvvUi.formatTimeAndDay(context, bike.mSince)))
        .setPositiveButton(R.string.close, null)
        .setNegativeButton(R.string.hvv_bike_back,
                           (dialog, which) -> {
                             forget(context);
                             onChanged.run();
                           })
        .setNeutralButton(R.string.hvv_bike_here,
                          (dialog, which) -> {
                            lockHere(context);
                            onChanged.run();
                          })
        .show();
  }

  private static void lockHere(@NonNull Context context)
  {
    final Location here = MwmApplication.from(context).getLocationHelper().getSavedLocation();
    final boolean isKnown =
        here != null && SystemClock.elapsedRealtimeNanos() - here.getElapsedRealtimeNanos() < MAX_AGE_NS;
    if (isKnown)
      LockedBike.set(context, new LockedBike(here.getLatitude(), here.getLongitude(), "", System.currentTimeMillis()));
    Toast.makeText(context, isKnown ? R.string.hvv_bike_saved : R.string.hvv_bike_no_position, Toast.LENGTH_SHORT)
        .show();
  }

  private static void forget(@NonNull Context context)
  {
    LockedBike.set(context, null);
    if (HvvConnections.getBikeUse() == BikeUse.PICK_UP)
      HvvConnections.setBikeUse(BikeUse.NONE);
  }
}
