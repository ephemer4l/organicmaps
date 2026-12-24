package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * The public transport connections of route planning: the last search, the connection picked among its answers, and
 * its drawing on the map. They stay as they are while the planning sheet is closed and opened again, and a new search
 * replaces them. The time to search for, the choice of trains and whether to plan offline are kept here too.
 *
 * <p>The picked connection can be followed. That starts a trip of its own, and the trip goes on whatever is searched
 * or picked here afterward.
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
  private static final String PREFS_NAME = "hvv_connections";
  private static final String PREF_REGIONAL_ONLY = "regional_only";

  /** The time the connections are searched for, or 0 for now, and whether it is the time to arrive by. */
  private static long sTimeMillis;
  private static boolean sArriveBy;
  /** Whether to plan without internet, on the timetable in the app or with the app's own routing. */
  private static boolean sOffline;
  /** What keeps the timetable from planning the route offline. The app's own routing plans it then. */
  @NonNull
  private static OfflineSource.Obstacle sObstacle = OfflineSource.Obstacle.NONE;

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

  /** The time the connections are searched for, or 0 for now. */
  public static long getTimeMillis()
  {
    return sTimeMillis;
  }

  /** The time the connections are searched for, also when that is now. */
  static long getTravelMillis()
  {
    return sTimeMillis != 0 ? sTimeMillis : System.currentTimeMillis();
  }

  /** Whether the time is the one to arrive by rather than to leave at. */
  public static boolean isArriveBy()
  {
    return sArriveBy;
  }

  /** Sets the time for the next search: a moment to leave at or to arrive by, or 0 for leaving now. */
  @MainThread
  public static void setTime(long millis, boolean arriveBy)
  {
    sTimeMillis = millis;
    sArriveBy = arriveBy && millis != 0;
  }

  /** Whether to plan without internet. Route planning plans with live data again each time it opens. */
  public static boolean isOffline()
  {
    return sOffline;
  }

  @MainThread
  public static void setOffline(boolean offline)
  {
    sOffline = offline;
  }

  @NonNull
  static OfflineSource.Obstacle getObstacle()
  {
    return sObstacle;
  }

  @MainThread
  static void setObstacle(@NonNull OfflineSource.Obstacle obstacle)
  {
    sObstacle = obstacle;
  }

  /** Whether only the trains that the Deutschlandticket covers count. The choice is kept. */
  public static boolean isRegionalOnly(@NonNull Context context)
  {
    return prefs(context).getBoolean(PREF_REGIONAL_ONLY, false);
  }

  public static void setRegionalOnly(@NonNull Context context, boolean regionalOnly)
  {
    prefs(context).edit().putBoolean(PREF_REGIONAL_ONLY, regionalOnly).apply();
  }

  /** The options for a search now: the chosen time, and the choice of trains. */
  @NonNull
  static TransitSource.Options options(@NonNull Context context)
  {
    return new TransitSource.Options(sTimeMillis, sArriveBy, isRegionalOnly(context));
  }

  /** Whether the connections come from Transitous. Only Transitous can leave out the long-distance trains. */
  public static boolean canLeaveOutLongDistance()
  {
    return sSource != null && sSource.getId().equals(TransitousSource.ID);
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }

  /**
   * Starts a search for the connections from a position to a place. It replaces any earlier search and removes the
   * connection drawn for that one. GTI only knows the HVV area, so when it finds no connection, Transitous is asked
   * instead.
   *
   * @param onDone runs on the main thread once the answer or an error is in. It doesn't run for a search that another
   *     one or {@link #reset} replaced.
   */
  @MainThread
  public static void search(@NonNull TransitSource source, @NonNull TransitSource.Destination to, double fromLat,
                            double fromLon, @NonNull TransitSource.Options options, @Nullable Runnable onDone)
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
      final Found found = find(source, TransitSource.Start.atPoint(fromLat, fromLon), to, options);
      UiThread.run(() -> onSearched(generation, found, onDone));
    });
  }

  /** The connections that a search found, the error it ended with, and the source that answered it. */
  static final class Found
  {
    @Nullable
    final List<GtiRoute> mRoutes;
    @Nullable
    final GtiException mError;
    @NonNull
    final TransitSource mSource;

    Found(@Nullable List<GtiRoute> routes, @Nullable GtiException error, @NonNull TransitSource source)
    {
      mRoutes = routes;
      mError = error;
      mSource = source;
    }
  }

  /** Searches with the source, and with Transitous after GTI when GTI finds nothing or fails on its side. */
  @WorkerThread
  @NonNull
  static Found find(@NonNull TransitSource source, @NonNull TransitSource.Start from,
                    @NonNull TransitSource.Destination to, @NonNull TransitSource.Options options)
  {
    return find(source, TransitSource.fallbackFor(source), from, to, options);
  }

  /**
   * Searches with the source, and with the fallback if there is one and the source finds nothing or fails on its
   * side. A rejected login is shown as it is, so that it can be fixed, and without a network the fallback can't
   * answer either.
   */
  @VisibleForTesting
  @WorkerThread
  @NonNull
  static Found find(@NonNull TransitSource source, @Nullable TransitSource fallback,
                    @NonNull TransitSource.Start from, @NonNull TransitSource.Destination to,
                    @NonNull TransitSource.Options options)
  {
    final Found first = findWith(source, from, to, options);
    final GtiException error = first.mError;
    final boolean fallBack = first.mRoutes != null ? first.mRoutes.isEmpty()
                                                   : error != null && error.getKind() != GtiException.Kind.AUTH
                                                         && error.getKind() != GtiException.Kind.NETWORK;
    if (fallback == null || !fallBack)
      return first;
    // GTI's stops mean nothing to Transitous, so it starts from where the stop lies.
    final TransitSource.Start point = TransitSource.Start.atPoint(from.mLat, from.mLon);
    return findWith(fallback, from.mStopId == null ? from : point, to, options);
  }

  @WorkerThread
  @NonNull
  private static Found findWith(@NonNull TransitSource source, @NonNull TransitSource.Start from,
                                @NonNull TransitSource.Destination to, @NonNull TransitSource.Options options)
  {
    try
    {
      return new Found(source.getRoutes(from, to, MAX_CONNECTIONS, options), null, source);
    }
    catch (GtiException e)
    {
      return new Found(null, e, source);
    }
    catch (RuntimeException e)
    {
      // An answer that the parsers didn't expect must not take the app down.
      Logger.e(TAG, "The connection search failed", e);
      return new Found(null, new GtiException(GtiException.Kind.SERVER, String.valueOf(e.getMessage()), e), source);
    }
  }

  @MainThread
  private static void onSearched(int generation, @NonNull Found found, @Nullable Runnable onDone)
  {
    if (generation != sGeneration)
      return;
    final List<GtiRoute> routes = found.mRoutes;
    sLoading = false;
    sRoutes = routes;
    sError = found.mError;
    sSource = found.mSource;
    sCreditName = found.mSource.getCreditName();
    sCreditUrl = found.mSource.getCreditUrl();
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
      this(route.getLegs(), new HashMap<>());
    }

    /** The legs of a followed connection, and those of the connections that go on from the stops of its tour. */
    @NonNull
    static Drawing of(@NonNull List<GtiLeg> followed, @NonNull HvvTour tour)
    {
      final List<GtiLeg> legs = new ArrayList<>(followed);
      final HashMap<Integer, String> stops = new HashMap<>();
      for (HvvTour.Stop stop : tour.getStops())
      {
        if (!legs.isEmpty())
          stops.put(legs.size() - 1, stop.mPlace.mName);
        if (stop.mOnward == null)
          break;
        legs.addAll(stop.mOnward.getLegs());
      }
      return new Drawing(legs, stops);
    }

    /** @param stops the names of the stops on the way that legs lead to, by the index of the leg. */
    private Drawing(@NonNull List<GtiLeg> legs, @NonNull HashMap<Integer, String> stops)
    {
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
        // Walks have no color here, which draws them dashed. Only one to a stop on the way gets a name at its end.
        final String line = leg.getLine();
        if (leg.isRide() && line != null)
        {
          mColors[i] = String.format(Locale.ROOT, "#%06X", HvvUi.colorOf(leg, line) & 0xFFFFFF);
          mFromNames[i] = leg.getFromName();
          mToNames[i] = leg.getToName();
        }
        else
          mToNames[i] = stops.get(i);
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
