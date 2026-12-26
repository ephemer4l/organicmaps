package app.organicmaps.hvv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.location.Location;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.routing.RouteMarkData;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tells below the buttons of route planning how long it takes to get there on foot, by public transport and by bicycle,
 * and marks the fastest one. For public transport, that is the time until the user is there, with the wait.
 *
 * <p>All of it comes from the maps and the timetable on the phone, so no server learns about a trip that isn't planned
 * with public transport. The live times take the place of those once they are there.
 */
@MainThread
public final class HvvModeTimes implements HvvConnections.Listener
{
  private static final String TAG = HvvModeTimes.class.getSimpleName();
  /** The times are worked out again after this long, since the next train is another one then. */
  private static final long FRESH_MS = 60_000;
  /** The way on foot is looked up on the map up to this distance, and estimated beyond it. */
  private static final double MAX_WALK_M = 5_000;
  /** Nobody wants to know how long a walk takes that is longer than this. */
  private static final int MAX_WALK_S = 3 * 60 * 60;
  private static final int CONNECTIONS = 3;

  private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

  /** Where a trip begins and ends, and when. */
  private static final class Trip
  {
    final double mFromLat;
    final double mFromLon;
    final double mToLat;
    final double mToLon;
    @NonNull
    final TransitSource.Options mOptions;

    Trip(double fromLat, double fromLon, double toLat, double toLon, @NonNull TransitSource.Options options)
    {
      mFromLat = fromLat;
      mFromLon = fromLon;
      mToLat = toLat;
      mToLon = toLon;
      mOptions = options;
    }

    double distance()
    {
      return HvvDepartures.distanceMeters(mFromLat, mFromLon, mToLat, mToLon);
    }

    /** Somebody who has only gone a few steps in the meantime still makes the same trip. */
    boolean isSame(@Nullable Trip other)
    {
      return other != null && mToLat == other.mToLat && mToLon == other.mToLon
   && mOptions.mTimeMillis == other.mOptions.mTimeMillis && mOptions.mArriveBy == other.mOptions.mArriveBy
   && HvvDepartures.distanceMeters(mFromLat, mFromLon, other.mFromLat, other.mFromLon) < 30;
    }
  }

  @NonNull
  private final View mFrame;
  private final Map<Router, TextView> mViews = new EnumMap<>(Router.class);
  private final Map<Router, ColorStateList> mColors = new EnumMap<>(Router.class);
  /** The seconds that each way takes, as far as they are known. */
  private final Map<Router, Integer> mSeconds = new EnumMap<>(Router.class);
  @Nullable
  private Trip mTrip;
  private long mWorkedOutAt;
  private int mGeneration;

  /**
   * @param frame the texts below the buttons.
   * @param buttons the buttons. Tapping a text is as good as tapping the button above it.
   */
  public HvvModeTimes(@NonNull View frame, @NonNull ViewGroup buttons)
  {
    mFrame = frame;
    add(Router.Vehicle, R.id.hvv_time_vehicle, buttons.findViewById(R.id.vehicle));
    add(Router.Pedestrian, R.id.hvv_time_pedestrian, buttons.findViewById(R.id.pedestrian));
    add(Router.Transit, R.id.hvv_time_transit, buttons.findViewById(R.id.transit));
    add(Router.Bicycle, R.id.hvv_time_bicycle, buttons.findViewById(R.id.bicycle));
    HvvConnections.addListener(this);
  }

  private void add(@NonNull Router router, int id, @NonNull View button)
  {
    final TextView view = mFrame.findViewById(id);
    view.setOnClickListener(v -> button.performClick());
    mViews.put(router, view);
    mColors.put(router, view.getTextColors());
  }

  /** Brings the times up to date after anything about the planned route has changed. */
  public void update()
  {
    final RoutingController controller = RoutingController.get();
    final Trip trip = controller.isFollowingTrack() ? null : getTrip();
    if (trip == null || !trip.isSame(mTrip) || System.currentTimeMillis() - mWorkedOutAt > FRESH_MS)
    {
      if (trip == null || !trip.isSame(mTrip))
        mSeconds.clear();
      mTrip = trip;
      mWorkedOutAt = System.currentTimeMillis();
      final int generation = ++mGeneration;
      if (trip != null)
      {
        final Context context = mFrame.getContext().getApplicationContext();
        sExecutor.execute(() -> workOut(context, trip, generation));
      }
    }
    if (trip != null && controller.isBuilt())
      takeBuiltRoute(controller);
    render();
  }

  @Override
  public void onConnectionsChanged()
  {
    update();
  }

  public void destroy()
  {
    HvvConnections.removeListener(this);
    mGeneration++;
  }

  /** The trip that is planned, or null without both of its ends or with stops on the way. */
  @Nullable
  private Trip getTrip()
  {
    final RouteMarkData[] points = Framework.nativeGetRoutePoints();
    if (points == null || points.length != 2)
      return null;
    double fromLat = points[0].mLat;
    double fromLon = points[0].mLon;
    if (points[0].mIsMyPosition)
    {
      final Location here = MwmApplication.from(mFrame.getContext()).getLocationHelper().getSavedLocation();
      if (here != null)
      {
        fromLat = here.getLatitude();
        fromLon = here.getLongitude();
      }
    }
    return new Trip(fromLat, fromLon, points[1].mLat, points[1].mLon, HvvConnections.options(mFrame.getContext()));
  }

