package app.organicmaps.hvv;

import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The user's places and regular trips. A tap plans the way to a place, and holding a place changes it. */
public final class MyPlacesSheet extends BottomSheetDialogFragment
{
  static final String TAG = "MY_PLACES_SHEET_TAG";
  private static final int MIN_COLUMNS = 4;
  private static final int COLUMN_DP = 90;
  private static final float EMPTY_ALPHA = 0.45f;
  @ColorInt
  private static final int BIKE_COLOR = 0xFF00695C;

  @Nullable
  private GridLayout mPlaces;
  @Nullable
  private View mHint;
  @Nullable
  private ViewGroup mTrips;
  @Nullable
  private View mAddTrip;
  @Nullable
  private View mTripsHint;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    return inflater.inflate(R.layout.my_places_sheet, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    mPlaces = view.findViewById(R.id.my_places_grid);
    mHint = view.findViewById(R.id.my_places_hint);
    mTrips = view.findViewById(R.id.regular_trips_list);
    mAddTrip = view.findViewById(R.id.regular_trips_add);
    mTripsHint = view.findViewById(R.id.regular_trips_hint);
    RegularTrips.setListener(this::renderTrips);
    render();
  }

  @Override
  public void onStart()
  {
    super.onStart();
    // In landscape, a sheet would only show its top.
    final BottomSheetBehavior<View> behavior = BottomSheetBehavior.from((View) requireView().getParent());
    behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
    behavior.setSkipCollapsed(true);
  }

  @Override
  public void onDestroyView()
  {
    super.onDestroyView();
    RegularTrips.setListener(null);
    mPlaces = null;
    mHint = null;
    mTrips = null;
    mAddTrip = null;
    mTripsHint = null;
  }

  private void render()
  {
    if (mPlaces == null || mHint == null || !isAdded())
      return;
    final MwmActivity activity = (MwmActivity) requireActivity();
    mPlaces.removeAllViews();
    mPlaces.setColumnCount(Math.max(MIN_COLUMNS, getResources().getConfiguration().screenWidthDp / COLUMN_DP));
    final List<MyPlace> places = MyPlaces.get(activity);
    for (MyPlace place : places)
    {
      final View item = addItem(place.mIcon.mImage, place.mIcon.mColor, place.mName);
      item.setOnClickListener(v -> {
        dismiss();
        MyPlacesUi.routeTo(place);
      });
      item.setOnLongClickListener(v -> {
        MyPlaceDialog.edit(activity, place, this::render);
        return true;
      });
    }
    addBike(activity);
    if (places.isEmpty())
    {
      addSuggestion(activity, MyPlace.Icon.HOME);
      addSuggestion(activity, MyPlace.Icon.WORK);
    }
    final View add =
        addItem(R.drawable.ic_plus, ThemeUtils.getColor(activity, R.attr.iconTint), getString(R.string.my_place_add));
    add.setOnClickListener(v -> add(activity, places.isEmpty() ? MyPlace.Icon.HOME : MyPlace.Icon.STAR));
    UiUtils.showIf(!places.isEmpty(), mHint);
    renderTrips();
  }

  /** The bicycle that is locked somewhere. Its button leads there. */
  private void addBike(@NonNull MwmActivity activity)
  {
    final LockedBike bike = LockedBike.get(activity);
    if (bike == null)
      return;
    final View item = addItem(HvvRows.BIKE_ICON, BIKE_COLOR, getString(R.string.hvv_bike_title));
    item.setOnClickListener(v -> {
      dismiss();
      MyPlacesUi.routeTo(
          new MyPlace(MyPlaces.newId(), bike.getTitle(activity), MyPlace.Icon.STAR, bike.mLat, bike.mLon, ""));
    });
    item.setOnLongClickListener(v -> {
      BikeOptions.show(activity, bike, this::render);
      return true;
    });
  }

