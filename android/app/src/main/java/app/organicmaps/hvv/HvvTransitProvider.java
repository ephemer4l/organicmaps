package app.organicmaps.hvv;

import android.content.Context;
import android.location.Location;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.concurrency.UiThread;
import java.util.ArrayList;
import java.util.List;

/**
 * Plans the public transport routes of route planning with live connections. Inside the HVV area they come from GTI
 * with a login, and everywhere else from Transitous. Transitous has the long-distance trains too. The app's own public
 * transport routing only knows metro lines, so this takes every route over, with any stops on the way. The planning
 * sheet lists the connections, and Start follows the one picked.
 *
 * <p>Offline, the timetable on the phone plans the routes inside the HVV area. Everywhere else, and on days the
 * timetable doesn't cover, the app's own routing plans them, and the planning sheet says why.
 */
public final class HvvTransitProvider implements RoutingController.TransitProvider
{
  @NonNull
  private final Context mContext;

  private HvvTransitProvider(@NonNull Context context)
  {
    mContext = context.getApplicationContext();
  }

  /** Lets route planning use the live connections. Doing it again changes nothing. */
  @MainThread
  public static void install(@NonNull Context context)
  {
    RoutingController.get().setTransitProvider(new HvvTransitProvider(context));
  }

  @Override
  public boolean handles(@NonNull List<MapObject> points)
  {
    OfflineSource.Obstacle obstacle = OfflineSource.Obstacle.NONE;
    for (int i = 1; HvvConnections.isOffline() && obstacle == OfflineSource.Obstacle.NONE && i < points.size(); i++)
    {
      final double[] from = positionOf(points.get(i - 1));
      final double[] to = positionOf(points.get(i));
      obstacle = OfflineSource.obstacle(OfflineStore.get(mContext), from[0], from[1], to[0], to[1],
                                        HvvConnections.getTravelMillis());
    }
    HvvConnections.setObstacle(obstacle);
    return obstacle == OfflineSource.Obstacle.NONE;
  }

  @Override
  public void build(@NonNull List<MapObject> points)
  {
    OfflineUpdater.checkIfDue(mContext);
    // The app's own route from another profile or an earlier build would lie under the connections.
    if (Map.isEngineCreated())
    {
      HvvRouteLayer.nativeDropAppRoute();
      UiThread.runLater(HvvRouteLayer::nativeRestore);
    }

    final double[] from = positionOf(points.get(0));
    HvvAboard.setFromHere(points.get(0).isMyPosition());
    final int last = points.size() - 1;
    final List<HvvTour.Stop> stops = new ArrayList<>();
    for (MapObject point : points.subList(1, last))
    {
      final TransitSource.Destination place = placeOf(point);
      stops.add(new HvvTour.Stop(place, HvvConnections.getStay(place.mKey)));
    }
    HvvConnections.search(mContext, from[0], from[1], HvvTour.through(stops, placeOf(points.get(last))),
                          HvvConnections.options(mContext), () -> RoutingController.get().onTransitProviderBuilt());
  }

  /** Where a route point is. The user's own position is the last one known. */
  @NonNull
  private double[] positionOf(@NonNull MapObject point)
  {
    if (point.isMyPosition())
    {
      final Location location = MwmApplication.from(mContext).getLocationHelper().getSavedLocation();
      if (location != null)
        return new double[] {location.getLatitude(), location.getLongitude()};
    }
    return new double[] {point.getLat(), point.getLon()};
  }

  /** Route points come without the kind of place they are, so the connections lead to the point itself. */
  @NonNull
  private TransitSource.Destination placeOf(@NonNull MapObject point)
  {
    final double[] at = positionOf(point);
    final String name = point.getTitle().isEmpty() ? mContext.getString(R.string.hvv_stop_unnamed) : point.getTitle();
    return new TransitSource.Destination(HvvDepartures.stopKey(point), at[0], at[1], name, false);
  }

  @Override
  public void cancel()
  {
    HvvConnections.reset();
  }

  @Override
  public boolean start()
  {
    return HvvConnections.follow(mContext);
  }

  @Override
  public void onAppRouteChanged()
  {
    if (Map.isEngineCreated())
      UiThread.runLater(HvvRouteLayer::nativeRestore);
  }

  /** The next time route planning opens, the connections leave now again, and with live data. */
  @Override
  public void onPlanningClosed()
  {
    HvvConnections.setTime(0, false);
    HvvConnections.setOffline(false);
    HvvConnections.setBikeUse(BikeUse.NONE);
    HvvConnections.forgetStays();
    HvvAboard.reset();
  }
}
