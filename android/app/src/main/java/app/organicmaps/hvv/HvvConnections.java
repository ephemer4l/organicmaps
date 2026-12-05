package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.util.concurrency.UiThread;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Searches HVV connections from the user's position to a place and keeps the last answer, together with the
 * connection drawn on the map. Both outlive the place page: closing it leaves the route on the map, and opening the
 * same place again shows the connections as they were. A search for another place replaces both.
 *
 * <p>The connection on the map can be followed. Following stops when the connection leaves the map.
 *
 * <p>Everything here runs on the main thread, except the requests, which share the departures' background thread.
 */
public final class HvvConnections
{
  public interface Listener
  {
    void onConnectionsChanged();
  }

  public static final int MAX_CONNECTIONS = 4;

  private static final List<Listener> sListeners = new ArrayList<>();
  /** The place that the state below belongs to, as {@link HvvDepartures#stopKey} names it. */
  @Nullable
  private static String sPlaceKey;
  @Nullable
  private static List<GtiRoute> sRoutes;
  @Nullable
  private static GtiException sError;
  private static boolean sLoading;
  private static long sSearchedAtMillis;
  /** Where the connections come from, and the place they lead to. */
  @Nullable
  private static TransitSource sSource;
  @Nullable
  private static TransitSource.Destination sDestination;
  /** Who the connections come from, and where the credit for them links to. */
  @Nullable
  private static String sCreditName;
  @Nullable
  private static String sCreditUrl;
  /** The connection drawn on the map, or -1. */
  private static int sSelected = -1;
  /** Grows with every search, so that a late answer to an earlier one is dropped. */
  private static int sGeneration;

  private HvvConnections() {}

  @MainThread
  public static void addListener(@NonNull Listener listener)
  {
    if (!sListeners.contains(listener))
      sListeners.add(listener);
  }

  @MainThread
  public static void removeListener(@NonNull Listener listener)
  {
    sListeners.remove(listener);
  }

  /** Whether the search state belongs to this place. */
  public static boolean isFor(@Nullable String placeKey)
  {
    return placeKey != null && placeKey.equals(sPlaceKey);
  }

  public static boolean isLoading()
  {
    return sLoading;
  }

  @Nullable
  public static List<GtiRoute> getRoutes()
  {
    return sRoutes;
  }

  @Nullable
  public static GtiException getError()
  {
    return sError;
  }

  public static long getSearchedAtMillis()
  {
    return sSearchedAtMillis;
  }

  @Nullable
  public static String getCreditName()
  {
    return sCreditName;
  }

  @Nullable
  public static String getCreditUrl()
  {
    return sCreditUrl;
  }

  public static int getSelected()
  {
    return sSelected;
  }

  /** The connection drawn on the map, or null. */
  @Nullable
  static GtiRoute getSelectedRoute()
  {
    return sRoutes == null || sSelected < 0 || sSelected >= sRoutes.size() ? null : sRoutes.get(sSelected);
  }

  /**
   * Starts following the connection drawn on the map, in place of any connection followed before, and lets the map
   * follow the position.
   */
  @MainThread
  public static void follow(@NonNull Context context)
  {
    final GtiRoute route = getSelectedRoute();
    final TransitSource source = sSource;
    final TransitSource.Destination destination = sDestination;
    if (route == null || source == null || destination == null)
      return;
    final HvvTrip trip = new HvvTrip(route, destination.mLat, destination.mLon, destination.mName,
                                     System.currentTimeMillis(), !source.isMadeUp());
    HvvTripService.start(context, route, trip, source);

    if (Map.isEngineCreated())
    {
      final int mode = LocationState.getMode();
      if (mode == LocationState.NOT_FOLLOW || mode == LocationState.NOT_FOLLOW_NO_POSITION)
        LocationState.nativeSwitchToNextMode();
    }
  }

