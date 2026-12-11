package app.organicmaps.hvv;

import android.content.Context;
import android.location.Location;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.concurrency.UiThread;

/**
 * Plans the public transport routes of route planning with live connections. Inside the HVV area they come from GTI
 * with a login, and everywhere else from Transitous. Transitous has the long-distance trains too. The app's own public
 * transport routing only knows metro lines, so this takes every route over. The planning sheet lists the connections,
 * and Start follows the one picked.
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
  public boolean handles(@NonNull MapObject start, @NonNull MapObject end)
  {
    return true;
  }

  @Override
  public void build(@NonNull MapObject start, @NonNull MapObject end)
  {
    // The app's own route from another profile or an earlier build would lie under the connections.
    if (Map.isEngineCreated())
    {
      HvvRouteLayer.nativeDropAppRoute();
      UiThread.runLater(HvvRouteLayer::nativeRestore);
    }

    double fromLat = start.getLat();
    double fromLon = start.getLon();
    if (start.isMyPosition())
    {
      final Location location = MwmApplication.from(mContext).getLocationHelper().getSavedLocation();
      if (location != null)
      {
        fromLat = location.getLatitude();
        fromLon = location.getLongitude();
      }
    }
    // Route points come without the kind of place they are, so the connections lead to the point itself.
    final TransitSource.Destination to =
        new TransitSource.Destination(HvvDepartures.stopKey(end), end.getLat(), end.getLon(), end.getTitle(), false);
    final TransitSource source = TransitSource.forTrip(mContext, fromLat, fromLon, to.mLat, to.mLon);
    HvvConnections.search(source, to, fromLat, fromLon, HvvConnections.options(mContext),
                          () -> RoutingController.get().onTransitProviderBuilt());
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

  /** The next time route planning opens, the connections leave now again. */
  @Override
  public void onPlanningClosed()
  {
    HvvConnections.setTime(0, false);
  }
}
