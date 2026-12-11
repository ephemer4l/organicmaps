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
import app.organicmaps.sdk.Map;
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
 * next one, and keeps a notification with the next step and a button to stop. Route planning may show other
 * connections meanwhile, and the followed one stays on the map.
 *
 * <p>A missed ride, a cancelled one, one that the user won't get to in time, or a change that the live times have
 * broken sends it looking for another connection, and it then follows that one instead. On a ride the search starts
 * at the ride's next stop, so the new connection may keep the user on board or get them off there. Elsewhere it
 * starts where the user is.
 *
 * <p>Following ends on arrival, after a missed ride with no other connection, and from the notification or the guide.
 * It is kept in a file, so that it goes on when the app is opened again after Android ended its process.
 */
public class HvvTripService extends Service implements LocationListener
{
  /** Hears when following starts, ends, or moves on to another step. */
  public interface Listener
  {
    void onFollowingChanged();
  }

  private static final String TAG = HvvTripService.class.getSimpleName();
  private static final String ACTION_STOP = "app.organicmaps.hvv.STOP_FOLLOWING";
  /** Puts the notification back after the user swiped it away. Android 14 allows that. */
  private static final String ACTION_SHOW = "app.organicmaps.hvv.SHOW_FOLLOWING";
  /** How often the trip is moved on when no position comes, as in a tunnel. */
  private static final long TICK_MS = 10_000;
  private static final long MIN_TICK_MS = 200;
  /** Positions come up to ten times a second while the map follows them; the trip takes one a second. */
  private static final long POSITION_INTERVAL_MS = 1_000;
  private static final long REFRESH_MS = 60_000;
  /** The CPU stays awake until a while after the connection should arrive, so that the timetable's alerts come. */
  private static final long WAKE_AFTER_END_MS = HvvTrip.GIVE_UP_MS + 10 * 60_000;
  /** Long enough for a train across the country. */
  private static final long MAX_WAKE_MS = 12 * 60 * 60_000L;
  /** Another connection is searched at most this often, and this many times while following. */
  private static final long REROUTE_INTERVAL_MS = 2 * 60_000;
  private static final int MAX_REROUTES = 4;

  // The followed connection, where it goes, and the source that can tell its latest times or null if none can.
  // Only used on the main thread.
  @Nullable
  private static HvvTrip sTrip;
  @Nullable
  private static TransitSource.Destination sDestination;
  @Nullable
  private static TransitSource sSource;
  private static final List<Listener> sListeners = new ArrayList<>();
  /** Whether the service is running and has got to the foreground. Only then is stopping it safe. */
  private static boolean sInForeground;

  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = this::tick;
  /** The trip this service has set up its exits and wake lock for. */
  @Nullable
  private HvvTrip mTrip;
  @Nullable
  private PowerManager.WakeLock mWakeLock;
  @Nullable
  private PendingIntent mContentIntent;
  @Nullable
  private PendingIntent mStopIntent;
  @Nullable
  private PendingIntent mShowIntent;
  /** The notification as last shown, so that it is only updated when it changes. */
  @Nullable
  private String mShown;
  private boolean mListening;
  private long mLastPositionAt;
  private long mLastRefreshAt;
  private boolean mRefreshing;
  private boolean mRerouting;
  private int mReroutes;
  private long mLastRerouteAt;

  /** Whether a connection is followed, which keeps the position updated in the background. */
  public static boolean isFollowing()
  {
    return sTrip != null;
  }

  /** The followed connection, or null. */
  @Nullable
  static HvvTrip getTrip()
  {
    return sTrip;
  }

  @MainThread
  public static void addListener(@NonNull Listener listener)
  {
    if (!sListeners.contains(listener))
      sListeners.add(listener);
  }

  @MainThread
  public static void removeListener(@NonNull Listener listener)
  {
    sListeners.remove(listener);
  }

  @MainThread
  private static void notifyListeners()
  {
    for (Listener listener : new ArrayList<>(sListeners))
      listener.onFollowingChanged();
  }

