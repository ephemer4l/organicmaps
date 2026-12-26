package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

/**
 * Draws public transport connections on the map in the style of the app's own public transport routes: a line in
 * the line's color for every ride, a dashed one for every walk and for every way on the user's own bicycle, and the
 * stops where each ride begins and ends.
 *
 * <p>There are two drawings. One is the connection that is followed and the other is one that is only looked at, so
 * both can be on the map at once. The app's own routing removes every route from the map when it closes or replaces
 * its route, and {@link #nativeRestore} puts the drawings back. They live as long as the app's process.
 *
 * <p>It also shows where vehicles are, and looks up the station entrances in the downloaded maps, so that following a
 * connection can name the exit to take.
 */
public final class HvvRouteLayer
{
  /** The drawing of the connection that is followed. */
  public static final int FOLLOWED = 0;
  /** The drawing of a connection that is only looked at in route planning. */
  public static final int PREVIEW = 1;
  /** Stands in place of the color of a leg that the user rides on their own bicycle. */
  public static final String BICYCLE = "bicycle";

  private HvvRouteLayer() {}

  /**
   * Draws a connection in place of the one drawn before in the same drawing.
   *
   * @param drawing {@link #FOLLOWED} or {@link #PREVIEW}.
   * @param latLons the latitude and longitude pairs of all legs, one leg after another.
   * @param legSizes how many of the pairs belong to each leg.
   * @param legColors each leg's line color as "#RRGGBB", {@link #BICYCLE}, or null for a walk.
   * @param legFromNames the stop where each ride begins, or null.
   * @param legToNames the stop where each ride ends, the place that another leg leads to if it gets a mark there, or
   *     null.
   * @param frame whether to move the map so that it shows the whole connection.
   * @return false if the map is not ready or the legs have no length.
   */
  @MainThread
  public static native boolean nativeShow(int drawing, @NonNull double[] latLons, @NonNull int[] legSizes,
                                          @NonNull String[] legColors, @NonNull String[] legFromNames,
                                          @NonNull String[] legToNames, boolean frame);

  /** Removes a drawing from the map if it is there and forgets it. */
  @MainThread
  public static native void nativeClear(int drawing);

  /**
   * Draws again what the app's own routing has removed from the map. The map doesn't move. The routing removes the
   * transit marks on the main thread after the routes, so this belongs on the main thread's queue after the change.
   *
   * @return whether anything was drawn again.
   */
  @MainThread
  public static native boolean nativeRestore();

  /**
   * Tells which part of the map nothing covers. Whatever this class moves the map to fits into that part.
   *
   * @param width the map's width in pixels, as everything here.
   * @param height the map's height.
   * @param left the left edge of the part, seen from the map's upper left corner like the other three.
   */
  @MainThread
  public static native void nativeSetFreeArea(int width, int height, int left, int top, int right, int bottom);

  /**
   * Moves the map so that it shows the whole of a drawing and stops following the position.
   *
   * @return false if the drawing is empty.
   */
  @MainThread
  public static native boolean nativeShowOnMap(int drawing);

  /**
   * Shows where some vehicles are, each by a badge with the name of its line. They take the place of the ones shown
   * before, so showing the same ones again elsewhere moves them, and showing none removes them all.
   *
   * @param latLons the latitude and longitude of each vehicle.
   * @param lines the name of each vehicle's line.
   * @param colors three ARGB colors for each vehicle: its badge's, the outline's and the text's.
   */
  @MainThread
  public static native void nativeShowVehicles(@NonNull double[] latLons, @NonNull String[] lines,
                                               @NonNull int[] colors);

  /**
   * Moves the map so that it shows some places with a bit of room around them, and stops following the position.
   *
   * @param latLons the latitude and longitude of each place.
   */
  @MainThread
  public static native void nativeFrame(@NonNull double[] latLons);

  /**
   * Removes the app's own route from the map and stops any build of it. Its start and finish stay. Route planning
   * does this when the public transport route comes from elsewhere. It removes the drawings here too, so
   * {@link #nativeRestore} has to follow.
   */
  @MainThread
  public static native void nativeDropAppRoute();

  /**
   * Finds the entrances of underground stations, which OpenStreetMap tags as railway=subway_entrance, in the
   * downloaded maps around a point.
   *
   * @return four strings for every entrance: its name, its ref, its latitude and its longitude. The name and the ref
   *     are empty where the map has none.
   */
  @WorkerThread
  @NonNull
  public static native String[] nativeGetStationEntrances(double lat, double lon, double radiusMeters);

  /**
   * Finds the platforms of trains in the downloaded maps around a point.
   *
   * @return for every platform the number of its points, and then the latitude and the longitude of each of them. They
   *     cover the whole platform, but they are in no order.
   */
  @WorkerThread
  @Nullable
  public static native double[] nativeGetPlatforms(double lat, double lon, double radiusMeters);
}
