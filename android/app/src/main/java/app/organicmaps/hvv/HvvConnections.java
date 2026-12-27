package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.TextUtils;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The public transport connections of route planning: the last search, the connection picked among its answers, and
 * its drawing on the map. They stay as they are while the planning sheet is closed and opened again, and a new search
 * replaces them. The time to search for, the choice of trains, whether to plan offline and how long the user stays at
 * the stops on the way are kept here too.
 *
 * <p>The picked connection can be followed. That starts a trip of its own, and the trip goes on whatever is searched
 * or picked here afterward.
 *
 * <p>The timetable on the phone answers within a moment, and a server takes a second or more. So where the timetable
 * can plan the trip too, its connections are there first, and the live ones take their place once they are in.
 *
 * <p>Everything here runs on the main thread, except the requests, which share the departures' background thread, and
 * the search on the timetable, which has one of its own.
 */
public final class HvvConnections
{
  public interface Listener
  {
    void onConnectionsChanged();
  }

  private static final String TAG = HvvConnections.class.getSimpleName();
  public static final int MAX_CONNECTIONS = 4;
  /** A connection that left longer ago than this is not picked on its own. */
  private static final long PICK_SLACK_MS = 60_000;
  /** Following can start this long before a connection leaves. It keeps the position on for all that time. */
  private static final long MAX_START_AHEAD_MS = 60 * 60_000L;
  /** The servers aren't asked again for this long, even if they only know connections that have left. */
  private static final long MIN_AGE_MS = 60_000;
  /** For this long after a connection was shown on the map, it goes along when the panel grows or shrinks. */
  private static final long SETTLE_MS = 1_500;
  /** How many minutes the user stays at a stop that they haven't been asked about. */
  static final int USUAL_STAY = 10;
  private static final String PREFS_NAME = "hvv_connections";
  private static final String PREF_REGIONAL_ONLY = "regional_only";

  /** The time the connections are searched for, or 0 for now, and whether it is the time to arrive by. */
  private static long sTimeMillis;
  private static boolean sArriveBy;
  /** Whether to plan without internet, on the timetable in the app or with the app's own routing. */
  private static boolean sOffline;
  /** What the user does with their bicycle on the way. */
  @NonNull
  private static BikeUse sBikeUse = BikeUse.NONE;
  /** Whether the connections come from the timetable on the phone because the server couldn't be reached. */
  private static boolean sIsWithoutServer;
  /** Whether the connections come from the timetable on the phone while the live ones are still on their way. */
  private static boolean sIsEarly;
  /** What keeps the timetable from planning the route offline. The app's own routing plans it then. */
  @NonNull
  private static OfflineSource.Obstacle sObstacle = OfflineSource.Obstacle.NONE;

  /** How many minutes the user stays at the stops of this planning, by the stops' keys. */
  private static final java.util.Map<String, Integer> sStays = new HashMap<>();

  private static final ExecutorService sTimetable = Executors.newSingleThreadExecutor();
  private static final List<Listener> sListeners = new ArrayList<>();
  @Nullable
  private static List<HvvPlan> sPlans;
  @Nullable
  private static GtiException sError;
  /** The place on the way that no connection was found to, or null. */
  @Nullable
  private static TransitSource.Destination sMissing;
  /** Whether there is no way to get through the stops and to the goal by the time to arrive by. */
  private static boolean sIsTooLate;
  private static boolean sLoading;
  /** The places that the connections lead to. */
  @Nullable
  private static HvvTour sTour;
  private static boolean sCanLeaveOutLongDistance;
  /** Who the connections come from, and where the credit for them links to. */
  @Nullable
  private static String sCreditName;
  @Nullable
  private static String sCreditUrl;
  /** The connection drawn on the map, or -1. */
  private static int sSelected = -1;
  /** Whether the user has picked it. Otherwise it is there because it is the best one. */
  private static boolean sIsPicked;
  /** When the last search began, by the clock that never jumps. */
  private static long sSearchedMs;
  /** When the map last moved to show a connection, by the clock that never jumps. */
  private static long sFramedMs;
  /** The last good connection of the night, or null if it isn't known or if there is none. */
  @Nullable
  private static HvvNight.Last sLast;
  /** Where the connections of the last search begin. */
  private static double sFromLat;
  private static double sFromLon;
  /** Whether the legs of the picked connection are listed. */
  private static boolean sExpanded;
  /** Grows with every search, so that a late answer to an earlier one is dropped. */
  private static volatile int sGeneration;

  private HvvConnections() {}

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

  public static boolean isLoading()
  {
    return sLoading;
  }

  @Nullable
  static List<HvvPlan> getPlans()
  {
    return sPlans;
  }

