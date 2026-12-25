package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

/**
 * Finds the way on foot between two places on the downloaded maps. Route planning and navigation use it for walks too.
 */
public final class HvvWalks
{
  private HvvWalks() {}

  /**
   * Gets the search ready and lets route planning use it. Doing it again changes nothing. The core has to be
   * initialized before.
   */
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

  /**
   * Lets all searches go around ways that nobody gets through for a while, besides what is closed for a single one.
   * {@link #nativePrepare} has to run before.
   *
   * @param lines lines across these ways, as {@link #nativeFind} takes them. They replace the ones from before.
   */
  public static native void nativeSetBlocked(@NonNull double[] lines);

  /** Tells how many meters per second the user walks, which the times in route planning and navigation go by. */
  public static native void nativeSetPace(double pace);

  /**
   * The way that navigation leads along on foot right now, up to the next stop or the destination.
   *
   * @return latitude and longitude pairs along it, or null if navigation doesn't lead along such a way.
   */
  @MainThread
  @Nullable
  public static native double[] nativeGetFollowedWay();

  /**
   * Lets navigation find another way, because the user has left the one that they followed or doesn't get through.
   *
   * @param lat where the user is.
   * @param closed lines that this way must not lead through, as {@link #nativeFind} takes them.
   * @param closedLater the same for all ways that navigation finds after this one.
   */
  @MainThread
  public static native void nativeLeaveFollowedWay(double lat, double lon, @NonNull double[] closed,
                                                   @NonNull double[] closedLater);

  /** Whether vehicles drive on the left at a place, as far as the downloaded maps know. */
  @WorkerThread
  public static native boolean nativeIsDrivingOnLeft(double lat, double lon);
}
