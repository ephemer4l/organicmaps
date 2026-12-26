package app.organicmaps.hvv;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.Calendar;
import java.util.List;

/**
 * The connections in the public transport tab of route planning. They take the place of the app's own public
 * transport route. Tapping a connection draws it on the map, and tapping it again lists its legs. Start follows it.
 * Above them sit the time to travel at, how long the user stays at each stop on the way, and a switch that leaves out
 * the trains the Deutschlandticket doesn't cover. The switch only shows when Transitous answers. The menu of the time
 * also switches between planning with live data and planning offline. A search that can't reach the server goes by the
 * timetable on the phone, and tapping that searches again. A button lets the user go to the station by bicycle.
 *
 * <p>Where the timetable on the phone can't plan a route offline, the app's own routing does. The panel then only says
 * why, and offers to plan with live data again.
 */
public final class HvvRoutingPanel implements HvvConnections.Listener
{
  /** How often the "in 4 min" figures are brought up to date while the panel is on screen. */
  private static final long TICK_MS = 30_000;
  /** Following can start this long before the connection leaves. */
  private static final long MAX_START_AHEAD_MS = 60 * 60_000L;

  @NonNull
  private final View mFrame;
  @NonNull
  private final TextView mStatus;
  @NonNull
  private final ColorStateList mStatusColors;
  @NonNull
  private final LinearLayout mStays;
  @NonNull
  private final LinearLayout mRows;
  @NonNull
  private final TextView mCredit;
  @NonNull
  private final TextView mTime;
  @NonNull
  private final View mRegional;
  @NonNull
  private final View mBike;
  @NonNull
  private final TextView mBikeText;
  /** Runs whenever the panel has changed its contents, so that its host can resize and update Start. */
  @NonNull
  private final Runnable mOnChanged;
  @NonNull
  private final View mLast;
  @NonNull
  private final TextView mLastText;
  @NonNull
  private final ImageView mRemind;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = new Runnable() {
    @Override
    public void run()
    {
      render();
      mHandler.postDelayed(this, TICK_MS);
    }
  };
  private boolean mShown;

  public HvvRoutingPanel(@NonNull View frame, @NonNull Runnable onChanged)
  {
    mFrame = frame;
    mOnChanged = onChanged;
    mStatus = frame.findViewById(R.id.hvv_routing_status);
    mStatusColors = mStatus.getTextColors();
    mStays = frame.findViewById(R.id.hvv_routing_stays);
    mRows = frame.findViewById(R.id.hvv_routing_rows);
    mCredit = frame.findViewById(R.id.hvv_routing_credit);
    mTime = frame.findViewById(R.id.hvv_routing_time);
    mRegional = frame.findViewById(R.id.hvv_routing_regional);
    mBike = frame.findViewById(R.id.hvv_routing_bike);
    mBikeText = frame.findViewById(R.id.hvv_routing_bike_text);
    mLast = frame.findViewById(R.id.hvv_routing_last);
    mLastText = frame.findViewById(R.id.hvv_routing_last_text);
    mRemind = frame.findViewById(R.id.hvv_routing_last_remind);
    mTime.setOnClickListener(v -> chooseTime());
    mBike.setOnClickListener(v -> BikeOptions.choose(v.getContext(), this::searchAgain));
    mBikeText.setOnClickListener(v -> {
      if (HvvConnections.getBikeUse() == BikeUse.NONE)
      {
        HvvConnections.setBikeUse(BikeUse.PICK_UP);
        searchAgain();
      }
      else
        BikeOptions.choose(v.getContext(), this::searchAgain);
    });
    mRegional.setOnClickListener(v -> {
      HvvConnections.setRegionalOnly(v.getContext(), !mRegional.isSelected());
      searchAgain();
    });
    mStatus.setOnClickListener(v -> onStatusClicked());
    mCredit.setOnClickListener(v -> {
      final String url = HvvConnections.getCreditUrl();
      if (url != null)
        Utils.openUrl(v.getContext(), url);
    });
    // Changed credentials plan the route again on their own.
    mCredit.setOnLongClickListener(v -> {
      changeCredentials();
      return true;
    });
  }

  /** Shows the connections and keeps them up to date until {@link #hide}. */
  public void show()
  {
    if (!mShown)
    {
      mShown = true;
      HvvConnections.addListener(this);
      mHandler.postDelayed(mTick, TICK_MS);
    }
    UiUtils.show(mFrame);
    render();
  }

