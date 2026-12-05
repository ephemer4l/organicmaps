package app.organicmaps.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.util.concurrency.UiThread;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONException;

/**
 * Searches HVV connections from the user's position to a place and keeps the last answer, together with the
 * connection drawn on the map. Both outlive the place page: closing it leaves the route on the map, and opening the
 * same place again shows the connections as they were. A search for another place replaces both.
 *
 * <p>Everything here runs on the main thread, except the GTI calls, which share the departures' background thread.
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

  public static int getSelected()
  {
    return sSelected;
  }

  /**
   * Starts a search for the connections from a position to a place, in place of any earlier search, and removes
   * the connection drawn for that one.
   *
   * @param isStop whether the place is a public transport stop, which GTI then knows as a station.
   */
  @MainThread
  public static void search(@NonNull GtiCredentials credentials, @NonNull String placeKey, double lat, double lon,
                            @NonNull String name, boolean isStop, double fromLat, double fromLon)
  {
    clearRoute();
    sPlaceKey = placeKey;
    sRoutes = null;
    sError = null;
    sLoading = true;
    sSearchedAtMillis = 0;
    final int generation = ++sGeneration;
    notifyListeners();

    final String language = HvvDepartures.gtiLanguage();
    HvvDepartures.execute(() -> {
      final GtiClient client = new GtiClient(credentials.getUser(), credentials.getPassword(), language);
      List<GtiRoute> routes = null;
      GtiException error = null;
      try
      {
        final GtiPlace start = placeAt(client, fromLat, fromLon);
        final GtiStation station = isStop ? HvvDepartures.findStation(client, placeKey, lat, lon, name) : null;
        final GtiPlace dest = station != null ? GtiPlace.fromStation(station) : placeAt(client, lat, lon);
        routes = client.getRoutes(start, dest, MAX_CONNECTIONS);
      }
      catch (GtiException e)
      {
        error = e;
      }
      catch (JSONException e)
      {
        error = new GtiException(GtiException.Kind.SERVER, "Could not describe a place to GTI", e);
      }
      final List<GtiRoute> foundRoutes = routes;
      final GtiException foundError = error;
      UiThread.run(() -> onSearched(generation, foundRoutes, foundError));
    });
  }

  /** The address that GTI knows at a point, or the bare point if it knows none. */
  @WorkerThread
  @NonNull
  private static GtiPlace placeAt(@NonNull GtiClient client, double lat, double lon)
      throws GtiException, JSONException
  {
    final GtiPlace place = client.findPlaceAt(lat, lon);
    return place != null ? place : GtiPlace.atCoordinate(lat, lon);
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
          mColors[i] = String.format(Locale.ROOT, "#%06X", HvvUi.lineColor(line, leg.getType()) & 0xFFFFFF);
          mFromNames[i] = leg.getFromName();
          mToNames[i] = leg.getToName();
        }
      }
    }
  }

  private static void notifyListeners()
  {
    for (Listener listener : new ArrayList<>(sListeners))
      listener.onConnectionsChanged();
  }
}
