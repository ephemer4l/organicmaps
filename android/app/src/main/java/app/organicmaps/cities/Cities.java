package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The cities that the app gets from APIs of their own. */
public final class Cities
{
  /**
   * New cities go here. If two of them cover the same place, the first one is asked.
   *
   * <p>{@link Berlin} is only the example. It isn't on the list, because Transitous has the live times of Berlin too.
   */
  private static final List<City> ALL = Collections.unmodifiableList(Arrays.asList(
      // new Berlin(),
      ));

  private Cities() {}

  @NonNull
  public static List<City> getAll()
  {
    return ALL;
  }

  /** The city that covers a place, or null. */
  @Nullable
  public static City at(double lat, double lon)
  {
    for (City city : ALL)
    {
      if (city.covers(lat, lon))
        return city;
    }
    return null;
  }

  @Nullable
  public static City byId(@NonNull String id)
  {
    for (City city : ALL)
    {
      if (city.getId().equals(id))
        return city;
    }
    return null;
  }
}