  public void hide()
  {
    if (mShown)
    {
      mShown = false;
      HvvConnections.removeListener(this);
      mHandler.removeCallbacks(mTick);
    }
    UiUtils.hide(mFrame);
  }

  /**
   * Whether there is a connection to start following. One that leaves more than an hour from now is only for looking
   * at, since following it would keep the position on for all that time.
   */
  public boolean canStart()
  {
    final HvvPlan plan = HvvConnections.getSelectedPlan();
    if (plan == null || HvvConnections.isLoading())
      return false;
    final long start = plan.mFirst.getStartMillis();
    return start == GtiLeg.UNKNOWN_TIME || start - System.currentTimeMillis() <= MAX_START_AHEAD_MS;
  }

  /** Whether the route is planned offline but without the timetable. The panel tells why then. */
  public boolean hasObstacle()
  {
    final RoutingController controller = RoutingController.get();
    if (!controller.isTransitType() || controller.isBuiltByTransitProvider())
      return false;
    return HvvConnections.isOffline() && HvvConnections.getObstacle() != OfflineSource.Obstacle.NONE;
  }

  @Override
  public void onConnectionsChanged()
  {
    render();
  }

  private void onStatusClicked()
  {
    if (hasObstacle())
    {
      HvvConnections.setOffline(false);
      rebuild();
      return;
    }
    final GtiException error = HvvConnections.getError();
    final HvvTour.Stop unclear = HvvConnections.getUnclearStay();
    if (HvvConnections.isLoading())
      return;
    if (unclear != null)
      HvvStops.askPlannedStay(mFrame.getContext(), unclear);
    else if (error != null && error.getKind() == GtiException.Kind.AUTH)
      changeCredentials();
    else if (error != null && error.getKind() == GtiException.Kind.NETWORK)
    {
      HvvConnections.setOffline(true);
      searchAgain();
    }
    else if (error != null || isEmpty(HvvConnections.getPlans()) || HvvConnections.isWithoutServer())
      searchAgain();
  }

  /** Shows the login for the connections. A source has to know both of their ends, so the goal tells which one. */
  private void changeCredentials()
  {
    final HvvTour tour = HvvConnections.getTour();
    if (tour != null)
      HvvCredentialsDialog.show(mFrame.getContext(), tour.getGoal().mLat, tour.getGoal().mLon, () -> {});
  }

  /**
   * Asks whether to leave now, to leave at a time or to arrive by one, and then for the day and the time. The last
   * choice switches between planning with live data and planning offline.
   */
  private void chooseTime()
  {
    final Context context = mFrame.getContext();
    final boolean offline = HvvConnections.isOffline();
    final CharSequence[] items = {context.getString(R.string.hvv_time_now),
                                  context.getString(R.string.hvv_time_choose_leave),
                                  context.getString(R.string.hvv_time_choose_arrive),
                                  offline ? context.getString(R.string.hvv_time_plan_live) : planOfflineText(context)};
    new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
        .setTitle(R.string.hvv_time_title)
        .setItems(items, (dialog, which) -> {
          if (which == 0)
          {
            HvvConnections.setTime(0, false);
            searchAgain();
          }
          else if (which == 3)
          {
            HvvConnections.setOffline(!offline);
            searchAgain();
          }
          else
            chooseDayAndTime(context, which == 2);
        })
        .show();
  }

  /** Offers to plan offline and tells how long the timetable for that lasts. */
  @NonNull
  private static String planOfflineText(@NonNull Context context)
  {
    final OfflineTimetable.Header header = OfflineStore.get(context).header(HvvConnections.getTravelMillis());
    return header == null
      ? context.getString(R.string.hvv_time_plan_offline)
      : context.getString(R.string.hvv_time_plan_offline_until, HvvUi.formatEpochDay(context, header.lastDay()));
  }

  /** Asks for the day, then for the time, starting from the time chosen before or from now. */
  private void chooseDayAndTime(@NonNull Context context, boolean arriveBy)
  {
    final long chosen = HvvConnections.getTimeMillis();
    final Calendar calendar = Calendar.getInstance();
    if (chosen != 0)
      calendar.setTimeInMillis(chosen);
    final DatePickerDialog days = new DatePickerDialog(context, (view, year, month, day) -> {
      calendar.set(year, month, day);
      new TimePickerDialog(context, (timeView, hour, minute) -> {
        calendar.set(Calendar.HOUR_OF_DAY, hour);
        calendar.set(Calendar.MINUTE, minute);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        HvvConnections.setTime(calendar.getTimeInMillis(), arriveBy);
        searchAgain();
      }, calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show();
    }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH));
    // Connections that have left are of no use, and the sources keep no timetable from long ago.
    days.getDatePicker().setMinDate(System.currentTimeMillis() - 1000);
    days.show();
  }

