package app.organicmaps.hvv;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.location.LocationUtils;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.List;

/**
 * Follows a connection in the background, so that its alerts come with the screen off. It feeds the trip with
 * positions and the time, asks the source once a minute for the latest times of the ride the user is on and of the
 * next one, and keeps a notification with the next step and a button to stop.
 *
 * <p>Following ends on arrival, after a missed ride, from the notification, from the place page, and when the
 * connection is taken off the map.
 */
public class HvvTripService extends Service implements LocationListener, HvvConnections.Listener
{
  private static final String TAG = HvvTripService.class.getSimpleName();
  private static final String ACTION_STOP = "app.organicmaps.hvv.STOP_FOLLOWING";
  /** How often the trip is moved on when no position comes, as in a tunnel. */
  private static final long TICK_MS = 10_000;
  /** Positions come up to ten times a second while the map follows them; the trip takes one a second. */
  private static final long POSITION_INTERVAL_MS = 1_000;
  private static final long REFRESH_MS = 60_000;
  /** The CPU stays awake until a while after the connection should arrive, so that the timetable's alerts come. */
  private static final long WAKE_AFTER_END_MS = HvvTrip.GIVE_UP_MS + 10 * 60_000;
  private static final long MAX_WAKE_MS = 4 * 60 * 60_000L;

  // The followed connection, shared with the place page. Only used on the main thread.
  @Nullable
  private static HvvTrip sTrip;
  @Nullable
  private static GtiRoute sRoute;
  @Nullable
  private static TransitSource sSource;

  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = this::tick;
  /** The trip this service has set up its notification, exits and wake lock for. */
  @Nullable
  private HvvTrip mTrip;
  @Nullable
  private PowerManager.WakeLock mWakeLock;
  @Nullable
  private PendingIntent mContentIntent;
  @Nullable
  private PendingIntent mStopIntent;
  /** The words of the notification as last shown, so that it is only updated when they change. */
  @Nullable
  private String mShown;
  private long mLastPositionAt;
  private long mLastRefreshAt;
  private boolean mRefreshing;

  /** Whether this connection is the one followed. */
  public static boolean isFollowing(@Nullable GtiRoute route)
  {
    return route != null && route == sRoute;
  }

  /** Whether a connection is followed, which keeps the position updated in the background. */
  public static boolean isFollowing()
  {
    return sTrip != null;
  }

  @MainThread
  static void start(@NonNull Context context, @NonNull GtiRoute route, @NonNull HvvTrip trip,
                    @NonNull TransitSource source)
  {
    sTrip = trip;
    sRoute = route;
    sSource = source;
    HvvAlerts.createChannels(context);
    ContextCompat.startForegroundService(context, new Intent(context, HvvTripService.class));
    HvvConnections.notifyListeners();
  }

  @MainThread
  static void stop(@NonNull Context context)
  {
    clear();
    context.stopService(new Intent(context, HvvTripService.class));
  }

  private static void clear()
  {
    if (sTrip == null)
      return;
    sTrip = null;
    sRoute = null;
    sSource = null;
    HvvConnections.notifyListeners();
  }

  @Nullable
  @Override
  public IBinder onBind(Intent intent)
  {
    return null;
  }

  @Override
  public int onStartCommand(@Nullable Intent intent, int flags, int startId)
  {
    final MwmApplication app = MwmApplication.from(this);
    // Android may deliver a start again after the process died, when nothing is left to follow.
    if (!app.getOrganicMaps().arePlatformAndCoreInitialized() || sTrip == null
        || (intent != null && ACTION_STOP.equals(intent.getAction())))
    {
      clear();
      stopSelf();
      return START_NOT_STICKY;
    }
    if (!LocationUtils.checkLocationPermission(this))
    {
      Logger.w(TAG, "No location permission, can't follow a connection");
      clear();
      stopSelf();
      return START_NOT_STICKY;
    }

    final HvvTrip trip = sTrip;
    final long now = System.currentTimeMillis();
    final HvvTripText.Lines lines = HvvTripText.describe(this, trip, now);
    try
    {
      final int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0;
      ServiceCompat.startForeground(this, HvvAlerts.TRIP_NOTIFICATION_ID, buildNotification(lines), type);
    }
    catch (IllegalStateException | SecurityException e)
    {
      // Android 14 and later check the location permission here.
      Logger.e(TAG, "The system refused the location foreground service", e);
      clear();
      stopSelf();
      return START_NOT_STICKY;
    }

    if (trip != mTrip)
    {
      mTrip = trip;
      mShown = lines.mTitle + '\n' + lines.mText;
      mLastPositionAt = 0;
      mLastRefreshAt = 0;
      acquireWakeLock(trip, now);
      findExits(trip);
    }
    HvvConnections.addListener(this);
    app.getLocationHelper().addListener(this);
    // The position now has to keep coming in the background, as often as for the map.
    app.getLocationHelper().restartWithNewMode();
    tick();
    return START_NOT_STICKY;
  }

