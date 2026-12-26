package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.hvv.HvvBikes;

/**
 * How fast the user rides a bicycle, as a number of times what the app reckons with. That depends on the road and on
 * how steep it is, and nobody rides as evenly as they walk. The app learns it in navigation, and the times of all ways
 * by bicycle go by it. It stays on the phone.
 */
@MainThread
final class HvvBikePace
{
  private static final String PREFS_NAME = "hvv_bike_pace";
  private static final String PREF_RECKONED = "reckoned";
  private static final String PREF_SECONDS = "seconds";

  private static final Meter sMeter = new Meter();
  private static boolean sLoaded;
  private static boolean sChanged;
  /** What the times of the app go by right now. */
  private static double sApplied = 1;

  private HvvBikePace() {}

  /** Lets the times of all ways go by what was learned before. */
  static void apply(@NonNull Context context)
  {
    if (!sLoaded)
    {
      sLoaded = true;
      final SharedPreferences prefs = prefs(context);
      sMeter.restore(prefs.getFloat(PREF_RECKONED, 0), prefs.getFloat(PREF_SECONDS, 0));
    }
    sApplied = sMeter.getPace();
    HvvBikes.nativeSetPace(sApplied);
    BikeWays.MAPS.forget();
  }

  /** How many times as fast as the app reckons with the user rides. */
  static double get()
  {
    return sMeter.getPace();
  }

  /** Tells how many seconds the rest of the way takes that the user follows, as the app shows it. */
  static void onRiding(double left, long time)
  {
    sChanged |= sMeter.onRiding(left * sApplied, time);
  }

  /** The way has changed, so that its rest can't be compared with the one from before. */
  static void onOtherWay()
  {
    sMeter.pause();
  }

  /** Ends the ride, and keeps what was learned on it. */
  static void onRideEnded(@NonNull Context context)
  {
    sMeter.pause();
    if (!sChanged)
      return;
    sChanged = false;
    prefs(context)
        .edit()
        .putFloat(PREF_RECKONED, (float) sMeter.getReckoned())
        .putFloat(PREF_SECONDS, (float) sMeter.getSeconds())
        .apply();
    apply(context);
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }

  /**
   * Compares how long a ride takes with how long the app reckons with. Red lights belong to it, but breaks don't. What
   * was ridden long ago counts less and less.
   */
  static final class Meter
  {
    /** The way is looked at in stretches that should take this long. */
    private static final double STRETCH_S = 60;
    /** The user has got on if this much less is left. Positions jitter by less than that. */
    private static final double STEP_S = 8;
    /** Whoever needs longer than this for such a step has taken a break. */
    private static final long BREAK_MS = 150_000;
    /** After this long without a position, nobody knows what the user did. */
    private static final long GAP_MS = 20_000;
    /** Nobody gets this much further or back from one position to the next one. */
    private static final double JUMP_S = 30;
    /** What was ridden this many seconds ago counts a third of what is ridden now. */
    private static final double MEMORY_S = 2 * 60 * 60;
    /** Before the first ride, what the app reckons with counts as much as a ride of this many seconds. */
    private static final double START_S = 10 * 60;
    /** Nobody is taken to be slower or faster than this, whatever the positions say. */
    private static final double MIN = 0.6;
    private static final double MAX = 1.8;

    private double mReckoned = START_S;
    private double mSeconds = START_S;

    private boolean mHasStart;
    /** Whether the user has set off. */
    private boolean mIsRiding;
    private double mStartLeft;
    private long mStartTime;
    private double mLastLeft;
    private long mLastTime;
    private double mMovedLeft;
    private long mMovedAt;

    void restore(double reckoned, double seconds)
    {
      if (!(reckoned > 0) || !(seconds > 0) || reckoned / seconds < MIN || reckoned / seconds > MAX)
        return;
      mReckoned = reckoned;
      mSeconds = seconds;
    }

    double getReckoned()
    {
      return mReckoned;
    }

    double getSeconds()
    {
      return mSeconds;
    }

    double getPace()
    {
      return Math.max(MIN, Math.min(MAX, mReckoned / mSeconds));
    }

    /**
     * Takes how many seconds the rest of the way should take.
     *
     * @return whether the pace has changed.
     */
    boolean onRiding(double left, long time)
    {
      if (!mHasStart || time <= mLastTime || time - mLastTime > GAP_MS || Math.abs(left - mLastLeft) > JUMP_S)
      {
        mIsRiding = false;
        startAt(left, time);
        return false;
      }
      mLastLeft = left;
      mLastTime = time;
      if (mMovedLeft - left >= STEP_S)
      {
        if (time - mMovedAt > BREAK_MS)
          mStartTime += time - mMovedAt - (long) (STEP_S * 1000);
        mMovedLeft = left;
        mMovedAt = time;
        // How long the user has stood there before doesn't matter.
        if (!mIsRiding)
          startAt(left, time);
        mIsRiding = true;
      }
      final double reckoned = mStartLeft - left;
      if (reckoned < STRETCH_S)
        return false;
      final double seconds = (time - mStartTime) / 1000.0;
      final double rest = Math.exp(-seconds / MEMORY_S);
      mReckoned = mReckoned * rest + reckoned;
      mSeconds = mSeconds * rest + seconds;
      startAt(left, time);
      return true;
    }

    void pause()
    {
      mHasStart = false;
    }

    private void startAt(double left, long time)
    {
      mHasStart = true;
      mStartLeft = left;
      mStartTime = time;
      mLastLeft = left;
      mLastTime = time;
      mMovedLeft = left;
      mMovedAt = time;
    }
  }
}