  /** Plans the route again with what has been chosen. That searches the connections again. */
  private void searchAgain()
  {
    if (RoutingController.get().isBuiltByTransitProvider() || hasObstacle())
      rebuild();
  }

  private static void rebuild()
  {
    RoutingController.get().rebuildLastRoute();
  }

  private void render()
  {
    if (!mShown)
      return;
    final Context context = mFrame.getContext();
    mStays.removeAllViews();
    mRows.removeAllViews();
    UiUtils.hide(mCredit);
    mTime.setText(timeText(context));
    mTime.setSelected(HvvConnections.getTimeMillis() != 0 || HvvConnections.isOffline());
    if (hasObstacle())
    {
      UiUtils.hide(mRegional, mLast, mBike, mBikeText);
      setStatus(obstacleText(context), false);
      mOnChanged.run();
      return;
    }
    mRegional.setSelected(HvvConnections.isRegionalOnly(context));
    UiUtils.showIf(HvvConnections.canLeaveOutLongDistance(), mRegional);
    renderBike(context);

    addStays(context);
    final List<HvvPlan> plans = HvvConnections.getPlans();
    final GtiException error = HvvConnections.getError();
    final HvvTour.Stop unclear = HvvConnections.getUnclearStay();
    if (HvvConnections.isLoading())
      setStatus(context.getString(R.string.hvv_connections_loading), false);
    else if (unclear != null)
      setStatus(context.getString(R.string.hvv_stop_stay_unclear, unclear.mPlace.mName), false);
    else if (error != null)
      setStatus(errorText(context, error), true);
    else if (isEmpty(plans))
      setStatus(noneText(context), false);
    else if (HvvConnections.isWithoutServer())
      setStatus(context.getString(R.string.hvv_connections_without_server), false);
    else
      UiUtils.hide(mStatus);

    if (plans != null)
    {
      final int selected = HvvConnections.getSelected();
      for (int i = 0; i < plans.size(); i++)
      {
        final int index = i;
        final boolean isExpanded = i == selected && HvvConnections.isExpanded();
        final View row = HvvRows.connectionRow(mRows, plans.get(i), i == selected, isExpanded);
        row.setOnClickListener(v -> HvvConnections.select(index));
        mRows.addView(row);
        if (isExpanded)
          HvvRows.addPlan(mRows, plans.get(i));
      }
    }

    renderLast(context);

    // The sources ask to be credited wherever their data is shown.
    final String creditName = HvvConnections.getCreditName();
    if (creditName != null && !HvvConnections.isLoading())
      UiUtils.setTextAndShow(mCredit, context.getString(R.string.hvv_data_credit, creditName));
    mOnChanged.run();
  }

  /** The button for the bicycle, and what the user does with it. A locked one is offered for picking up. */
  private void renderBike(@NonNull Context context)
  {
    mBike.setSelected(HvvConnections.getBikeUse() != BikeUse.NONE);
    UiUtils.show(mBike);
    final String text = BikeOptions.describe(context);
    if (text != null)
      mBikeText.setText(text);
    UiUtils.showIf(text != null, mBikeText);
  }

  /** Tells about the last good connection of the night. Tapping it searches at its time, and the bell reminds of it. */
  private void renderLast(@NonNull Context context)
  {
    final HvvNight.Last last = HvvConnections.getLast();
    final HvvTour tour = HvvConnections.getTour();
    UiUtils.showIf(last != null && tour != null, mLast);
    if (last == null || tour == null)
      return;
    String text = context.getString(R.string.hvv_last_good, HvvUi.formatTime(context, last.mRoute.getStartMillis()),
                                    HvvUi.formatTime(context, last.mRoute.getEndMillis()));
    if (last.mNext != null)
      text += " "
            + context.getString(R.string.regular_trip_after_last, HvvUi.formatTime(context, last.mNext.getEndMillis()));
    mLastText.setText(text);
    mLastText.setOnClickListener(v -> {
      HvvConnections.setTime(last.mRoute.getStartMillis(), false);
      searchAgain();
    });
    final boolean isSet = HvvLastReminder.isSet(context, last);
    mRemind.setImageTintList(ColorStateList.valueOf(
        ThemeUtils.getColor(context, isSet ? androidx.appcompat.R.attr.colorAccent : R.attr.iconTint)));
    mRemind.setContentDescription(context.getString(isSet ? R.string.hvv_last_dont_remind : R.string.hvv_last_remind));
    mRemind.setOnClickListener(v -> {
      if (isSet)
        HvvLastReminder.remove(context);
      else
        HvvLastReminder.set(context, last, HvvConnections.getFromLat(), HvvConnections.getFromLon(), tour.getGoal());
      render();
    });
  }

