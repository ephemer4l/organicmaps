package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A ride on one line, from the stop where it is boarded to the one where it is left, or a whole trip of a line. */
public final class Ride
{
  /** A message about a disruption. */
  public static final class Notice
  {
    @Nullable
    private final String mTitle;
    @Nullable
    private final String mText;
    @Nullable
    private final String mUrl;

    private Notice(@Nullable String title, @Nullable String text, @Nullable String url)
    {
      mTitle = title;
      mText = text;
      mUrl = url;
    }

    @Nullable
    public String getTitle()
    {
      return mTitle;
    }

    @Nullable
    public String getText()
    {
      return mText;
    }

    @Nullable
    public String getUrl()
    {
      return mUrl;
    }
  }

  @NonNull
  private final Line mLine;
  @Nullable
  private final String mDirection;
  @NonNull
  private final List<Call> mCalls;
  private final List<Notice> mNotices = new ArrayList<>();
  @Nullable
  private String mTripId;
  @Nullable
  private double[] mShape;
  private boolean mIsCancelled;

  /**
   * @param direction where the vehicle goes, as its front says.
   * @param calls the stops of the ride in order, with the first and the last one. If the API doesn't tell the stops on
   *     the way, those two are enough.
   */
  public Ride(@NonNull Line line, @Nullable String direction, @NonNull List<Call> calls)
  {
    if (calls.size() < 2)
      throw new IllegalArgumentException("A ride needs the stop where it begins and the one where it ends");
    mLine = line;
    mDirection = direction;
    mCalls = Collections.unmodifiableList(new ArrayList<>(calls));
  }

  /** @param id what the API calls the trip of the ride. {@link City#findTrip} gets it again. */
  @NonNull
  public Ride withTrip(@Nullable String id)
  {
    mTripId = id;
    return this;
  }

  /**
   * @param shape the way of the ride on the map, which {@link Shape} reads from the usual formats. It can be the shape
   *     of the whole trip too. Without one, the app draws straight lines from stop to stop.
   */
  @NonNull
  public Ride withShape(@Nullable double[] shape)
  {
    mShape = shape;
    return this;
  }

  @NonNull
  public Ride withCancelled(boolean isCancelled)
  {
    mIsCancelled = isCancelled;
    return this;
  }

  /** Adds a message about a disruption that affects the ride. */
  @NonNull
  public Ride withNotice(@Nullable String title, @Nullable String text, @Nullable String url)
  {
    mNotices.add(new Notice(title, text, url));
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
  public List<Call> getCalls()
  {
    return mCalls;
  }

  @Nullable
  public String getTripId()
  {
    return mTripId;
  }

  /** Latitude and longitude of each point in turn, or null. */
  @Nullable
  public double[] getShape()
  {
    return mShape;
  }

  public boolean isCancelled()
  {
    return mIsCancelled;
  }

  @NonNull
  public List<Notice> getNotices()
  {
    return Collections.unmodifiableList(mNotices);
  }
}
