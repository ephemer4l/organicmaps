package app.organicmaps.hvv;

import android.content.Context;
import android.graphics.Paint;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ForegroundColorSpan;
import android.text.util.Linkify;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import app.organicmaps.R;
import app.organicmaps.util.UiUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;

/** The rows that show connections and their legs in route planning and in the guide to a followed connection. */
final class HvvRows
{
  private static final int MAX_BADGES = 5;
  /** The user is asked about so many lines at once. */
  private static final int MAX_ABOARD = 3;
  /** A walk to a stop or from one is told along with the lines if it takes this long. */
  private static final int LONG_WALK_MIN = 10;
  /** A connection that left longer ago than this gets no "in … min". */
  private static final long DEPARTED_SLACK_MS = 60_000;
  /** A connection that leaves later than this gets its time alone. */
  private static final long MAX_LEAVE_IN_MINUTES = 60;
  private static final String SEPARATOR = " · ";
  /** How strongly the row of the current step is tinted with the accent color. */
  private static final int HIGHLIGHT_ALPHA = 0x2E;
  /** A ride's row names this many of its notices. Tapping them shows all. */
  private static final int MAX_NOTICES = 3;
  /** Stands for the user's own bicycle. */
  @DrawableRes
  static final int BIKE_ICON = app.organicmaps.sdk.R.drawable.ic_bookmark_bicycle_parking;
  @DrawableRes
  static final int WALK_ICON = app.organicmaps.sdk.R.drawable.ic_20px_route_planning_walk;

  private HvvRows() {}

  /**
   * A row for one connection: its lines and long walks, when the user is there, how soon they set off, and a sign if a
   * ride is disrupted. All of it fits into one line, unless there are many changes.
   *
   * @param selected whether the connection is the one on the map. Its row is tinted.
   * @param expanded whether its legs are listed under it. The chevron shows it.
   */
  @NonNull
  static View connectionRow(@NonNull ViewGroup parent, @NonNull HvvPlan plan, boolean selected, boolean expanded)
  {
    final GtiRoute route = plan.getWhole();
    final Context context = parent.getContext();
    final LayoutInflater inflater = LayoutInflater.from(context);
    final View row = inflater.inflate(R.layout.hvv_connection_row, parent, false);
    final ViewGroup parts = row.findViewById(R.id.hvv_connection_line);
    final TextView summary = row.findViewById(R.id.hvv_connection_summary);
    final TextView leave = row.findViewById(R.id.hvv_connection_leave);
    final ImageView chevron = row.findViewById(R.id.hvv_connection_chevron);

    final List<GtiLeg> rides = route.getRides();
    int lines = 0;
    for (GtiLeg leg : route.getLegs())
    {
      final String line = leg.getLine();
      TextView badge = null;
      if (leg.isRide() && line != null && ++lines <= MAX_BADGES)
      {
        badge = (TextView) inflater.inflate(R.layout.hvv_line_badge, parts, false);
        HvvUi.styleBadge(badge, line, HvvUi.colorOf(leg, line));
      }
      else if (!rides.isEmpty() && "FOOTPATH".equals(leg.getType()) && leg.getDurationMinutes() >= LONG_WALK_MIN)
      {
        badge = (TextView) inflater.inflate(R.layout.hvv_walk_badge, parts, false);
        badge.setText(HvvTripText.minutesText(context, leg.getDurationMinutes()));
        badge.setContentDescription(context.getString(R.string.hvv_leg_walk, leg.getDurationMinutes()));
      }
      if (badge != null)
        parts.addView(badge, parts.indexOfChild(summary));
    }
    // The sources suggest a connection on foot only when the place is close by.
    final ImageView walk = row.findViewById(R.id.hvv_connection_walk);
    final boolean isByBike = isByBike(route);
    if (isByBike)
      walk.setImageResource(BIKE_ICON);
    UiUtils.showIf(rides.isEmpty() || isByBike, walk);

    summary.setText(summaryText(context, plan));
    alignParts(parts);
    if (route.isCancelled())
    {
      leave.setText(R.string.hvv_departures_cancelled);
      leave.setTextColor(ContextCompat.getColor(context, R.color.base_red));
    }
    else if (plan.mNeedsHurry)
    {
      leave.setText(R.string.hvv_connections_hurry);
      leave.setTextColor(ContextCompat.getColor(context, R.color.hvv_tight_text));
    }
    else if (plan.mIsOnBoard)
      UiUtils.setTextAndHideIfEmpty(leave, getOffText(context, plan.getLastChanceMillis()));
    else
      UiUtils.setTextAndHideIfEmpty(leave, leaveText(context, route.getStartMillis()));

    boolean disrupted = false;
    for (GtiLeg ride : rides)
      disrupted |= !ride.getNotices().isEmpty();
    UiUtils.showIf(disrupted, row.findViewById(R.id.hvv_connection_notice));

    chevron.setImageResource(expanded ? R.drawable.ic_expand_less : R.drawable.ic_expand_more);
    UiUtils.showIf(selected, chevron);
    row.setSelected(selected);
    return row;
  }