  @Override
  public void onDestroy()
  {
    mHandler.removeCallbacksAndMessages(null);
    HvvConnections.removeListener(this);
    releaseWakeLock();
    if (sTrip == mTrip)
      clear();
    mTrip = null;
    final MwmApplication app = MwmApplication.from(this);
    if (app.getOrganicMaps().arePlatformAndCoreInitialized())
    {
      app.getLocationHelper().removeListener(this);
      app.onNavigationOrRecordingStopped();
    }
    super.onDestroy();
  }

  @Override
  public void onLocationUpdated(@NonNull Location location)
  {
    final long now = System.currentTimeMillis();
    final HvvTrip trip = sTrip;
    if (trip == null || trip != mTrip || now - mLastPositionAt < POSITION_INTERVAL_MS)
      return;
    mLastPositionAt = now;
    // The first position can be one saved a while ago, so its age counts.
    long ageMs = 0;
    if (location.getElapsedRealtimeNanos() > 0)
      ageMs = Math.max(0, (SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos()) / 1_000_000);
    trip.onLocation(location.getLatitude(), location.getLongitude(),
                    location.hasAccuracy() ? location.getAccuracy() : Float.MAX_VALUE, now - ageMs);
    process(now);
  }

  @Override
  public void onConnectionsChanged()
  {
    // Following stops with the connection's drawing: a new search, another connection or none on the map.
    if (sRoute != null && HvvConnections.getSelectedRoute() != sRoute)
    {
      clear();
      stopSelf();
    }
  }

  private void tick()
  {
    mHandler.removeCallbacks(mTick);
    process(System.currentTimeMillis());
    if (sTrip != null && sTrip == mTrip)
      mHandler.postDelayed(mTick, TICK_MS);
  }

  /** Moves the trip on, gives the alerts that are due and updates the notification. */
  private void process(long now)
  {
    final HvvTrip trip = sTrip;
    if (trip == null || trip != mTrip)
      return;
    for (HvvTrip.Event event : trip.update(now))
    {
      final HvvTripText.Lines lines = HvvTripText.describe(this, trip, event);
      HvvAlerts.post(this, event.mAlert, lines.mTitle, lines.mText, getContentIntent());
    }
    if (trip.isEnded())
    {
      clear();
      stopSelf();
      return;
    }
    updateNotification(HvvTripText.describe(this, trip, now));
    refreshIfDue(trip, now);
  }

  private void updateNotification(@NonNull HvvTripText.Lines lines)
  {
    final String shown = lines.mTitle + '\n' + lines.mText;
    if (shown.equals(mShown) || !HvvAlerts.canPost(this))
      return;
    mShown = shown;
    NotificationManagerCompat.from(this).notify(HvvAlerts.TRIP_NOTIFICATION_ID, buildNotification(lines));
  }

  @NonNull
  private Notification buildNotification(@NonNull HvvTripText.Lines lines)
  {
    final int newline = lines.mText.indexOf('\n');
    return new NotificationCompat.Builder(this, HvvAlerts.TRIP_CHANNEL)
        .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setSmallIcon(app.organicmaps.branding.R.drawable.ic_splash)
        .setColor(ContextCompat.getColor(this, R.color.notification))
        .setContentTitle(lines.mTitle)
        .setContentText(newline < 0 ? lines.mText : lines.mText.substring(0, newline))
        .setStyle(new NotificationCompat.BigTextStyle().bigText(lines.mText))
        .setContentIntent(getContentIntent())
        .addAction(0, getString(R.string.hvv_follow_stop), getStopIntent())
        .build();
  }

