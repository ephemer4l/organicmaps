package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;

/**
 * Draws one public transport connection on the map in the style of the app's own public transport routes: a line in
 * the line's colour for every ride, a dashed one for every walk, and the stops where each ride begins and ends.
 * The drawing lives only as long as the map engine; it is not saved anywhere.
 *
 * <p>It also looks up the station entrances in the downloaded maps, so that following a connection can name the exit
 * to take.
 */
public final class HvvRouteLayer
{
  private HvvRouteLayer() {}

  /**
   * Draws a connection in place of the one drawn before and moves the map to it.
   *
   * @param latLons the latitude and longitude pairs of all legs, one leg after another.
   * @param legSizes how many of the pairs belong to each leg.
   * @param legColors each leg's line colour as "#RRGGBB", or null for a walk.
   * @param legFromNames the stop where each ride begins, or null.
   * @param legToNames the stop where each ride ends, or null.
   * @return false if the map is not ready or the legs have no length.
   */
  @MainThread
  public static native boolean nativeShow(@NonNull double[] latLons, @NonNull int[] legSizes,
                                          @NonNull String[] legColors, @NonNull String[] legFromNames,
                                          @NonNull String[] legToNames);

  /** Removes the drawn connection, if there is one. */
  @MainThread
  public static native void nativeClear();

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
}