  /** The stops of the last search and its goal, or null. */
  @Nullable
  static HvvTour getTour()
  {
    return sTour;
  }

  /** The place on the way that no connection was found to, or null. */
  @Nullable
  static TransitSource.Destination getMissing()
  {
    return sMissing;
  }

  /** Whether there is no way to get through the stops and to the goal by the time to arrive by. */
  static boolean isTooLate()
  {
    return sIsTooLate;
  }

  /**
   * The stop whose unknown length of stay keeps the connections from being planned, or null. Arriving by a time takes
   * planning backward, and that needs to know how long the user stays.
   */
  @Nullable
  static HvvTour.Stop getUnclearStay()
  {
    if (sTour == null || !isArriveBy())
      return null;
    for (HvvTour.Stop stop : sTour.getStops())
    {
      if (stop.isOpen())
        return stop;
    }
    return null;
  }

  /** How many minutes the user stays at a stop, or {@link HvvTour#OPEN}. */
  static int getStay(@NonNull String stopKey)
  {
    final Integer minutes = sStays.get(stopKey);
    return minutes == null ? USUAL_STAY : minutes;
  }

  /** Whether the user has been asked how long they stay at a stop. */
  static boolean knowsStay(@NonNull String stopKey)
  {
    return sStays.containsKey(stopKey);
  }

  /** Sets how long the user stays at a stop. The next search counts with it. */
  @MainThread
  static void setStay(@NonNull String stopKey, int minutes)
  {
    sStays.put(stopKey, minutes);
  }

  @MainThread
  static void forgetStays()
  {
    sStays.clear();
  }

  @Nullable
  public static GtiException getError()
  {
    return sError;
  }

  @Nullable
  public static String getCreditName()
  {
    return sCreditName;
  }

  @Nullable
  public static String getCreditUrl()
  {
    return sCreditUrl;
  }

  public static int getSelected()
  {
    return sSelected;
  }

  public static boolean isExpanded()
  {
    return sExpanded;
  }

  /** The connection drawn on the map, or null. */
  @Nullable
  static HvvPlan getSelectedPlan()
  {
    return sPlans == null || sSelected < 0 || sSelected >= sPlans.size() ? null : sPlans.get(sSelected);
  }

  /** The time the connections are searched for, or 0 for now. */
  public static long getTimeMillis()
  {
    return sTimeMillis;
  }

  /** The time the connections are searched for, also when that is now. */
  static long getTravelMillis()
  {
    return sTimeMillis != 0 ? sTimeMillis : System.currentTimeMillis();
  }

  /** Whether the time is the one to arrive by rather than to leave at. */
  public static boolean isArriveBy()
  {
    return sArriveBy;
  }

  /** Sets the time for the next search: a moment to leave at or to arrive by, or 0 for leaving now. */
  @MainThread
  public static void setTime(long millis, boolean arriveBy)
  {
    sTimeMillis = millis;
    sArriveBy = arriveBy && millis != 0;
  }

  /** Whether to plan without internet. Route planning plans with live data again each time it opens. */
  public static boolean isOffline()
  {
    return sOffline;
  }

  @MainThread
  public static void setOffline(boolean offline)
  {
    sOffline = offline;
  }

  /** What the user does with their bicycle on the way. Route planning begins without it each time it opens. */
  @NonNull
  static BikeUse getBikeUse()
  {
    return sBikeUse;
  }

  @MainThread
  static void setBikeUse(@NonNull BikeUse use)
  {
    sBikeUse = use;
  }

  /** Whether the connections come from the timetable on the phone because the server couldn't be reached. */
  static boolean isWithoutServer()
  {
    return sIsWithoutServer;
  }

  /** Whether the connections come from the timetable on the phone while the live ones are still on their way. */
  static boolean isEarly()
  {
    return sIsEarly;
  }

  @NonNull
  static OfflineSource.Obstacle getObstacle()
  {
    return sObstacle;
  }

  @MainThread
  static void setObstacle(@NonNull OfflineSource.Obstacle obstacle)
  {
    sObstacle = obstacle;
  }

  /** Does something with the timetable on the phone, after the searches there that have been asked for before. */
  static void onTimetable(@NonNull Runnable task)
  {
    sTimetable.execute(task);
  }

  /** Whether only the trains that the Deutschlandticket covers count. The choice is kept. */
  public static boolean isRegionalOnly(@NonNull Context context)
  {
    return prefs(context).getBoolean(PREF_REGIONAL_ONLY, false);
  }

  public static void setRegionalOnly(@NonNull Context context, boolean regionalOnly)
  {
    prefs(context).edit().putBoolean(PREF_REGIONAL_ONLY, regionalOnly).apply();
  }

