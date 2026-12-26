package app.organicmaps.hvv;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.annotation.IdRes;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.location.TrackRecordingService;
import app.organicmaps.routing.RoutingPlanViewModel;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.search.SearchPageViewModel;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import java.util.Arrays;

/**
 * Keeps what matters on the map out from under the card of the followed connection and the panels that come up from
 * below. A connection that is shown on the map fits into the part that none of them covers, and what is at the top of
 * the map goes below the card.
 */
@MainThread
final class HvvMapArea
{
  /** The panels that come up from below: for route planning, for a place, and for the search. */
  private static final int[] SHEETS = {R.id.routing_sheet_frame, R.id.placepage, R.id.search_page_container};
  /** A sheet slides and grows step by step. It has come to rest once it stayed the same for this long. */
  private static final long REST_MS = 150;
  private static final int LEFT = 0;
  private static final int TOP = 1;
  private static final int RIGHT = 2;
  private static final int BOTTOM = 3;

  @NonNull
  private final MwmActivity mActivity;
  @NonNull
  private final View mMap;
  @NonNull
  private final View mCard;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTell = HvvConnections::onMapAreaChanged;
  private int mCompassOffset = -1;
  @Nullable
  private int[] mArea;

  /** Call once the activity has its views. */
  HvvMapArea(@NonNull MwmActivity activity, @NonNull View card)
  {
    mActivity = activity;
    mMap = activity.findViewById(R.id.map);
    mCard = card;
    // The card's own listener would not hear that it is gone.
    ((View) card.getParent())
        .addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> update());
    final Observer<Integer> onSheetMoved = distance -> update();
    final ViewModelProvider models = new ViewModelProvider(activity);
    models.get(RoutingPlanViewModel.class).getRoutingBottomDistanceToTop().observe(activity, onSheetMoved);
    models.get(PlacePageViewModel.class).getPlacePageDistanceToTop().observe(activity, onSheetMoved);
    models.get(SearchPageViewModel.class).getSearchPageDistanceToTop().observe(activity, onSheetMoved);
  }

  /** Call this from time to time too, since the buttons on the map are made anew for route planning. */
  void update()
  {
    final WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(mMap);
    if (insets == null || mMap.getWidth() == 0)
      return;
    final Insets bars =
        insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
    clearTop(insets.getInsets(WindowInsetsCompat.Type.systemBars()).top, mMap.getWidth() - bars.right);

    final int[] area = {bars.left, bars.top, mMap.getWidth() - bars.right, mMap.getHeight() - bars.bottom};
    cut(area, edgesOf(mCard));
    for (int sheet : SHEETS)
      cut(area, edgesOf(mActivity.findViewById(sheet)));
    // Somebody who opens a sheet all the way doesn't look at the map.
    final int least = mActivity.getResources().getDimensionPixelSize(R.dimen.viewport_min_height);
    if (area[RIGHT] - area[LEFT] < least || area[BOTTOM] - area[TOP] < least)
      return;
    if (Arrays.equals(area, mArea))
      return;
    mArea = area;
    HvvRouteLayer.nativeSetFreeArea(mMap.getWidth(), mMap.getHeight(), area[LEFT], area[TOP], area[RIGHT],
                                    area[BOTTOM]);
    mHandler.removeCallbacks(mTell);
    mHandler.postDelayed(mTell, REST_MS);
  }

  /** The buttons and the compass at the top of the map go below the card, as far as it reaches over them. */
  private void clearTop(int top, int right)
  {
    final int[] card = edgesOf(mCard);
    final int padding = mActivity.getResources().getDimensionPixelSize(R.dimen.nav_frame_padding);
    final int button = mActivity.getResources().getDimensionPixelSize(R.dimen.map_button_size);
    final int down = Math.max(0, card[BOTTOM] - top);
    final boolean isWide = card[RIGHT] > right - 2 * padding - button;
    move(R.id.map_buttons_top, down);
    move(R.id.track_recording_status, isWide ? down : 0);

    final boolean isRecording = Boolean.TRUE.equals(TrackRecordingService.isRecording().getValue());
    final int offset = top + (isWide ? down : 0) + (isRecording ? button : 0);
    if (offset == mCompassOffset)
      return;
    mCompassOffset = offset;
    mActivity.updateCompassOffset(offset);
  }

  private void move(@IdRes int id, int down)
  {
    final View view = mActivity.findViewById(id);
    if (view != null && view.getTranslationY() != down)
      view.setTranslationY(down);
  }

  /** Where a view is on the map. One that isn't there covers nothing. */
  @NonNull
  private int[] edgesOf(@Nullable View view)
  {
    if (view == null || !view.isShown())
      return new int[4];
    final int[] map = new int[2];
    final int[] place = new int[2];
    mMap.getLocationInWindow(map);
    view.getLocationInWindow(place);
    final int left = place[0] - map[0];
    final int top = place[1] - map[1];
    return new int[] {left, top, left + view.getWidth(), top + view.getHeight()};
  }

  /**
   * Takes what something covers away from an area. The largest of the parts above it, below it and on either side of it
   * is left.
   *
   * @param area the left, the top, the right and the bottom edge.
   * @param cover the same of what covers it.
   */
  @VisibleForTesting
  static void cut(@NonNull int[] area, @NonNull int[] cover)
  {
    if (cover[LEFT] >= area[RIGHT] || cover[RIGHT] <= area[LEFT] || cover[TOP] >= area[BOTTOM]
        || cover[BOTTOM] <= area[TOP])
      return;
    final int[][] parts = {{area[LEFT], area[TOP], area[RIGHT], cover[TOP]},
                           {area[LEFT], cover[BOTTOM], area[RIGHT], area[BOTTOM]},
                           {area[LEFT], area[TOP], cover[LEFT], area[BOTTOM]},
                           {cover[RIGHT], area[TOP], area[RIGHT], area[BOTTOM]}};
    int[] largest = new int[4];
    for (int[] part : parts)
      if (sizeOf(part) > sizeOf(largest))
        largest = part;
    System.arraycopy(largest, 0, area, 0, area.length);
  }

  private static long sizeOf(@NonNull int[] area)
  {
    return (long) Math.max(0, area[RIGHT] - area[LEFT]) * Math.max(0, area[BOTTOM] - area[TOP]);
  }
}
