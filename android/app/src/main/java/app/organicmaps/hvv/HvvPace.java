package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;

/**
 * How fast the user walks. The app learns it from their positions on the walks of followed connections, and it is
 * what the moment to leave, the changes and the searches for connections go by. It stays on the phone except as a
 * rounded number in a search.
 */
final class HvvPace
{
  /** The pace of someone who hasn't walked with the app yet, in meters per second. The sources reckon with it too. */
  static final double USUAL = 1.2;
  /** Whoever runs late can walk this much faster for a while. */
  static final double HURRY = 5.0 / 3;

  private static final String PREFS_NAME = "hvv_pace";
  private static final String PREF_METERS = "meters";
  private static final String PREF_SECONDS = "seconds";

  private static final Meter sMeter = new Meter();
  private static boolean sLoaded;
  private static boolean sChanged;
  /** Read on the threads that search for connections too. */
  private static volatile double sPace = USUAL;

  private HvvPace() {}

  /** How fast the user walks in meters per second, stops at traffic lights included. */
  static double get()
  {
    return sPace;
  }

  /**
   * GTI's word for a pace, the value of its penalty "AnyHandicap": -1 for "gut zu Fuß", 0 for "normal", 1 for
   * "langsam" and 2 for "sehr langsam".
   */
  static int toGti(double pace)
  {
    if (pace >= 1.4)
      return -1;
    if (pace >= 1.0)
      return 0;
    return pace >= 0.8 ? 1 : 2;
  }

  /** The pace that GTI's word stands for. GTI doesn't say, so this is about what each of them means. */
  static double fromGti(int word)
  {
    switch (word)
    {
    case -1: return 1.5;
    case 1: return 0.9;
    case 2: return 0.7;
    default: return USUAL;
    }
  }

  /** How fast they are walking right now, or NaN if they aren't or it can't be told. */
  @MainThread
  static double getPresent(long now)
  {
    return sMeter.getPresent(now);
  }

  /** Brings back what was learned before. */
  @MainThread
  static void load(@NonNull Context context)
  {
    if (sLoaded)
      return;
    sLoaded = true;
    final SharedPreferences prefs = prefs(context);
    if (prefs.contains(PREF_METERS) && prefs.contains(PREF_SECONDS))
      sMeter.restore(prefs.getFloat(PREF_METERS, 0), prefs.getFloat(PREF_SECONDS, 0));
    sPace = sMeter.getPace();
  }

  /** Takes a position on a walk. */
  @MainThread
  static void onWalking(double lat, double lon, float accuracy, long time)
  {
    if (!sMeter.onLocation(lat, lon, accuracy, time))
      return;
    sPace = sMeter.getPace();
    sChanged = true;
  }

  /** Ends the walk, and keeps what was learned on it. */
  @MainThread
  static void onWalkEnded(@NonNull Context context)
  {
    sMeter.pause();
    if (!sChanged)
      return;
    sChanged = false;
    prefs(context)
        .edit()
        .putFloat(PREF_METERS, (float) sMeter.getMeters())
        .putFloat(PREF_SECONDS, (float) sMeter.getSeconds())
        .apply();
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }

  /**
   * Measures the pace of a walk from positions. They jitter by a few meters, so the way is added up in stretches that
   * are longer than that. A red light on the way counts, but standing somewhere for longer doesn't, and neither does
   * anything faster than a walk. What was walked long ago counts less and less.
   */
  static final class Meter
  {
    /** A position less accurate than this says too little. */
    private static final float ACCURACY_M = 20;
    private static final double STRETCH_M = 25;
    /** Whoever doesn't get this far in this time hasn't set off yet. */
    private static final double SET_OFF_M = 10;
    private static final long SET_OFF_MS = 20_000;
    /** On a walk, one stretch may take this long, which is enough for a red light. */
    private static final long RED_LIGHT_MS = 75_000;
    /** After this long without a position, nobody knows which way the user took. */
    private static final long GAP_MS = 20_000;
    /** Faster than this is running or riding, and so may be what comes right before and after it. */
    private static final double FASTEST = 2.4;
    private static final long RIDING_MS = 30_000;
    /** What was walked this many seconds ago counts a third of what is walked now. */
    private static final double MEMORY_S = 20 * 60;
    private static final double PRESENT_MEMORY_S = 60;
    /** Before the first walk, the usual pace counts as much as a walk of this many seconds. */
    private static final double START_S = 5 * 60;
    /** The pace right now takes this many seconds of walking to tell, and is old after this long. */
    private static final double PRESENT_S = 40;
    private static final long PRESENT_FRESH_MS = 60_000;
    /** Nobody is taken to be slower or faster than this, whatever the positions say. */
    private static final double MIN = 0.6;
    private static final double MAX = 2.0;

