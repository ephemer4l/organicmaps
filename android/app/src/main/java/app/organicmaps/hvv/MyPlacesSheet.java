package app.organicmaps.hvv;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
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
 * Where to? A search, the user's places as large buttons, and what leaves from the stations near them. A tap on any of
 * it plans the way there. The places and the regular trips are changed here too, but only after a tap on "Edit".
 */
public final class MyPlacesSheet extends BottomSheetDialogFragment
{
  static final String TAG = "MY_PLACES_SHEET_TAG";
  private static final int MIN_COLUMNS = 4;
  private static final int COLUMN_DP = 90;
  private static final int MAX_CELL_DP = 120;
  /** Half of another place shows that there are more of them. */
  private static final float PART_OF_NEXT = 0.5f;
  /** This many departures say enough for most trips. A button shows more. */
  private static final int FEW_ROWS = 3;
  private static final float EMPTY_ALPHA = 0.45f;
  /** How long to wait for the position before looking for departures again. */
  private static final long RETRY_MS = 2_000;
  /** A server takes one request a second, and the way to a place that the user taps shouldn't have to wait. */
  private static final long PAUSE_MS = 1_000;

  private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

  @Nullable
  private GridLayout mPlaces;
  /** Whether a tap on a place changes it. The regular trips are there then too. */
  private boolean mIsEditing;
  @NonNull
  private List<NearbyDepartures.Row> mNear = new ArrayList<>();
  @NonNull
  private String mNearCredit = "";
  private boolean mIsAllShown;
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
    view.findViewById(R.id.my_places_edit).setOnClickListener(v -> edit(true));
    view.findViewById(R.id.my_places_done).setOnClickListener(v -> edit(false));
    view.findViewById(R.id.hvv_near_more).setOnClickListener(v -> {
      mIsAllShown = true;
      render();
    });
    RegularTrips.setListener(this::render);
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
  }

  private void edit(boolean isEditing)
  {
    mIsEditing = isEditing;
    render();
  }

  private void render()
  {
    if (mPlaces == null || !isAdded())
      return;
    final MwmActivity activity = (MwmActivity) requireActivity();
    final View view = requireView();
    final boolean hasPlaces = !MyPlaces.get(activity).isEmpty();
    mIsEditing &= hasPlaces;
    renderPlaces(activity, mPlaces);

    UiUtils.showIf(mIsEditing, view, R.id.my_places_head, R.id.regular_trips);
    UiUtils.showIf(!mIsEditing, view, R.id.my_places_search);
    UiUtils.showIf(!mIsEditing && hasPlaces, view, R.id.my_places_edit);
    ((TextView) view.findViewById(R.id.my_places_title))
        .setText(mIsEditing        ? R.string.regular_trips
                 : mNear.isEmpty() ? R.string.my_places
                                   : R.string.hvv_near_title);
    if (mIsEditing)
      renderTrips(activity, view);
    renderNear(view);
  }

  private void renderPlaces(@NonNull MwmActivity activity, @NonNull GridLayout grid)
  {
    grid.removeAllViews();
    final List<MyPlace> places = MyPlaces.get(activity);
    for (MyPlace place : places)
    {
      final View item = addItem(grid, place.mIcon.mImage, place.mIcon.mColor, R.color.place_drawing, place.mName);
      setActions(item, () -> MyPlacesUi.routeTo(place), () -> MyPlaceDialog.edit(activity, place, this::render));
    }
    addBike(activity, grid);
    if (places.isEmpty())
    {
      addSuggestion(activity, grid, MyPlace.Icon.HOME);
      addSuggestion(activity, grid, MyPlace.Icon.WORK);
    }
    final View add = addItem(grid, R.drawable.ic_plus, R.color.place_other, R.color.place_other_drawing,
                             getString(R.string.my_place_add));
    add.setOnClickListener(v -> add(activity, places.isEmpty() ? MyPlace.Icon.HOME : MyPlace.Icon.STAR));
    fit(grid);
  }

  /** Puts the places into one row, or into several while they are changed, and gives each of them its width. */
  private void fit(@NonNull GridLayout grid)
  {
    final DisplayMetrics metrics = getResources().getDisplayMetrics();
    final View sheet = requireView();
    final int width = (sheet.getWidth() == 0 ? metrics.widthPixels : sheet.getWidth())
                    - 2 * getResources().getDimensionPixelSize(R.dimen.margin_half);
    final int columns = Math.max(MIN_COLUMNS, Math.round(width / metrics.density / COLUMN_DP));
    final int count = grid.getChildCount();
    final float cells = mIsEditing ? columns : count > columns ? columns + PART_OF_NEXT : count;
    grid.setColumnCount(mIsEditing ? columns : count);
    for (int i = 0; i < count; i++)
      grid.getChildAt(i).getLayoutParams().width =
          Math.round(mIsEditing ? width / cells : Math.min(width / cells, MAX_CELL_DP * metrics.density));
    grid.requestLayout();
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
  private void addBike(@NonNull MwmActivity activity, @NonNull GridLayout grid)
  {
    final LockedBike bike = LockedBike.get(activity);
    if (bike == null)
      return;
    final View item = addItem(grid, HvvRows.BIKE_ICON, R.color.place_bicycle, R.color.place_drawing,
                              getString(R.string.hvv_bike_title));
    final MyPlace place =
        new MyPlace(MyPlaces.newId(), bike.getTitle(activity), MyPlace.Icon.STAR, bike.mLat, bike.mLon, "");
    setActions(item, () -> MyPlacesUi.routeTo(place), () -> BikeOptions.show(activity, bike, this::render));
  }

  /** Looks for what leaves near the user: at once in the timetable on the phone, and then with live times. */
  private void loadNear()
  {
    mHandler.removeCallbacks(mRefresh);
    if (mPlaces == null || !isAdded())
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
    final boolean isFirst = mNear.isEmpty();
    final int generation = ++mGeneration;
    sExecutor.execute(() -> {
      try
      {
        findNear(context, source, lat, lon, isFirst, generation);
      }
      catch (RuntimeException e)
      {
        // The places are of use without it.
        Logger.e(TAG, "Could not find out what leaves nearby", e);
      }
    });
  }

  @WorkerThread
  private void findNear(@NonNull Context context, @NonNull TransitSource source, double lat, double lon,
                        boolean isFirst, int generation)
  {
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
  }

  @WorkerThread
  private void showNear(int generation, @NonNull List<NearbyDepartures.Stop> stops, @NonNull List<StopBoard> boards)
  {
    final List<StopBoard> shown = new ArrayList<>(boards);
    UiThread.run(() -> takeNear(generation, stops, shown));
  }

  private void takeNear(int generation, @NonNull List<NearbyDepartures.Stop> stops, @NonNull List<StopBoard> boards)
  {
    if (generation != mGeneration || !isAdded())
      return;
    final List<List<GtiDeparture>> departures = new ArrayList<>();
    final Set<String> credits = new LinkedHashSet<>();
    for (StopBoard board : boards)
    {
      departures.add(board.mDepartures);
      credits.add(board.mSource.getCreditName());
    }
    mNear = NearbyDepartures.toRows(stops, departures);
    mNearCredit = getString(R.string.hvv_data_credit, TextUtils.join(", ", credits));
    render();
  }

  private void renderNear(@NonNull View view)
  {
    final boolean isShown = !mIsEditing && !mNear.isEmpty();
    final int count = mIsAllShown ? mNear.size() : Math.min(FEW_ROWS, mNear.size());
    final ViewGroup rows = view.findViewById(R.id.hvv_near_rows);
    rows.removeAllViews();
    for (NearbyDepartures.Row row : mNear.subList(0, count))
      rows.addView(nearRow(rows, row));
    ((TextView) view.findViewById(R.id.hvv_near_credit)).setText(mNearCredit);
    UiUtils.showIf(isShown, view, R.id.hvv_near_rows, R.id.hvv_near_foot);
    UiUtils.visibleIf(count < mNear.size(), view.findViewById(R.id.hvv_near_more));
  }

  @NonNull
  private View nearRow(@NonNull ViewGroup parent, @NonNull NearbyDepartures.Row row)
  {
    final GtiDeparture departure = row.mNext;
    final GtiStation station = row.mStop.mStation;
    final String detail = getString(R.string.hvv_near_stop, station.getName(), row.mStop.mWalkMinutes);
    final int color = departure.getColor() != 0 ? departure.getColor()
                                                : HvvUi.lineColor(departure.getLine(), departure.getSimpleType());
    final View view = HvvRows.departureRow(parent, departure, color, detail);
    // The minutes are the real ones already.
    UiUtils.hide(view.findViewById(R.id.hvv_delay));
    view.setBackgroundResource(ThemeUtils.getResource(parent.getContext(), R.attr.clickableBackground));
    view.setOnClickListener(v -> {
      dismiss();
      MyPlacesUi.routeTo(
          MapObject.createMapObject(MapObject.POI, station.getName(), "", station.getLat(), station.getLon()));
    });
    return view;
  }

  private void renderTrips(@NonNull MwmActivity activity, @NonNull View view)
  {
    final ViewGroup trips = view.findViewById(R.id.regular_trips_list);
    trips.removeAllViews();
    for (RegularTrip trip : RegularTrips.get(activity))
      addTrip(activity, trip, trips);
    // A trip goes from one place to another.
    final boolean canAdd = MyPlaces.get(activity).size() >= 2;
    final View add = view.findViewById(R.id.regular_trips_add);
    UiUtils.showIf(canAdd, add);
    UiUtils.showIf(!canAdd, view.findViewById(R.id.regular_trips_hint));
    add.setOnClickListener(v -> RegularTripDialog.show(activity, null));
  }

  private void addTrip(@NonNull MwmActivity activity, @NonNull RegularTrip trip, @NonNull ViewGroup list)
  {
    final MyPlace from = RegularTrips.getFrom(activity, trip);
    final MyPlace to = RegularTrips.getTo(activity, trip);
    if (from == null || to == null)
      return;
    final View item = getLayoutInflater().inflate(R.layout.regular_trip_item, list, false);
    ((TextView) item.findViewById(R.id.regular_trip_title)).setText(titleOf(trip, from, to));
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

  /** Where a trip goes. One that is only made once begins at a place without a name. */
  @NonNull
  private String titleOf(@NonNull RegularTrip trip, @NonNull MyPlace from, @NonNull MyPlace to)
  {
    if (trip.mOnce == null)
      return getString(R.string.regular_trip_from_to, from.mName, to.mName);
    return getString(TripReminder.isLast(trip) ? R.string.regular_trip_last_to : R.string.hvv_plan_to, to.mName);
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
  private void addSuggestion(@NonNull MwmActivity activity, @NonNull GridLayout grid, @NonNull MyPlace.Icon icon)
  {
    final View item = addItem(grid, icon.mImage, icon.mColor, R.color.place_drawing, getString(icon.mName));
    item.setAlpha(EMPTY_ALPHA);
    item.setOnClickListener(v -> add(activity, icon));
  }

  private void add(@NonNull MwmActivity activity, @NonNull MyPlace.Icon icon)
  {
    dismiss();
    MyPlaceDialog.add(activity, icon);
  }

  @NonNull
  private View addItem(@NonNull GridLayout grid, @DrawableRes int image, @ColorRes int color, @ColorRes int drawing,
                       @NonNull String name)
  {
    final View item = getLayoutInflater().inflate(R.layout.my_place_item, grid, false);
    final ImageView icon = item.findViewById(R.id.my_place_image);
    icon.setImageResource(image);
    icon.setColorFilter(ContextCompat.getColor(requireContext(), drawing));
    icon.setBackground(MyPlaces.circle(requireContext(), color));
    ((TextView) item.findViewById(R.id.my_place_title)).setText(name);
    grid.addView(item);
    return item;
  }
}