  /** The route on the screen knows best how long it takes. */
  private void takeBuiltRoute(@NonNull RoutingController controller)
  {
    final Router router = controller.getLastRouterType();
    if (router == Router.Transit && controller.isBuiltByTransitProvider())
    {
      final List<HvvPlan> plans = HvvConnections.getPlans();
      if (plans == null || HvvConnections.isLoading())
        return;
      int least = -1;
      for (HvvPlan plan : plans)
        least = shorter(
            least, secondsOf(plan.getWhole(), HvvConnections.options(mFrame.getContext()), System.currentTimeMillis()));
      put(router, least);
      return;
    }
    final RoutingInfo info = controller.getCachedRoutingInfo();
    if (info != null && mViews.containsKey(router))
      put(router, info.totalTimeInSeconds);
  }

  /** Works the times out one by one, and shows each of them at once. */
  @WorkerThread
  private void workOut(@NonNull Context context, @NonNull Trip trip, int generation)
  {
    final TransitSource.Destination goal = new TransitSource.Destination(
        HvvDepartures.stopKey(trip.mToLat, trip.mToLon), trip.mToLat, trip.mToLon, "", false);
    try
    {
      tell(Router.Pedestrian, walkSeconds(trip), generation);
      tell(Router.Transit, transitSeconds(context, trip, goal), generation);
      final BikeWays.Way way = trip.distance() > BikeWays.MAX_RIDE_M
                                 ? null
                                 : BikeWays.MAPS.get(trip.mFromLat, trip.mFromLon, trip.mToLat, trip.mToLon);
      tell(Router.Bicycle, way == null || !way.exists() ? -1 : way.mSeconds, generation);
    }
    catch (RuntimeException e)
    {
      // Nobody needs these times to plan a route.
      Logger.w(TAG, "Could not work out how long the trip takes", e);
    }
  }

  @WorkerThread
  private static int walkSeconds(@NonNull Trip trip)
  {
    final int estimate = OfflineSource.walkSeconds(trip.distance());
    if (estimate > MAX_WALK_S)
      return -1;
    if (trip.distance() > MAX_WALK_M)
      return estimate;
    final int seconds =
        OfflineWalks.between(OfflineWalks.MAPS, trip.mFromLat, trip.mFromLon, trip.mToLat, trip.mToLon).mSeconds;
    return seconds == OfflineWalks.NO_WAY ? -1 : seconds;
  }

  @WorkerThread
  private static int transitSeconds(@NonNull Context context, @NonNull Trip trip,
                                    @NonNull TransitSource.Destination goal)
  {
    if (!OfflineSource.canPlan(context, trip.mFromLat, trip.mFromLon, trip.mToLat, trip.mToLon,
                               trip.mOptions.mTimeMillis))
      return -1;
    int least = -1;
    try
    {
      final long now = System.currentTimeMillis();
      for (GtiRoute route : TransitSource.offline(context).getRoutes(
               TransitSource.Start.atPoint(trip.mFromLat, trip.mFromLon), goal, CONNECTIONS, trip.mOptions))
        least = shorter(least, secondsOf(route, trip.mOptions, now));
    }
    catch (GtiException e)
    {
      Logger.d(TAG, "The timetable has no connection: " + e.getMessage());
    }
    return least;
  }

  /**
   * How long it takes by public transport until the user is there: from now, or from the time that they want to leave
   * at. If they want to be there by a time, it is how long before it they have to leave.
   *
   * @return the seconds, or -1 if they can't be told. The planner also offers to walk all the way, which has a button
   *     of its own.
   */
  @VisibleForTesting
  static int secondsOf(@NonNull GtiRoute route, @NonNull TransitSource.Options options, long now)
  {
    final long start = route.getStartMillis();
    final long end = route.getEndMillis();
    if (route.getRides().isEmpty() || route.isCancelled() || (options.mArriveBy ? start : end) == GtiLeg.UNKNOWN_TIME)
      return -1;
    final long time = options.mTimeMillis == 0 ? now : options.mTimeMillis;
    return (int) Math.max(0, (options.mArriveBy ? time - start : end - time) / 1000);
  }

  private static int shorter(int a, int b)
  {
    return a < 0 || (b >= 0 && b < a) ? b : a;
  }

  @WorkerThread
  private void tell(@NonNull Router router, int seconds, int generation)
  {
    UiThread.run(() -> {
      // The route on the screen has told already, and it knows better.
      final RoutingController controller = RoutingController.get();
      if (generation != mGeneration || (controller.isBuilt() && controller.getLastRouterType() == router))
        return;
      put(router, seconds);
      render();
    });
  }

  private void put(@NonNull Router router, int seconds)
  {
    if (seconds < 0)
      mSeconds.remove(router);
    else
      mSeconds.put(router, seconds);
  }

  private void render()
  {
    int least = -1;
    for (int seconds : mSeconds.values())
      least = shorter(least, seconds);
    for (Map.Entry<Router, TextView> entry : mViews.entrySet())
    {
      final Integer seconds = mSeconds.get(entry.getKey());
      final TextView view = entry.getValue();
      // One alone isn't the fastest of anything.
      final boolean isFastest = seconds != null && seconds == least && mSeconds.size() > 1;
      view.setText(
          seconds == null ? "" : HvvTripText.minutesText(view.getContext(), Math.max(1, Math.round(seconds / 60f))));
      view.setTypeface(Typeface.DEFAULT, isFastest ? Typeface.BOLD : Typeface.NORMAL);
      if (isFastest)
        view.setTextColor(ContextCompat.getColor(view.getContext(), R.color.hvv_fastest));
      else
        view.setTextColor(mColors.get(entry.getKey()));
    }
  }
}
