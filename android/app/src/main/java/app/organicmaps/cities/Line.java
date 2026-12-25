package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** A line, such as the bus 100. */
public final class Line
{
  @NonNull
  private final String mName;
  @NonNull
  private final Vehicle mVehicle;
  @Nullable
  private String mColor;

  /** @param name what is written on the vehicle, such as "100" or "U2". */
  public Line(@NonNull String name, @NonNull Vehicle vehicle)
  {
    mName = name;
    mVehicle = vehicle;
  }

  /** @param color the color of the line, such as "#0072BC", or null for the app's own. */
  @NonNull
  public Line withColor(@Nullable String color)
  {
    mColor = color;
    return this;
  }

  @NonNull
  public String getName()
  {
    return mName;
  }

  @NonNull
  public Vehicle getVehicle()
  {
    return mVehicle;
  }

  @Nullable
  public String getColor()
  {
    return mColor;
  }
}
