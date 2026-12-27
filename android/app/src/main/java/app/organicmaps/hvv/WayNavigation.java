package app.organicmaps.hvv;

import android.content.Context;
import android.location.Location;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.routing.NavigationService;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.hvv.HvvBikes;
import app.organicmaps.sdk.hvv.HvvWalks;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Looks after navigation on foot and by bicycle, as {@link HvvTripService} does after the walks of a connection.
 * Whoever leaves the way gets another one at once, and so does whoever says that they don't get through. The app also
 * learns from these ways how fast the user is.
 */
@MainThread
public final class WayNavigation implements LocationListener
{
  private static final String TAG = WayNavigation.class.getSimpleName();
  private static final long POSITION_INTERVAL_MS = 1_000;
  /** What blocks the way matters for this far at most. The rest of a long way follows from that. */
  private static final double AHEAD_ON_FOOT_M = 1_500;
  private static final double AHEAD_BY_BIKE_M = 4_000;

  private static final Executor sExecutor = Executors.newSingleThreadExecutor();
  @Nullable
  private static WayNavigation sInstance;

  @NonNull
  private final Context mContext;
  @NonNull
  private final LocationHelper mLocationHelper;
  @NonNull
  private HvvMeans mMeans = HvvMeans.ON_FOOT;
  @NonNull
  private HvvDetour mDetour = new HvvDetour(mMeans);
  /** The way that navigation leads along. As long as it stays the same, so does the array. */
  @Nullable
  private double[] mWay;
  @NonNull
  private final LightGuide mLights;
  private long mLastPositionAt;
  private boolean mIsSearching;

  private WayNavigation(@NonNull MwmApplication app)
  {
    mContext = app;
    mLocationHelper = app.getLocationHelper();
    mLights = new LightGuide(app);
  }

  /** Looks after navigation from now on. Call once when the app starts. */
  public static void install(@NonNull MwmApplication app)
  {
    sInstance = new WayNavigation(app);
    RoutingController.get().addNavigationStateListener(sInstance::onNavigationStateChanged);
    NavigationService.setWayBlockedAction(app.getString(R.string.hvv_way_blocked), () -> goAround(app));
  }

  /** Whether navigation leads along a way that can be left for another one. */
  public static boolean canGoAround()
  {
    return getMeans() != null;
  }

  /** What is known about the next traffic light for somebody on a bicycle, or null. */
  @Nullable
  static LightGuide.Ahead getLightAhead()
  {
    return sInstance != null && getMeans() == HvvMeans.BY_BIKE ? sInstance.mLights.getAhead() : null;
  }

  /** How navigation leads the user along such a way, or null if it doesn't. */
  @Nullable
  private static HvvMeans getMeans()
  {
    final RoutingController controller = RoutingController.get();
    if (!controller.isNavigating() || controller.isFollowingTrack())
      return null;
    final Router router = Router.get();
    if (router == Router.Bicycle)
      return HvvMeans.BY_BIKE;
    return router == Router.Pedestrian ? HvvMeans.ON_FOOT : null;
  }

  /** The user doesn't get through ahead, and wants to go another way. */
  public static void goAround(@NonNull Context context)
  {
    final WayNavigation self = sInstance;
    if (self == null || self.mIsSearching)
      return;
    final double[] way = self.getWay();
    final Location location = self.mLocationHelper.getSavedLocation();
    if (way == null || location == null)
    {
      Toast.makeText(context, R.string.hvv_way_none, Toast.LENGTH_LONG).show();
      return;
    }
    final double lat = location.getLatitude();
    final double lon = location.getLongitude();
    self.search(self.mDetour.onBlocked(way, 0, lat, lon, HvvBlocked.isNear(context, lat, lon, self.mMeans)), way, true);
  }

  private void onNavigationStateChanged(boolean isNavigating)
  {
    if (isNavigating)
    {
      HvvPace.load(mContext);
      mLocationHelper.addListener(this);
      return;
    }
    mLocationHelper.removeListener(this);
    mWay = null;
    mDetour.reset();
    mLights.reset();
    HvvBikePace.onRideEnded(mContext);
    if (HvvTripService.isFollowing())
      return;
    HvvPace.onWalkEnded(mContext);
    HvvWalks.nativeSetPace(HvvPace.get());
  }