  /**
   * Starts a search for the connections from a position to a place, in place of any earlier search, and removes
   * the connection drawn for that one.
   */
  @MainThread
  public static void search(@NonNull TransitSource source, @NonNull TransitSource.Destination to, double fromLat,
                            double fromLon)
  {
    clearRoute();
    sPlaceKey = to.mKey;
    sRoutes = null;
    sError = null;
    sLoading = true;
    sSearchedAtMillis = 0;
    sSource = source;
    sDestination = to;
    sCreditName = source.getCreditName();
    sCreditUrl = source.getCreditUrl();
    final int generation = ++sGeneration;
    notifyListeners();

    HvvDepartures.execute(() -> {
      List<GtiRoute> routes = null;
      GtiException error = null;
      try
      {
        routes = source.getRoutes(fromLat, fromLon, to, MAX_CONNECTIONS);
      }
      catch (GtiException e)
      {
        error = e;
      }
      final List<GtiRoute> foundRoutes = routes;
      final GtiException foundError = error;
      UiThread.run(() -> onSearched(generation, foundRoutes, foundError));
    });
  }

  @MainThread
  private static void onSearched(int generation, @Nullable List<GtiRoute> routes, @Nullable GtiException error)
  {
    if (generation != sGeneration)
      return;
    sLoading = false;
    sRoutes = routes;
    sError = error;
    sSearchedAtMillis = System.currentTimeMillis();
    notifyListeners();
  }

  /** Forgets the search and removes its connection from the map, as when the credentials change. */
  @MainThread
  public static void reset()
  {
    clearRoute();
    sPlaceKey = null;
    sRoutes = null;
    sError = null;
    sLoading = false;
    sSearchedAtMillis = 0;
    sSource = null;
    sDestination = null;
    sCreditName = null;
    sCreditUrl = null;
    sGeneration++;
    notifyListeners();
  }

  /** Draws a connection on the map, or removes it if it is the one drawn already. */
  @MainThread
  public static void toggle(int index)
  {
    if (sRoutes == null || index < 0 || index >= sRoutes.size())
      return;
    if (index == sSelected)
      clearRoute();
    else
      sSelected = draw(sRoutes.get(index)) ? index : -1;
    notifyListeners();
  }

  @MainThread
  private static void clearRoute()
  {
    if (sSelected < 0)
      return;
    HvvRouteLayer.nativeClear();
    sSelected = -1;
  }

  @MainThread
  private static boolean draw(@NonNull GtiRoute route)
  {
    final Drawing drawing = new Drawing(route);
    return HvvRouteLayer.nativeShow(drawing.mLatLons, drawing.mSizes, drawing.mColors, drawing.mFromNames,
                                    drawing.mToNames);
  }

  /** A connection in the form that {@link HvvRouteLayer#nativeShow} takes. */
  @VisibleForTesting
  static final class Drawing
  {
    final double[] mLatLons;
    final int[] mSizes;
    final String[] mColors;
    final String[] mFromNames;
    final String[] mToNames;

    Drawing(@NonNull GtiRoute route)
    {
      final List<GtiLeg> legs = route.getLegs();
      int coordinates = 0;
      for (GtiLeg leg : legs)
        coordinates += leg.getPath().length;

      mLatLons = new double[coordinates];
      mSizes = new int[legs.size()];
      mColors = new String[legs.size()];
      mFromNames = new String[legs.size()];
      mToNames = new String[legs.size()];
      int offset = 0;
      for (int i = 0; i < legs.size(); i++)
      {
        final GtiLeg leg = legs.get(i);
        final double[] path = leg.getPath();
        System.arraycopy(path, 0, mLatLons, offset, path.length);
        offset += path.length;
        mSizes[i] = path.length / 2;
        // Walks keep null here, which draws them dashed and without stop names.
        final String line = leg.getLine();
        if (leg.isRide() && line != null)
        {
          mColors[i] = String.format(Locale.ROOT, "#%06X", HvvUi.colorOf(leg, line) & 0xFFFFFF);
          mFromNames[i] = leg.getFromName();
          mToNames[i] = leg.getToName();
        }
      }
    }
  }

  /** Tells the listeners that something they show has changed, such as whether a connection is followed. */
  @MainThread
  static void notifyListeners()
  {
    for (Listener listener : new ArrayList<>(sListeners))
      listener.onConnectionsChanged();
  }
}
