package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

/** Finds what buses use on the downloaded maps: the roads and the stops. */
public final class HvvRoads
{
  private HvvRoads() {}

  /** Gets the maps ready. Doing it again changes nothing. The core has to be initialized before. */
  @MainThread
  public static native void nativePrepare();

  /**
   * Finds the roads around a line. The answer has these for each of them, one road after another: whether vehicles may
   * only drive along its points in their order, as 1 or 0; how unlikely a bus is to take it when another one runs next
   * to it, from 0 on; the number of its points; and their latitudes and longitudes.
   *
   * @param latLons latitude and longitude pairs along the line.
   * @return the roads, or null if {@link #nativePrepare} hasn't run.
   */
  @WorkerThread
  @Nullable
  public static native double[] nativeFind(@NonNull double[] latLons, double radiusMeters);

  /**
   * Finds the bus stops around a place. They are where people wait, which is mostly the pole on the sidewalk.
   *
   * @return the name, the latitude and the longitude of each stop in turn, or null if {@link #nativePrepare} hasn't
   *     run.
   */
  @WorkerThread
  @Nullable
  public static native String[] nativeFindStops(double lat, double lon, double radiusMeters);
}
