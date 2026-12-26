package app.organicmaps.sdk.hvv;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;

/** Shows the places that the user often goes to on the map. Tapping one opens its page. */
public final class HvvPlaces
{
  private HvvPlaces() {}

  /**
   * Shows these places in place of those shown before.
   *
   * @param latLons the latitude and longitude of each place, one after another.
   * @param icons each place's icon, such as "home". The textures of the map have it as "place-home".
   * @param names each place's name.
   */
  @MainThread
  public static native void nativeShow(@NonNull double[] latLons, @NonNull String[] icons, @NonNull String[] names);
}
