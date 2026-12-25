package app.organicmaps.hvv;

import android.content.Context;
import android.widget.Toast;
import androidx.annotation.NonNull;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.RoutingController;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;

/**
 * The stops on the way of a connection, as the page of a place offers them. Route planning keeps its stops itself, so
 * this only asks how long the user stays at each. While a connection is followed, the same buttons add and remove its
 * stops.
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
    ask(activity, stop.mName, true, minutes -> {
      // The connection may have ended while the question was open.
      if (!HvvTripService.canAddStop())
        return;
      Toast.makeText(activity, activity.getString(R.string.hvv_stop_looking, stop.mName), Toast.LENGTH_SHORT).show();
      HvvTripService.wish(activity, HvvTourGuide.Wish.add(stop, minutes));
      activity.onAddedStop();
    });
  }

  /**
   * Asks how long the user stays at a stop that route planning has just got. The connections are searched meanwhile as
   * if it was the usual time.
   */
  public static void onPlannedStopAdded(@NonNull Context context)
  {
    final HvvTour tour = HvvConnections.getTour();
    if (tour == null || !RoutingController.get().isBuiltByTransitProvider())
      return;
    for (HvvTour.Stop stop : tour.getStops())
    {
      if (!HvvConnections.knowsStay(stop.mPlace.mKey))
      {
        askPlannedStay(context, stop);
        return;
      }
    }
  }

  /** Asks how long the user stays at a stop of route planning, and plans again if that changes. */
  static void askPlannedStay(@NonNull Context context, @NonNull HvvTour.Stop stop)
  {
    // To arrive by a time, the way is planned backward, and every stay needs a length for that.
    ask(context, stop.mPlace.mName, !HvvConnections.isArriveBy(), minutes -> {
      HvvConnections.setStay(stop.mPlace.mKey, minutes);
      if (minutes != stop.mMinutes && RoutingController.get().isBuiltByTransitProvider())
        RoutingController.get().rebuildLastRoute();
    });
  }

  private interface OnStayChosen
  {
    void onStayChosen(int minutes);
  }

  /** @param canBeOpen whether the user may not know yet how long they stay. */
  private static void ask(@NonNull Context context, @NonNull String name, boolean canBeOpen,
                          @NonNull OnStayChosen onChosen)
  {
    final List<String> stays = new ArrayList<>();
    for (int minutes : STAYS)
    {
      if (canBeOpen || minutes != HvvTour.OPEN)
        stays.add(HvvTripText.stayText(context, minutes));
    }
    new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
        .setTitle(context.getString(R.string.hvv_stop_ask, name))
        .setItems(stays.toArray(new String[0]), (dialog, which) -> onChosen.onStayChosen(STAYS[which]))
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