  /** The options for a search now: the chosen time, and the choice of trains. */
  @NonNull
  static TransitSource.Options options(@NonNull Context context)
  {
    return new TransitSource.Options(sTimeMillis, sArriveBy, isRegionalOnly(context));
  }

  /** Whether one of the sources of the connections can leave out the long-distance trains. */
  public static boolean canLeaveOutLongDistance()
  {
    return sCanLeaveOutLongDistance;
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }

  /**
   * Starts a search for the connections from a position through the stops of a tour to its goal. It replaces any
   * earlier search and removes the connection drawn for that one. GTI only knows the HVV area, so when it finds no
   * connection, Transitous is asked instead. Without a network, the timetable on the phone has to do.
   *
   * @param onDone runs on the main thread once the answer or an error is in. It doesn't run for a search that another
   *     one or {@link #reset} replaced.
   */
  @MainThread
  static void search(@NonNull Context context, double fromLat, double fromLon, @NonNull HvvTour tour,
                     @NonNull TransitSource.Options options, @NonNull Runnable onDone)
  {
    final Context app = context.getApplicationContext();
    final boolean offline = sOffline;
    final LockedBike bike = LockedBike.get(app);
    // Nobody takes their bicycle on trains with stops on the way, and nobody gets one back that isn't locked anywhere.
    if ((sBikeUse == BikeUse.TAKE && tour.hasStops()) || (sBikeUse == BikeUse.PICK_UP && bike == null))
      sBikeUse = BikeUse.NONE;
    final BikeUse use = sBikeUse;
    final TransitSource.Destination toBike = use == BikeUse.PICK_UP ? bike.asPlace(app) : null;
    final TransitSource source = sourceFor(app, offline, fromLat, fromLon, tour.getNext().mLat, tour.getNext().mLon);
    clearRoute();
    sPlans = null;
    sError = null;
    sMissing = null;
    sIsTooLate = false;
    sIsWithoutServer = false;
    sIsEarly = false;
    sIsPicked = false;
    sLoading = true;
    sSearchedMs = SystemClock.elapsedRealtime();
    sLast = null;
    sFromLat = fromLat;
    sFromLon = fromLon;
    sTour = tour;
    setSources(Collections.singletonList(source));
    sExpanded = false;
    final int generation = ++sGeneration;
    final OfflineVehicles.Vehicle vehicle = HvvAboard.getVehicle(app, System.currentTimeMillis());
    HvvAboard.look(app);
    notifyListeners();
    if (getUnclearStay() != null)
    {
      UiThread.runLater(() -> onSearched(generation, null, false, onDone));
      return;
    }

    if (!offline && use == BikeUse.NONE && !source.isMadeUp())
      sTimetable.execute(() -> {
        if (!canPlanOffline(app, fromLat, fromLon, tour, options.mTimeMillis))
          return;
        final HvvPlanner.Result early = plan(app, use, true, vehicle, fromLat, fromLon, tour, null, options);
        UiThread.run(() -> onFoundEarly(generation, early, onDone));
      });

    HvvDepartures.execute(() -> {
      final HvvPlanner.Result live = plan(app, use, offline, vehicle, fromLat, fromLon, tour, toBike, options);
      final boolean isUnreachable =
          !offline && live.mError != null && live.mError.getKind() == GtiException.Kind.NETWORK;
      final HvvPlanner.Result planned =
          isUnreachable ? plan(app, use, true, vehicle, fromLat, fromLon, tour, toBike, options) : null;
      final boolean isWithoutServer = planned != null && planned.mPlans != null && !planned.mPlans.isEmpty();
      final HvvPlanner.Result result = isWithoutServer ? planned : live;
      UiThread.run(() -> onSearched(generation, result, isWithoutServer, onDone));
      if (use == BikeUse.NONE && vehicle == null && result.mPlans != null && !result.mPlans.isEmpty()
          && !tour.hasStops() && !options.mArriveBy)
        searchLast(app, offline || isWithoutServer, generation, TransitSource.Start.atPoint(fromLat, fromLon),
                   tour.getGoal(), options);
    });
  }

  /** Whether the timetable on the phone can plan the way through all places of a tour. */
  @WorkerThread
  private static boolean canPlanOffline(@NonNull Context context, double fromLat, double fromLon, @NonNull HvvTour tour,
                                        long time)
  {
    final TransitSource.Destination goal = tour.getGoal();
    boolean can = OfflineSource.canPlan(context, fromLat, fromLon, goal.mLat, goal.mLon, time);
    for (HvvTour.Stop stop : tour.getStops())
      can &= OfflineSource.canPlan(context, stop.mPlace.mLat, stop.mPlace.mLon, goal.mLat, goal.mLon, time);
    return can;
  }

