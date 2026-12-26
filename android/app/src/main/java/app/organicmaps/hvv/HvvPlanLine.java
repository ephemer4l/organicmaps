package app.organicmaps.hvv;

import android.content.Context;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.RouteMarkData;
import app.organicmaps.sdk.routing.RoutingController;

/**
 * The line below the ways to pick from in route planning. It says where they lead, as in "To Home · Leave at 18:00",
 * and names only what isn't as usual. A tap opens everything that can be changed about them.
 */
@MainThread
public final class HvvPlanLine implements HvvConnections.Listener
{
  @NonNull
  private final TextView mText;
  @NonNull
  private final TextView mChange;

  public HvvPlanLine(@NonNull View line, @NonNull Runnable onChange)
  {
    mText = line.findViewById(R.id.hvv_plan_text);
    mChange = line.findViewById(R.id.hvv_plan_change);
    line.setOnClickListener(v -> onChange.run());
    HvvConnections.addListener(this);
  }

  public void destroy()
  {
    HvvConnections.removeListener(this);
  }

  @Override
  public void onConnectionsChanged()
  {
    update();
  }

  /** @param isOpen whether everything that can be changed shows now. */
  public void setOpen(boolean isOpen)
  {
    mChange.setText(isOpen ? R.string.done : R.string.hvv_plan_change);
  }

  /** Brings the line up to date after anything about the planned way has changed. */
  public void update()
  {
    final RoutingController controller = RoutingController.get();
    // A track has no goal to name, but it can be turned around too.
    mText.setText(controller.isFollowingTrack() ? "" : describe(mText.getContext(), controller));
  }

  @NonNull
  private static String describe(@NonNull Context context, @NonNull RoutingController controller)
  {
    final MapObject from = controller.getStartPoint();
    final MapObject to = controller.getEndPoint();
    if (to == null)
      return "";
    final String goal = nameOf(context, to);
    String text = from == null || from.isMyPosition()
                    ? context.getString(R.string.hvv_plan_to, goal)
                    : context.getString(R.string.hvv_plan_from_to, nameOf(context, from), goal);
    final RouteMarkData[] points = Framework.nativeGetRoutePoints();
    final int stops = points == null ? 0 : Math.max(0, points.length - 2);
    if (stops > 0)
      text = HvvTripText.join(text, context.getResources().getQuantityString(R.plurals.hvv_plan_stops, stops, stops));
    if (!controller.isTransitType() || !controller.isBuiltByTransitProvider())
      return text;
    if (HvvConnections.getTimeMillis() != 0 || HvvConnections.isOffline())
      text = HvvTripText.join(text, HvvRoutingPanel.timeText(context));
    if (HvvConnections.getBikeUse() != BikeUse.NONE)
      text = HvvTripText.join(text, context.getString(R.string.hvv_plan_with_bike));
    if (HvvConnections.isEarly())
      text = HvvTripText.join(text, context.getString(R.string.hvv_plan_live_soon));
    return text;
  }

  @NonNull
  private static String nameOf(@NonNull Context context, @Nullable MapObject place)
  {
    if (place == null || place.isMyPosition())
      return context.getString(R.string.hvv_plan_your_position);
    final String name = place.getTitle();
    return name.isEmpty() ? context.getString(R.string.hvv_stop_unnamed) : name;
  }
}
