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
import android.widget.Toast;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Follows a connection in the background, so that its alerts come with the screen off. It feeds the trip with
 * positions and the time, asks the source once a minute for the latest times of the ride the user is on and of the
 * next one, or more often while they watch a vehicle on the map, and keeps a notification with the next step and a
 * button to stop. Route planning may show other connections meanwhile, and the followed one stays on the map.
 *
 * <p>The walks of the connection also teach {@link HvvPace} how fast the user walks.
 *
 * <p>A missed ride, a canceled one, one that the user won't get to in time, or a change that the live times have
 * broken sends it looking for another connection, and it then follows that one instead. On a ride the search starts
 * at the ride's next stop, so the new connection may keep the user on board or get them off there. Elsewhere it
 * starts where the user is.
 *
 * <p>On a walk, {@link HvvDetour} notices when the user has left the way, and the downloaded maps have another one from
 * there. They can also say themselves that the way is blocked.
 *
 * <p>Without a network, the timetable in the app plans the rest inside the HVV area, and its rides get their live
 * times once the network is back. Where the timetable can't help, the search is repeated once there is a network.
 *
 * <p>The user can make stops on the way. The trip then only leads to the next one, and {@link HvvTourGuide} decides
 * when to go on from there.
 *
 * <p>Following ends on arrival, after a missed ride with no other connection, and from the notification or the guide.
 * It is kept in a file, so that it goes on when the app is opened again after Android ended its process.
 */
