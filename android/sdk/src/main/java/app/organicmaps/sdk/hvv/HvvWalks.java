package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

/**
 * Finds the way on foot between two places on the downloaded maps. It takes no part in route planning and leaves the
 * route there alone.
 */
public final class HvvWalks
{
  private HvvWalks() {}

  /** Gets the routing ready. Doing it again changes nothing. The core has to be initialized before. */
  @MainThread
  public static native void nativePrepare();

  /**
   * Finds the best way from one of some places to one of some others. It avoids ferries, since those are public
   * transport themselves.
   *
   * @param from three numbers for each place: its latitude, its longitude, and how many meters it is from where the
   *     user really comes from, as from the platform to an entrance of its station.
   * @param to the same where the way ends.
   * @param closed lines across the ways that nobody gets through, with the latitude and longitude of both ends for each
   *     of them, or null. Only a walk of up to two kilometers can go around them.
   * @return latitude and longitude pairs along the way, an empty array if there is no way, or null if the maps can't
   *     tell, because one is missing or {@link #nativePrepare} hasn't run.
   */
  @WorkerThread
  @Nullable
  public static native double[] nativeFind(@NonNull double[] from, @NonNull double[] to, @Nullable double[] closed);

  /** Whether vehicles drive on the left at a place, as far as the downloaded maps know. */
  @WorkerThread
  public static native boolean nativeIsDrivingOnLeft(double lat, double lon);
}
