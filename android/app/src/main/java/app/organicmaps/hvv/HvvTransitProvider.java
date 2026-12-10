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
 * Plans the public transport routes of route planning inside the HVV area with HVV's own connections. They come from
 * GTI with a login and from Transitous without one. The planning sheet lists them, and Start follows the one picked.
 */
public final class HvvTransitProvider implements RoutingController.TransitProvider
{
  @NonNull
  private final Context mContext;

  private HvvTransitProvider(@NonNull Context context)
  {
    mContext = context.getApplicationContext();
  }

  /** Lets route planning use HVV's connections. Doing it again changes nothing. */
  @MainThread
  public static void install(@NonNull Context context)
  {
    RoutingController.get().setTransitProvider(new HvvTransitProvider(context));
  }

  @Override
  public boolean handles(@NonNull MapObject start, @NonNull MapObject end)
  {
    return HvvDepartures.isInArea(start.getLat(), start.getLon()) && HvvDepartures.isInArea(end.getLat(), end.getLon());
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
    HvvConnections.search(TransitSource.current(mContext), to, fromLat, fromLon,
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
}