  /** Lists how long the user stays at each stop on the way. Tapping one changes that. */
  private void addStays(@NonNull Context context)
  {
    final HvvTour tour = HvvConnections.getTour();
    if (tour == null)
      return;
    for (HvvTour.Stop stop : tour.getStops())
    {
      final TextView stay = (TextView) LayoutInflater.from(context).inflate(R.layout.hvv_routing_stay, mStays, false);
      stay.setText(
          context.getString(R.string.hvv_stop_stay, stop.mPlace.mName, HvvTripText.stayText(context, stop.mMinutes)));
      stay.setOnClickListener(v -> HvvStops.askPlannedStay(context, stop));
      mStays.addView(stay);
    }
  }

  /** Why there is no connection. With stops on the way, it says which place can't be reached. */
  @NonNull
  private static String noneText(@NonNull Context context)
  {
    final HvvTour tour = HvvConnections.getTour();
    final TransitSource.Destination missing = HvvConnections.getMissing();
    if (HvvConnections.isTooLate())
      return context.getString(R.string.hvv_connections_too_late);
    return tour == null || !tour.hasStops() || missing == null
      ? context.getString(R.string.hvv_connections_none)
      : context.getString(R.string.hvv_connections_none_to, missing.mName);
  }

  /** Why the timetable didn't plan the route. */
  @NonNull
  private static String obstacleText(@NonNull Context context)
  {
    final OfflineStore store = OfflineStore.get(context);
    final long time = HvvConnections.getTravelMillis();
    final String reason;
    switch (HvvConnections.getObstacle())
    {
    case ENDED:
      reason = context.getString(R.string.hvv_offline_ended,
                                 HvvUi.formatEpochDay(context, OfflineSource.lastDayBefore(store, time)));
      break;
    case NOT_STARTED:
      reason = context.getString(R.string.hvv_offline_not_started,
                                 HvvUi.formatEpochDay(context, OfflineSource.firstDayAfter(store, time)));
      break;
    case NO_TIMETABLE: reason = context.getString(R.string.hvv_offline_no_timetable); break;
    default: reason = context.getString(R.string.hvv_offline_outside); break;
    }
    return RoutingController.get().isBuilt() ? context.getString(R.string.hvv_offline_own_route, reason)
                                             : context.getString(R.string.hvv_offline_no_route, reason);
  }

  /** For example "Leave now", "Leave at 14:30 · offline" or "Arrive by Sat, 12 Dec, 9:00". */
  @NonNull
  private static String timeText(@NonNull Context context)
  {
    final long time = HvvConnections.getTimeMillis();
    final String text;
    if (time == 0)
      text = context.getString(R.string.hvv_time_now);
    else
    {
      final String when = HvvUi.formatTimeAndDay(context, time);
      text = context.getString(HvvConnections.isArriveBy() ? R.string.hvv_time_arrive_by
                                                           : R.string.hvv_time_leave_at, when);
    }
    return HvvConnections.isOffline() ? context.getString(R.string.hvv_time_offline, text) : text;
  }

  private void setStatus(@NonNull String text, boolean isError)
  {
    if (isError)
      mStatus.setTextColor(ContextCompat.getColor(mFrame.getContext(), R.color.base_red));
    else
      mStatus.setTextColor(mStatusColors);
    UiUtils.setTextAndShow(mStatus, text);
  }

  @NonNull
  private static String errorText(@NonNull Context context, @NonNull GtiException error)
  {
    switch (error.getKind())
    {
    case NO_ROUTE: return context.getString(R.string.hvv_connections_none);
    case RATE_LIMIT: return context.getString(R.string.hvv_connections_error_rate);
    case NETWORK: return context.getString(R.string.hvv_connections_error_offline);
    default: return HvvUi.errorText(context, error);
    }
  }

  private static boolean isEmpty(@Nullable List<HvvPlan> plans)
  {
    return plans != null && plans.isEmpty();
  }
}
