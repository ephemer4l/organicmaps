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
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;

/**
 * The connections in the public transport tab of route planning. They take the place of the app's own public
 * transport route. The best one is picked already, and Start follows it. Tapping another one draws it on the map, and
 * tapping it again lists its legs. How long the user stays at each stop on the way comes above them.
 *
 * <p>Somebody who moves along a line is asked above them whether they are on its vehicle, so that the way begins there.
 *
 * <p>What can be changed shows once the sheet is pulled up: the time to travel at, the vehicle that the user is on, a
 * ride to the station by bicycle, and a switch that leaves out the trains the Deutschlandticket doesn't cover. The
 * switch only shows when Transitous answers. The menu of the time also switches between planning with live data and
 * planning offline. A search that can't reach the server goes by the timetable on the phone, and tapping that searches
 * again.
 *
 * <p>Where the timetable on the phone can't plan a route offline, the app's own routing does. The panel then only says
 * why, and offers to plan with live data again.
 */
public final class HvvRoutingPanel implements HvvConnections.Listener
{
  /** How often the "in 4 min" figures are brought up to date while the panel is on screen. */
  private static final long TICK_MS = 15_000;
  /** The last connection of the night only matters once it leaves in less than this. */
  private static final long LAST_NEAR_MS = 150 * 60_000L;
  /** This many connections are enough to pick from. */
  private static final int MAX_ROWS = 3;

  /** What helps if there is no connection, and how the big button says it. */
  private enum Remedy
  {
    STAY(R.string.hvv_plan_choose_stay),
    LOGIN(R.string.hvv_plan_change_login),
    OFFLINE(R.string.hvv_plan_without_internet),
    AGAIN(R.string.hvv_plan_search_again);

    @StringRes
    final int mText;

    Remedy(@StringRes int text)
    {
      mText = text;
    }

    @NonNull
    static Remedy find()
    {
      final GtiException error = HvvConnections.getError();
      if (HvvConnections.getUnclearStay() != null)
        return STAY;
      if (error != null && error.getKind() == GtiException.Kind.AUTH)
        return LOGIN;
      return error != null && error.getKind() == GtiException.Kind.NETWORK && !HvvConnections.isOffline() ? OFFLINE
                                                                                                          : AGAIN;
    }
  }