  /** Makes the picture, the badges and the text of a row equally high, whatever the size of the letters is. */
  private static void alignParts(@NonNull ViewGroup parts)
  {
    int height = 0;
    for (int i = 0; i < parts.getChildCount(); i++)
    {
      final View part = parts.getChildAt(i);
      part.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
      if (part.getVisibility() != View.GONE)
        height = Math.max(height, part.getMeasuredHeight());
    }
    for (int i = 0; i < parts.getChildCount(); i++)
      parts.getChildAt(i).getLayoutParams().height = height;
  }

  /**
   * Fills the row above the connections that asks whether the user is on a vehicle, or tells that they are.
   *
   * @param rides the rides on the vehicles that it can be.
   * @param isSaid whether the user has said that they are on the first of them.
   */
  static void fillAboard(@NonNull View row, @NonNull List<GtiLeg> rides, boolean isSaid)
  {
    final Context context = row.getContext();
    final ViewGroup badges = row.findViewById(R.id.hvv_routing_aboard_lines);
    final TextView text = row.findViewById(R.id.hvv_routing_aboard_text);
    final TextView action = row.findViewById(R.id.hvv_routing_aboard_action);
    badges.removeAllViews();
    final List<String> lines = new ArrayList<>();
    for (GtiLeg ride : rides)
    {
      final String line = ride.getLine();
      if (line == null || lines.contains(line) || lines.size() == MAX_ABOARD)
        continue;
      lines.add(line);
      final TextView badge = (TextView) LayoutInflater.from(context).inflate(R.layout.hvv_line_badge, badges, false);
      HvvUi.styleBadge(badge, line, HvvUi.colorOf(ride, line));
      badges.addView(badge);
    }
    final String direction = rides.get(0).getDirection();
    if (isSaid)
      text.setText(context.getString(R.string.hvv_aboard_is, direction));
    else if (rides.size() == 1)
      text.setText(context.getString(R.string.hvv_aboard_ask, direction));
    else
      text.setText(R.string.hvv_aboard_ask_which);
    action.setText(isSaid ? R.string.hvv_aboard_change : rides.size() == 1 ? R.string.yes : R.string.hvv_aboard_choose);
  }

