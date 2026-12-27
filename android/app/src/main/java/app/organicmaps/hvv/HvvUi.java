package app.organicmaps.hvv;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.text.HtmlCompat;
import app.organicmaps.R;
import java.time.LocalDate;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/** Line colors, line badges and texts that the HVV sections of the place page share. */
final class HvvUi
{
  private static final float BADGE_CORNER_RADIUS_DP = 4;

  // Colors by vehicle type, for lines that have no color of their own.
  private static final int COLOR_U_BAHN = 0xFF1565C0;
  private static final int COLOR_S_BAHN = 0xFF2E7D32;
  private static final int COLOR_OTHER_TRAIN = 0xFF546E7A;
  private static final int COLOR_BUS = 0xFFC62828;
  private static final int COLOR_FERRY = 0xFF0277BD;
  private static final int COLOR_OTHER = 0xFF455A64;

  /** Colors of the rapid transit lines, close to the ones on HVV's network map. */
  private static final Map<String, Integer> LINE_COLORS = new HashMap<>();

  static
  {
    LINE_COLORS.put("U1", 0xFF006AB3);
    LINE_COLORS.put("U2", 0xFFE2001A);
    LINE_COLORS.put("U3", 0xFFFFDC00);
    LINE_COLORS.put("U4", 0xFF0098A1);
    LINE_COLORS.put("S1", 0xFF00962C);
    LINE_COLORS.put("S2", 0xFFB41439);
    LINE_COLORS.put("S3", 0xFF54216E);
    LINE_COLORS.put("S5", 0xFF008ABD);
  }

  private HvvUi() {}

  /** Whether the screen that a view belongs to can still show a dialog. After a search, it may be gone. */
  static boolean canShowDialog(@NonNull Context context)
  {
    Context at = context;
    while (at instanceof ContextWrapper && !(at instanceof Activity))
      at = ((ContextWrapper) at).getBaseContext();
    return at instanceof Activity && !((Activity) at).isFinishing() && !((Activity) at).isDestroyed();
  }

  /**
   * The color of a line: HVV's own for the U-Bahn and S-Bahn lines, otherwise one that tells the vehicle type.
   *
   * @param simpleType GTI's coarse vehicle type, such as BUS, TRAIN or SHIP.
   */
  static int lineColor(@NonNull String line, @Nullable String simpleType)
  {
    final Integer known = LINE_COLORS.get(line);
    if (known != null)
      return known;
    if ("SHIP".equals(simpleType))
      return COLOR_FERRY;
    if ("BUS".equals(simpleType))
      return COLOR_BUS;
    if ("TRAIN".equals(simpleType))
    {
      if (line.matches("U\\d+"))
        return COLOR_U_BAHN;
      if (line.matches("S\\d+"))
        return COLOR_S_BAHN;
      return COLOR_OTHER_TRAIN;
    }
    return COLOR_OTHER;
  }

  /** The color of a ride: the one its source gives, or else {@link #lineColor}. */
  static int colorOf(@NonNull GtiLeg ride, @NonNull String line)
  {
    return ride.getColor() != 0 ? ride.getColor() : lineColor(line, ride.getType());
  }

  /** Turns a text view into a line badge: the line's name on a rounded patch of its color. */
  static void styleBadge(@NonNull TextView badge, @NonNull String line, int color)
  {
    final GradientDrawable background = new GradientDrawable();
    background.setCornerRadius(BADGE_CORNER_RADIUS_DP * badge.getResources().getDisplayMetrics().density);
    background.setColor(color);
    badge.setBackground(background);
    badge.setTextColor(ColorUtils.calculateLuminance(color) > 0.5 ? Color.BLACK : Color.WHITE);
    badge.setText(line);
  }

  /**
   * A clock time in the user's 12- or 24-hour format and in the phone's time zone. At home that is Hamburg's, and on
   * a journey the phone takes on the local zone by itself.
   */
  @NonNull
  static String formatTime(@NonNull Context context, long millis)
  {
    return DateFormat.getTimeFormat(context).format(new Date(millis));
  }

  /** A day such as "Sat, 12 Dec" in the user's format. */
  @NonNull
  static String formatDay(@NonNull Context context, long millis)
  {
    return DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_ABBREV_WEEKDAY
                                                         | DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH
                                                         | DateUtils.FORMAT_NO_YEAR);
  }

  /** The same for a day counted in days since 1970. */
  @NonNull
  static String formatEpochDay(@NonNull Context context, int day)
  {
    // Noon in Hamburg is on the same day all over Europe.
    return formatDay(
        context, LocalDate.ofEpochDay(day).atTime(12, 0).atZone(OfflineTimetable.HAMBURG).toInstant().toEpochMilli());
  }

  /** A time with its day in front unless it is today, such as "14:30" or "Sat, 12 Dec, 14:30". */
  @NonNull
  static String formatTimeAndDay(@NonNull Context context, long millis)
  {
    final String time = formatTime(context, millis);
    return DateUtils.isToday(millis) ? time : context.getString(R.string.hvv_day_and_time, formatDay(context, millis),
                                                                  time);
  }

  /** A text from a source as plain text. Some of them come with HTML tags. */
  @NonNull
  static String plainText(@Nullable String text)
  {
    if (text == null)
      return "";
    if (text.indexOf('<') < 0 && text.indexOf('&') < 0)
      return text.trim();
    return HtmlCompat.fromHtml(text, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim();
  }

  @NonNull
  static String errorText(@NonNull Context context, @NonNull GtiException error)
  {
    switch (error.getKind())
    {
    case AUTH: return context.getString(R.string.hvv_departures_error_auth);
    case RATE_LIMIT: return context.getString(R.string.hvv_departures_error_rate);
    case NETWORK: return context.getString(R.string.hvv_departures_error_network);
    default:
      final String message = error.getMessage();
      return context.getString(R.string.hvv_departures_error_server, message == null ? "?" : message);
    }
  }
}