public class HvvTripService extends Service implements LocationListener, HvvTourGuide.Host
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
  private static final String ACTION_GO_ON = "app.organicmaps.hvv.GO_ON";
  private static final String ACTION_STAY_LONGER = "app.organicmaps.hvv.STAY_LONGER";
  private static final String ACTION_MISSED = "app.organicmaps.hvv.MISSED";
  private static final String ACTION_BLOCKED = "app.organicmaps.hvv.BLOCKED";
  private static final String ACTION_GET_OFF = "app.organicmaps.hvv.GET_OFF";
  private static final String ACTION_IS_OFF = "app.organicmaps.hvv.IS_OFF";
  private static final String ACTION_STAY_ON = "app.organicmaps.hvv.STAY_ON";
  /** How often the trip is moved on when no position comes, as in a tunnel. */
  private static final long TICK_MS = 10_000;
  /** The same while the user looks at the map. */
  private static final long WATCHED_TICK_MS = 3_000;
  private static final long MIN_TICK_MS = 200;
  /** Positions come up to ten times a second while the map follows them; the trip takes one a second. */
  private static final long POSITION_INTERVAL_MS = 1_000;
  /** After GTI has complained about too many requests, it gets none for this long. */
  private static final long RATE_LIMIT_MS = 2 * 60_000;
  /** The CPU stays awake until a while after the connection should arrive, so that the timetable's alerts come. */
  private static final long WAKE_AFTER_END_MS = HvvTrip.GIVE_UP_MS + 10 * 60_000;
  /** Long enough for a train across the country. */
  private static final long MAX_WAKE_MS = 12 * 60 * 60_000L;
  /** Another connection is searched at most this often, and this many times while following. */
  private static final long REROUTE_INTERVAL_MS = 2 * 60_000;
  private static final int MAX_REROUTES = 4;
  /** A search that found no network is repeated this often while there seems to be one, and for this long. */
  private static final long REPEAT_INTERVAL_MS = 20_000;
  private static final long REPEAT_FOR_MS = 15 * 60_000;
  /** The same for the way on of somebody who has got off early. By then they have found another one themselves. */
  private static final long MAX_REPEAT_INTERVAL_MS = 5 * 60_000;
  private static final long SEARCH_WAY_ON_FOR_MS = 60 * 60_000;
  /** Whoever would be at the goal this much later should rather stay on. */
  private static final long FAR_LATER_MS = 60 * 60_000;
  /** Somebody at a stop on the way can be this many meters further from the next one than the plan reckoned with. */
  private static final double WALK_SLACK_M = 500;
  /** A bicycle that a ride begins this close to is the one that was locked, and it is gone once they are this far. */
  private static final double TAKEN_FROM_M = 100;
  private static final double TAKEN_M = 150;
  /** A ride from the timetable that the live source didn't know this many times is left as it is. */
  private static final int MAX_LIVE_SEARCHES = 5;

  /** A problem that no connection was found for because there was no network. */
  private static final class Unanswered
  {
    @NonNull
    final HvvTrip mTrip;
    @NonNull
    final HvvTrip.Event mEvent;
    @NonNull
    final HvvTripText.Lines mProblem;
    final long mSince;

    Unanswered(@NonNull HvvTrip trip, @NonNull HvvTrip.Event event, @NonNull HvvTripText.Lines problem, long since)
    {
      mTrip = trip;
      mEvent = event;
      mProblem = problem;
      mSince = since;
    }
  }

  /** Where and when a search begins, and which source to ask. */
  private static final class Search
  {
    /** The ride the user is on and the stop of it where the search begins, or null if it begins elsewhere. */
    @Nullable
    final GtiLeg mRide;
    @Nullable
    final HvvReplan.Board mBoard;
    @NonNull
    final TransitSource mSource;
    @NonNull
    final TransitSource.Start mStart;
    @NonNull
    final TransitSource.Options mOptions;

    Search(@Nullable GtiLeg ride, @Nullable HvvReplan.Board board, @NonNull TransitSource source,
           @NonNull TransitSource.Start start, @NonNull TransitSource.Options options)
    {
      mRide = ride;
      mBoard = board;
      mSource = source;
      mStart = start;
      mOptions = options;
    }
  }

  // The followed connection, the places it leads to one after another, and the source that can tell its latest times or
  // null if none can. Only used on the main thread.
  @Nullable
  private static HvvTrip sTrip;
  @Nullable
  private static HvvTour sTour;
  @Nullable
  private static TransitSource sSource;
  /** What was followed before the user wanted to get off, as long as they are still on board, or null. */
  @Nullable
  private static HvvGetOff.Before sBefore;
  /** What the user asks for about the stops, on its way to the service. */
  private static final List<HvvTourGuide.Wish> sWishes = new ArrayList<>();
  private static final List<Listener> sListeners = new ArrayList<>();
  /** Searches for ways to walk. Nobody can wait for a slow answer from the network before that. */
  private static final Executor sWayExecutor = Executors.newSingleThreadExecutor();
  /** Whether the service is running and has got to the foreground. Only then is stopping it safe. */
  private static boolean sInForeground;
  /** Whether the map is on screen, where the user can watch the vehicles. */
  private static boolean sIsWatched;

  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = this::tick;
  /** Leads through the stops of the connection that is followed. Another connection gets another one. */
  @NonNull
  private HvvTourGuide mGuide = new HvvTourGuide(this);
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
  @Nullable
  private PendingIntent mGoOnIntent;
  @Nullable
  private PendingIntent mLongerIntent;
  @Nullable
  private PendingIntent mMissedIntent;
  @Nullable
  private PendingIntent mBlockedIntent;
  @Nullable
  private PendingIntent mGetOffIntent;
  @Nullable
  private PendingIntent mIsOffIntent;
  @Nullable
  private PendingIntent mStayOnIntent;
  /** The notification as last shown, so that it is only updated when it changes. */
  @Nullable
  private String mShown;
  private boolean mListening;
  private long mLastPositionAt;
  /** When the latest times of each ride were asked for, by the index of its leg. */
  private final HashMap<Integer, Long> mRefreshedAt = new HashMap<>();
  private long mNoRefreshBefore;
  private boolean mRefreshing;
  private boolean mRerouting;
  private int mReroutes;
  private long mLastRerouteAt;
  private long mLastSearchAt;
  @Nullable
  private Unanswered mUnanswered;
  /** A problem that came up while another search was under way, and that is looked at after it. */
  @Nullable
  private Unanswered mWaiting;
  /** Whether the user is still on the way of the walk that they are on, the index of that walk, or -1 on none. */
  @NonNull
  private HvvDetour mDetour = new HvvDetour(HvvMeans.ON_FOOT);
  private int mWatchedWalk = -1;
  /** Looks where the user leaves their bicycle while they are at the station, or null. */
  @Nullable
  private BikeSpot mBikeSpot;
  private boolean mSearchingWay;
  /** The ride that the user gets off before its end, or null once the way on from there is found. */
  @Nullable
  private GtiLeg mLeftRide;
  /** Since when there has been none, and how many searches for it have come to nothing. */
  private long mOpenSince;
  private int mVainSearches;
  /** When they would have been at the next place that they go to if they had stayed on. */
  private long mEndBefore = GtiLeg.UNKNOWN_TIME;
  /** The lines that they got off like that. They don't take them again on this trip. */
  private final Set<String> mWithoutLines = new HashSet<>();
  /** How often each ride from the timetable was looked up in the live source in vain, by the name of its trip. */
  private final HashMap<String, Integer> mLiveSearches = new HashMap<>();

  /** Whether a connection is followed, which keeps the position updated in the background. */
  public static boolean isFollowing()
  {
    return sTrip != null;
  }

  /** The followed connection, or null. With stops on the way, it leads to the next one. */
  @Nullable
  static HvvTrip getTrip()
  {
    return sTrip;
  }

  /** The places that the followed connection leads to, or null. */
  @Nullable
  static HvvTour getTour()
  {
    return sTour;
  }

  /** Whether the followed connection can make another stop. A made-up one leads nowhere real. */
  static boolean canAddStop()
  {
    return sTrip != null && sTour != null && sTrip.usesPosition() && sTour.getStops().size() < HvvTour.MAX_STOPS;
  }

  /** Whether the user is walking, and can say that they don't get through. */
  static boolean isOnWalk()
  {
    final long now = System.currentTimeMillis();
    return sTrip != null && sTrip.isWalking(now) && sTrip.getWalkIndex(now) >= 0;
  }

  /** Searches for another way to walk, since the user doesn't get through right ahead. */
  @MainThread
  static void goAround(@NonNull Context context)
  {
    // The service is there as long as a connection is followed.
    if (sTrip != null)
      context.startService(new Intent(context, HvvTripService.class).setAction(ACTION_BLOCKED));
  }

  /** The user says that the ride they should be on has left without them. */
  @MainThread
  static void sayMissedRide(@NonNull Context context)
  {
    if (sTrip != null)
      context.startService(new Intent(context, HvvTripService.class).setAction(ACTION_MISSED));
  }

  /**
   * Whether the user can get off the ride that they are on right away. With a bicycle, the way on is another matter.
   */
  static boolean canGetOff(long now)
  {
    return isOnRideAsPlanned() && sTrip.canGetOff(now);
  }

  private static boolean isOnRideAsPlanned()
  {
    return sTrip != null && sTour != null && sBefore == null && sTrip.usesPosition() && sTrip.isOnBoard()
 && HvvTourGuide.wayTo(sTour, sTrip, sTrip.getStay()) == HvvTour.Way.TRANSIT;
  }

  /** Whether the user gets off at the next stop because they wanted to. Until then, they can also stay on. */
  static boolean isGettingOff()
  {
    return sTrip != null && sBefore != null && sTrip.isOnBoard();
  }

  /** The user wants to get off the vehicle that they are on, and to go on without it. */
  @MainThread
  static void getOff(@NonNull Context context)
  {
    if (sTrip != null)
      context.startService(new Intent(context, HvvTripService.class).setAction(ACTION_GET_OFF));
  }

  /** They have got off before the next stop. */
  @MainThread
  static void sayOff(@NonNull Context context)
  {
    if (sTrip != null)
      context.startService(new Intent(context, HvvTripService.class).setAction(ACTION_IS_OFF));
  }

  /** They stay on after all. */
  @MainThread
  static void stayOn(@NonNull Context context)
  {
    if (sTrip != null)
      context.startService(new Intent(context, HvvTripService.class).setAction(ACTION_STAY_ON));
  }

  /** Asks for another stop on the way, or for something else about the stops. */
  @MainThread
  static void wish(@NonNull Context context, @NonNull HvvTourGuide.Wish wish)
  {
    if (sTrip == null)
      return;
    sWishes.add(wish);
    try
    {
      ContextCompat.startForegroundService(context, new Intent(context, HvvTripService.class));
    }
    catch (RuntimeException e)
    {
      Logger.e(TAG, "Could not reach the service that follows", e);
      sWishes.remove(wish);
    }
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

  /** Tells whether the map is on screen. The live times of the vehicles on it are asked for more often then. */
  @MainThread
  static void setWatched(@NonNull Context context, boolean watched)
  {
    sIsWatched = watched;
    updateIdle(context);
  }

  /**
   * Has positions come less often while the user stays at a stop or waits for the time to leave, unless they look at
   * the map.
   */
  @MainThread
  private static void updateIdle(@NonNull Context context)
  {
    final MwmApplication app = MwmApplication.from(context);
    if (!app.getOrganicMaps().arePlatformAndCoreInitialized() || !LocationUtils.checkLocationPermission(context))
      return;
    final HvvTrip.Phase phase = sTrip == null ? HvvTrip.Phase.ENDED : sTrip.getPhase(System.currentTimeMillis());
    final boolean waits = phase == HvvTrip.Phase.STAY || phase == HvvTrip.Phase.BEFORE;
    app.getLocationHelper().setIdle(waits && !sIsWatched && app.getDisplayManager().isDeviceDisplayUsed());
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
  static boolean start(@NonNull Context context, @NonNull HvvPlan plan)
  {
    final boolean hasStarted = start(context, plan.mFirst, plan.mTour, null, plan.mSource, plan.mSource.isMadeUp());
    if (hasStarted && plan.mIsOnBoard)
      sTrip.sayOnBoard();
    return hasStarted;
  }

  /**
   * @param route the connection to the next place of the tour, or null while the user stays at a stop without one.
   * @param stay the user's stay at the stop where the connection begins, or null.
   */
  @MainThread
  private static boolean start(@NonNull Context context, @Nullable GtiRoute route, @NonNull HvvTour tour,
                               @Nullable HvvStay stay, @Nullable TransitSource source, boolean madeUp)
  {
    // Android only lets a foreground service for the location start with the permission for it.
    if (!LocationUtils.checkLocationPermission(context))
    {
      Logger.w(TAG, "No location permission, can't follow a connection");
      return false;
    }
    sTrip = HvvTrip.along(tour, route, stay, System.currentTimeMillis(), !madeUp);
    sTour = tour;
    sSource = source;
    sBefore = null;
    sWishes.clear();
    HvvPace.load(context);
    if (sTrip.isByBike())
      HvvBikePace.apply(context);
    setPace(sTrip, source);
    drawFollowed();
    save(context);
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
    HvvTripStore.Saved saved = HvvTripStore.load(context);
    if (saved != null)
      saved = saved.at(System.currentTimeMillis());
    if (saved == null)
    {
      HvvTripStore.delete(context);
      return;
    }
    // Only the source that found the connection can tell the latest times of its rides. GTI is gone without a login.
    final TransitSource source = TransitSource.byId(context, saved.mSourceId);
    final boolean same = source != null && source.isMadeUp() == saved.mMadeUp;
    if (!start(context, saved.mRoute, saved.mTour, saved.mStay, same ? source : null, saved.mMadeUp))
      HvvTripStore.delete(context);
  }

  /** Follows a connection that was found before the app was opened, unless it's over by now. */
  @MainThread
  static boolean follow(@NonNull Context context, @NonNull HvvTripStore.Saved found)
  {
    final HvvTripStore.Saved left = found.at(System.currentTimeMillis());
    if (left == null)
      return false;
    final TransitSource source = TransitSource.byId(context, left.mSourceId);
    return start(context, left.mRoute, left.mTour, left.mStay, source, left.mMadeUp);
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
    sTour = null;
    sSource = null;
    sBefore = null;
    sWishes.clear();
    if (Map.isEngineCreated())
      HvvRouteLayer.nativeClear(HvvRouteLayer.FOLLOWED);
    notifyListeners();
  }

  /** Tells a new trip how fast the user walks and how fast its source took them to walk. */
  @MainThread
  private static void setPace(@NonNull HvvTrip trip, @Nullable TransitSource source)
  {
    trip.setPlannedPace(source == null ? HvvPace.USUAL : source.getPlanningPace());
    trip.setPace(HvvPace.get(), HvvPace.getPresent(System.currentTimeMillis()));
  }

  /** Keeps what is followed in the file, so that it goes on after the process has ended. */
  @MainThread
  private static void save(@NonNull Context context)
  {
    // One that leads nowhere yet is of no use later.
    if (sTrip == null || sTour == null || sTrip.isOpen())
      return;
    final GtiRoute route = sTrip.isOnlyStay() ? null : new GtiRoute(sTrip.getLegs(), -1);
    HvvTripStore.save(context, new HvvTripStore.Saved(route, sTour, sTrip.getStay(),
                                                      sSource == null ? "" : sSource.getId(), !sTrip.usesPosition()));
  }

  /** Draws the followed connection and the ones that go on from the stops. */
  @MainThread
  private static void drawFollowed()
  {
    if (!Map.isEngineCreated() || sTrip == null || sTour == null)
      return;
    final HvvConnections.Drawing drawing = HvvConnections.Drawing.of(sTrip.getLegs(), sTour);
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

    final HvvStay stay = sTrip.getStay();
    if (ACTION_SHOW.equals(action))
      mShown = null;
    else if (ACTION_GO_ON.equals(action) && stay != null)
      sWishes.add(HvvTourGuide.Wish.goOn(stay.getPlace()));
    else if (ACTION_STAY_LONGER.equals(action) && stay != null)
      sWishes.add(HvvTourGuide.Wish.stayLonger(stay.getPlace()));
    try
    {
      if (sTrip != mTrip)
      {
        mGuide = new HvvTourGuide(this);
        mReroutes = 0;
        mUnanswered = null;
        mLeftRide = null;
        mWithoutLines.clear();
        setUp(sTrip);
      }
      if (!mListening)
      {
        mListening = true;
        app.getLocationHelper().addListener(this);
        // The position has to keep coming in the background now.
        app.getLocationHelper().restartWithNewMode();
      }
      if (ACTION_BLOCKED.equals(action))
        goAround(sTrip, System.currentTimeMillis());
      if (ACTION_MISSED.equals(action))
      {
        final long now = System.currentTimeMillis();
        mGuide.onEvents(sTrip, sTrip.sayMissedRide(now), now);
      }
      if (ACTION_GET_OFF.equals(action))
        getOff(sTrip, System.currentTimeMillis());
      if (ACTION_IS_OFF.equals(action))
        goOnFromHere(sTrip, System.currentTimeMillis());
      if (ACTION_STAY_ON.equals(action))
        stayOn(System.currentTimeMillis());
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
    HvvPace.onWalkEnded(this);
    HvvBikePace.onRideEnded(this);
    sInForeground = false;
    // Ended by Android rather than by the user: the file keeps the connection for when the app is opened again.
    if (sTrip != null && sTrip == mTrip)
      forget(this, false);
    mTrip = null;
    updateIdle(this);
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
    HvvBikePace.onRideEnded(this);
    mWatchedWalk = -1;
    mLastPositionAt = 0;
    mRefreshedAt.clear();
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
    try
    {
      takePosition(trip, location, now);
    }
    catch (RuntimeException e)
    {
      Logger.e(TAG, "Could not take a position", e);
    }
    process(now);
  }

  private void takePosition(@NonNull HvvTrip trip, @NonNull Location location, long now)
  {
    // The first position can be one saved a while ago, so its age counts.
    long ageMs = 0;
    if (location.getElapsedRealtimeNanos() > 0)
      ageMs = Math.max(0, (SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos()) / 1_000_000);
    final float accuracy = location.hasAccuracy() ? location.getAccuracy() : Float.MAX_VALUE;
    trip.onLocation(location.getLatitude(), location.getLongitude(), accuracy, now - ageMs);
    if (trip.isWalking(now) && !trip.isByBike())
      HvvPace.onWalking(location.getLatitude(), location.getLongitude(), accuracy, now - ageMs, trip.isInHurry(now));
    else
      HvvPace.onWalkEnded(this);
    trip.setPace(HvvPace.get(), HvvPace.getPresent(now));
    final double bikeLeft = trip.getBikeSecondsLeft(now);
    if (!Double.isNaN(bikeLeft))
      HvvBikePace.onRiding(bikeLeft, now - ageMs);
    HvvBlocked.onPosition(this, location, meansOf(trip));
    watchBike(trip, location, accuracy, now - ageMs);
    watchWalk(trip, location, accuracy, now);
  }

  /** How the user gets along where no vehicle takes them. */
  @NonNull
  private static HvvMeans meansOf(@NonNull HvvTrip trip)
  {
    return trip.isByBike() ? HvvMeans.BY_BIKE : HvvMeans.ON_FOOT;
  }

  /** Remembers where the user locks their bicycle, and forgets that once they ride away with it. */
  private void watchBike(@NonNull HvvTrip trip, @NonNull Location location, float accuracy, long time)
  {
    if (mBikeSpot != null && (trip.isOnBoard() || trip.isByBike()))
      mBikeSpot = null;
    final LockedBike bike = LockedBike.get(this);
    if (bike == null)
      return;
    final double speed = location.hasSpeed() ? location.getSpeed() : Double.NaN;
    if (mBikeSpot != null
        && mBikeSpot.onLocation(location.getLatitude(), location.getLongitude(), accuracy, speed, time))
    {
      final double[] spot = mBikeSpot.get();
      if (spot != null)
        LockedBike.set(this, bike.at(spot[0], spot[1]));
    }
    final double[] start = trip.isByBike() ? trip.getStartPoint() : null;
    if (start != null && bike.distanceTo(start[0], start[1]) < TAKEN_FROM_M
        && bike.distanceTo(location.getLatitude(), location.getLongitude()) > TAKEN_M + accuracy)
      LockedBike.set(this, null);
  }

  /** Searches for another way to walk as soon as the user has left the one on the map. */
  private void watchWalk(@NonNull HvvTrip trip, @NonNull Location location, float accuracy, long now)
  {
    final int index = trip.getWalkIndex(now);
    if (index != mWatchedWalk)
    {
      mWatchedWalk = index;
      mDetour = new HvvDetour(meansOf(trip));
    }
    if (index < 0 || mSearchingWay)
      return;
    final GtiLeg walk = trip.getLeg(index);
    final HvvDetour.Search search = mDetour.onPosition(walk.getPath(), trip.getWayFrom(index), trip.getWayTo(index),
                                                       location.getLatitude(), location.getLongitude(), accuracy, now);
    if (search != null && (trip.getPhase(now) != HvvTrip.Phase.BEFORE || search.hasSetOff()))
      searchWay(trip, index, search, false);
  }

  /** The user doesn't get through ahead, and wants to walk another way. */
  private void goAround(@NonNull HvvTrip trip, long now)
  {
    final int index = trip.getWalkIndex(now);
    final double[] here = trip.getSearchPosition(now);
    if (index < 0 || here == null || mSearchingWay)
      return;
    if (index != mWatchedWalk)
    {
      mWatchedWalk = index;
      mDetour = new HvvDetour(meansOf(trip));
    }
    final boolean isKnown = HvvBlocked.isNear(this, here[0], here[1], meansOf(trip));
    searchWay(trip, index,
              mDetour.onBlocked(trip.getLeg(index).getPath(), trip.getWayFrom(index), here[0], here[1], isKnown), true);
  }

  /** @param isAsked whether the user has asked for it, and is told if there is no other way. */
  private void searchWay(@NonNull HvvTrip trip, int index, @NonNull HvvDetour.Search search, boolean isAsked)
  {
    mSearchingWay = true;
    final GtiLeg walk = trip.getLeg(index);
    final HvvMeans means = meansOf(trip);
    final HvvDetour.Finder finder =
        means == HvvMeans.BY_BIKE ? BikeWays.finderTo(walk) : HvvCurbs.finderTo(walk, trip.getRideAfterWalk(index));
    sWayExecutor.execute(() -> {
      HvvDetour.Way found = null;
      try
      {
        found = HvvDetour.find(search, finder);
      }
      catch (RuntimeException e)
      {
        Logger.e(TAG, "Could not find another way to walk", e);
      }
      final HvvDetour.Way way = found;
      runOnMain(() -> {
        mSearchingWay = false;
        if (way == null && isAsked)
          Toast.makeText(this, R.string.hvv_way_none, Toast.LENGTH_LONG).show();
        if (way == null || sTrip != trip || trip != mTrip || trip.getLeg(index) != walk)
          return;
        mDetour.onFound(search);
        HvvBikePace.onOtherWay();
        HvvBlocked.remember(this, search.getClosed(), means, isAsked);
        if (isAsked)
          Toast.makeText(this, R.string.hvv_blocked_remembered, Toast.LENGTH_LONG).show();
        trip.setWay(index, way.mPath, search.mReached);
        drawFollowed();
        save(this);
        process(System.currentTimeMillis());
        notifyListeners();
      });
    });
  }

  /** Goes on with what a search has found. An error there must not end the app, which leads the user on their way. */
  private static void runOnMain(@NonNull Runnable task)
  {
    UiThread.run(() -> {
      try
      {
        task.run();
      }
      catch (RuntimeException e)
      {
        Logger.e(TAG, "Could not go on with what was found", e);
      }
    });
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
    final long tick = sIsWatched ? WATCHED_TICK_MS : TICK_MS;
    final long delay = next == GtiLeg.UNKNOWN_TIME ? tick : Math.max(MIN_TICK_MS, Math.min(tick, next - now));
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
      mGuide.onEvents(trip, trip.update(now), now);
      for (HvvTourGuide.Wish wish : sWishes)
        mGuide.wish(wish);
      sWishes.clear();
      if (mGuide.step(now))
      {
        process(now);
        return;
      }
      // Whoever is off can't stay on any more.
      if (!trip.isOnBoard())
        sBefore = null;
      lookAtWaiting(trip, now);
      repeatSearch(trip, now);
      if (trip.isOpen() && !trip.isOnBoard() && now - mOpenSince > SEARCH_WAY_ON_FOR_MS)
      {
        HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, getString(R.string.hvv_get_off_ended),
                       getString(R.string.hvv_problem_missed_text), getContentIntent());
        forget(this, true);
        quit();
        return;
      }
      // The first search only waits for the end of another one. The longer nothing is found, the rarer they get.
      if (trip.isOpen()
          && (mVainSearches == 0
              || now - mLastSearchAt
                     >= Math.min(MAX_REPEAT_INTERVAL_MS, REPEAT_INTERVAL_MS << Math.min(mVainSearches - 1, 10))))
        searchWayOn(trip, now);
      // Following a missed ride waits for the search for another connection.
      if (trip.isEnded() && !mRerouting && mUnanswered == null)
      {
        forget(this, true);
        quit();
        return;
      }
      updateNotification(now);
      updateIdle(this);
      if (!trip.isEnded())
        refreshIfDue(trip, now);
    }
    catch (RuntimeException e)
    {
      Logger.e(TAG, "Could not move the followed connection on", e);
    }
  }

  @Nullable
  @Override
  public HvvTrip getFollowedTrip()
  {
    return sTrip;
  }

  @NonNull
  @Override
  public HvvTour getFollowedTour()
  {
    return sTour;
  }

  @Override
  public void setTour(@NonNull HvvTour tour)
  {
    sTour = tour;
    if (sTrip != null)
      sTrip.setNextStop(tour.hasStops() ? tour.getStops().get(0) : null);
    drawFollowed();
    save(this);
    mShown = null;
    notifyListeners();
  }

  @Override
  public void follow(@Nullable GtiRoute route, @Nullable HvvStay stay, @Nullable TransitSource source, long now)
  {
    mReroutes = 0;
    mUnanswered = null;
    final List<HvvTrip.Event> first = switchTo(route, stay, source != null ? source : sSource, now);
    mGuide.onEvents(sTrip, first, now);
  }

  @Nullable
  @Override
  public TransitSource sourceById(@NonNull String id)
  {
    return TransitSource.byId(this, id);
  }

  @NonNull
  @Override
  public double[] whereabouts(long now)
  {
    final double[] position = sTrip.getSearchPosition(now);
    if (position != null)
      return position;
    final double[] planned = sTrip.getPlannedPosition(now);
    return planned != null ? planned : new double[] {sTour.getNext().mLat, sTour.getNext().mLon};
  }

  @Override
  public boolean isSearching()
  {
    return mRerouting;
  }

  @Override
  public void search(@NonNull HvvTourGuide.Request request, @NonNull HvvTrip trip, long now)
  {
    final HvvTour tour = request.mTour;
    final TransitSource.Destination to = tour.getNext();
    final HvvTour.Way way = HvvTourGuide.wayTo(tour, trip, request.mStay != null ? request.mStay : trip.getStay());
    final long tripEnd = trip.getEndMillis();
    final Search search = request.mKeepsTrip ? null : searchFor(request, trip, now);
    final boolean regionalOnly = HvvConnections.isRegionalOnly(this);
    final HvvTourGuide guide = mGuide;
    mRerouting = true;
    mLastSearchAt = now;
    HvvDepartures.execute(() -> {
      HvvTourGuide.Answer answer = new HvvTourGuide.Answer(null, null, false, tour);
      try
      {
        GtiRoute route = null;
        TransitSource source = null;
        boolean offline = false;
        if (search != null)
        {
          final HvvConnections.Found found =
              HvvTourPlanner.findBy(way, this, search.mSource, search.mStart, to, search.mOptions, search.mRide,
                                    search.mBoard, new ArrayList<>());
          route = pickFirst(found, search, way == HvvTour.Way.TRANSIT ? to : null, now);
          source = found.mSource;
          offline = HvvTourPlanner.isOffline(found);
        }
        final long arrival = search == null ? tripEnd : route == null ? GtiLeg.UNKNOWN_TIME : route.getEndMillis();
        final HvvTour planned =
            tour.planOnward((stop, next, leaveMillis)
                                -> HvvTourPlanner.findOnward(this, stop, next, leaveMillis, regionalOnly),
                            arrival);
        answer = new HvvTourGuide.Answer(route, source, offline, planned);
      }
      catch (RuntimeException e)
      {
        // An answer that nobody expected must not take the app down.
        Logger.e(TAG, "Could not plan the way through the stops", e);
      }
      final HvvTourGuide.Answer found = answer;
      UiThread.run(() -> {
        mRerouting = false;
        // Stopped meanwhile, or the user follows another connection now.
        if (sTrip == null || sTrip != mTrip || guide != mGuide)
          return;
        final long then = System.currentTimeMillis();
        try
        {
          guide.onAnswer(request, trip, found, then);
        }
        catch (RuntimeException e)
        {
          Logger.e(TAG, "Could not go on through the stops", e);
        }
        process(then);
      });
    });
  }

  /** The search for the way to the next place of a tour: from the ride the user is on, or from where they are. */
  @NonNull
  private Search searchFor(@NonNull HvvTourGuide.Request request, @NonNull HvvTrip trip, long now)
  {
    final TransitSource.Destination to = request.mTour.getNext();
    final HvvReplan.Board board = trip.findBoard(now);
    if (board != null)
      return searchFrom(trip, board, null, to, 0, null);
    final HvvStay stay = request.mStay;
    if (stay != null)
      return searchFrom(trip, null, new double[] {stay.getPlace().mLat, stay.getPlace().mLon}, to, stay.getUntil(),
                        null);
    // A trip that hasn't begun yet still begins where and when it was planned to.
    final double[] start = trip.getStartPoint();
    if (trip.getStay() == null && trip.getPhase(now) == HvvTrip.Phase.BEFORE && start != null)
      return searchFrom(trip, null, start, to, Math.min(trip.getStartMillis(), trip.getLeaveMillis()), null);
    return searchFrom(trip, null, whereabouts(now), to, 0, null);
  }

  /**
   * @param board the stop of the ride the user is on where the search begins, or null for a search from a position.
   * @param leaveMillis when to leave the position, if that isn't now.
   * @param source the source to ask, or null for the one that knows both ends.
   */
  @NonNull
  private Search searchFrom(@NonNull HvvTrip trip, @Nullable HvvReplan.Board board, @Nullable double[] position,
                            @NonNull TransitSource.Destination to, long leaveMillis, @Nullable TransitSource source)
  {
    final GtiLeg ride = board != null ? trip.rideLeg(board.mRide) : null;
    final double lat = board != null ? board.mPlace.getLat() : position[0];
    final double lon = board != null ? board.mPlace.getLon() : position[1];
    final TransitSource asked = source != null ? source : TransitSource.forTrip(this, lat, lon, to.mLat, to.mLon);
    // A source only knows the stops of its own rides by their ids.
    final boolean ownStop = ride != null && (asked.getId().equals(TransitSource.idOfRide(ride)) || Double.isNaN(lat));
    final TransitSource.Start start =
        ownStop ? TransitSource.Start.atStop(board.mPlace) : TransitSource.Start.atPoint(lat, lon);
    final long leaveAt = board != null ? board.mArrivalMillis : Math.max(0, leaveMillis);
    return new Search(ride, board, asked, start,
                      new TransitSource
                          .Options(board != null || leaveAt > System.currentTimeMillis() ? leaveAt : 0, false,
                                   HvvConnections.isRegionalOnly(this))
                          .withoutLines(mWithoutLines));
  }

  /** A search from the stop where a ride has left without the user, for right now. */
  @NonNull
  private Search searchFromStop(@NonNull GtiLeg left, @NonNull double[] position, @NonNull TransitSource.Destination to,
                                @Nullable TransitSource source)
  {
    final TransitSource asked =
        source != null ? source : TransitSource.forTrip(this, position[0], position[1], to.mLat, to.mLon);
    // From a point, the connections would begin with a walk to the platform where the user is already.
    final boolean ownStop = left.getFromStopId() != null && asked.getId().equals(TransitSource.idOfRide(left));
    final TransitSource.Start start =
        ownStop ? TransitSource.Start.atStop(new GtiLeg.Stop(left.getFromName(), left.getFromStopId(), position[0],
                                                             position[1], GtiLeg.UNKNOWN_TIME, GtiLeg.UNKNOWN_TIME))
                : TransitSource.Start.atPoint(position[0], position[1]);
    return new Search(
        null, null, asked, start,
        new TransitSource.Options(0, false, HvvConnections.isRegionalOnly(this)).withoutLines(mWithoutLines));
  }

  /**
   * The connection that gets to the next place first among those found, or the way there on foot, or null.
   *
   * @param to the next place if the user can walk there, or null if they have their bicycle with them.
   */
  @WorkerThread
  @Nullable
  private static GtiRoute pickFirst(@NonNull HvvConnections.Found found, @NonNull Search search,
                                    @Nullable TransitSource.Destination to, long now)
  {
    if (search.mBoard != null && search.mRide != null)
    {
      final HvvReplan.Choice choice =
          found.mRoutes == null ? null : HvvReplan.pick(search.mRide, search.mBoard, found.mRoutes, new ArrayList<>());
      return choice == null ? null : choice.mRoute;
    }
    final long leaveAt = Math.max(now, search.mOptions.mTimeMillis);
    final GtiRoute route =
        found.mRoutes == null ? null : HvvReplan.pickFromHere(found.mRoutes, new ArrayList<>(), leaveAt);
    return route != null || to == null
      ? route
      : HvvTourPlanner.walk(search.mStart.mLat, search.mStart.mLon, null, to, leaveAt, WALK_SLACK_M);
  }

  @Override
  public void onStopReached(long now)
  {
    final HvvStay stay = sTrip.getStay();
    if (stay != null && stay.getKind() == HvvTour.Kind.LOCK_BIKE)
    {
      // Until the positions tell better, it is where the way led.
      final TransitSource.Destination place = stay.getPlace();
      LockedBike.set(this, new LockedBike(place.mLat, place.mLon, place.mName, now));
      mBikeSpot = new BikeSpot(place.mLat, place.mLon);
    }
    final HvvTripText.Lines lines = HvvTripText.atStop(this, sTrip, now);
    HvvAlerts.post(this, HvvTrip.Alert.ARRIVED, lines.mTitle, lines.mText, getContentIntent());
  }

  @Override
  public void onWayFound(long now)
  {
    final HvvTripText.Lines step = HvvTripText.describe(this, sTrip, now);
    HvvAlerts.post(this, HvvTrip.Alert.CHANGE, step.mTitle, step.mText, getContentIntent());
  }

  @Override
  public void onFulfilled(@NonNull HvvTourGuide.Wish wish, long goalBefore, long goalNow)
  {
    final String text = HvvTripText.fulfilled(this, wish, sTrip, goalBefore, goalNow);
    if (!text.isEmpty())
      tell(text);
  }

  @Override
  public void onNothingFound(@NonNull TransitSource.Destination place, boolean isOffline)
  {
    tell(getString(isOffline ? R.string.hvv_stop_no_signal : R.string.hvv_stop_no_way, place.mName));
  }

  @Override
  public void onNoWay(@NonNull TransitSource.Destination place, boolean isOffline)
  {
    HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, getString(R.string.hvv_stop_no_way, place.mName),
                   getString(isOffline ? R.string.hvv_stop_waiting : R.string.hvv_stop_still_looking),
                   getContentIntent());
  }

  @Override
  public void end()
  {
    forget(this, true);
    quit();
  }

  /** Tells the user something that they are looking at the phone for. */
  private void tell(@NonNull String text)
  {
    Toast.makeText(this, text, Toast.LENGTH_LONG).show();
  }

  /**
   * Follows another connection to the next place of the tour.
   *
   * @param route the connection, or null while the user stays at a stop without one.
   * @param stay the stay that the connection begins with, or null.
   * @param source the source that found the connection. The timetable only stands in for one that finds live ones.
   * @return what is due on the new connection right away.
   */
  @NonNull
  private List<HvvTrip.Event> switchTo(@Nullable GtiRoute route, @Nullable HvvStay stay, @Nullable TransitSource source,
                                       long now)
  {
    return switchTo(route, stay, source, false, now);
  }

  /** @param isOpen whether the way on from the end of the connection is still being looked for. */
  @NonNull
  private List<HvvTrip.Event> switchTo(@Nullable GtiRoute route, @Nullable HvvStay stay, @Nullable TransitSource source,
                                       boolean isOpen, long now)
  {
    final HvvTrip next = HvvTrip.along(sTour, route, stay, now, sTrip.usesPosition());
    if (isOpen)
      next.setOpen();
    next.copyPositionFrom(sTrip);
    setPace(next, source);
    // This gets the user on board the ride they are on already, so that the next text tells the right step.
    final List<HvvTrip.Event> first = next.update(now);
    sTrip = next;
    if (source != null && (sSource == null || !source.getId().equals(OfflineSource.ID)))
      sSource = source;
    drawFollowed();
    save(this);
    setUp(next);
    notifyListeners();
    return first;
  }

  /**
   * Leads the user out of the vehicle that they are on at its next stop. What comes then is looked for without its
   * line, and until it is found, the trip ends there.
   */
  private void getOff(@NonNull HvvTrip trip, long now)
  {
    // The next stop can have become the one where they get off anyway since they have seen the button.
    final HvvReplan.Board exit = isOnRideAsPlanned() ? trip.findExit(now) : null;
    if (exit == null)
      return;
    final GtiLeg ride = trip.rideTo(exit, now);
    final String line = String.valueOf(ride.getLine());
    final HvvGetOff.Before before = new HvvGetOff.Before(trip.getRest(), sSource, line);
    mReroutes = 0;
    mUnanswered = null;
    mOpenSince = now;
    mVainSearches = 0;
    mLeftRide = ride;
    mEndBefore = trip.getEndMillis();
    mWithoutLines.add(line);
    trip.sayGettingOff(now);
    switchTo(new GtiRoute(Collections.singletonList(ride), -1), null, sSource, true, now);
    sBefore = before;
    tell(getString(R.string.hvv_get_off_at, String.valueOf(ride.getToName())));
    searchWayOn(sTrip, now);
  }

  /** The user has got off somewhere before the next stop, so the way on begins where they are. */
  private void goOnFromHere(@NonNull HvvTrip trip, long now)
  {
    final double[] here = isGettingOff() ? trip.getPlaceNow(now) : null;
    if (here == null)
      return;
    if (mLeftRide == null)
      mLeftRide = trip.rideLeg(trip.getCurrentRide());
    final GtiLeg standing = new GtiLeg("FOOTPATH", null, null, null, null, null, now, now, 0, 0, false,
                                       new double[] {here[0], here[1], here[0], here[1]}, 0);
    switchTo(new GtiRoute(Collections.singletonList(standing), -1), null, sSource, true, now);
    sBefore = null;
    mOpenSince = now;
    mVainSearches = 0;
    tell(getString(R.string.hvv_get_off_searching_here));
    searchWayOn(sTrip, now);
  }

  /** The user stays on, and everything goes on as planned before. */
  private void stayOn(long now)
  {
    final HvvGetOff.Before before = isGettingOff() ? sBefore : null;
    if (before == null)
      return;
    sBefore = null;
    mLeftRide = null;
    mWithoutLines.remove(before.mLine);
    sTrip.sayOnBoard();
    final List<HvvTrip.Event> first = switchTo(before.mRoute, null, before.mSource, now);
    mGuide.onEvents(sTrip, first, now);
  }

  /** Searches the way on from the stop where the user gets off, or from where they are once they are off. */
  private void searchWayOn(@NonNull HvvTrip trip, long now)
  {
    final GtiLeg ride = mLeftRide;
    if (ride == null || mRerouting)
      return;
    final TransitSource.Destination to = sTour.getNext();
    final HvvReplan.Board exit = trip.isOnBoard() ? HvvReplan.endOf(ride, 0, now + HvvTrip.EXIT_MS) : null;
    double[] here = trip.getPlaceNow(now);
    if (here == null)
      here = trip.getPlannedPosition(now);
    if (exit == null && here == null)
      return;
    final Search search = searchFrom(trip, exit, here, to, 0, null);
    mRerouting = true;
    mLastSearchAt = now;
    final Runnable task = () ->
    {
      HvvTour.Found answer = null;
      try
      {
        answer = HvvGetOff.find(this, ride, exit, search.mStart, to, search.mOptions);
      }
      catch (RuntimeException e)
      {
        Logger.e(TAG, "Could not search the way on", e);
      }
      final HvvTour.Found found = answer;
      runOnMain(() -> onWayOn(trip, ride, exit != null, found));
    };
    // A slow answer of a server to something else doesn't hold up the timetable.
    if (HvvGetOff.isInTimetable(this, search.mStart, to))
      HvvConnections.onTimetable(task);
    else
      HvvDepartures.execute(task);
  }

  /**
   * The way on doesn't work any more, and the user is still on the ride that they want to get off. The usual search
   * would have them stay on it.
   */
  private void searchOtherWayOn(@NonNull HvvTrip trip, long now)
  {
    final GtiLeg ride = trip.getExpectedRide(trip.getCurrentRide());
    mReroutes++;
    mLastRerouteAt = now;
    mOpenSince = now;
    mVainSearches = 0;
    mLeftRide = ride;
    switchTo(new GtiRoute(Collections.singletonList(ride), -1), null, sSource, true, now);
    searchWayOn(sTrip, now);
  }

  /** @param withRide whether the way on begins with the ride up to where the user gets off. */
  private void onWayOn(@NonNull HvvTrip trip, @NonNull GtiLeg ride, boolean withRide, @Nullable HvvTour.Found found)
  {
    mRerouting = false;
    final long now = System.currentTimeMillis();
    // Stopped meanwhile, or the user is off already or stays on.
    if (sTrip != trip || trip != mTrip)
    {
      process(now);
      return;
    }
    if (found == null)
    {
      if (mVainSearches++ == 0)
        HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, HvvTripText.describe(this, trip, now).mTitle,
                       getString(trip.isOnBoard() ? R.string.hvv_get_off_none : R.string.hvv_get_off_none_here),
                       getContentIntent());
      process(now);
      return;
    }
    mLeftRide = null;
    final List<HvvTrip.Event> first = switchTo(found.mRoute, null, TransitSource.byId(this, found.mSourceId), now);
    final List<GtiLeg> rides = found.mRoute.getRides();
    boolean isSameLine = false;
    for (GtiLeg next : rides.subList(withRide ? 1 : 0, rides.size()))
      isSameLine |=
          ride.getLine() != null && next.getLine() != null && OfflineRide.isSameLine(ride.getLine(), next.getLine());
    // What comes after an added stop hasn't been planned again yet, so this is about the next place that they go to.
    final long end = sTrip.getEndMillis();
    final String arrival = end == GtiLeg.UNKNOWN_TIME ? "" : HvvTripText.arrival(this, end, mEndBefore);
    if (isSameLine)
      tell(getString(R.string.hvv_get_off_same_line, ride.getLine()) + '\n' + arrival);
    else if (!arrival.isEmpty())
      tell(arrival);
    mGuide.onEvents(sTrip, first, now);
    if (sTrip.isOnBoard() && end != GtiLeg.UNKNOWN_TIME && mEndBefore != GtiLeg.UNKNOWN_TIME
        && end - mEndBefore >= FAR_LATER_MS)
      HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, HvvTripText.describe(this, sTrip, now).mTitle,
                     arrival + '\n' + getString(R.string.hvv_get_off_late), getContentIntent());
    process(now);
  }

  @Override
  public void onEvent(@NonNull HvvTrip trip, @NonNull HvvTrip.Event event, long now)
  {
    final HvvTripText.Lines lines = HvvTripText.describe(this, trip, event, now);
    final boolean isReroutable = event.mAlert == HvvTrip.Alert.PROBLEM && isReroutable(event.mProblem);
    if (isReroutable && mRerouting && mWaiting == null)
    {
      mWaiting = new Unanswered(trip, event, lines, now);
      return;
    }
    final boolean searching = isReroutable && startReroute(trip, event, lines, now);
    // While another connection is searched, the alert waits to come with it.
    if (!searching)
      HvvAlerts.post(this, event.mAlert, lines.mTitle, lines.mText, getContentIntent());
  }

  private static boolean isReroutable(@NonNull HvvTrip.Problem problem)
  {
    return problem == HvvTrip.Problem.MISSED || problem == HvvTrip.Problem.TOO_LATE
        || problem == HvvTrip.Problem.LEFT_BEHIND || problem == HvvTrip.Problem.CANCELLED
        || problem == HvvTrip.Problem.CHANGE_AT_RISK;
  }

  /** Looks at a problem that had to wait for another search, if it still stands. */
  private void lookAtWaiting(@NonNull HvvTrip trip, long now)
  {
    final Unanswered waiting = mWaiting;
    if (waiting == null || mRerouting)
      return;
    mWaiting = null;
    if (waiting.mTrip == trip && trip.stands(waiting.mEvent))
      onEvent(trip, waiting.mEvent, now);
  }

  /** Repeats a search that found no network, once there seems to be one and while the problem still stands. */
  private void repeatSearch(@NonNull HvvTrip trip, long now)
  {
    final Unanswered open = mUnanswered;
    if (open == null || mRerouting)
      return;
    if (open.mTrip != trip || !trip.stands(open.mEvent))
      mUnanswered = null;
    else if (now - open.mSince > REPEAT_FOR_MS)
      giveUp(open);
    else if (now - mLastSearchAt >= REPEAT_INTERVAL_MS && HvvNetwork.isConnected())
      startReroute(trip, open.mEvent, open.mProblem, now);
  }

  /** Ends the wait for another connection. After a ride that is gone, the user has to plan again themselves. */
  private void giveUp(@NonNull Unanswered open)
  {
    mUnanswered = null;
    if (open.mEvent.mProblem == HvvTrip.Problem.MISSED || open.mEvent.mProblem == HvvTrip.Problem.CANCELLED)
      HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, open.mProblem.mTitle, open.mProblem.mText, getContentIntent());
  }

  /**
   * Searches the next connections to the destination. When the problem lies after the ride the user is on, the
   * search starts at that ride's next stop at the time the vehicle gets there. Otherwise it starts where the user is.
   *
   * @return whether a search started.
   */
  private boolean startReroute(@NonNull HvvTrip trip, @NonNull HvvTrip.Event event, @NonNull HvvTripText.Lines problem,
                               long now)
  {
    // A ride can only leave without the user once, so that doesn't have to wait.
    final boolean isLeftBehind = event.mProblem == HvvTrip.Problem.LEFT_BEHIND;
    if (mRerouting || sTour == null
        || (!isLeftBehind
            && (mReroutes >= MAX_REROUTES || (mReroutes > 0 && now - mLastRerouteAt < REROUTE_INTERVAL_MS))))
      return false;
    if (isGettingOff() && trip == sTrip)
    {
      searchOtherWayOn(trip, now);
      return true;
    }
    final TransitSource.Destination destination = sTour.getNext();
    final HvvReplan.Board board = event.mRide > trip.getCurrentRide() ? trip.findBoard(now) : null;
    // Inside a shop there may be no position, but it's known where the user is.
    final double[] position = isLeftBehind           ? trip.boardingPoint(event.mRide)
                            : trip.getStay() != null ? whereabouts(now)
                                                     : trip.getSearchPosition(now);
    if (board == null && position == null)
      return false;
    // The connection keeps asking the source that found it. A trip resumed without its source picks one, and so does
    // a trip planned offline. A connection that hasn't begun yet begins no earlier than it was going to.
    final TransitSource known = sSource != null && !sSource.getId().equals(OfflineSource.ID) ? sSource : null;
    final Search search = isLeftBehind
                            ? searchFromStop(trip.rideLeg(event.mRide), position, destination, known)
                            : searchFrom(trip, board, position, destination, trip.getSetOffMillis(now), known);
    if (search.mSource.isMadeUp())
      return false;
    final List<GtiLeg> gone = new ArrayList<>();
    for (int k = trip.getCurrentRide(); k < trip.getRideCount(); k++)
    {
      if (k == event.mRide || trip.rideLeg(k).isCancelled())
        gone.add(trip.rideLeg(k));
    }
    final boolean isWithBike = HvvTourGuide.wayTo(sTour, trip, trip.getStay()) == HvvTour.Way.TRANSIT_WITH_BIKE;
    mRerouting = true;
    mLastSearchAt = now;
    HvvDepartures.execute(() -> {
      HvvConnections.Found answer;
      boolean isOffline = false;
      try
      {
        final TransitSource.Start start = search.mBoard == null
                                            ? search.mStart
                                            : HvvTourPlanner.startAt(search.mSource, search.mBoard, search.mStart);
        final HvvConnections.Found any = HvvConnections.find(search.mSource, start, destination, search.mOptions);
        answer = isWithBike ? BikePlanner.findTrains(this, any, search.mStart, destination, search.mOptions)
                            : HvvTourPlanner.withWalks(this, any, search.mStart, destination, search.mOptions,
                                                       search.mRide, search.mBoard, gone);
        if (answer.mError != null)
          Logger.w(TAG, "Found no other connection: " + answer.mError.getMessage());
        isOffline = HvvTourPlanner.isOffline(answer);
        if (isOffline || HvvTourPlanner.isLeftOut(answer, search.mOptions))
          answer = HvvTourPlanner.findOffline(this, answer, search.mStart, destination, search.mOptions, search.mRide,
                                              search.mBoard, gone);
        // Rather with a line that the user has got off than not at all.
        if (HvvTourPlanner.isLeftOut(answer, search.mOptions))
          answer = HvvTourPlanner.find(this, search.mSource, search.mStart, destination,
                                       search.mOptions.withoutLines(Collections.emptySet()), search.mRide,
                                       search.mBoard, gone);
      }
      catch (RuntimeException e)
      {
        // Without another connection, the user still has this one.
        Logger.e(TAG, "Could not search for another connection", e);
        answer = new HvvConnections.Found(
            null, new GtiException(GtiException.Kind.SERVER, String.valueOf(e.getMessage()), e), search.mSource);
      }
      final HvvConnections.Found found = answer;
      final boolean offline = isOffline;
      runOnMain(() -> onRerouted(trip, event, problem, board, found, offline));
    });
    return true;
  }

  /** @param offline whether the live search found no network, whatever the timetable in the app had to say then. */
  private void onRerouted(@NonNull HvvTrip trip, @NonNull HvvTrip.Event event, @NonNull HvvTripText.Lines problem,
                          @Nullable HvvReplan.Board board, @NonNull HvvConnections.Found found, boolean offline)
  {
    mRerouting = false;
    final long now = System.currentTimeMillis();
    // Stopped meanwhile, or another connection is followed now, and that one may wait for a search of its own.
    if (sTrip != trip || trip != mTrip)
    {
      process(now);
      return;
    }
    final Unanswered open =
        mUnanswered != null && mUnanswered.mTrip == trip && mUnanswered.mEvent == event ? mUnanswered : null;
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
    else if (found.mRoutes != null && event.mProblem == HvvTrip.Problem.LEFT_BEHIND)
      next = HvvReplan.pickFromHere(HvvReplan.withoutRide(found.mRoutes, trip.rideLeg(event.mRide)), new ArrayList<>(),
                                    now);
    else if (found.mRoutes != null)
      next = HvvReplan.pickFromHere(found.mRoutes, trip.getRidesLeft(), now);
    if (next == null)
    {
      if (offline && open == null)
      {
        mUnanswered = new Unanswered(trip, event, problem, now);
        final HvvTripText.Lines lines = HvvTripText.waiting(this, event, problem);
        HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, lines.mTitle, lines.mText, getContentIntent());
      }
      else if (!offline && open != null)
        giveUp(open);
      else if (!offline)
        HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, problem.mTitle, problem.mText, getContentIntent());
      process(now);
      return;
    }
    mUnanswered = null;
    mReroutes++;
    mLastRerouteAt = now;

    final long plannedEnd = trip.getEndMillis();
    // Somebody who waits at a stop has set off.
    final HvvStay stay = event.mProblem == HvvTrip.Problem.LEFT_BEHIND ? null : trip.getStay();
    final List<HvvTrip.Event> first = switchTo(next, stay, found.mSource, now);
    final HvvTrip nextTrip = sTrip;
    // The timetable also helps out where the server has nothing without a line that the user doesn't want to take.
    final HvvTripText.Lines lines = HvvTripText.replanned(
        this, problem, nextTrip, stayOn, plannedEnd, offline && found.mSource.getId().equals(OfflineSource.ID), now);
    HvvAlerts.post(this, HvvTrip.Alert.PROBLEM, lines.mTitle, lines.mText, getContentIntent());
    // The alert above tells the first step already, and an alert to get off would only repeat it.
    first.removeIf(due -> due.mAlert == HvvTrip.Alert.GET_OFF || due.mAlert == HvvTrip.Alert.LEAVE);
    mGuide.onEvents(nextTrip, first, now);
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
    final HvvStay stay = sTrip == null ? null : sTrip.getStay();
    final boolean canMiss = sTrip != null && sTrip.canMissRide(now);
    final String shown = lines.mTitle + '\n' + lines.mText + '\n' + when + '\n' + (stay == null ? -1 : stay.getUntil())
                       + '\n' + canMiss + '\n' + isOnWalk() + '\n' + canGetOff(now) + '\n' + isGettingOff();
    if (shown.equals(mShown))
      return;
    mShown = shown;
    if (HvvAlerts.canPost(this))
      NotificationManagerCompat.from(this).notify(HvvAlerts.TRIP_NOTIFICATION_ID, buildNotification(lines, when));
    // The card on the map and the guide show the same step.
    notifyListeners();
  }

  /**
   * The notification that stays: the step, what comes next, a countdown to the next moment and a button to stop. It
   * comes back when it is swiped away. Android 16 and later also show the countdown in the status bar, and keep the
   * notification on top of the lock screen.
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
            .setRequestPromotedOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setSmallIcon(app.organicmaps.branding.R.drawable.ic_splash)
            .setColor(ContextCompat.getColor(this, R.color.notification))
            .setContentTitle(lines.mTitle)
            .setContentText(newline < 0 ? lines.mText : lines.mText.substring(0, newline))
            .setStyle(new NotificationCompat.BigTextStyle().bigText(lines.mText))
            .setContentIntent(getContentIntent())
            .setDeleteIntent(getShowIntent());
    // Once the ride after a stop has left, there is another button for somebody who is still there.
    final HvvStay stay = sTrip == null || sTrip.isOnBoard() ? null : sTrip.getStay();
    if (stay != null)
    {
      builder.addAction(0, getString(R.string.hvv_stop_go_on), getGoOnIntent());
      if (!stay.isOpen())
        builder.addAction(0, getString(R.string.hvv_stop_longer, HvvTourGuide.LONGER_MIN), getLongerIntent());
    }
    // There is room for three of them.
    if (isGettingOff())
    {
      builder.addAction(0, getString(R.string.hvv_get_off_is_off), getIsOffIntent());
      builder.addAction(0, getString(R.string.hvv_get_off_stay), getStayOnIntent());
    }
    else if (sTrip != null && sTrip.canMissRide(System.currentTimeMillis()))
      builder.addAction(0, getString(R.string.hvv_follow_missed), getMissedIntent());
    else if (stay == null && isOnWalk())
      builder.addAction(0, getString(R.string.hvv_way_blocked), getBlockedIntent());
    if (canGetOff(System.currentTimeMillis()))
      builder.addAction(0, getString(R.string.hvv_get_off), getGetOffIntent());
    builder.addAction(0, getString(R.string.hvv_follow_stop), getStopIntent());
    if (when != GtiLeg.UNKNOWN_TIME && when > System.currentTimeMillis())
      builder.setShowWhen(true).setWhen(when).setUsesChronometer(true).setChronometerCountDown(true);
    else
      builder.setShowWhen(false).setShortCriticalText(currentLine());
    return builder.build();
  }

  /** The line the user is on or heading for, for the status bar while there is nothing to count down to. */
  @Nullable
  private static String currentLine()
  {
    final HvvTrip trip = sTrip;
    if (trip == null || trip.getCurrentRide() >= trip.getRideCount())
      return null;
    return trip.rideLeg(trip.getCurrentRide()).getLine();
  }

  /** Asks the sources for the latest times of the ride the user is on or heading for, and of the one after it. */
  private void refreshIfDue(@NonNull HvvTrip trip, long now)
  {
    final TransitSource source = sSource;
    if (source == null || mRefreshing || now < mNoRefreshBefore)
      return;
    final List<Integer> indices = new ArrayList<>();
    final List<GtiLeg> rides = new ArrayList<>();
    for (int k = trip.getCurrentRide(); k < Math.min(trip.getCurrentRide() + 2, trip.getRideCount()); k++)
    {
      final GtiLeg ride = trip.rideLeg(k);
      final int index = trip.legIndexOf(k);
      final Integer searches = mLiveSearches.get(ride.getTripId());
      final Long last = mRefreshedAt.get(index);
      if ((searches != null && searches >= MAX_LIVE_SEARCHES)
          || (last != null
              && now - last < HvvLiveRides.refreshInterval(ride, sIsWatched && trip.isVehicleShown(k, now), now)))
        continue;
      mRefreshedAt.put(index, now);
      indices.add(index);
      rides.add(ride);
    }
    if (rides.isEmpty())
      return;
    mRefreshing = true;
    HvvLiveRides.execute(() -> {
      final List<GtiLeg> fresh = new ArrayList<>();
      final List<String> unknown = new ArrayList<>();
      boolean tooOften = false;
      for (GtiLeg ride : rides)
      {
        GtiLeg live = null;
        try
        {
          live = HvvLiveRides.latest(this, source, ride);
          if (live == null && HvvLiveRides.isFromTimetable(ride))
            unknown.add(ride.getTripId());
        }
        catch (GtiException | RuntimeException e)
        {
          Logger.w(TAG, "Could not refresh a ride: " + e.getMessage());
          tooOften |= e instanceof GtiException && ((GtiException) e).getKind() == GtiException.Kind.RATE_LIMIT;
        }
        fresh.add(live);
      }
      final long pause = tooOften ? RATE_LIMIT_MS : 0;
      runOnMain(() -> {
        mRefreshing = false;
        mNoRefreshBefore = System.currentTimeMillis() + pause;
        for (String id : unknown)
        {
          final Integer searches = mLiveSearches.get(id);
          mLiveSearches.put(id, searches == null ? 1 : searches + 1);
        }
        if (sTrip != trip || trip != mTrip)
          return;
        boolean moved = false;
        for (int i = 0; i < fresh.size(); i++)
        {
          // The user may turn out to be on another vehicle meanwhile.
          final String id = trip.getLegs().get(indices.get(i)).getTripId();
          if (fresh.get(i) != null && Objects.equals(id, rides.get(i).getTripId()))
            moved |= trip.setLeg(indices.get(i), fresh.get(i));
        }
        if (moved)
          drawFollowed();
        process(System.currentTimeMillis());
        notifyListeners();
      });
    });
  }

  /** Looks up in the map which exit each walk after a ride leaves its station by, and where to get on for it. */
  private void findExits(@NonNull HvvTrip trip)
  {
    final List<Integer> rides = new ArrayList<>();
    final List<Integer> walkIndices = new ArrayList<>();
    final List<GtiLeg[]> walks = new ArrayList<>();
    for (int k = 0; k < trip.getRideCount(); k++)
    {
      final GtiLeg walk = trip.walkAfter(k);
      if (walk == null)
        continue;
      rides.add(k);
      walkIndices.add(trip.walkIndexAfter(k));
      walks.add(new GtiLeg[] {trip.rideLeg(k), walk, k + 1 < trip.getRideCount() ? trip.rideLeg(k + 1) : null});
    }
    if (walks.isEmpty())
      return;
    HvvDepartures.execute(() -> {
      final List<String> exits = new ArrayList<>();
      final List<HvvPlatforms.Part> parts = new ArrayList<>();
      for (GtiLeg[] walk : walks)
      {
        HvvExits.Entrance exit = null;
        HvvPlatforms.Part part = null;
        try
        {
          exit = findExit(walk[0], walk[1], walk[2]);
          part = findPart(walk[0], walk[1], walk[2], exit);
        }
        catch (RuntimeException e)
        {
          Logger.e(TAG, "Could not find an exit", e);
        }
        exits.add(exit == null ? null : exit.getLabel());
        parts.add(part);
      }
      runOnMain(() -> {
        if (sTrip != trip || trip != mTrip)
          return;
        for (int i = 0; i < exits.size(); i++)
        {
          trip.setExit(walkIndices.get(i), exits.get(i));
          trip.setPart(rides.get(i), parts.get(i));
        }
        process(System.currentTimeMillis());
        notifyListeners();
      });
    });
  }

  @Nullable
  private static HvvExits.Entrance findExit(@NonNull GtiLeg ride, @NonNull GtiLeg walk, @Nullable GtiLeg nextRide)
  {
    // The entrances around the stop where the ride ends.
    final double[] path = ride.getPath().length >= 2 ? ride.getPath() : walk.getPath();
    if (path.length < 2)
      return null;
    final boolean fromRide = path == ride.getPath();
    final double lat = fromRide ? path[path.length - 2] : path[0];
    final double lon = fromRide ? path[path.length - 1] : path[1];
    final String[] fields = HvvRouteLayer.nativeGetStationEntrances(lat, lon, HvvExits.SEARCH_RADIUS_M);
    return HvvExits.find(HvvExits.parse(fields), ride, walk, nextRide);
  }

  /** The part of the train to get on for a short way to an exit, or to the next train if the walk stays inside. */
  @Nullable
  private static HvvPlatforms.Part findPart(@NonNull GtiLeg ride, @NonNull GtiLeg walk, @Nullable GtiLeg nextRide,
                                            @Nullable HvvExits.Entrance exit)
  {
    final double[] line = ride.getPath();
    if (line.length < 4 || !HvvPlatforms.isCityTrain(ride) || "CHANGE_SAME_PLATFORM".equals(walk.getType()))
      return null;
    final double[] to;
    final boolean isExit = exit != null || walk.getSurfacePoint() != null;
    if (exit != null)
      to = new double[] {exit.mLat, exit.mLon};
    else if (isExit)
      to = walk.getSurfacePoint();
    else if (nextRide != null && "TRAIN".equals(nextRide.getType()) && nextRide.getPath().length >= 2)
      to = nextRide.getPath();
    else
      return null;
    final double[] platforms =
        HvvRouteLayer.nativeGetPlatforms(line[line.length - 2], line[line.length - 1], HvvPlatforms.SEARCH_RADIUS_M);
    return HvvPlatforms.partFor(ride, HvvPlatforms.parse(platforms), to, isExit);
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
      mContentIntent = PendingIntent.getActivity(this, HvvAlerts.TRIP_NOTIFICATION_ID, intent,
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

  @NonNull
  private PendingIntent getGoOnIntent()
  {
    if (mGoOnIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_GO_ON);
      mGoOnIntent = PendingIntent.getService(this, 3, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mGoOnIntent;
  }

  @NonNull
  private PendingIntent getMissedIntent()
  {
    if (mMissedIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_MISSED);
      mMissedIntent = PendingIntent.getService(this, 5, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mMissedIntent;
  }

  @NonNull
  private PendingIntent getBlockedIntent()
  {
    if (mBlockedIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_BLOCKED);
      mBlockedIntent = PendingIntent.getService(this, 6, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mBlockedIntent;
  }

  @NonNull
  private PendingIntent getGetOffIntent()
  {
    if (mGetOffIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_GET_OFF);
      mGetOffIntent = PendingIntent.getService(this, 7, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mGetOffIntent;
  }

  @NonNull
  private PendingIntent getIsOffIntent()
  {
    if (mIsOffIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_IS_OFF);
      mIsOffIntent = PendingIntent.getService(this, 8, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mIsOffIntent;
  }

  @NonNull
  private PendingIntent getStayOnIntent()
  {
    if (mStayOnIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_STAY_ON);
      mStayOnIntent = PendingIntent.getService(this, 9, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mStayOnIntent;
  }

  @NonNull
  private PendingIntent getLongerIntent()
  {
    if (mLongerIntent == null)
    {
      final Intent intent = new Intent(this, HvvTripService.class).setAction(ACTION_STAY_LONGER);
      mLongerIntent = PendingIntent.getService(this, 4, intent, PendingIntent.FLAG_UPDATE_CURRENT | immutable());
    }
    return mLongerIntent;
  }
}