  /**
   * A row for one departure: the line, its direction and in how many minutes it leaves.
   *
   * @param detail what stands below the direction, such as the platform, or null.
   */
  @NonNull
  static View departureRow(@NonNull ViewGroup parent, @NonNull GtiDeparture departure, @ColorInt int color,
                           @Nullable String detail)
  {
    final Context context = parent.getContext();
    final View row = LayoutInflater.from(context).inflate(R.layout.hvv_departure_row, parent, false);
    final TextView direction = row.findViewById(R.id.hvv_direction);
    final TextView time = row.findViewById(R.id.hvv_time);
    final TextView delay = row.findViewById(R.id.hvv_delay);

    HvvUi.styleBadge(row.findViewById(R.id.hvv_line), departure.getLine(), color);
    direction.setText(departure.getDirection() == null ? "" : departure.getDirection());
    UiUtils.setTextAndHideIfEmpty(row.findViewById(R.id.hvv_platform), detail);

    if (departure.isCancelled())
    {
      direction.setPaintFlags(direction.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
      time.setText(R.string.hvv_departures_cancelled);
      time.setTextColor(ContextCompat.getColor(context, R.color.base_red));
      UiUtils.hide(delay);
      return row;
    }

    final int minutes = departure.getExpectedMinutes();
    time.setText(minutes <= 0 ? context.getString(R.string.hvv_departures_now)
                              : context.getString(R.string.hvv_departures_minutes, minutes));
    final int delayMinutes = departure.getDelayMinutes();
    if (delayMinutes > 0)
      UiUtils.setTextAndShow(delay, context.getString(R.string.hvv_departures_delay, delayMinutes));
    else
      UiUtils.hide(delay);
    return row;
  }

  /** Whether the user rides their own bicycle on a part of a connection. */
  private static boolean isByBike(@NonNull GtiRoute route)
  {
    for (GtiLeg leg : route.getLegs())
    {
      if (BikeWays.isRide(leg))
        return true;
    }
    return false;
  }

  /**
   * A row for one leg: a ride with its badge, direction, times and platform, or a walk with its length. What disrupts
   * a ride comes below, and tapping it shows the whole text.
   *
   * @param stopsPassed for a ride, how many of its stops on the way to list as passed; -1 lists none of them.
   * @param minutes how long a walk takes, or -1 if that is unknown.
   * @param exit the exit that a walk leaves its station by, or null.
   */
  @NonNull
  static View legRow(@NonNull ViewGroup parent, @NonNull GtiLeg leg, int stopsPassed, int minutes,
                     @Nullable String exit)
  {
    final Context context = parent.getContext();
    final View row = LayoutInflater.from(context).inflate(R.layout.hvv_leg_row, parent, false);
    final TextView badge = row.findViewById(R.id.hvv_leg_line);
    final ImageView walk = row.findViewById(R.id.hvv_leg_walk);
    final TextView title = row.findViewById(R.id.hvv_leg_title);
    final TextView detail = row.findViewById(R.id.hvv_leg_detail);

    final String line = leg.getLine();
    if (leg.isRide() && line != null)
    {
      HvvUi.styleBadge(badge, line, HvvUi.colorOf(leg, line));
      UiUtils.show(badge);
      final String direction = leg.getDirection();
      title.setText(direction == null ? line : direction);
      if (leg.isCancelled())
        title.setPaintFlags(title.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
      // Passed stops keep the text's color at a third of its strength. That reads as grayed out in either theme.
      final int dimmed = ColorUtils.setAlphaComponent(detail.getCurrentTextColor(), 0x55);
      UiUtils.setTextAndShow(detail, rideDetail(context, leg, stopsPassed, dimmed));
      if (!leg.getNotices().isEmpty())
      {
        final View notice = row.findViewById(R.id.hvv_leg_notice);
        ((TextView) row.findViewById(R.id.hvv_leg_notice_text)).setText(noticesText(context, leg.getNotices()));
        notice.setOnClickListener(v -> showNotices(context, leg));
        UiUtils.show(notice);
      }
    }
    else
    {
      if (BikeWays.isRide(leg))
        walk.setImageResource(BIKE_ICON);
      UiUtils.show(walk);
      title.setText(walkTitle(context, leg, minutes));
      final List<String> parts = new ArrayList<>();
      final String to = leg.getToName();
      if (to != null)
        parts.add(context.getString(R.string.hvv_leg_to, to));
      if (exit != null)
        parts.add(context.getString(R.string.hvv_step_take_exit, exit));
      UiUtils.setTextAndHideIfEmpty(detail, TextUtils.join("\n", parts));
    }
    return row;
  }

  /** Adds to the row of a ride where on the train to get on, if that is known. */
  static void addPart(@NonNull View row, @Nullable HvvPlatforms.Part part)
  {
    if (part == null)
      return;
    final TextView detail = row.findViewById(R.id.hvv_leg_detail);
    detail.setText(TextUtils.concat(HvvTripText.partText(row.getContext(), part), "\n", detail.getText()));
  }

  /** Adds a button to the row of a walk that searches for another way around what is right ahead. */
  static void addBlockedButton(@NonNull View row, @NonNull View.OnClickListener onBlocked)
  {
    final View button = row.findViewById(R.id.hvv_leg_blocked);
    button.setOnClickListener(onBlocked);
    UiUtils.show(button);
  }

  /** The legs of a connection that route planning has found, with its stops in between. */
  static void addPlan(@NonNull ViewGroup parent, @NonNull HvvPlan plan)
  {
    addLegs(parent, plan.mFirst);
    for (HvvTour.Stop stop : plan.mTour.getStops())
    {
      parent.addView(stopRow(parent, stop, null));
      if (stop.mOnward == null)
        return;
      addLegs(parent, stop.mOnward);
    }
  }

  private static void addLegs(@NonNull ViewGroup parent, @NonNull GtiRoute route)
  {
    for (GtiLeg leg : route.getLegs())
      parent.addView(legRow(parent, leg, -1, leg.getDurationMinutes(), null));
  }

  /**
   * A row for a stop on the way that is still to come.
   *
   * @param onRemove the button to remove it, or null for none.
   */
  @NonNull
  static View stopRow(@NonNull ViewGroup parent, @NonNull HvvTour.Stop stop, @Nullable View.OnClickListener onRemove)
  {
    final Context context = parent.getContext();
    final View row = LayoutInflater.from(context).inflate(R.layout.hvv_stop_row, parent, false);
    ((TextView) row.findViewById(R.id.hvv_stop_name)).setText(HvvTripText.stopTitle(context, stop));
    String detail = context.getString(R.string.hvv_stop_open_text);
    if (!stop.isOpen())
    {
      detail = HvvTripText.stayText(context, stop.mMinutes);
      final long leave = stop.mOnward == null ? GtiLeg.UNKNOWN_TIME : stop.mOnward.getStartMillis();
      if (leave != GtiLeg.UNKNOWN_TIME)
        detail += SEPARATOR + context.getString(R.string.hvv_step_leave_at, HvvTripText.time(context, leave));
    }
    ((TextView) row.findViewById(R.id.hvv_stop_detail)).setText(detail);
    final View remove = row.findViewById(R.id.hvv_stop_remove);
    remove.setContentDescription(context.getString(R.string.hvv_stop_remove, stop.mPlace.mName));
    remove.setOnClickListener(onRemove);
    UiUtils.showIf(onRemove != null, remove);
    return row;
  }

  /**
   * A row for the stop where the user is, with buttons to go on and to stay longer.
   *
   * @param onLonger the button to stay longer, or null while the stay has no end.
   */
  @NonNull
  static View stayRow(@NonNull ViewGroup parent, @NonNull String name, @NonNull String detail,
                      @NonNull View.OnClickListener onGoOn, @Nullable View.OnClickListener onLonger)
  {
    final Context context = parent.getContext();
    final View row = LayoutInflater.from(context).inflate(R.layout.hvv_stop_row, parent, false);
    ((TextView) row.findViewById(R.id.hvv_stop_name)).setText(name);
    ((TextView) row.findViewById(R.id.hvv_stop_detail)).setText(detail);
    row.findViewById(R.id.hvv_stop_go_on).setOnClickListener(onGoOn);
    final TextView longer = row.findViewById(R.id.hvv_stop_longer);
    longer.setText(context.getString(R.string.hvv_stop_longer, HvvTourGuide.LONGER_MIN));
    longer.setOnClickListener(onLonger);
    UiUtils.showIf(onLonger != null, longer);
    UiUtils.show(row.findViewById(R.id.hvv_stop_actions));
    return row;
  }

  /** A line for each notice, such as "Construction work: Sperrung Barmbek – Ohlstedt". */
  @NonNull
  private static String noticesText(@NonNull Context context, @NonNull List<HvvNotice> notices)
  {
    final List<String> lines = new ArrayList<>();
    for (HvvNotice notice : notices.subList(0, Math.min(MAX_NOTICES, notices.size())))
    {
      final String kind = notice.kindText(context);
      final String title = HvvUi.plainText(notice.getTitle());
      if (!kind.isEmpty() && !title.isEmpty())
        lines.add(context.getString(R.string.hvv_notice_kind_and_title, kind, title));
      else if (!kind.isEmpty() || !title.isEmpty())
        lines.add(kind + title);
      else
        lines.add(context.getString(R.string.hvv_notice_other));
    }
    if (notices.size() > MAX_NOTICES)
      lines.add("…");
    return TextUtils.join("\n", lines);
  }

  /** Shows the notices about a ride in full. Their text can be selected, for example to have it translated. */
  private static void showNotices(@NonNull Context context, @NonNull GtiLeg ride)
  {
    final List<String> parts = new ArrayList<>();
    for (HvvNotice notice : ride.getNotices())
    {
      final List<String> lines = new ArrayList<>();
      for (String line : new String[] {notice.kindText(context), HvvUi.plainText(notice.getTitle()),
                                       HvvUi.plainText(notice.getText()), notice.getUrl()})
      {
        if (line != null && !line.isEmpty())
          lines.add(line);
      }
      parts.add(TextUtils.join("\n", lines));
    }
    final AlertDialog dialog =
        new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
            .setTitle(ride.getLine() == null ? context.getString(R.string.hvv_notices_sign)
                                             : context.getString(R.string.hvv_notices_title, ride.getLine()))
            .setMessage(TextUtils.join("\n\n", parts))
            .setPositiveButton(R.string.close, null)
            .show();
    final TextView message = dialog.findViewById(android.R.id.message);
    if (message != null)
    {
      message.setAutoLinkMask(Linkify.WEB_URLS);
      message.setText(message.getText());
      message.setTextIsSelectable(true);
      message.setMovementMethod(LinkMovementMethod.getInstance());
    }
  }

  /** Tints the row of the step the user is at with the accent color. */
  static void highlight(@NonNull View row)
  {
    final int accent = ContextCompat.getColor(row.getContext(), R.color.base_accent);
    row.setBackgroundColor(ColorUtils.setAlphaComponent(accent, HIGHLIGHT_ALPHA));
  }

  @NonNull
  private static String walkTitle(@NonNull Context context, @NonNull GtiLeg leg, int minutes)
  {
    switch (leg.getType())
    {
    case BikeWays.LEG_TYPE:
      return HvvTripText.join(context.getString(R.string.hvv_leg_ride_bike, Math.max(1, minutes)),
                              HvvTripText.formatDistance(context, new HvvGeo.Path(leg.getPath()).length()));
    case "CHANGE_SAME_PLATFORM": return context.getString(R.string.hvv_leg_change_same_platform);
    case "CHANGE":
      return minutes > 0 ? context.getString(R.string.hvv_leg_change_minutes, minutes)
                         : context.getString(R.string.hvv_leg_change);
    default:
      return minutes > 0 ? context.getString(R.string.hvv_leg_walk, minutes)
                         : context.getString(R.string.hvv_leg_walk_short);
    }
  }

  /** For example "there at 15:06", and where that is if the way from a stop on isn't known yet. */
  @NonNull
  private static String summaryText(@NonNull Context context, @NonNull HvvPlan plan)
  {
    final long end = plan.getWhole().getEndMillis();
    final TransitSource.Destination openEnd = plan.getOpenEnd();
    return HvvTripText.join(
        end == GtiLeg.UNKNOWN_TIME ? "" : context.getString(R.string.hvv_there_at, HvvUi.formatTime(context, end)),
        openEnd == null ? "" : context.getString(R.string.hvv_leg_to, openEnd.mName));
  }

  /** How soon the user gets off the vehicle that they are on, such as "off in 4 min". */
  @NonNull
  private static String getOffText(@NonNull Context context, long millis)
  {
    if (millis == GtiLeg.UNKNOWN_TIME)
      return "";
    final long minutes = (millis - System.currentTimeMillis()) / 60_000;
    return minutes <= 0 ? context.getString(R.string.hvv_connections_off_now)
                        : context.getString(R.string.hvv_connections_off_in, (int) minutes);
  }

  /** How soon to set off, such as "in 4 min", or when if that is further away or has passed. */
  @NonNull
  private static String leaveText(@NonNull Context context, long startMillis)
  {
    if (startMillis == GtiLeg.UNKNOWN_TIME)
      return "";
    if (!DateUtils.isToday(startMillis))
      return HvvUi.formatTimeAndDay(context, startMillis);
    final long untilStart = startMillis - System.currentTimeMillis();
    final long minutes = untilStart / 60_000;
    if (untilStart < -DEPARTED_SLACK_MS || minutes > MAX_LEAVE_IN_MINUTES)
      return HvvUi.formatTime(context, startMillis);
    return minutes <= 0 ? context.getString(R.string.hvv_departures_now)
                        : context.getString(R.string.hvv_connections_leave_in, (int) minutes);
  }

  /**
   * When and where the ride begins with its platform, and when and where it ends. With stopsPassed of 0 or more the
   * stops on the way come in between, and the passed ones are grayed out.
   */
  @NonNull
  private static CharSequence rideDetail(@NonNull Context context, @NonNull GtiLeg leg, int stopsPassed,
                                         int dimmedColor)
  {
    final SpannableStringBuilder text = new SpannableStringBuilder();
    appendStop(context, text, leg.getDepartureMillis(), leg.getDepartureDelayMinutes(), leg.getFromName(),
               leg.getPlatform());
    final List<GtiLeg.Stop> stops = leg.getStops();
    if (stopsPassed >= 0 && stops != null)
    {
      for (int i = 0; i < stops.size(); i++)
      {
        final GtiLeg.Stop stop = stops.get(i);
        text.append('\n');
        final int start = text.length();
        final long time = stop.getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stop.getArrivalMillis()
                                                                          : stop.getLeaveMillis();
        if (time != GtiLeg.UNKNOWN_TIME)
          text.append(HvvUi.formatTime(context, time)).append(' ');
        text.append(stop.getName() == null ? "?" : stop.getName());
        if (i < stopsPassed)
          text.setSpan(new ForegroundColorSpan(dimmedColor), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      }
    }
    text.append('\n');
    appendStop(context, text, leg.getArrivalMillis(), leg.getArrivalDelayMinutes(), leg.getToName(), null);
    if (leg.isCancelled())
    {
      text.append('\n');
      appendRed(context, text, context.getString(R.string.hvv_departures_cancelled));
    }
    return text;
  }

  private static void appendStop(@NonNull Context context, @NonNull SpannableStringBuilder text, long millis,
                                 int delayMinutes, @Nullable String name, @Nullable String platform)
  {
    if (millis != GtiLeg.UNKNOWN_TIME)
    {
      text.append(HvvUi.formatTime(context, millis));
      if (delayMinutes > 0)
      {
        text.append(' ');
        appendRed(context, text, context.getString(R.string.hvv_departures_delay, delayMinutes));
      }
      text.append(' ');
    }
    if (name != null)
      text.append(name);
    if (platform != null)
      text.append(SEPARATOR).append(platform);
  }

  private static void appendRed(@NonNull Context context, @NonNull SpannableStringBuilder text, @NonNull String part)
  {
    final int start = text.length();
    text.append(part);
    text.setSpan(new ForegroundColorSpan(ContextCompat.getColor(context, R.color.base_red)), start, text.length(),
                 Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }
}
