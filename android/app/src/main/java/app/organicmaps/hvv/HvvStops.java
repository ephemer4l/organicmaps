package app.organicmaps.hvv;

import android.content.Context;
import android.widget.Toast;
import androidx.annotation.NonNull;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.RoutingController;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * The stops on the way of a followed connection, as the page of a place offers them. The buttons are the ones that
 * route planning uses for the stops of its own routes, and it goes first while it plans one.
 */
public final class HvvStops
{
  /** The stays to choose from, in minutes. */
  private static final int[] STAYS = {5, 10, 15, 20, 30, 45, 60, 120, HvvTour.OPEN};

  private HvvStops() {}

  /** Whether a place can become a stop of the followed connection. */
  public static boolean canAdd()
  {
    final RoutingController routing = RoutingController.get();
    return HvvTripService.canAddStop() && !routing.isPlanning() && !routing.isNavigating();
  }

  /** Whether a place is a stop of the followed connection that the user hasn't got to yet. */
  public static boolean isStop(@NonNull MapObject place)
  {
    final HvvTour tour = HvvTripService.getTour();
    return tour != null && !RoutingController.get().isPlanning() && tour.indexOf(place.getLat(), place.getLon()) >= 0;
  }

  /** Asks how long the user stays at a place, and makes it a stop. */
  public static void add(@NonNull MwmActivity activity, @NonNull MapObject place)
  {
    final TransitSource.Destination stop = destinationOf(activity, place);
    final String[] stays = new String[STAYS.length];
    for (int i = 0; i < STAYS.length; i++)
      stays[i] = HvvTripText.stayText(activity, STAYS[i]);
    new MaterialAlertDialogBuilder(activity, R.style.MwmTheme_AlertDialog)
        .setTitle(activity.getString(R.string.hvv_stop_ask, stop.mName))
        .setItems(
            stays,
            (dialog, which) -> {
              // The connection may have ended while the question was open.
              if (!HvvTripService.canAddStop())
                return;
              Toast.makeText(activity, activity.getString(R.string.hvv_stop_looking, stop.mName), Toast.LENGTH_SHORT)
                  .show();
              HvvTripService.wish(activity, HvvTourGuide.Wish.add(stop, STAYS[which]));
              activity.onAddedStop();
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /** Takes a place out of the stops. */
  public static void remove(@NonNull MwmActivity activity, @NonNull MapObject place)
  {
    HvvTripService.wish(activity, HvvTourGuide.Wish.remove(destinationOf(activity, place)));
    activity.onRemovedStop();
  }

  @NonNull
  private static TransitSource.Destination destinationOf(@NonNull Context context, @NonNull MapObject place)
  {
    String name = place.getTitle();
    if (name.isEmpty())
      name = place.getAddress();
    if (name.isEmpty())
      name = context.getString(R.string.hvv_stop_unnamed);
    return new TransitSource.Destination(HvvDepartures.stopKey(place), place.getLat(), place.getLon(), name,
                                         place.isPublicTransportStop());
  }
}