  /**
   * Starts following a connection in place of any followed before.
   *
   * @param source the source of the connection to ask for the latest times, or null if none can tell them.
   * @param madeUp whether the connection is made up like the mock's. Positions don't count for those.
   * @return false if following can't start. It can't without the location permission.
   */
  @MainThread
  static boolean start(@NonNull Context context, @NonNull GtiRoute route,
                       @NonNull TransitSource.Destination destination, @Nullable TransitSource source,
                       boolean madeUp)
  {
    // Android only lets a foreground service for the location start with the permission for it.
    if (!LocationUtils.checkLocationPermission(context))
    {
      Logger.w(TAG, "No location permission, can't follow a connection");
      return false;
    }
    sTrip = new HvvTrip(route, destination.mLat, destination.mLon, destination.mName, System.currentTimeMillis(),
                        !madeUp);
    sDestination = destination;
    sSource = source;
    drawFollowed(route);
    HvvTripStore.save(context, route, destination, source == null ? "" : source.getId(), madeUp);
    HvvAlerts.createChannels(context);
    try
    {
      ContextCompat.startForegroundService(context, new Intent(context, HvvTripService.class));
    }
    catch (RuntimeException e)
    {
      // Android refuses foreground services to apps in the background. A late start after the app was left gets this.
      Logger.e(TAG, "Could not start following", e);
      forget(context, true);
      return false;
    }
    notifyListeners();
    return true;
  }

  /** Follows the connection again that was followed when the app's process ended. One that is over is dropped. */
  @MainThread
  public static void resume(@NonNull Context context)
  {
    if (sTrip != null)
      return;
    final HvvTripStore.Saved saved = HvvTripStore.load(context);
    if (saved == null)
      return;
    final long end = saved.mRoute.getEndMillis();
    if (end != GtiLeg.UNKNOWN_TIME && System.currentTimeMillis() > end + HvvTrip.GIVE_UP_MS)
    {
      HvvTripStore.delete(context);
      return;
    }
    // Only the source that found the connection can tell the latest times of its rides. GTI is gone without a login.
    final TransitSource source = TransitSource.byId(context, saved.mSourceId);
    final boolean same = source != null && source.isMadeUp() == saved.mMadeUp;
    if (!start(context, saved.mRoute, saved.mDestination, same ? source : null, saved.mMadeUp))
      HvvTripStore.delete(context);
  }

  /** Stops following. */
  @MainThread
  public static void stop(@NonNull Context context)
  {
    forget(context, true);
    // A service still on its way to the foreground stops by itself once it gets there and finds nothing to follow.
    if (sInForeground)
      context.stopService(new Intent(context, HvvTripService.class));
  }

  /** Moves the map so that it shows the whole of the followed connection. */
  @MainThread
  static void showOnMap()
  {
    if (sTrip != null && Map.isEngineCreated())
      HvvRouteLayer.nativeShowOnMap(HvvRouteLayer.FOLLOWED);
  }

  /**
   * Forgets the followed connection and takes it off the map.
   *
   * @param forever whether to delete the file too. Without that, following goes on the next time the app is opened.
   */
  @MainThread
  private static void forget(@NonNull Context context, boolean forever)
  {
    if (forever)
      HvvTripStore.delete(context);
    if (sTrip == null)
      return;
    sTrip = null;
    sDestination = null;
    sSource = null;
    if (Map.isEngineCreated())
      HvvRouteLayer.nativeClear(HvvRouteLayer.FOLLOWED);
    notifyListeners();
  }

  @MainThread
  private static void drawFollowed(@NonNull GtiRoute route)
  {
    if (!Map.isEngineCreated())
      return;
    final HvvConnections.Drawing drawing = new HvvConnections.Drawing(route);
    HvvRouteLayer.nativeShow(HvvRouteLayer.FOLLOWED, drawing.mLatLons, drawing.mSizes, drawing.mColors,
                             drawing.mFromNames, drawing.mToNames, false);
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
    // Android ends the app if a service started for the foreground doesn't get there in time, so this comes first
    // whatever happens next. A service there already only shows its notification again.
    final boolean wasInForeground = sInForeground;
    final boolean inForeground = enterForeground();
    sInForeground |= inForeground;
    final String action = intent == null ? null : intent.getAction();
    final MwmApplication app = MwmApplication.from(this);
    // After the process died, Android may also deliver a start again with nothing left to follow.
    if (!(inForeground || wasInForeground) || ACTION_STOP.equals(action) || sTrip == null
        || !app.getOrganicMaps().arePlatformAndCoreInitialized() || !LocationUtils.checkLocationPermission(this))
    {
      forget(this, true);
      quit();
      return START_NOT_STICKY;
    }

    if (ACTION_SHOW.equals(action))
      mShown = null;
    try
    {
      if (sTrip != mTrip)
        setUp(sTrip);
      if (!mListening)
      {
        mListening = true;
        app.getLocationHelper().addListener(this);
        // The position has to keep coming in the background now.
        app.getLocationHelper().restartWithNewMode();
      }
      tick();
    }
    catch (RuntimeException e)
    {
      Logger.e(TAG, "Could not follow the connection", e);
    }
    return START_NOT_STICKY;
  }