  /**
   * Plans the ways for a search.
   *
   * @param offline whether only the timetable on the phone counts.
   * @param vehicle what the user is on, or null.
   * @param toBike where the user picks up their bicycle on the way, or null.
   */
  @WorkerThread
  @NonNull
  private static HvvPlanner.Result plan(@NonNull Context context, @NonNull BikeUse use, boolean offline,
                                        @Nullable OfflineVehicles.Vehicle vehicle, double fromLat, double fromLon,
                                        @NonNull HvvTour tour, @Nullable TransitSource.Destination toBike,
                                        @NonNull TransitSource.Options options)
  {
    final long now = System.currentTimeMillis();
    final HvvPlanner.Finder transit = (from, to, when) ->
    {
      final TransitSource asked = sourceFor(context, offline, from.mLat, from.mLon, to.mLat, to.mLon);
      final Found any = find(asked, from, to, when);
      // Nobody walks from one station to another with a bicycle that they could ride.
      final Found walked = use == BikeUse.TAKE
                             ? any
                             : HvvTourPlanner.withWalks(context, any, from, to, when, null, null, new ArrayList<>());
      // Only the first way of all begins now, and somebody on their bicycle is there soon enough.
      final Found found = when.mTimeMillis != 0 || use == BikeUse.TAKE || use == BikeUse.LOCK
                            ? walked
                            : HvvTourPlanner.withHurry(context, walked, from, to, when, now);
      return tour.hasStops() || use == BikeUse.PICK_UP ? orOnFoot(found, from, to, when) : found;
    };
    if (use == BikeUse.LOCK || use == BikeUse.TAKE)
      return BikePlanner.plan(context, use, offline, fromLat, fromLon, tour, options, transit, now);
    final TransitSource source =
        sourceFor(context, offline, fromLat, fromLon, tour.getNext().mLat, tour.getNext().mLon);
    final HvvPlanner.Finder byBike =
        (from, to, when) -> new Found(BikeWays.MAPS.find(from, to, when, now), null, source);
    final HvvTour whole = toBike == null ? tour : tour.withBike(toBike, BikePlanner.GET_MIN, fromLat, fromLon);
    final HvvPlanner.Finder onBoard =
        vehicle == null ? null
                        : (from, to, when) -> HvvTourPlanner.findOnBoard(context, offline, vehicle, to, when, now);
    return HvvPlanner.plan(onBoard, transit, byBike, fromLat, fromLon, whole, options, now);
  }

  /** Searches the last good connection of the night, as long as nobody searches anything else. */
  @WorkerThread
  private static void searchLast(@NonNull Context context, boolean offline, int generation,
                                 @NonNull TransitSource.Start from, @NonNull TransitSource.Destination to,
                                 @NonNull TransitSource.Options options)
  {
    final long time = options.mTimeMillis != 0 ? options.mTimeMillis : System.currentTimeMillis();
    if (!HvvNight.isEvening(time, ZoneId.systemDefault()))
      return;
    // The timetable on the phone answers at once, and nobody knows the delays of the night in the evening.
    final TransitSource source = OfflineSource.canPlan(context, from.mLat, from.mLon, to.mLat, to.mLon, time)
                                   ? TransitSource.offline(context)
                                   : sourceFor(context, offline, from.mLat, from.mLon, to.mLat, to.mLon);
    if (source.isMadeUp())
      return;
    try
    {
      final HvvNight.Last last = HvvNight.find(leave -> {
        if (generation != sGeneration)
          throw new GtiException(GtiException.Kind.SERVER, "Another search has begun");
        return source.getRoutes(from, to, MAX_CONNECTIONS, options.leavingAt(leave));
      }, time, ZoneId.systemDefault());
      if (last == null)
        return;
      final List<GtiRoute> routes = HvvCurbs.apply(Collections.singletonList(last.mRoute), from, to, source);
      final HvvNight.Last found = routes.isEmpty() ? last : new HvvNight.Last(routes.get(0), last.mNext);
      UiThread.run(() -> {
        if (generation != sGeneration)
          return;
        sLast = found;
        notifyListeners();
      });
    }
    catch (GtiException | RuntimeException e)
    {
      Logger.w(TAG, "Could not find the last connection of the night", e);
    }
  }

  /** The last good connection of the night, or null if it isn't known, or if there are good ones all night. */
  @Nullable
  static HvvNight.Last getLast()
  {
    return sLast;
  }

  static double getFromLat()
  {
    return sFromLat;
  }

