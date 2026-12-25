package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

/**
 * Finds the way on foot between two points with the app's own routing on the downloaded maps. It takes no part in route
 * planning and leaves the route there alone.
 */
public final class HvvWalks
{
  private HvvWalks() {}

  /** Gets the routing ready. Doing it again changes nothing. The core has to be initialized before. */
  @MainThread
  public static native void nativePrepare();

  /**
   * Finds the way from one point to another. It avoids ferries, since those are public transport themselves.
   *
   * @return latitude and longitude pairs along the way, an empty array if there is no way, or null if the maps can't
   *     tell, because one is missing or {@link #nativePrepare} hasn't run.
   */
  @WorkerThread
  @Nullable
  public static native double[] nativeFind(double fromLat, double fromLon, double toLat, double toLon);

  /** Whether vehicles drive on the left at a place, as far as the downloaded maps know. */
  @WorkerThread
  public static native boolean nativeIsDrivingOnLeft(double lat, double lon);
}