  /** Asks the source for the latest times of the ride the user is on or heading for, and of the one after it. */
  private void refreshIfDue(@NonNull HvvTrip trip, long now)
  {
    final TransitSource source = sSource;
    if (source == null || mRefreshing || now - mLastRefreshAt < REFRESH_MS)
      return;
    final List<Integer> indices = new ArrayList<>();
    final List<GtiLeg> rides = new ArrayList<>();
    for (int k = trip.getCurrentRide(); k < Math.min(trip.getCurrentRide() + 2, trip.getRideCount()); k++)
    {
      indices.add(trip.legIndexOf(k));
      rides.add(trip.rideLeg(k));
    }
    if (rides.isEmpty())
      return;
    mLastRefreshAt = now;
    mRefreshing = true;
    HvvDepartures.execute(() -> {
      final List<GtiLeg> fresh = new ArrayList<>();
      for (GtiLeg ride : rides)
      {
        GtiLeg live = null;
        try
        {
          live = source.refreshRide(ride);
        }
        catch (GtiException e)
        {
          Logger.w(TAG, "Could not refresh a ride: " + e.getMessage());
        }
        fresh.add(live);
      }
      UiThread.run(() -> {
        mRefreshing = false;
        if (sTrip != trip || trip != mTrip)
          return;
        for (int i = 0; i < fresh.size(); i++)
        {
          if (fresh.get(i) != null)
            trip.setLeg(indices.get(i), fresh.get(i));
        }
        process(System.currentTimeMillis());
      });
    });
  }

  /** Looks up in the map which exit each walk after a ride leaves its station by. */
  private void findExits(@NonNull HvvTrip trip)
  {
    final List<Integer> walkIndices = new ArrayList<>();
    final List<GtiLeg[]> walks = new ArrayList<>();
    for (int k = 0; k < trip.getRideCount(); k++)
    {
      final GtiLeg walk = trip.walkAfter(k);
      if (walk == null)
        continue;
      walkIndices.add(trip.walkIndexAfter(k));
      walks.add(new GtiLeg[] {trip.rideLeg(k), walk, k + 1 < trip.getRideCount() ? trip.rideLeg(k + 1) : null});
    }
    if (walks.isEmpty())
      return;
    HvvDepartures.execute(() -> {
      final List<String> exits = new ArrayList<>();
      for (GtiLeg[] walk : walks)
        exits.add(findExit(walk[0], walk[1], walk[2]));
      UiThread.run(() -> {
        if (sTrip != trip || trip != mTrip)
          return;
        for (int i = 0; i < exits.size(); i++)
          trip.setExit(walkIndices.get(i), exits.get(i));
        process(System.currentTimeMillis());
      });
    });
  }

  @Nullable
  private static String findExit(@NonNull GtiLeg ride, @NonNull GtiLeg walk, @Nullable GtiLeg nextRide)
  {
    // The entrances around the stop where the ride ends.
    final double[] path = ride.getPath().length >= 2 ? ride.getPath() : walk.getPath();
    if (path.length < 2)
      return null;
    final boolean fromRide = path == ride.getPath();
    final double lat = fromRide ? path[path.length - 2] : path[0];
    final double lon = fromRide ? path[path.length - 1] : path[1];
    final String[] fields = HvvRouteLayer.nativeGetStationEntrances(lat, lon, HvvExits.SEARCH_RADIUS_M);
    return HvvExits.pick(HvvExits.parse(fields), ride, walk, nextRide);
  }

  private void acquireWakeLock(@NonNull HvvTrip trip, long now)
  {
    releaseWakeLock();
    final PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
    if (power == null)
      return;
    final long end = trip.getEndMillis();
    final long timeout = end == GtiLeg.UNKNOWN_TIME ? MAX_WAKE_MS
                                                   : Math.max(WAKE_AFTER_END_MS, Math.min(MAX_WAKE_MS,
                                                                                          end - now + WAKE_AFTER_END_MS));
    mWakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OrganicMaps:HvvTrip");
    mWakeLock.setReferenceCounted(false);
    mWakeLock.acquire(timeout);
  }

  private void releaseWakeLock()
  {
    if (mWakeLock != null && mWakeLock.isHeld())
      mWakeLock.release();
    mWakeLock = null;
  }

  @NonNull
  private PendingIntent getContentIntent()
  {
    if (mContentIntent == null)
    {
      final int flags = PendingIntent.FLAG_UPDATE_CURRENT
                      | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
      mContentIntent = PendingIntent.getActivity(this, 0, new Intent(this, MwmActivity.class), flags);
    }
    return mContentIntent;
  }

  @NonNull
  private PendingIntent getStopIntent()
  {
    if (mStopIntent == null)
    {
      final int flags = PendingIntent.FLAG_UPDATE_CURRENT
                      | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_STOP);
      mStopIntent = PendingIntent.getService(this, 1, intent, flags);
    }
    return mStopIntent;
  }
}
