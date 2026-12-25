package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** A stop that a ride calls at, with its times there. */
public final class Call
{
  @NonNull
  private final Stop mStop;
  @Nullable
  private final Time mArrival;
  @Nullable
  private final Time mDeparture;
  @Nullable
  private String mPlatform;
  private boolean mIsCancelled;

  /**
   * @param arrival null if the trip begins there or the API doesn't tell.
   * @param departure null if the trip ends there or the API doesn't tell.
   */
  public Call(@NonNull Stop stop, @Nullable Time arrival, @Nullable Time departure)
  {
    mStop = stop;
    mArrival = arrival;
    mDeparture = departure;
  }

  /** @param platform the number alone, such as "2", or the whole name. */
  @NonNull
  public Call withPlatform(@Nullable String platform)
  {
    mPlatform = platform;
    return this;
  }

  /** @param isCancelled whether the vehicle leaves out this stop today. */
  @NonNull
  public Call withCancelled(boolean isCancelled)
  {
    mIsCancelled = isCancelled;
    return this;
  }

  @NonNull
  public Stop getStop()
  {
    return mStop;
  }

  @Nullable
  public Time getArrival()
  {
    return mArrival;
  }

  @Nullable
  public Time getDeparture()
  {
    return mDeparture;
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
