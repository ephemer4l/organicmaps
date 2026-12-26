package app.organicmaps.hvv;

import android.content.Context;
import android.location.Location;
import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.json.JSONException;

/**
 * Looks after the next traffic light on the way that the user rides along. It tells when the light will change, and how
 * fast to ride to it. It only asks the city about a light while the user comes to it and sees what it says.
 */
@MainThread
final class LightGuide
{
  /** What the user gets to know about the next light. */
  static final class Ahead
  {
    /** How far it is, in meters. */
    final double mMeters;
    final boolean mIsGreen;
    /** In how many seconds it will change: at the earliest, and at the latest. */
    final int mFrom;
    final int mTo;
    /** How fast to ride in meters per second, or 0 if the user is there already. */
    final double mSpeed;

    private Ahead(double meters, boolean isGreen, int from, int to, double speed)
    {
      mMeters = meters;
      mIsGreen = isGreen;
      mFrom = from;
      mTo = to;
      mSpeed = speed;
    }
  }

  /** A light that is being asked about. */
  private static final class Watched
  {
    @NonNull
    final LightList.OnWay mLight;
    @Nullable
    LightSource.History mHistory;
    boolean mIsLoading;
    long mNextAt;
    /** What was advised last, so that it stays steady. */
    double mSpeed;

    Watched(@NonNull LightList.OnWay light)
    {
      mLight = light;
    }
  }

  private static final String TAG = LightGuide.class.getSimpleName();
  /** A light matters from this far on. */
  private static final double AHEAD_M = 450;
  private static final double CLOSE_M = 250;
  /** Whoever is this far behind it has got through. */
  private static final double PAST_M = 8;
  /** Whoever is this close to it doesn't need any advice. */
  private static final double THERE_M = 20;
  /** Whoever is further than this from the way isn't on it. */
  private static final double OFF_M = 20;
  private static final long INTERVAL_MS = 5_000;
  private static final long CLOSE_INTERVAL_MS = 2_000;
  private static final long RETRY_MS = 15_000;
  /** Nobody looks at it any more if it hasn't been drawn for this long. */
  private static final long SHOWN_MS = 5_000;
  /** A position is taken to be this old at most, so that a wrong clock does no harm. */
  private static final long MAX_AGE_MS = 3_000;
  private static final int LOOK_AHEAD_S = 200;
  /** Nine out of ten times, the light changes between these moments. */
  private static final double EARLIEST = 0.1;
  private static final double LATEST = 0.9;
  /** How fast people ride on a flat road between two lights, in meters per second. */
  private static final double USUAL = 5.0;
  private static final double SLOWEST_USUAL = 3.3;
  private static final double FASTEST_USUAL = 7.0;

  private static final Executor sExecutor = Executors.newSingleThreadExecutor();

  @NonNull
  private final Context mContext;
  @Nullable
  private double[] mWay;
  @Nullable
  private HvvGeo.Path mPath;
  /** The lights on the way, or null as long as they haven't been looked for. */
  @Nullable
  private List<LightList.OnWay> mLights;
  private boolean mIsFinding;
  @Nullable
  private Watched mWatched;
  private double mAlong;
  private long mShownAt;

  LightGuide(@NonNull Context context)
  {
    mContext = context;
  }

  /** The user is no longer on any way. */
  void reset()
  {
    mWay = null;
    mPath = null;
    mLights = null;
    mWatched = null;
  }

  /** Takes a position of the user on the way that they ride along. */
  void onPosition(@NonNull double[] way, @NonNull Location location)
  {
    if (way != mWay)
    {
      reset();
      mWay = way;
      mPath = new HvvGeo.Path(way);
    }
    if (mLights == null)
      findLights(way);
    final HvvGeo.Projection at = mPath.project(location.getLatitude(), location.getLongitude(), 0);
    if (at.mDistance > OFF_M)
    {
      mWatched = null;
      return;
    }
    // Where the user is by now.
    final long ageMs = (SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos()) / 1_000_000;
    mAlong = at.mAlong + location.getSpeed() * Math.max(0, Math.min(MAX_AGE_MS, ageMs)) / 1000;
    watch(findNext());
    if (mWatched != null && SystemClock.elapsedRealtime() - mShownAt < SHOWN_MS)
      load(mWatched);
  }

  private void findLights(@NonNull double[] way)
  {
    final LightList list = LightStore.get(mContext);
    if (list == null || mIsFinding)
      return;
    mIsFinding = true;
    sExecutor.execute(() -> {
      List<LightList.OnWay> found = Collections.emptyList();
      try
      {
        found = list.findOn(way);
      }
      catch (RuntimeException e)
      {
        Logger.e(TAG, "Could not find the traffic lights on the way", e);
      }
      final List<LightList.OnWay> lights = found;
      UiThread.run(() -> {
        mIsFinding = false;
        if (way == mWay)
          mLights = lights;
      });
    });
  }

  /** The next light, or null if there is none nearby. */
  @Nullable
  private LightList.OnWay findNext()
  {
    for (LightList.OnWay light : mLights == null ? Collections.<LightList.OnWay>emptyList() : mLights)
    {
      if (light.mAlong > mAlong - PAST_M)
        return light.mAlong < mAlong + AHEAD_M ? light : null;
    }
    return null;
  }

  private void watch(@Nullable LightList.OnWay light)
  {
    if (light == null)
      mWatched = null;
    else if (mWatched == null || mWatched.mLight != light)
      mWatched = new Watched(light);
  }

  private void load(@NonNull Watched watched)
  {
    final long now = SystemClock.elapsedRealtime();
    if (watched.mIsLoading || now < watched.mNextAt)
      return;
    watched.mIsLoading = true;
    final LightSource.History history = watched.mHistory;
    final LightList.Light light = watched.mLight.mLight;
    sExecutor.execute(() -> {
      LightSource.History loaded = null;
      try
      {
        loaded = history == null ? LightSource.load(light) : history.with(LightSource.loadNew(light));
      }
      catch (IOException | JSONException | RuntimeException e)
      {
        Logger.w(TAG, "Could not look at a traffic light", e);
      }
      final LightSource.History result = loaded;
      UiThread.run(() -> {
        watched.mIsLoading = false;
        if (result != null)
          watched.mHistory = result;
        final boolean isClose = watched.mLight.mAlong - mAlong < CLOSE_M;
        watched.mNextAt = now + (result == null ? RETRY_MS : isClose ? CLOSE_INTERVAL_MS : INTERVAL_MS);
      });
    });
  }

  /** What to show about the next light, or null if nothing is known about it. */
  @Nullable
  Ahead getAhead()
  {
    mShownAt = SystemClock.elapsedRealtime();
    final Watched watched = mWatched;
    if (watched == null || watched.mHistory == null)
      return null;
    final LightForecast.Outlook outlook = watched.mHistory.toForecast().lookAhead(LightSource.now(), LOOK_AHEAD_S);
    if (outlook == null)
      return null;
    final double meters = Math.max(0, watched.mLight.mAlong - mAlong);
    double speed = 0;
    if (meters > THERE_M)
    {
      final double usual = Math.max(SLOWEST_USUAL, Math.min(FASTEST_USUAL, USUAL * HvvBikePace.get()));
      watched.mSpeed = LightAdvice.find(outlook, meters, usual, watched.mSpeed).mSpeed;
      speed = watched.mSpeed;
    }
    return new Ahead(meters, outlook.isGreen(), outlook.getChange(EARLIEST), outlook.getChange(LATEST), speed);
  }
}