  static double getFromLon()
  {
    return sFromLon;
  }

  @NonNull
  private static TransitSource sourceFor(@NonNull Context context, boolean offline, double fromLat, double fromLon,
                                         double toLat, double toLon)
  {
    return offline ? TransitSource.offline(context) : TransitSource.forTrip(context, fromLat, fromLon, toLat, toLon);
  }

  /** The way on foot if a source finds none between two places close by, as a stop often is to the next one. */
  @WorkerThread
  @NonNull
  private static Found orOnFoot(@NonNull Found found, @NonNull TransitSource.Start from,
                                @NonNull TransitSource.Destination to, @NonNull TransitSource.Options options)
  {
    final boolean isNone = found.mRoutes != null
                             ? found.mRoutes.isEmpty()
                             : found.mError != null && found.mError.getKind() == GtiException.Kind.NO_ROUTE;
    final long time = options.mTimeMillis != 0 ? options.mTimeMillis : System.currentTimeMillis();
    final GtiRoute walk = isNone ? HvvTourPlanner.walk(from.mLat, from.mLon, from.mStopName, to, time) : null;
    if (walk == null)
      return found;
    final GtiLeg leg = walk.getLegs().get(0);
    final long early = options.mArriveBy ? leg.getArrivalMillis() - leg.getDepartureMillis() : 0;
    return new Found(Collections.singletonList(new GtiRoute(Collections.singletonList(leg.shiftedBy(-early)), -1)),
                     null, found.mSource);
  }

  /** The connections that a search found, the error it ended with, and the source that answered it. */
  static final class Found
  {
    @Nullable
    final List<GtiRoute> mRoutes;
    @Nullable
    final GtiException mError;
    @NonNull
    final TransitSource mSource;

    Found(@Nullable List<GtiRoute> routes, @Nullable GtiException error, @NonNull TransitSource source)
    {
      mRoutes = routes;
      mError = error;
      mSource = source;
    }
  }

  /** Searches with the source, and with Transitous after GTI when GTI finds nothing or fails on its side. */
  @WorkerThread
  @NonNull
  static Found find(@NonNull TransitSource source, @NonNull TransitSource.Start from,
                    @NonNull TransitSource.Destination to, @NonNull TransitSource.Options options)
  {
    return find(source, TransitSource.fallbackFor(source), from, to, options);
  }

  /**
   * Searches with the source, and with the fallback if there is one and the source finds nothing or fails on its
   * side. A rejected login is shown as it is, so that it can be fixed, and without a network the fallback can't
   * answer either.
   */
  @VisibleForTesting
  @WorkerThread
  @NonNull
  static Found find(@NonNull TransitSource source, @Nullable TransitSource fallback,
                    @NonNull TransitSource.Start from, @NonNull TransitSource.Destination to,
                    @NonNull TransitSource.Options options)
  {
    final Found first = findWith(source, from, to, options);
    final GtiException error = first.mError;
    final boolean fallBack = first.mRoutes != null ? first.mRoutes.isEmpty()
                                                   : error != null && error.getKind() != GtiException.Kind.AUTH
                                                         && error.getKind() != GtiException.Kind.NETWORK;
    if (fallback == null || !fallBack)
      return first;
    // GTI's stops mean nothing to Transitous, so it starts from where the stop lies.
    final TransitSource.Start point = TransitSource.Start.atPoint(from.mLat, from.mLon);
    return findWith(fallback, from.mStopId == null ? from : point, to, options);
  }

  @WorkerThread
  @NonNull
  private static Found findWith(@NonNull TransitSource source, @NonNull TransitSource.Start from,
                                @NonNull TransitSource.Destination to, @NonNull TransitSource.Options options)
  {
    try
    {
      final List<GtiRoute> routes = options.leaveOut(source.getRoutes(from, to, MAX_CONNECTIONS, options));
      return new Found(HvvCurbs.apply(routes, from, to, source), null, source);
    }
    catch (GtiException e)
    {
      return new Found(null, e, source);
    }
    catch (RuntimeException e)
    {
      // An answer that the parsers didn't expect must not take the app down.
      Logger.e(TAG, "The connection search failed", e);
      return new Found(null, new GtiException(GtiException.Kind.SERVER, String.valueOf(e.getMessage()), e), source);
    }
  }

  /** Shows what the timetable has if the server isn't faster. Finding nothing there doesn't mean anything yet. */
  @MainThread
  private static void onFoundEarly(int generation, @NonNull HvvPlanner.Result result, @NonNull Runnable onDone)
  {
    if (generation != sGeneration || !sLoading || result.mPlans == null || result.mPlans.isEmpty())
      return;
    sLoading = false;
    sIsEarly = true;
    show(result, null);
    notifyListeners();
    onDone.run();
  }

