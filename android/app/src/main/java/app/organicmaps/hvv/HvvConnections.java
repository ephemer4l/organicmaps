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
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The HVV connections of route planning: the last search, the connection picked among its answers, and its drawing
 * on the map. They stay as they are while the planning sheet is closed and opened again, and a new search replaces
 * them.
 *
 * <p>The picked connection can be followed. That starts a trip of its own, and the trip goes on whatever is searched
 * or picked here afterwards.
 *
 * <p>Everything here runs on the main thread, except the requests, which share the departures' background thread.
 */
public final class HvvConnections
{
  public interface Listener
  {
    void onConnectionsChanged();
  }

  private static final String TAG = HvvConnections.class.getSimpleName();
  public static final int MAX_CONNECTIONS = 4;
  /** A connection that left longer ago than this is not picked on its own. */
  private static final long PICK_SLACK_MS = 60_000;

  private static final List<Listener> sListeners = new ArrayList<>();
  @Nullable
  private static List<GtiRoute> sRoutes;
  @Nullable
  private static GtiException sError;
  private static boolean sLoading;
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
  /** Whether the legs of the picked connection are listed. */
  private static boolean sExpanded;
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

  public static boolean isExpanded()
  {
    return sExpanded;
  }

  /** The connection drawn on the map, or null. */
  @Nullable
  static GtiRoute getSelectedRoute()
  {
    return sRoutes == null || sSelected < 0 || sSelected >= sRoutes.size() ? null : sRoutes.get(sSelected);
  }

  /**
   * Starts a search for the connections from a position to a place. It replaces any earlier search and removes the
   * connection drawn for that one.
   *
   * @param onDone runs on the main thread once the answer or an error is in. It doesn't run for a search that another
   *     one or {@link #reset} replaced.
   */
  @MainThread
  public static void search(@NonNull TransitSource source, @NonNull TransitSource.Destination to, double fromLat,
                            double fromLon, @Nullable Runnable onDone)
  {
    clearRoute();
    sRoutes = null;
    sError = null;
    sLoading = true;
    sSource = source;
    sDestination = to;
    sCreditName = source.getCreditName();
    sCreditUrl = source.getCreditUrl();
    sExpanded = false;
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
      catch (RuntimeException e)
      {
        // An answer that the parsers didn't expect must not take the app down.
        Logger.e(TAG, "The connection search failed", e);
        error = new GtiException(GtiException.Kind.SERVER, String.valueOf(e.getMessage()), e);
      }
      final List<GtiRoute> foundRoutes = routes;
      final GtiException foundError = error;
      UiThread.run(() -> onSearched(generation, foundRoutes, foundError, onDone));
    });
  }

  @MainThread
  private static void onSearched(int generation, @Nullable List<GtiRoute> routes, @Nullable GtiException error,
                                 @Nullable Runnable onDone)
  {
    if (generation != sGeneration)
      return;
    sLoading = false;
    sRoutes = routes;
    sError = error;
    if (routes != null)
    {
      final int pick = pickFirst(routes, System.currentTimeMillis());
      if (pick >= 0)
        sSelected = draw(routes.get(pick), true) ? pick : -1;
    }
    notifyListeners();
    if (onDone != null)
      onDone.run();
  }

  /** The first connection that hasn't left yet, or the first one if all have, or -1 if there are none. */
  @VisibleForTesting
  static int pickFirst(@NonNull List<GtiRoute> routes, long now)
  {
    for (int i = 0; i < routes.size(); i++)
    {
      final long start = routes.get(i).getStartMillis();
      if (!routes.get(i).isCancelled() && (start == GtiLeg.UNKNOWN_TIME || start >= now - PICK_SLACK_MS))
        return i;
    }
    return routes.isEmpty() ? -1 : 0;
  }

  /** Forgets the search and removes its connection from the map. Route planning does this when it closes. */
  @MainThread
  public static void reset()
  {
    clearRoute();
    sRoutes = null;
    sError = null;
    sLoading = false;
    sSource = null;
    sDestination = null;
    sCreditName = null;
    sCreditUrl = null;
    sExpanded = false;
    sGeneration++;
    notifyListeners();
  }

  /**
   * Draws a connection on the map in place of the one drawn before and shows the whole of it. Picking the one drawn
   * already lists its legs or hides them again.
   */
  @MainThread
  public static void select(int index)
  {
    if (sRoutes == null || index < 0 || index >= sRoutes.size())
      return;
    if (index == sSelected)
      sExpanded = !sExpanded;
    else
    {
      sSelected = draw(sRoutes.get(index), true) ? index : -1;
      sExpanded = false;
    }
    notifyListeners();
  }

  /**
   * Starts following the picked connection in place of any connection followed before and lets the map follow the
   * position.
   *
   * @return whether following started.
   */
  @MainThread
  public static boolean follow(@NonNull Context context)
  {
    final GtiRoute route = getSelectedRoute();
    final TransitSource source = sSource;
    final TransitSource.Destination destination = sDestination;
    if (route == null || source == null || destination == null
        || !HvvTripService.start(context, route, destination, source, source.isMadeUp()))
      return false;

    // Route planning closes after this and resets the map's view of the position, so the switch has to wait.
    UiThread.runLater(() -> {
      if (!Map.isEngineCreated())
        return;
      final int mode = LocationState.getMode();
      if (mode == LocationState.NOT_FOLLOW || mode == LocationState.NOT_FOLLOW_NO_POSITION)
        LocationState.nativeSwitchToNextMode();
    });
    return true;
  }

  @MainThread
  private static void clearRoute()
  {
    if (sSelected < 0)
      return;
    if (Map.isEngineCreated())
      HvvRouteLayer.nativeClear(HvvRouteLayer.PREVIEW);
    sSelected = -1;
    sExpanded = false;
  }

  @MainThread
  private static boolean draw(@NonNull GtiRoute route, boolean frame)
  {
    if (!Map.isEngineCreated())
      return false;
    final Drawing drawing = new Drawing(route);
    return HvvRouteLayer.nativeShow(HvvRouteLayer.PREVIEW, drawing.mLatLons, drawing.mSizes, drawing.mColors,
                                    drawing.mFromNames, drawing.mToNames, frame);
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
        coordinates += leg.getPath().length / 2 * 2;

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
        final int points = path.length / 2;
        System.arraycopy(path, 0, mLatLons, offset, points * 2);
        offset += points * 2;
        mSizes[i] = points;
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

  /** Tells the listeners that something they show has changed. */
  @MainThread
  static void notifyListeners()
  {
    for (Listener listener : new ArrayList<>(sListeners))
      listener.onConnectionsChanged();
  }
}
