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
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.hvv.HvvWalks;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Looks after navigation on foot as {@link HvvTripService} does after the walks of a connection. Whoever leaves the way
 * gets another one at once, and so does whoever says that they don't get through. These walks teach {@link HvvPace} how
 * fast the user walks, too.
 */
@MainThread
public final class WalkNavigation implements LocationListener
{
  private static final String TAG = WalkNavigation.class.getSimpleName();
  private static final long POSITION_INTERVAL_MS = 1_000;
  /** What blocks the way matters for this far at most. The rest of a long walk follows from that. */
  private static final double AHEAD_M = 1_500;

  private static final Executor sExecutor = Executors.newSingleThreadExecutor();
  @Nullable
  private static WalkNavigation sInstance;

  @NonNull
  private final Context mContext;
  @NonNull
  private final LocationHelper mLocationHelper;
  private final HvvDetour mDetour = new HvvDetour();
  /** The way that navigation leads along. As long as it stays the same, so does the array. */
  @Nullable
  private double[] mWay;
  private long mLastPositionAt;
  private boolean mIsSearching;

  private WalkNavigation(@NonNull MwmApplication app)
  {
    mContext = app;
    mLocationHelper = app.getLocationHelper();
  }

  /** Looks after navigation from now on. Call once when the app starts. */
  public static void install(@NonNull MwmApplication app)
  {
    sInstance = new WalkNavigation(app);
    RoutingController.get().addNavigationStateListener(sInstance::onNavigationStateChanged);
    NavigationService.setWayBlockedAction(app.getString(R.string.hvv_way_blocked), () -> goAround(app));
  }

  /** Whether navigation leads along a way that can be left for another one. */
  public static boolean isWalking()
  {
    final RoutingController controller = RoutingController.get();
    return controller.isNavigating() && !controller.isFollowingTrack() && Router.get() == Router.Pedestrian;
  }

  /** The user doesn't get through ahead, and wants to walk another way. */
  public static void goAround(@NonNull Context context)
  {
    final WalkNavigation self = sInstance;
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
    self.search(self.mDetour.onBlocked(way, 0, lat, lon, HvvBlocked.isNear(context, lat, lon)), way, true);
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
    if (HvvTripService.isFollowing())
      return;
    HvvPace.onWalkEnded(mContext);
    HvvWalks.nativeSetPace(HvvPace.get());
  }

  @Override
  public void onLocationUpdated(@NonNull Location location)
  {
    final long now = System.currentTimeMillis();
    if (now - mLastPositionAt < POSITION_INTERVAL_MS || !isWalking())
      return;
    mLastPositionAt = now;
    final double[] way = getWay();
    if (way == null)
      return;
    final float accuracy = location.hasAccuracy() ? location.getAccuracy() : Float.MAX_VALUE;
    // The first position can be one saved a while ago, so its age counts.
    final long ageMs =
        Math.max(0, (SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos()) / 1_000_000);
    if (!HvvTripService.isFollowing())
      HvvPace.onWalking(location.getLatitude(), location.getLongitude(), accuracy, now - ageMs);
    HvvBlocked.onPosition(mContext, location);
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
    final double[] way = isWalking() ? HvvWalks.nativeGetFollowedWay() : null;
    if (!Arrays.equals(way, mWay))
      mWay = way == null || way.length < 4 ? null : way;
    return mWay;
  }

  /** @param isAsked whether the user has asked for it, and is told if there is no other way. */
  private void search(@NonNull HvvDetour.Search search, @NonNull double[] way, boolean isAsked)
  {
    mIsSearching = true;
    final double[] goal = new HvvGeo.Path(way).pointAt(search.mReached + AHEAD_M);
    final double[] to = {goal[0], goal[1], 0};
    final HvvDetour.Finder finder = (lat, lon, closed) -> HvvWalks.nativeFind(new double[] {lat, lon, 0}, to, closed);
    sExecutor.execute(() -> {
      HvvDetour.Way found = null;
      try
      {
        found = HvvDetour.find(search, finder);
      }
      catch (RuntimeException e)
      {
        Logger.e(TAG, "Could not find another way to walk", e);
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
        HvvBlocked.remember(mContext, search.getClosed(), isAsked);
        if (isAsked)
          Toast.makeText(mContext, R.string.hvv_blocked_remembered, Toast.LENGTH_LONG).show();
        HvvWalks.nativeLeaveFollowedWay(search.mLat, search.mLon, other.mClosed, mDetour.getClosed());
      });
    });
  }
}