  /**
   * @param result what the search has found, or null if there was nothing to search yet.
   * @param isWithoutServer whether it comes from the timetable, since the server couldn't be reached.
   */
  @MainThread
  private static void onSearched(int generation, @Nullable HvvPlanner.Result result, boolean isWithoutServer,
                                 @NonNull Runnable onDone)
  {
    if (generation != sGeneration)
      return;
    final HvvPlan before = sIsEarly ? getSelectedPlan() : null;
    // A server that reports an error is of no more help than none. Only the login is the user's to put right.
    final boolean keepsEarly = sIsEarly && result != null && result.mError != null
                            && result.mError.getKind() != GtiException.Kind.AUTH
                            && result.mError.getKind() != GtiException.Kind.NO_ROUTE;
    sLoading = false;
    sIsEarly = false;
    sIsWithoutServer = isWithoutServer || keepsEarly;
    // Whoever hasn't been asked by now has seen how long they stay in the list.
    if (sTour != null)
    {
      for (HvvTour.Stop stop : sTour.getStops())
        sStays.putIfAbsent(stop.mPlace.mKey, stop.mMinutes);
    }
    if (result != null && !keepsEarly)
      show(result, before);
    notifyListeners();
    onDone.run();
  }

  /**
   * Puts the connections of a search into the list and draws the best one, or the one that the user has picked among
   * the early ones.
   *
   * @param before the connection of the timetable that is on the map already, or null.
   */
  @MainThread
  private static void show(@NonNull HvvPlanner.Result result, @Nullable HvvPlan before)
  {
    final boolean wasPicked = sIsPicked;
    final boolean wasExpanded = sExpanded;
    final long now = System.currentTimeMillis();
    sPlans = result.mPlans == null ? null : bestFirst(result.mPlans, sArriveBy, now);
    sError = result.mError;
    sMissing = result.mMissing;
    sIsTooLate = result.mIsTooLate;
    setSources(result.mSources);
    final List<GtiRoute> routes = new ArrayList<>();
    for (HvvPlan plan : sPlans == null ? Collections.<HvvPlan>emptyList() : sPlans)
      routes.add(plan.getWhole());
    final int same = before == null ? -1 : indexOfSame(routes, before.getWhole());
    final int pick = wasPicked && same >= 0 ? same : sPlans == null ? -1 : pickFirst(sPlans, now);
    if (pick < 0)
    {
      clearRoute();
      return;
    }
    // The map only moves for another connection.
    sSelected = draw(routes.get(pick), before == null || pick != same) ? pick : -1;
    sIsPicked = wasPicked && pick == same;
    sExpanded = wasExpanded && pick == same;
  }

  /** The place in a list of the connection that has the same rides, or -1. */
  @VisibleForTesting
  static int indexOfSame(@NonNull List<GtiRoute> routes, @NonNull GtiRoute route)
  {
    final List<GtiLeg> rides = route.getRides();
    for (int i = 0; i < routes.size(); i++)
    {
      final List<GtiLeg> others = routes.get(i).getRides();
      boolean isSame = others.size() == rides.size();
      for (int j = 0; isSame && j < rides.size(); j++)
        isSame = HvvLiveRides.isSameRide(others.get(j), rides.get(j));
      if (isSame)
        return i;
    }
    return -1;
  }

  /** Credits every source that has part in the connections. */
  private static void setSources(@NonNull List<TransitSource> sources)
  {
    if (sources.isEmpty())
      return;
    final List<String> names = new ArrayList<>();
    sCreditUrl = null;
    sCanLeaveOutLongDistance = false;
    for (TransitSource source : sources)
    {
      final String name = source.getCreditName();
      if (name != null && !names.contains(name))
        names.add(name);
      if (sCreditUrl == null)
        sCreditUrl = source.getCreditUrl();
      sCanLeaveOutLongDistance |= source.canLeaveOutLongDistance();
    }
    sCreditName = names.isEmpty() ? null : TextUtils.join(", ", names);
  }

  /**
   * Sorts connections so that the best one comes first. It is the one that gets there first, or the one that leaves
   * last if the user wants to be there by a time. A change counts as {@link GtiRoute#CHANGE_COST_MS}, and of two that
   * are equally good, the one that leaves later wins. Those that nobody can take anymore come last.
   */
  @VisibleForTesting
  @NonNull
  static List<HvvPlan> bestFirst(@NonNull List<HvvPlan> plans, boolean arriveBy, long now)
  {
    final List<HvvPlan> sorted = new ArrayList<>(plans);
    Collections.sort(sorted, (a, b) -> {
      final int byChance = Boolean.compare(canTake(b, now), canTake(a, now));
      if (byChance != 0)
        return byChance;
      final int byStart = Long.compare(b.getWeighedStart(), a.getWeighedStart());
      final int byEnd = Long.compare(a.getWeighedEnd(), b.getWeighedEnd());
      return arriveBy || byEnd == 0 ? byStart : byEnd;
    });
    return sorted;
  }