  private void renderTrips()
  {
    if (mTrips == null || mAddTrip == null || mTripsHint == null || !isAdded())
      return;
    final MwmActivity activity = (MwmActivity) requireActivity();
    mTrips.removeAllViews();
    for (RegularTrip trip : RegularTrips.get(activity))
      addTrip(activity, trip, mTrips);
    // A trip goes from one place to another.
    final boolean canAdd = MyPlaces.get(activity).size() >= 2;
    UiUtils.showIf(canAdd, mAddTrip);
    UiUtils.showIf(!canAdd, mTripsHint);
    mAddTrip.setOnClickListener(v -> RegularTripDialog.show(activity, null));
  }

  private void addTrip(@NonNull MwmActivity activity, @NonNull RegularTrip trip, @NonNull ViewGroup list)
  {
    final MyPlace from = RegularTrips.getFrom(activity, trip);
    final MyPlace to = RegularTrips.getTo(activity, trip);
    if (from == null || to == null)
      return;
    final View item = getLayoutInflater().inflate(R.layout.regular_trip_item, list, false);
    ((TextView) item.findViewById(R.id.regular_trip_title))
        .setText(trip.mOnce == null ? getString(R.string.regular_trip_from_to, from.mName, to.mName)
                                    : getString(R.string.regular_trip_last_to, to.mName));
    ((TextView) item.findViewById(R.id.regular_trip_detail)).setText(detailOf(activity, trip));
    final CompoundButton isOn = item.findViewById(R.id.regular_trip_on);
    isOn.setChecked(trip.mIsOn);
    isOn.setOnCheckedChangeListener((button, checked) -> {
      if (trip.mOnce == null)
        RegularTrips.put(activity, trip.turned(checked));
      else
        RegularTrips.remove(activity, trip.mId);
    });
    if (trip.mOnce == null)
      item.setOnClickListener(v -> RegularTripDialog.show(activity, trip));
    list.addView(item);
  }

  /** For example "Mon, Tue, Wed, there by 9:00", and when to leave the next time. */
  @NonNull
  private String detailOf(@NonNull MwmActivity activity, @NonNull RegularTrip trip)
  {
    final RegularTripRun run = RegularTrips.getRun(activity, trip.mId);
    final boolean isKnown = run.mLeave > System.currentTimeMillis();
    if (trip.mOnce != null)
      return isKnown ? getString(R.string.hvv_step_leave_at, HvvUi.formatTimeAndDay(activity, run.mLeave)) : "";
    final Locale locale = Locale.getDefault();
    final List<String> days = new ArrayList<>();
    for (DayOfWeek day : trip.getDays())
      days.add(day.getDisplayName(TextStyle.SHORT, locale));
    final String when = getString(R.string.regular_trip_when, TextUtils.join(", ", days),
                                  RegularTripDialog.formatMinute(activity, trip.mArriveMinute));
    if (!trip.mIsOn)
      return when;
    return isKnown ? when + "\n" + getString(R.string.regular_trip_next, HvvUi.formatTimeAndDay(activity, run.mLeave))
                   : when;
  }

  /** A place that most people have, but this user not yet. */
  private void addSuggestion(@NonNull MwmActivity activity, @NonNull MyPlace.Icon icon)
  {
    final View item = addItem(icon.mImage, icon.mColor, getString(icon.mName));
    item.setAlpha(EMPTY_ALPHA);
    item.setOnClickListener(v -> add(activity, icon));
  }

  private void add(@NonNull MwmActivity activity, @NonNull MyPlace.Icon icon)
  {
    dismiss();
    MyPlaceDialog.add(activity, icon);
  }

  @NonNull
  private View addItem(@DrawableRes int image, @ColorInt int color, @NonNull String name)
  {
    final View item = getLayoutInflater().inflate(R.layout.my_place_item, mPlaces, false);
    final ImageView icon = item.findViewById(R.id.my_place_image);
    icon.setImageResource(image);
    icon.setColorFilter(Color.WHITE);
    icon.setBackground(MyPlaces.circle(color));
    ((TextView) item.findViewById(R.id.my_place_title)).setText(name);
    if (mPlaces != null)
      mPlaces.addView(item);
    return item;
  }
}
