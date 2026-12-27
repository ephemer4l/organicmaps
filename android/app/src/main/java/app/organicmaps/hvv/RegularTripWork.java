package app.organicmaps.hvv;

import android.content.Context;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.hvv.HvvWalks;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Finds the connection for the next time of a regular trip, and tells the user when they have to leave for it. */
public final class RegularTripWork extends Worker
{
  private static final String TAG = RegularTripWork.class.getSimpleName();
  /** Followed by the id of the trip. */
  private static final String WORK = "HvvRegularTrip_";
  private static final String KEY_ID = "id";
  private static final long MAX_CORE_START_S = 20;

  public RegularTripWork(@NonNull Context context, @NonNull WorkerParameters params)
  {
    super(context, params);
  }

  /** Looks at a trip now. */
  static void look(@NonNull Context context, @NonNull String id)
  {
    final OneTimeWorkRequest.Builder request = new OneTimeWorkRequest.Builder(RegularTripWork.class)
                                                   .setInputData(new Data.Builder().putString(KEY_ID, id).build());
    // Only such work gets to the internet while the phone lies still. Before Android 12, it would need a notification.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
      request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST);
    WorkManager.getInstance(context).enqueueUniqueWork(WORK + id, ExistingWorkPolicy.REPLACE, request.build());
  }

  @NonNull
  @Override
  public Result doWork()
  {
    final Context context = getApplicationContext();
    final RegularTrip trip = RegularTrips.byId(context, getInputData().getString(KEY_ID));
    if (trip == null || !trip.mIsOn)
      return Result.success();
    final MyPlace from = RegularTrips.getFrom(context, trip);
    final MyPlace to = RegularTrips.getTo(context, trip);
    if (from == null || to == null)
      return Result.success();

    final long now = System.currentTimeMillis();
    final RegularTripRun before = RegularTrips.getRun(context, trip.mId).at(trip, now, ZoneId.systemDefault());
    if (before.mArriveBy == 0 && trip.mOnce != null)
    {
      RegularTrips.forget(context, trip.mId);
      return Result.success();
    }
    RegularTripRun run = before;
    // Whoever follows a connection is on their way already, be it this one or another.
    final boolean isFollowing = HvvTripService.isFollowing();
    if (before.mArriveBy != 0 && (!isFollowing || before.mLeave == 0))
    {
      startCore(context);
      final HvvPlan plan = find(context, from, to, before.mArriveBy);
      if (plan != null)
        run = before.with(new HvvTripStore.Saved(plan.mFirst, plan.mTour, null, plan.mSource.getId(), false),
                          plan.mFirst.getStartMillis());
    }
    if (isStopped())
      return Result.success();

    final RegularTripRun.News news =
        isFollowing ? RegularTripRun.News.NONE : run.since(before, System.currentTimeMillis(), trip.getNoticeMillis());
    if (news != RegularTripRun.News.NONE)
      run = run.told();
    // The trip may be another one by now, and then its own look tells the user.
    if (RegularTrips.putRun(context, trip, run))
    {
      if (news != RegularTripRun.News.NONE && run.mFound != null)
      {
        RegularTrips.putTold(context, trip.mId, run.mFound);
        RegularTripAlerts.show(context, trip, to, run, news);
      }
      RegularTripReceiver.schedule(context, trip, run);
    }
    return Result.success();
  }

  /** The connection to take, with live times if they can be had, and by the timetable on the phone otherwise. */
  @WorkerThread
  @Nullable
  private static HvvPlan find(@NonNull Context context, @NonNull MyPlace from, @NonNull MyPlace to, long arriveBy)
  {
    final HvvPlan plan = find(context, from, to, arriveBy, false);
    return plan != null ? plan : find(context, from, to, arriveBy, true);
  }

  @WorkerThread
  @Nullable
  private static HvvPlan find(@NonNull Context context, @NonNull MyPlace from, @NonNull MyPlace to, long arriveBy,
                              boolean isOffline)
  {
    final boolean regionalOnly = HvvConnections.isRegionalOnly(context);
    final List<HvvPlan> inTime =
        search(context, from, to, new TransitSource.Options(arriveBy, true, regionalOnly), isOffline);
    if (inTime == null)
      return null;
    final long now = System.currentTimeMillis();
    final GtiRoute best = RegularTripRun.lastInTime(routesOf(inTime), now, arriveBy);
    if (best != null)
      return planOf(inTime, best);
    // It's too late to be there in time. The next best is to be there as soon as possible.
    final List<HvvPlan> next = search(context, from, to, new TransitSource.Options(0, false, regionalOnly), isOffline);
    final GtiRoute first = next == null ? null : RegularTripRun.firstThere(routesOf(next), now);
    // Long before the trip, that would be a connection of today.
    return first == null || first.getEndMillis() < arriveBy ? null : planOf(next, first);
  }

  @WorkerThread
  @Nullable
  private static List<HvvPlan> search(@NonNull Context context, @NonNull MyPlace from, @NonNull MyPlace to,
                                      @NonNull TransitSource.Options options, boolean isOffline)
  {
    final HvvTour tour = HvvTour.to(new TransitSource.Destination(to.mId, to.mLat, to.mLon, to.mName, false));
    return HvvPlanner
        .plan(
            (start, goal, when)
                -> {
              final TransitSource source =
                  isOffline ? TransitSource.offline(context)
                            : TransitSource.forTrip(context, start.mLat, start.mLon, goal.mLat, goal.mLon);
              return HvvTourPlanner.withWalks(context, HvvConnections.find(source, start, goal, when), start, goal,
                                              when, null, null, new ArrayList<>());
            },
            null, from.mLat, from.mLon, tour, options, System.currentTimeMillis())
        .mPlans;
  }

  @NonNull
  private static List<GtiRoute> routesOf(@NonNull List<HvvPlan> plans)
  {
    final List<GtiRoute> routes = new ArrayList<>();
    for (HvvPlan plan : plans)
      routes.add(plan.mFirst);
    return routes;
  }

  @Nullable
  private static HvvPlan planOf(@NonNull List<HvvPlan> plans, @NonNull GtiRoute route)
  {
    for (HvvPlan plan : plans)
    {
      if (plan.mFirst == route)
        return plan;
    }
    return null;
  }

  /**
   * Starts the app's core if the app isn't open, because the walks to and from the stops need the maps. Without it, the
   * walks go by the times of the source.
   */
  @WorkerThread
  private static void startCore(@NonNull Context context)
  {
    final CountDownLatch done = new CountDownLatch(1);
    UiThread.run(() -> {
      final MwmApplication app = MwmApplication.from(context);
      try
      {
        app.initOrganicMaps();
      }
      catch (IOException | RuntimeException e)
      {
        Logger.e(TAG, "Could not start the core", e);
        done.countDown();
        return;
      }
      app.getMapsReadiness().runWhenReady(() -> {
        HvvPace.load(app);
        HvvWalks.nativePrepare();
        HvvWalks.nativeSetPace(HvvPace.get());
        HvvBlocked.apply(app);
        done.countDown();
      });
    });
    try
    {
      if (!done.await(MAX_CORE_START_S, TimeUnit.SECONDS))
        Logger.w(TAG, "The core took too long to start");
    }
    catch (InterruptedException e)
    {
      Thread.currentThread().interrupt();
    }
  }
}