  /** Whether a connection runs and hasn't left yet. */
  private static boolean canTake(@NonNull HvvPlan plan, long now)
  {
    final long time = plan.getLastChanceMillis();
    return !plan.getWhole().isCancelled() && (time == GtiLeg.UNKNOWN_TIME || time >= now - PICK_SLACK_MS);
  }

  /** The first connection that can still be taken, or the first one if none can, or -1 if there are none. */
  @VisibleForTesting
  static int pickFirst(@NonNull List<HvvPlan> plans, long now)
  {
    for (int i = 0; i < plans.size(); i++)
    {
      if (canTake(plans.get(i), now))
        return i;
    }
    return plans.isEmpty() ? -1 : 0;
  }

  /**
   * Whether the picked connection has left while the user was still looking at it, or has been left if they are on
   * board already. Others take its place by now.
   */
  @MainThread
  static boolean hasLeft()
  {
    final HvvPlan plan = getSelectedPlan();
    if (plan == null || sLoading || sTimeMillis != 0 || SystemClock.elapsedRealtime() - sSearchedMs < MIN_AGE_MS)
      return false;
    final long time = plan.getLastChanceMillis();
    return time != GtiLeg.UNKNOWN_TIME && time < System.currentTimeMillis() - PICK_SLACK_MS;
  }

  /** Whether the picked connection leaves so late that following it now makes no sense. */
  @MainThread
  static boolean isForLater()
  {
    final HvvPlan plan = getSelectedPlan();
    final long start = plan == null ? GtiLeg.UNKNOWN_TIME : plan.mFirst.getStartMillis();
    return start != GtiLeg.UNKNOWN_TIME && start - System.currentTimeMillis() > MAX_START_AHEAD_MS;
  }

  /** Whether the user can be reminded of the picked connection. The reminder knows no stops on the way and no bike. */
  @MainThread
  static boolean canRemind()
  {
    return getSelectedPlan() != null && sTour != null && !sTour.hasStops() && sBikeUse == BikeUse.NONE;
  }

  /** Whether the user will be reminded of the picked connection. */
  @MainThread
  static boolean isReminderSet(@NonNull Context context)
  {
    final HvvPlan plan = getSelectedPlan();
    return plan != null && TripReminder.isSet(context, plan.getWhole());
  }

  /** Reminds the user of the picked connection, or doesn't anymore. */
  @MainThread
  static void toggleReminder(@NonNull Context context)
  {
    final HvvPlan plan = getSelectedPlan();
    if (plan == null || sPlans == null || sTour == null || !canRemind())
      return;
    final GtiRoute route = plan.getWhole();
    if (TripReminder.isSet(context, route))
      TripReminder.remove(context, route);
    else
    {
      final long arriveBy =
          sArriveBy ? Math.max(sTimeMillis, route.getEndMillis()) : TripReminder.latestArrival(route, sPlans);
      TripReminder.set(context, route, arriveBy, sFromLat, sFromLon, sTour.getGoal());
    }
    notifyListeners();
  }

  /** Forgets the search and removes its connection from the map. Route planning does this when it closes. */
  @MainThread
  public static void reset()
  {
    clearRoute();
    sPlans = null;
    sError = null;
    sMissing = null;
    sIsTooLate = false;
    sIsWithoutServer = false;
    sIsEarly = false;
    sIsPicked = false;
    sLoading = false;
    sLast = null;
    sTour = null;
    sCanLeaveOutLongDistance = false;
    sCreditName = null;
    sCreditUrl = null;
    sExpanded = false;
    sGeneration++;
    notifyListeners();
  }

  /**
   * Draws a connection on the map in place of the one drawn before and shows the whole of it. Picking the one drawn
   * already lists its legs or hides them again.
   */
  @MainThread
  public static void select(int index)
  {
    if (sPlans == null || index < 0 || index >= sPlans.size())
      return;
    sIsPicked = true;
    if (index == sSelected)
      sExpanded = !sExpanded;
    else
    {
      sSelected = draw(sPlans.get(index).getWhole(), true) ? index : -1;
      sExpanded = false;
    }
    notifyListeners();
  }