  @Override
  public void onLocationUpdated(@NonNull Location location)
  {
    final long now = System.currentTimeMillis();
    if (now - mLastPositionAt < POSITION_INTERVAL_MS || !canGoAround())
      return;
    mLastPositionAt = now;
    try
    {
      takePosition(location, now);
    }
    catch (RuntimeException e)
    {
      // Navigation goes on without this, so it must not take the app down.
      Logger.e(TAG, "Could not take a position", e);
    }
  }

  private void takePosition(@NonNull Location location, long now)
  {
    final double[] way = getWay();
    if (way == null)
      return;
    final float accuracy = location.hasAccuracy() ? location.getAccuracy() : Float.MAX_VALUE;
    // The first position can be one saved a while ago, so its age counts.
    final long ageMs =
        Math.max(0, (SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos()) / 1_000_000);
    if (mMeans == HvvMeans.BY_BIKE)
    {
      final RoutingInfo info = Framework.nativeGetRouteFollowingInfo();
      if (info != null)
        HvvBikePace.onRiding(info.totalTimeInSeconds, now);
      mLights.onPosition(way, location);
    }
    else if (!HvvTripService.isFollowing())
      HvvPace.onWalking(location.getLatitude(), location.getLongitude(), accuracy, now - ageMs, false);
    HvvBlocked.onPosition(mContext, location, mMeans);
    if (mIsSearching)
      return;
    final HvvDetour.Search search = mDetour.onPosition(way, 0, new HvvGeo.Path(way).length(), location.getLatitude(),
                                                       location.getLongitude(), accuracy, now);
    if (search != null)
      search(search, way, false);
  }

  @Nullable
  private double[] getWay()
  {
    final HvvMeans means = getMeans();
    final double[] way = means == null ? null : HvvWalks.nativeGetFollowedWay();
    if (means != null && means != mMeans)
    {
      mMeans = means;
      mDetour = new HvvDetour(means);
    }
    if (!Arrays.equals(way, mWay))
    {
      mWay = way == null || way.length < 4 ? null : way;
      HvvBikePace.onOtherWay();
    }
    return mWay;
  }

  /** @param isAsked whether the user has asked for it, and is told if there is no other way. */
  private void search(@NonNull HvvDetour.Search search, @NonNull double[] way, boolean isAsked)
  {
    mIsSearching = true;
    final HvvMeans means = mMeans;
    final double ahead = means == HvvMeans.BY_BIKE ? AHEAD_BY_BIKE_M : AHEAD_ON_FOOT_M;
    final HvvDetour.Finder finder = finderTo(new HvvGeo.Path(way).pointAt(search.mReached + ahead), means);
    sExecutor.execute(() -> {
      HvvDetour.Way found = null;
      try
      {
        found = HvvDetour.find(search, finder);
      }
      catch (RuntimeException e)
      {
        Logger.e(TAG, "Could not find another way", e);
      }
      final HvvDetour.Way other = found;
      UiThread.run(() -> {
        mIsSearching = false;
        if (other == null && isAsked)
          Toast.makeText(mContext, R.string.hvv_way_none, Toast.LENGTH_LONG).show();
        // Navigation can have ended or found another way by itself.
        if (other == null || getWay() != way)
          return;
        mDetour.onFound(search);
        HvvBlocked.remember(mContext, search.getClosed(), means, isAsked);
        if (isAsked)
          Toast.makeText(mContext, R.string.hvv_blocked_remembered, Toast.LENGTH_LONG).show();
        HvvWalks.nativeLeaveFollowedWay(search.mLat, search.mLon, other.mClosed, mDetour.getClosed());
      });
    });
  }

  @NonNull
  private static HvvDetour.Finder finderTo(@NonNull double[] goal, @NonNull HvvMeans means)
  {
    if (means == HvvMeans.ON_FOOT)
    {
      final double[] to = {goal[0], goal[1], 0};
      return (lat, lon, closed) -> HvvWalks.nativeFind(new double[] {lat, lon, 0}, to, closed);
    }
    return (lat, lon, closed) ->
    {
      final double[] found = HvvBikes.nativeFind(lat, lon, goal[0], goal[1], closed);
      // The time that it takes comes first.
      return found == null ? null : Arrays.copyOfRange(found, 1, found.length);
    };
  }
}