  @Override
  public void onDestroy()
  {
    mHandler.removeCallbacksAndMessages(null);
    releaseWakeLock();
    sInForeground = false;
    // Ended by Android rather than by the user: the file keeps the connection for when the app is opened again.
    if (sTrip != null && sTrip == mTrip)
      forget(this, false);
    mTrip = null;
    final MwmApplication app = MwmApplication.from(this);
    if (mListening && app.getOrganicMaps().arePlatformAndCoreInitialized())
    {
      app.getLocationHelper().removeListener(this);
      app.onNavigationOrRecordingStopped();
    }
    mListening = false;
    super.onDestroy();
  }

  /** Shows the notification as the foreground service's own. */
  private boolean enterForeground()
  {
    try
    {
      final int type =
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0;
      final long now = System.currentTimeMillis();
      ServiceCompat.startForeground(this, HvvAlerts.TRIP_NOTIFICATION_ID,
                                    buildNotification(currentLines(now), nextEventMillis(now)), type);
      return true;
    }
    catch (RuntimeException e)
    {
      // Android 14 and later check the location permission here.
      Logger.e(TAG, "The system refused the location foreground service", e);
      return false;
    }
  }

  private void quit()
  {
    mHandler.removeCallbacksAndMessages(null);
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  /** Gets the service ready for a newly followed connection. */
  private void setUp(@NonNull HvvTrip trip)
  {
    mTrip = trip;
    mShown = null;
    mLastPositionAt = 0;
    mLastRefreshAt = 0;
    acquireWakeLock(trip, System.currentTimeMillis());
    findExits(trip);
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

  private void tick()
  {
    mHandler.removeCallbacks(mTick);
    process(System.currentTimeMillis());
    final HvvTrip trip = sTrip;
    if (trip == null || trip != mTrip)
      return;
    // The app's own routing takes every route off the map when it closes or replaces its route.
    if (Map.isEngineCreated())
      HvvRouteLayer.nativeRestore();
    // The next tick comes no later than the next moment of the timetable, so that its alert comes on time.
    final long now = System.currentTimeMillis();
    final long next = trip.getNextAlertMillis(now);
    final long delay = next == GtiLeg.UNKNOWN_TIME ? TICK_MS : Math.max(MIN_TICK_MS, Math.min(TICK_MS, next - now));
    mHandler.postDelayed(mTick, delay);
  }

  /** Moves the trip on, gives the alerts that are due and updates the notification. */
  private void process(long now)
  {
    final HvvTrip trip = sTrip;
    if (trip == null || trip != mTrip)
      return;
    try
    {
      for (HvvTrip.Event event : trip.update(now))
        onEvent(trip, event, now);
      // Following a missed ride waits for the search for another connection.
      if (trip.isEnded() && !mRerouting)
      {
        forget(this, true);
        quit();
        return;
      }
      updateNotification(now);
      if (!trip.isEnded())
        refreshIfDue(trip, now);
    }
    catch (RuntimeException e)
    {
      Logger.e(TAG, "Could not move the followed connection on", e);
    }
  }

  private void onEvent(@NonNull HvvTrip trip, @NonNull HvvTrip.Event event, long now)
  {
    final HvvTripText.Lines lines = HvvTripText.describe(this, trip, event, now);
    final boolean searching = event.mAlert == HvvTrip.Alert.PROBLEM && isReroutable(event.mProblem)
                           && startReroute(trip, event, lines, now);
    // While another connection is searched, the alert waits to come with it.
    if (!searching)
      HvvAlerts.post(this, event.mAlert, lines.mTitle, lines.mText, getContentIntent());
  }

  private static boolean isReroutable(@NonNull HvvTrip.Problem problem)
  {
    return problem == HvvTrip.Problem.MISSED || problem == HvvTrip.Problem.TOO_LATE
        || problem == HvvTrip.Problem.CANCELLED || problem == HvvTrip.Problem.CHANGE_AT_RISK;
  }

  /**
   * Searches the next connections to the destination. When the problem lies after the ride the user is on, the
   * search starts at that ride's next stop at the time the vehicle gets there. Otherwise it starts where the user is.
   *
   * @return whether a search started.
   */
  private boolean startReroute(@NonNull HvvTrip trip, @NonNull HvvTrip.Event event,
                               @NonNull HvvTripText.Lines problem, long now)
  {
    final TransitSource.Destination destination = sDestination;
    if (mRerouting || destination == null || mReroutes >= MAX_REROUTES
        || (mReroutes > 0 && now - mLastRerouteAt < REROUTE_INTERVAL_MS))
      return false;
    final HvvReplan.Board board = event.mRide > trip.getCurrentRide() ? trip.findBoard(now) : null;
    final double[] position = trip.getSearchPosition(now);
    if (board == null && position == null)
      return false;
    final TransitSource.Start start = board != null ? TransitSource.Start.atStop(board.mPlace)
                                                    : TransitSource.Start.atPoint(position[0], position[1]);
    // The connection keeps asking the source that found it. A trip resumed without its source picks one.
    final TransitSource source = sSource != null
                                   ? sSource
                                   : TransitSource.forTrip(this, start.mLat, start.mLon, destination.mLat,
                                                           destination.mLon);
    if (source.isMadeUp())
      return false;
    final TransitSource.Options options =
        new TransitSource.Options(board != null ? board.mArrivalMillis : 0, false, HvvConnections.isRegionalOnly(this));
    mRerouting = true;
    mReroutes++;
    mLastRerouteAt = now;
    HvvDepartures.execute(() -> {
      final HvvConnections.Found found = HvvConnections.find(source, start, destination, options);
      if (found.mError != null)
        Logger.w(TAG, "Found no other connection: " + found.mError.getMessage());
      UiThread.run(() -> onRerouted(trip, problem, board, found, destination));
    });
    return true;
  }

  private void onRerouted(@NonNull HvvTrip trip, @NonNull HvvTripText.Lines problem,
                          @Nullable HvvReplan.Board board, @NonNull HvvConnections.Found found,
                          @NonNull TransitSource.Destination destination)
  {
    mRerouting = false;
    // Stopped meanwhile, or another connection is followed now.
    if (sTrip != trip || trip != mTrip)
      return;
    final long now = System.currentTimeMillis();
    GtiRoute next = null;
    boolean stayOn = false;
    if (found.mRoutes != null && board != null && board.mRide < trip.getRideCount())
    {
      final HvvReplan.Choice choice =
          HvvReplan.pick(trip.rideLeg(board.mRide), board, found.mRoutes, trip.getRidesLeft());
      if (choice != null)
      {
        next = choice.mRoute;
        stayOn = choice.mStayOn;
      }
    }
    else if (found.mRoutes != null)
      next = HvvReplan.pickFromHere(found.mRoutes, trip.getRidesLeft(), now);
    if (next == null)
    {
      HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, problem.mTitle, problem.mText, getContentIntent());
      process(now);
      return;
    }

    final TransitSource source = found.mSource;
    final long plannedEnd = trip.getEndMillis();
    final HvvTrip nextTrip =
        new HvvTrip(next, destination.mLat, destination.mLon, destination.mName, now, !source.isMadeUp());
    nextTrip.copyPositionFrom(trip);
    // This gets the user on board the ride they are on already, so that the alert below tells the right step.
    final List<HvvTrip.Event> first = nextTrip.update(now);
    sTrip = nextTrip;
    sSource = source;
    drawFollowed(next);
    HvvTripStore.save(this, next, destination, source.getId(), source.isMadeUp());
    setUp(nextTrip);
    final HvvTripText.Lines lines = HvvTripText.replanned(this, problem, nextTrip, stayOn, plannedEnd, now);
    HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, lines.mTitle, lines.mText, getContentIntent());
    // The alert above tells the first step already, and an alert to get off would only repeat it.
    for (HvvTrip.Event event : first)
    {
      if (event.mAlert != HvvTrip.Alert.GET_OFF && event.mAlert != HvvTrip.Alert.LEAVE)
        onEvent(nextTrip, event, now);
    }
    notifyListeners();
    process(now);
  }