  /**
   * Starts following the picked connection in place of any connection followed before and lets the map follow the
   * position.
   *
   * @return whether following started.
   */
  @MainThread
  public static boolean follow(@NonNull Context context)
  {
    final HvvPlan plan = getSelectedPlan();
    if (plan == null || !HvvTripService.start(context, plan))
      return false;

    // Route planning closes after this and resets the map's view of the position, so the switch has to wait.
    UiThread.runLater(() -> {
      if (!Map.isEngineCreated())
        return;
      final int mode = LocationState.getMode();
      if (mode == LocationState.NOT_FOLLOW || mode == LocationState.NOT_FOLLOW_NO_POSITION)
        LocationState.nativeSwitchToNextMode();
    });
    return true;
  }

  @MainThread
  private static void clearRoute()
  {
    if (sSelected < 0)
      return;
    if (Map.isEngineCreated())
      HvvRouteLayer.nativeClear(HvvRouteLayer.PREVIEW);
    sSelected = -1;
    sExpanded = false;
  }

  @MainThread
  private static boolean draw(@NonNull GtiRoute route, boolean frame)
  {
    if (!Map.isEngineCreated())
      return false;
    if (frame)
      sFramedMs = SystemClock.elapsedRealtime();
    final Drawing drawing = new Drawing(route);
    return HvvRouteLayer.nativeShow(HvvRouteLayer.PREVIEW, drawing.mLatLons, drawing.mSizes, drawing.mColors,
                                    drawing.mFromNames, drawing.mToNames, frame);
  }

  /** Another part of the map is covered now. A connection that has only just been shown fits into the rest again. */
  @MainThread
  static void onMapAreaChanged()
  {
    if (sSelected >= 0 && SystemClock.elapsedRealtime() - sFramedMs < SETTLE_MS && Map.isEngineCreated())
      HvvRouteLayer.nativeShowOnMap(HvvRouteLayer.PREVIEW);
  }

  /** A connection in the form that {@link HvvRouteLayer#nativeShow} takes. */
  @VisibleForTesting
  static final class Drawing
  {
    final double[] mLatLons;
    final int[] mSizes;
    final String[] mColors;
    final String[] mFromNames;
    final String[] mToNames;

    Drawing(@NonNull GtiRoute route)
    {
      this(route.getLegs(), new HashMap<>());
    }

    /** The legs of a followed connection, and those of the connections that go on from the stops of its tour. */
    @NonNull
    static Drawing of(@NonNull List<GtiLeg> followed, @NonNull HvvTour tour)
    {
      final List<GtiLeg> legs = new ArrayList<>(followed);
      final HashMap<Integer, String> stops = new HashMap<>();
      for (HvvTour.Stop stop : tour.getStops())
      {
        if (!legs.isEmpty())
          stops.put(legs.size() - 1, stop.mPlace.mName);
        if (stop.mOnward == null)
          break;
        legs.addAll(stop.mOnward.getLegs());
      }
      return new Drawing(legs, stops);
    }

    /** @param stops the names of the stops on the way that legs lead to, by the index of the leg. */
    private Drawing(@NonNull List<GtiLeg> legs, @NonNull HashMap<Integer, String> stops)
    {
      int coordinates = 0;
      for (GtiLeg leg : legs)
        coordinates += leg.getPath().length / 2 * 2;

      mLatLons = new double[coordinates];
      mSizes = new int[legs.size()];
      mColors = new String[legs.size()];
      mFromNames = new String[legs.size()];
      mToNames = new String[legs.size()];
      int offset = 0;
      for (int i = 0; i < legs.size(); i++)
      {
        final GtiLeg leg = legs.get(i);
        final double[] path = leg.getPath();
        final int points = path.length / 2;
        System.arraycopy(path, 0, mLatLons, offset, points * 2);
        offset += points * 2;
        mSizes[i] = points;
        // Without a line's color, a leg is drawn dashed. Only one to a stop on the way gets a name at its end.
        final String line = leg.getLine();
        if (leg.isRide() && line != null)
        {
          mColors[i] = String.format(Locale.ROOT, "#%06X", HvvUi.colorOf(leg, line) & 0xFFFFFF);
          mFromNames[i] = leg.getFromName();
          mToNames[i] = leg.getToName();
        }
        else
        {
          mColors[i] = BikeWays.isRide(leg) ? HvvRouteLayer.BICYCLE : null;
          mToNames[i] = stops.get(i);
        }
      }
    }
  }

  /** Tells the listeners that something they show has changed. */
  @MainThread
  static void notifyListeners()
  {
    for (Listener listener : new ArrayList<>(sListeners))
      listener.onConnectionsChanged();
  }
}
