package app.organicmaps.hvv;

import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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
import androidx.annotation.WorkerThread;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Where to? A search, the user's places as large buttons, what leaves from the stations near them, and their regular
 * trips. A tap on any of it plans the way there.
 */
public final class MyPlacesSheet extends BottomSheetDialogFragment
{
  static final String TAG = "MY_PLACES_SHEET_TAG";
  private static final int MIN_COLUMNS = 4;
  private static final int COLUMN_DP = 90;
  private static final float EMPTY_ALPHA = 0.45f;
  /** How long to wait for the position before looking for departures again. */
  private static final long RETRY_MS = 2_000;
  /** A server takes one request a second, and the way to a place that the user taps shouldn't have to wait. */
  private static final long PAUSE_MS = 1_000;

  private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();
  @ColorInt
  private static final int BIKE_COLOR = 0xFF00695C;
  /** For the buttons that aren't places. */
  @ColorInt
  private static final int OTHER_COLOR = 0xFF757575;

  @Nullable
  private GridLayout mPlaces;
  @Nullable
  private View mNear;
  @Nullable
  private ViewGroup mNearRows;
  @Nullable
  private TextView mNearCredit;
  @Nullable
  private ViewGroup mTrips;
  @Nullable
  private View mAddTrip;
  @Nullable
  private View mTripsHint;
  /** Whether a tap on a place changes it. */
  private boolean mIsEditing;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mRefresh = this::loadNear;
  /** Grows with every request, so that nobody goes on with an old one. */
  private volatile int mGeneration;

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
    view.findViewById(R.id.my_places_search).setOnClickListener(v -> {
      final MwmActivity activity = (MwmActivity) requireActivity();
      dismiss();
      MyPlacesUi.searchGoal(activity);
    });
    mNear = view.findViewById(R.id.hvv_near);
    mNearRows = view.findViewById(R.id.hvv_near_rows);
    mNearCredit = view.findViewById(R.id.hvv_near_credit);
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
    loadNear();
  }

  @Override
  public void onStop()
  {
    super.onStop();
    mHandler.removeCallbacks(mRefresh);
    mGeneration++;
  }

  @Override
  public void onDestroyView()
  {
    super.onDestroyView();
    RegularTrips.setListener(null);
    mPlaces = null;
    mNear = null;
    mNearRows = null;
    mNearCredit = null;
    mTrips = null;
    mAddTrip = null;
    mTripsHint = null;
  }

  private void render()
  {
    if (mPlaces == null || !isAdded())
      return;
    final MwmActivity activity = (MwmActivity) requireActivity();
    mPlaces.removeAllViews();
    mPlaces.setColumnCount(Math.max(MIN_COLUMNS, getResources().getConfiguration().screenWidthDp / COLUMN_DP));
    final List<MyPlace> places = MyPlaces.get(activity);
    mIsEditing &= !places.isEmpty();
    for (MyPlace place : places)
    {
      final View item = addItem(place.mIcon.mImage, place.mIcon.mColor, place.mName);
      setActions(item, () -> MyPlacesUi.routeTo(place), () -> MyPlaceDialog.edit(activity, place, this::render));
    }
    addBike(activity);
    if (places.isEmpty())
    {
      addSuggestion(activity, MyPlace.Icon.HOME);
      addSuggestion(activity, MyPlace.Icon.WORK);
    }
    final View add = addItem(R.drawable.ic_plus, OTHER_COLOR, getString(R.string.my_place_add));
    add.setOnClickListener(v -> add(activity, places.isEmpty() ? MyPlace.Icon.HOME : MyPlace.Icon.STAR));
    if (!places.isEmpty())
    {
      final View edit = addItem(mIsEditing ? R.drawable.ic_check : R.drawable.ic_edit, OTHER_COLOR,
                                getString(mIsEditing ? R.string.my_places_done : R.string.my_places_edit));
      edit.setOnClickListener(v -> {
        mIsEditing = !mIsEditing;
        render();
      });
    }
    renderTrips();
  }

  /** A tap goes to a place, and holding it changes it. While the places are changed, a tap does that too. */
  private void setActions(@NonNull View item, @NonNull Runnable go, @NonNull Runnable change)
  {
    item.setOnClickListener(v -> {
      if (mIsEditing)
        change.run();
      else
      {
        dismiss();
        go.run();
      }
    });
    item.setOnLongClickListener(v -> {
      change.run();
      return true;
    });
    UiUtils.showIf(mIsEditing, item.findViewById(R.id.my_place_pencil));
  }

  /** The bicycle that is locked somewhere. Its button leads there. */
  private void addBike(@NonNull MwmActivity activity)
  {
    final LockedBike bike = LockedBike.get(activity);
    if (bike == null)
      return;
    final View item = addItem(HvvRows.BIKE_ICON, BIKE_COLOR, getString(R.string.hvv_bike_title));
    final MyPlace place =
        new MyPlace(MyPlaces.newId(), bike.getTitle(activity), MyPlace.Icon.STAR, bike.mLat, bike.mLon, "");
    setActions(item, () -> MyPlacesUi.routeTo(place), () -> BikeOptions.show(activity, bike, this::render));
  }

  /** Looks for what leaves near the user: at once in the timetable on the phone, and then with live times. */
  private void loadNear()
  {
    mHandler.removeCallbacks(mRefresh);
    if (mNear == null || !isAdded())
      return;
    final Context context = requireContext().getApplicationContext();
    final MapObject here = MwmApplication.from(context).getLocationHelper().getMyPosition();
    if (here == null)
    {
      mHandler.postDelayed(mRefresh, RETRY_MS);
      return;
    }
    final double lat = here.getLat();
    final double lon = here.getLon();
    final TransitSource source = TransitSource.forPlace(context, lat, lon);
    mHandler.postDelayed(mRefresh, source.getRefreshIntervalMs());
    final boolean isFirst = !UiUtils.isVisible(mNear);
    final int generation = ++mGeneration;
    sExecutor.execute(() -> {
      final List<NearbyDepartures.Stop> stops = NearbyDepartures.findStops(context, lat, lon);
      final List<StopBoard> boards = NearbyDepartures.askTimetable(context, stops);
      if (isFirst)
        showNear(generation, stops, boards);
      for (int i = 0; i < stops.size(); i++)
      {
        SystemClock.sleep(PAUSE_MS);
        if (generation != mGeneration)
          return;
        final StopBoard live = NearbyDepartures.askLive(source, stops.get(i));
        if (live.isUnreachable())
          break;
        if (live.mDepartures != null)
          boards.set(i, live);
      }
      showNear(generation, stops, boards);
    });
  }

  @WorkerThread
  private void showNear(int generation, @NonNull List<NearbyDepartures.Stop> stops, @NonNull List<StopBoard> boards)
  {
    final List<StopBoard> shown = new ArrayList<>(boards);
    UiThread.run(() -> renderNear(generation, stops, shown));
  }

  private void renderNear(int generation, @NonNull List<NearbyDepartures.Stop> stops, @NonNull List<StopBoard> boards)
  {
    if (generation != mGeneration || mNear == null || mNearRows == null || mNearCredit == null)
      return;
    final List<List<GtiDeparture>> departures = new ArrayList<>();
    final Set<String> credits = new LinkedHashSet<>();
    for (StopBoard board : boards)
    {
      departures.add(board.mDepartures);
      credits.add(board.mSource.getCreditName());
    }
    final List<NearbyDepartures.Row> rows = NearbyDepartures.toRows(stops, departures);
    mNearRows.removeAllViews();
    for (NearbyDepartures.Row row : rows)
      mNearRows.addView(nearRow(mNearRows, row));
    mNearCredit.setText(getString(R.string.hvv_data_credit, TextUtils.join(", ", credits)));
    UiUtils.showIf(!rows.isEmpty(), mNear);
  }

  @NonNull
  private View nearRow(@NonNull ViewGroup parent, @NonNull NearbyDepartures.Row row)
  {
    final GtiDeparture departure = row.mNext;
    final GtiStation station = row.mStop.mStation;
    String detail = getString(R.string.hvv_near_stop, station.getName(), row.mStop.mWalkMinutes);
    if (!row.mLater.isEmpty())
      detail = HvvTripText.join(detail, getString(R.string.hvv_near_later, TextUtils.join(", ", row.mLater)));
    final int color = departure.getColor() != 0 ? departure.getColor()
                                                : HvvUi.lineColor(departure.getLine(), departure.getSimpleType());
    final View view = HvvRows.departureRow(parent, departure, color, detail);
    view.setBackgroundResource(ThemeUtils.getResource(parent.getContext(), R.attr.clickableBackground));
    view.setOnClickListener(v -> {
      dismiss();
      MyPlacesUi.routeTo(
          MapObject.createMapObject(MapObject.POI, station.getName(), "", station.getLat(), station.getLon()));
    });
    return view;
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