    private double mMeters = USUAL * START_S;
    private double mSeconds = START_S;
    private double mPresentMeters;
    private double mPresentSeconds;
    private long mPresentAt;

    private boolean mHasStart;
    private double mStartLat;
    private double mStartLon;
    private long mStartTime;
    private long mLastTime;
    /** Whether the user has set off. The first stretch of a walk only tells that, as some of it may be standing. */
    private boolean mIsWalking;
    /** The last stretch, which only counts once the next one shows that it wasn't the beginning of a ride. */
    private double mPendingMeters;
    private double mPendingSeconds;
    private long mRidingUntil;

    void restore(double meters, double seconds)
    {
      if (!(meters > 0) || !(seconds > 0) || meters / seconds < MIN || meters / seconds > MAX)
        return;
      mMeters = meters;
      mSeconds = seconds;
    }

    double getMeters()
    {
      return mMeters;
    }

    double getSeconds()
    {
      return mSeconds;
    }

    /** The pace that the walks so far show, in meters per second. */
    double getPace()
    {
      return clamp(mMeters / mSeconds);
    }

    /** The pace of the last minutes, or NaN. */
    double getPresent(long now)
    {
      if (mPresentSeconds < PRESENT_S || now - mPresentAt > PRESENT_FRESH_MS)
        return Double.NaN;
      return clamp(mPresentMeters / mPresentSeconds);
    }

    /**
     * Takes the next position of a walk.
     *
     * @return whether the pace has changed.
     */
    boolean onLocation(double lat, double lon, float accuracy, long time)
    {
      if (accuracy > ACCURACY_M)
        return false;
      if (!mHasStart || time <= mLastTime || time - mLastTime > GAP_MS)
      {
        stand();
        startAt(lat, lon, time);
        return false;
      }
      mLastTime = time;
      final double meters = HvvDepartures.distanceMeters(mStartLat, mStartLon, lat, lon);
      final double seconds = (time - mStartTime) / 1000.0;
      if (meters < STRETCH_M)
      {
        final long since = time - mStartTime;
        if (mIsWalking ? since > RED_LIGHT_MS : since > SET_OFF_MS && meters < SET_OFF_M)
        {
          stand();
          startAt(lat, lon, time);
        }
        return false;
      }
      startAt(lat, lon, time);
      if (meters / seconds > FASTEST)
      {
        stand();
        mRidingUntil = time + RIDING_MS;
        return false;
      }
      if (time < mRidingUntil)
        return false;
      if (!mIsWalking)
      {
        mIsWalking = true;
        return false;
      }
      final boolean counts = mPendingSeconds > 0;
      if (counts)
        count(mPendingMeters, mPendingSeconds, time);
      mPendingMeters = meters;
      mPendingSeconds = seconds;
      return counts;
    }

    /** Ends a walk. Its last stretch may have been the first one of a ride, so it doesn't count. */
    void pause()
    {
      mHasStart = false;
      stand();
      mPresentMeters = 0;
      mPresentSeconds = 0;
    }

    private void stand()
    {
      mIsWalking = false;
      mPendingSeconds = 0;
    }

    private void startAt(double lat, double lon, long time)
    {
      mHasStart = true;
      mStartLat = lat;
      mStartLon = lon;
      mStartTime = time;
      mLastTime = time;
    }

    private void count(double meters, double seconds, long time)
    {
      final double rest = Math.exp(-seconds / MEMORY_S);
      mMeters = mMeters * rest + meters;
      mSeconds = mSeconds * rest + seconds;
      final double presentRest = Math.exp(-seconds / PRESENT_MEMORY_S);
      mPresentMeters = mPresentMeters * presentRest + meters;
      mPresentSeconds = mPresentSeconds * presentRest + seconds;
      mPresentAt = time;
    }

    private static double clamp(double pace)
    {
      return Math.max(MIN, Math.min(MAX, pace));
    }
  }
}