  @NonNull
  private final View mFrame;
  @NonNull
  private final TextView mStatus;
  @NonNull
  private final ColorStateList mStatusColors;
  @NonNull
  private final View mAboard;
  @NonNull
  private final TextView mOnBoard;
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
      mHandler.postDelayed(this, TICK_MS);
      // Nobody has to notice by themselves that the connection in front of them is gone.
      if (HvvConnections.hasLeft() && mFrame.getWindowVisibility() == View.VISIBLE)
        searchAgain();
      else
      {
        HvvAboard.look(mFrame.getContext());
        render();
      }
    }
  };
  private boolean mShown;

  /** @param sheet the part of the sheet that has the connections and what can be changed about them. */
  public HvvRoutingPanel(@NonNull View sheet, @NonNull Runnable onChanged)
  {
    final View frame = sheet.findViewById(R.id.hvv_routing_panel);
    mFrame = frame;
    mOnChanged = onChanged;
    mStatus = frame.findViewById(R.id.hvv_routing_status);
    mStatusColors = mStatus.getTextColors();
    mAboard = frame.findViewById(R.id.hvv_routing_aboard);
    mOnBoard = sheet.findViewById(R.id.hvv_routing_on_board);
    mStays = frame.findViewById(R.id.hvv_routing_stays);
    mRows = frame.findViewById(R.id.hvv_routing_rows);
    mCredit = sheet.findViewById(R.id.hvv_routing_credit);
    mTime = sheet.findViewById(R.id.hvv_routing_time);
    mRegional = sheet.findViewById(R.id.hvv_routing_regional);
    mBike = sheet.findViewById(R.id.hvv_routing_bike);
    mBikeText = sheet.findViewById(R.id.hvv_routing_bike_text);
    mLast = sheet.findViewById(R.id.hvv_routing_last);
    mLastText = sheet.findViewById(R.id.hvv_routing_last_text);
    mRemind = sheet.findViewById(R.id.hvv_routing_last_remind);
    mTime.setOnClickListener(v -> chooseTime());
    mAboard.setOnClickListener(v -> HvvAboard.onAsked(v.getContext(), this::searchAgain));
    mOnBoard.setOnClickListener(v -> HvvAboard.choose(v.getContext(), this::searchAgain));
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
    UiUtils.show(mFrame, mTime);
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
    UiUtils.hide(mFrame, mTime, mOnBoard, mRegional, mBike, mBikeText, mLast, mCredit);
  }

  /** Whether the big button does anything. It has nothing to do for a trip that nobody can be reminded of. */
  public boolean canStart()
  {
    if (HvvConnections.isLoading())
      return false;
    return HvvConnections.getSelectedPlan() == null || !HvvConnections.isForLater() || HvvConnections.canRemind();
  }

  /**
   * What the big button does: it follows the picked connection, or reminds of it if that is hours away. If there is
   * no connection, it helps to get one.
   */
  @StringRes
  public int getStartText()
  {
    if (HvvConnections.isLoading())
      return R.string.p2p_start;
    if (HvvConnections.getSelectedPlan() == null)
      return Remedy.find().mText;
    if (!HvvConnections.isForLater() || !HvvConnections.canRemind())
      return R.string.p2p_start;
    return HvvConnections.isReminderSet(mFrame.getContext()) ? R.string.hvv_last_dont_remind : R.string.hvv_plan_remind;
  }

  /** Does what the big button says. @return false if that is to follow the picked connection, which is up to others. */
  public boolean onStart()
  {
    if (HvvConnections.getSelectedPlan() == null)
      help(Remedy.find());
    else if (HvvConnections.isForLater())
      HvvConnections.toggleReminder(mFrame.getContext());
    else
      return false;
    return true;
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
    if (HvvConnections.isLoading())
      return;
    if (HvvConnections.getSelectedPlan() == null)
      help(Remedy.find());
    else if (HvvConnections.isWithoutServer())
      searchAgain();
  }

  private void help(@NonNull Remedy remedy)
  {
    switch (remedy)
    {
    case STAY -> HvvStops.askPlannedStay(mFrame.getContext(), HvvConnections.getUnclearStay());
    case LOGIN -> changeCredentials();
    case OFFLINE ->
    {
      HvvConnections.setOffline(true);
      searchAgain();
    }
    case AGAIN -> searchAgain();
    }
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
      UiUtils.hide(mAboard, mOnBoard, mRegional, mLast, mBike, mBikeText);
      setStatus(obstacleText(context), false);
      mOnChanged.run();
      return;
    }
    mRegional.setSelected(HvvConnections.isRegionalOnly(context));
    UiUtils.showIf(HvvConnections.canLeaveOutLongDistance(), mRegional);
    renderBike(context);
    renderAboard(context);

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
    else if (HvvConnections.isForLater() && !HvvConnections.canRemind())
      setStatus(context.getString(R.string.hvv_plan_too_early), false);
    else
      UiUtils.hide(mStatus);

    if (plans != null)
    {
      final int selected = HvvConnections.getSelected();
      for (int i = 0; i < Math.min(MAX_ROWS, plans.size()); i++)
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

  /**
   * Asks whether the user is on the vehicle that they move along with, or tells that they are. The button is there for
   * those who weren't asked.
   */
  private void renderAboard(@NonNull Context context)
  {
    final boolean isPossible = HvvAboard.isPossible(context);
    final OfflineVehicles.Vehicle vehicle = isPossible ? HvvAboard.getVehicle() : null;
    final List<GtiLeg> rides = new ArrayList<>();
    for (OfflineVehicles.Vehicle each : vehicle != null ? Collections.singletonList(vehicle) : HvvAboard.getLikely())
    {
      final GtiLeg ride = each.getRide(System.currentTimeMillis(), HvvDepartures.gtiLanguage());
      if (ride != null)
        rides.add(ride);
    }
    final boolean isOnBoard = vehicle != null && !rides.isEmpty();
    mOnBoard.setText(isOnBoard ? context.getString(R.string.hvv_aboard_chip_on, rides.get(0).getLine())
                               : context.getString(R.string.hvv_aboard_chip));
    mOnBoard.setSelected(isOnBoard);
    UiUtils.showIf(isPossible, mOnBoard);
    UiUtils.showIf(isPossible && !rides.isEmpty(), mAboard);
    if (!rides.isEmpty())
      HvvRows.fillAboard(mAboard, rides, isOnBoard);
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

  /**
   * Tells about the last good connection of the night once it comes near. Tapping it searches at its time, and the
   * bell reminds of it.
   */
  private void renderLast(@NonNull Context context)
  {
    final HvvNight.Last last = HvvConnections.getLast();
    final HvvTour tour = HvvConnections.getTour();
    final boolean isNear =
        last != null && last.mRoute.getStartMillis() - HvvConnections.getTravelMillis() <= LAST_NEAR_MS;
    UiUtils.showIf(isNear && tour != null, mLast);
    if (!isNear || tour == null)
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
    final boolean isSet = TripReminder.isSet(context, last);
    mRemind.setImageTintList(ColorStateList.valueOf(
        ThemeUtils.getColor(context, isSet ? androidx.appcompat.R.attr.colorAccent : R.attr.iconTint)));
    mRemind.setContentDescription(context.getString(isSet ? R.string.hvv_last_dont_remind : R.string.hvv_last_remind));
    mRemind.setOnClickListener(v -> {
      if (isSet)
        TripReminder.removeLast(context);
      else
        TripReminder.set(context, last, HvvConnections.getFromLat(), HvvConnections.getFromLon(), tour.getGoal());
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
  static String timeText(@NonNull Context context)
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
    final String message = error.getMessage();
    return switch (error.getKind())
    {
      case NO_ROUTE -> context.getString(R.string.hvv_connections_none);
      case AUTH -> context.getString(R.string.hvv_connections_error_auth);
      case RATE_LIMIT -> context.getString(R.string.hvv_connections_error_rate);
      case NETWORK -> context.getString(R.string.hvv_connections_error_offline);
      default -> context.getString(R.string.hvv_connections_error_server, message == null ? "?" : message);
    };
  }

  private static boolean isEmpty(@Nullable List<HvvPlan> plans)
  {
    return plans != null && plans.isEmpty();
  }
}