  @NonNull
  private HvvTripText.Lines currentLines(long now)
  {
    final HvvTrip trip = sTrip;
    if (trip != null)
    {
      try
      {
        return HvvTripText.describe(this, trip, now);
      }
      catch (RuntimeException e)
      {
        Logger.e(TAG, "Could not describe the followed connection", e);
      }
    }
    return new HvvTripText.Lines(getString(R.string.hvv_follow_channel), "");
  }

  private static long nextEventMillis(long now)
  {
    final HvvTrip trip = sTrip;
    return trip == null ? GtiLeg.UNKNOWN_TIME : trip.getNextEventMillis(now);
  }

  private void updateNotification(long now)
  {
    final HvvTripText.Lines lines = currentLines(now);
    long when = nextEventMillis(now);
    if (when != GtiLeg.UNKNOWN_TIME && when <= now)
      when = GtiLeg.UNKNOWN_TIME;
    final String shown = lines.mTitle + '\n' + lines.mText + '\n' + when;
    if (shown.equals(mShown))
      return;
    mShown = shown;
    if (HvvAlerts.canPost(this))
      NotificationManagerCompat.from(this).notify(HvvAlerts.TRIP_NOTIFICATION_ID, buildNotification(lines, when));
    // The button on the map and the guide show the same step.
    notifyListeners();
  }

