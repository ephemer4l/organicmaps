package app.organicmaps.hvv;

import android.app.TimePickerDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.util.ThemeUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** Asks for a regular trip: between which places, on which days, when to be there, and when to be told. */
final class RegularTripDialog
{
  private static final int[] NOTICES = {5, 10, 15, 20, 30, 45, 60};
  private static final int WORKDAYS = 0b0011111;
  private static final int NINE = 9 * 60;
  private static final int DAY_SIZE_DP = 36;

  @NonNull
  private final MwmActivity mActivity;
  @NonNull
  private final List<MyPlace> mPlaces;
  @NonNull
  private final Spinner mFrom;
  @NonNull
  private final Spinner mTo;
  @NonNull
  private final LinearLayout mDayViews;
  @NonNull
  private final TextView mTime;
  @NonNull
  private final Spinner mNotice;
  private int mDays;
  private int mArriveMinute;

  private RegularTripDialog(@NonNull MwmActivity activity, @NonNull View view, @NonNull List<MyPlace> places)
  {
    mActivity = activity;
    mPlaces = places;
    mFrom = view.findViewById(R.id.regular_trip_from);
    mTo = view.findViewById(R.id.regular_trip_to);
    mDayViews = view.findViewById(R.id.regular_trip_days);
    mTime = view.findViewById(R.id.regular_trip_time);
    mNotice = view.findViewById(R.id.regular_trip_notice);
  }

  /** @param trip the trip to change, or null for a new one. */
  static void show(@NonNull MwmActivity activity, @Nullable RegularTrip trip)
  {
    final View view = LayoutInflater.from(activity).inflate(R.layout.regular_trip_dialog, null);
    final RegularTripDialog dialog = new RegularTripDialog(activity, view, MyPlaces.get(activity));
    dialog.fill(trip);
    final MaterialAlertDialogBuilder builder =
        new MaterialAlertDialogBuilder(activity, R.style.MwmTheme_AlertDialog)
            .setTitle(trip == null ? R.string.regular_trip_add_title : R.string.regular_trip_edit_title)
            .setView(view)
            .setPositiveButton(R.string.save, (d, which) -> dialog.save(trip));
    if (trip == null)
      builder.setNegativeButton(R.string.cancel, null);
    else
      builder.setNegativeButton(R.string.delete, (d, which) -> RegularTrips.remove(activity, trip.mId));
    builder.show();
  }

  private void fill(@Nullable RegularTrip trip)
  {
    final List<String> names = new ArrayList<>();
    for (MyPlace place : mPlaces)
      names.add(place.mName);
    mFrom.setAdapter(adapter(names));
    mTo.setAdapter(adapter(names));
    final List<String> notices = new ArrayList<>();
    for (int minutes : NOTICES)
      notices.add(mActivity.getString(R.string.regular_trip_notice, minutes));
    mNotice.setAdapter(adapter(notices));

    // The first place is home for most people, and the second one is where they go every day.
    mFrom.setSelection(trip == null ? 0 : indexOf(trip.mFromId));
    mTo.setSelection(trip == null ? 1 : indexOf(trip.mToId));
    mDays = trip == null ? WORKDAYS : trip.mDays;
    mArriveMinute = trip == null ? NINE : trip.mArriveMinute;
    final int notice = trip == null ? RegularTrip.DEFAULT_NOTICE : trip.mNotice;
    for (int i = 0; i < NOTICES.length; i++)
    {
      if (NOTICES[i] == notice)
        mNotice.setSelection(i);
    }
    addDays();
    showTime();
    mTime.setOnClickListener(
        v -> new TimePickerDialog(mActivity, (picker, hour, minute) -> {
               mArriveMinute = hour * 60 + minute;
               showTime();
             }, mArriveMinute / 60, mArriveMinute % 60, DateFormat.is24HourFormat(mActivity)).show());
  }

  @NonNull
  private ArrayAdapter<String> adapter(@NonNull List<String> texts)
  {
    final ArrayAdapter<String> adapter = new ArrayAdapter<>(mActivity, android.R.layout.simple_spinner_item, texts);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    return adapter;
  }

  private int indexOf(@NonNull String placeId)
  {
    for (int i = 0; i < mPlaces.size(); i++)
    {
      if (mPlaces.get(i).mId.equals(placeId))
        return i;
    }
    return 0;
  }

  /** A round button for each day of the week, beginning with the day that the user's language begins it with. */
  private void addDays()
  {
    final Locale locale = Locale.getDefault();
    final int size = Math.round(DAY_SIZE_DP * mActivity.getResources().getDisplayMetrics().density);
    final DayOfWeek first = WeekFields.of(locale).getFirstDayOfWeek();
    for (int i = 0; i < 7; i++)
    {
      final DayOfWeek day = first.plus(i);
      final TextView view = new TextView(mActivity);
      view.setText(day.getDisplayName(TextStyle.SHORT, locale));
      view.setContentDescription(day.getDisplayName(TextStyle.FULL, locale));
      view.setGravity(Gravity.CENTER);
      view.setMaxLines(1);
      view.setOnClickListener(v -> {
        mDays ^= RegularTrip.bitOf(day);
        showDay(view, day);
      });
      showDay(view, day);
      mDayViews.addView(view, new LinearLayout.LayoutParams(0, size, 1));
    }
  }

  private void showDay(@NonNull TextView view, @NonNull DayOfWeek day)
  {
    final boolean isOn = (mDays & RegularTrip.bitOf(day)) != 0;
    final int accent = ThemeUtils.getColor(mActivity, androidx.appcompat.R.attr.colorAccent);
    final GradientDrawable shape = new GradientDrawable();
    shape.setCornerRadius(DAY_SIZE_DP * mActivity.getResources().getDisplayMetrics().density / 2);
    shape.setColor(isOn ? accent : Color.TRANSPARENT);
    view.setBackground(shape);
    view.setTextColor(isOn ? ColorStateList.valueOf(Color.WHITE) : mTime.getTextColors());
    view.setSelected(isOn);
  }

  private void showTime()
  {
    mTime.setText(mActivity.getString(R.string.regular_trip_be_there, formatMinute(mActivity, mArriveMinute)));
  }

  private void save(@Nullable RegularTrip old)
  {
    final MyPlace from = mPlaces.get(mFrom.getSelectedItemPosition());
    final MyPlace to = mPlaces.get(mTo.getSelectedItemPosition());
    if (from == to || mDays == 0)
    {
      Toast
          .makeText(mActivity, from == to ? R.string.regular_trip_same_place : R.string.regular_trip_no_day,
                    Toast.LENGTH_LONG)
          .show();
      return;
    }
    RegularTrips.put(mActivity, new RegularTrip(old == null ? MyPlaces.newId() : old.mId, from.mId, to.mId, mDays,
                                                mArriveMinute, NOTICES[mNotice.getSelectedItemPosition()], true));
    // Without the permission, there is no way to tell them.
    mActivity.requestPostNotificationsPermission();
  }

  /** A time of the day in the user's 12- or 24-hour format. */
  @NonNull
  static String formatMinute(@NonNull Context context, int minute)
  {
    final Calendar time = Calendar.getInstance();
    time.set(Calendar.HOUR_OF_DAY, minute / 60);
    time.set(Calendar.MINUTE, minute % 60);
    return HvvUi.formatTime(context, time.getTimeInMillis());
  }
}
