package app.organicmaps.cities;

import androidx.annotation.NonNull;

/** What connections a user looks for. */
public final class Search
{
  @NonNull
  private final Place mFrom;
  @NonNull
  private final Place mTo;
  private final long mTimeMillis;
  private final boolean mIsArrival;
  private final int mCount;
  private final double mPace;

  public Search(@NonNull Place from, @NonNull Place to, long timeMillis, boolean isArrival, int count, double pace)
  {
    mFrom = from;
    mTo = to;
    mTimeMillis = timeMillis;
    mIsArrival = isArrival;
    mCount = count;
    mPace = pace;
  }

  @NonNull
  public Place getFrom()
  {
    return mFrom;
  }

  @NonNull
  public Place getTo()
  {
    return mTo;
  }

  /** When to leave, or when to arrive if {@link #isArrival} is true, in milliseconds since 1970. */
  public long getTimeMillis()
  {
    return mTimeMillis;
  }

  public boolean isArrival()
  {
    return mIsArrival;
  }

  /** How many connections the app shows. */
  public int getCount()
  {
    return mCount;
  }

  /** How fast the user walks, in meters per second. */
  public double getPace()
  {
    return mPace;
  }
}
