package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** A departure from a stop. */
public final class Departure
{
  @NonNull
  private final Line mLine;
  @Nullable
  private final String mDirection;
  @NonNull
  private final Time mTime;
  @Nullable
  private String mPlatform;
  private boolean mIsCancelled;

  /** @param direction where the vehicle goes, as its front says. */
  public Departure(@NonNull Line line, @Nullable String direction, @NonNull Time time)
  {
    mLine = line;
    mDirection = direction;
    mTime = time;
  }

  /** @param platform the number alone, such as "2", or the whole name. */
  @NonNull
  public Departure withPlatform(@Nullable String platform)
  {
    mPlatform = platform;
    return this;
  }

  @NonNull
  public Departure withCancelled(boolean isCancelled)
  {
    mIsCancelled = isCancelled;
    return this;
  }

  @NonNull
  public Line getLine()
  {
    return mLine;
  }

  @Nullable
  public String getDirection()
  {
    return mDirection;
  }

  @NonNull
  public Time getTime()
  {
    return mTime;
  }

  @Nullable
  public String getPlatform()
  {
    return mPlatform;
  }

  public boolean isCancelled()
  {
    return mIsCancelled;
  }
}
