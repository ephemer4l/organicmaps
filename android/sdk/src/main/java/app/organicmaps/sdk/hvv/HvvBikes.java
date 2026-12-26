package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

/**
 * Finds the way by bicycle between two places on the downloaded maps. Route planning and navigation use the same search
 * once it is ready.
 */
public final class HvvBikes
{
  private HvvBikes() {}

  /** Gets the search ready, as {@link HvvWalks#nativePrepare} does it for walking. */
  @MainThread
  public static native void nativePrepare();

  /**
   * Finds the best way from one place to another.
   *
   * @param closed lines across the ways that nobody gets through, with the latitude and longitude of both ends for each
   *     of them, or null.
   * @return how many seconds it takes, and then latitude and longitude pairs along the way. There are none if there is
   *     no way. It is null if the maps can't tell, because one is missing or {@link #nativePrepare} hasn't run.
   */
  @WorkerThread
  @Nullable
  public static native double[] nativeFind(double fromLat, double fromLon, double toLat, double toLon,
                                           @Nullable double[] closed);

  /**
   * Finds the racks for bicycles around a place on the downloaded maps.
   *
   * @param radius how far away they may be, in meters.
   * @return latitude and longitude pairs. There are none if the map knows none, or if it is missing.
   */
  @WorkerThread
  @NonNull
  public static native double[] nativeFindRacks(double lat, double lon, double radius);

  /** Lets all searches go around ways that nobody gets through, as {@link HvvWalks#nativeSetBlocked} does it. */
  public static native void nativeSetBlocked(@NonNull double[] lines);

  /** Tells how many times as fast as the app reckons with the user rides. The times of all ways go by it. */
  public static native void nativeSetPace(double pace);
}