  /**
   * The notification that stays: the step, what comes next, a countdown to the next moment and a button to stop. It
   * comes back when it is swiped away.
   */
  @NonNull
  private Notification buildNotification(@NonNull HvvTripText.Lines lines, long when)
  {
    final int newline = lines.mText.indexOf('\n');
    final NotificationCompat.Builder builder =
        new NotificationCompat.Builder(this, HvvAlerts.TRIP_CHANNEL)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setSmallIcon(app.organicmaps.branding.R.drawable.ic_splash)
            .setColor(ContextCompat.getColor(this, R.color.notification))
            .setContentTitle(lines.mTitle)
            .setContentText(newline < 0 ? lines.mText : lines.mText.substring(0, newline))
            .setStyle(new NotificationCompat.BigTextStyle().bigText(lines.mText))
            .setContentIntent(getContentIntent())
            .setDeleteIntent(getShowIntent())
            .addAction(0, getString(R.string.hvv_follow_stop), getStopIntent());
    if (when != GtiLeg.UNKNOWN_TIME && when > System.currentTimeMillis())
      builder.setShowWhen(true).setWhen(when).setUsesChronometer(true).setChronometerCountDown(true);
    else
      builder.setShowWhen(false);
    return builder.build();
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
        catch (GtiException | RuntimeException e)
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
        notifyListeners();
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
      {
        String exit = null;
        try
        {
          exit = findExit(walk[0], walk[1], walk[2]);
        }
        catch (RuntimeException e)
        {
          Logger.e(TAG, "Could not find an exit", e);
        }
        exits.add(exit);
      }
      UiThread.run(() -> {
        if (sTrip != trip || trip != mTrip)
          return;
        for (int i = 0; i < exits.size(); i++)
          trip.setExit(walkIndices.get(i), exits.get(i));
        process(System.currentTimeMillis());
        notifyListeners();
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
    final long timeout = end == GtiLeg.UNKNOWN_TIME
                           ? MAX_WAKE_MS
                           : Math.max(WAKE_AFTER_END_MS, Math.min(MAX_WAKE_MS, end - now + WAKE_AFTER_END_MS));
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

  private static int immutable()
  {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0;
  }

  /** Opens the app with the guide to the followed connection. */
  @NonNull
  private PendingIntent getContentIntent()
  {
    if (mContentIntent == null)
    {
      final Intent intent = new Intent(this, MwmActivity.class).setAction(HvvFollowUi.ACTION_SHOW_GUIDE);
      mContentIntent =
          PendingIntent.getActivity(this, HvvAlerts.TRIP_NOTIFICATION_ID, intent,
                                    PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mContentIntent;
  }

  @NonNull
  private PendingIntent getStopIntent()
  {
    if (mStopIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_STOP);
      mStopIntent = PendingIntent.getService(this, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mStopIntent;
  }

  @NonNull
  private PendingIntent getShowIntent()
  {
    if (mShowIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_SHOW);
      mShowIntent = PendingIntent.getService(this, 2, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mShowIntent;
  }
}
