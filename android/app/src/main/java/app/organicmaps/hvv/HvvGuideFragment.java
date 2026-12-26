package app.organicmaps.hvv;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.util.UiUtils;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import java.util.List;

/**
 * The guide to the followed connection: where to get on and off, the stops of each ride with their latest times, the
 * exits, and the step the user is at. With places to stop at on the way, it goes on from each of them to the goal. It
 * can add such a place, show the connection on the map and stop following.
 */
public class HvvGuideFragment extends BottomSheetDialogFragment implements HvvTripService.Listener
{
  static final String TAG = "HVV_GUIDE_FRAGMENT_TAG";
  /** How often the guide is brought up to date while nothing else changes it. */
  private static final long TICK_MS = 30_000;

  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = new Runnable() {
    @Override
    public void run()
    {
      render();
      mHandler.postDelayed(this, TICK_MS);
    }
  };

  @Nullable
  private TextView mTitle;
  @Nullable
  private TextView mSubtitle;
  @Nullable
  private View mAddStop;
  @Nullable
  private LinearLayout mSteps;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    return inflater.inflate(R.layout.hvv_guide, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    mTitle = view.findViewById(R.id.hvv_guide_title);
    mSubtitle = view.findViewById(R.id.hvv_guide_subtitle);
    mSteps = view.findViewById(R.id.hvv_guide_steps);
    mAddStop = view.findViewById(R.id.hvv_guide_add_stop);
    mAddStop.setOnClickListener(v -> searchStop());
    view.findViewById(R.id.hvv_guide_show_on_map).setOnClickListener(v -> {
      HvvTripService.showOnMap();
      dismiss();
    });
    view.findViewById(R.id.hvv_guide_stop).setOnClickListener(v -> {
      HvvTripService.stop(requireContext());
      dismiss();
    });
  }

  @Override
  public void onDestroyView()
  {
    super.onDestroyView();
    mTitle = null;
    mSubtitle = null;
    mSteps = null;
    mAddStop = null;
  }

  @Override
  public void onStart()
  {
    super.onStart();
    HvvTripService.addListener(this);
    render();
    mHandler.postDelayed(mTick, TICK_MS);
  }

  @Override
  public void onStop()
  {
    super.onStop();
    HvvTripService.removeListener(this);
    mHandler.removeCallbacks(mTick);
  }

  @Override
  public void onFollowingChanged()
  {
    render();
  }

  /** Opens the search for a place. The page of the place found has the button that makes it a stop. */
  private void searchStop()
  {
    final MwmActivity activity = (MwmActivity) requireActivity();
    final String hint = getString(R.string.hvv_stop_hint, getString(R.string.placepage_add_stop));
    Toast.makeText(activity, hint, Toast.LENGTH_LONG).show();
    dismiss();
    activity.showSearch("");
  }

  private void render()
  {
    final HvvTrip trip = HvvTripService.getTrip();
    final HvvTour tour = HvvTripService.getTour();
    if (trip == null || tour == null)
    {
      // Following has ended.
      dismissAllowingStateLoss();
      return;
    }
    if (mTitle == null || mSubtitle == null || mSteps == null || mAddStop == null)
      return;
    final Context context = requireContext();
    final long now = System.currentTimeMillis();
    mTitle.setText(getString(R.string.hvv_guide_to, tour.getGoal().mName));
    UiUtils.showIf(HvvStops.canAdd(), mAddStop);
    String subtitle = HvvTripText.describe(context, trip, now).mTitle;
    final long end = tour.getGoalMillis(trip.getEndMillis());
    if (end != GtiLeg.UNKNOWN_TIME)
      subtitle += " · " + getString(R.string.hvv_step_arrive_about, HvvTripText.time(context, end));
    mSubtitle.setText(subtitle);

    mSteps.removeAllViews();
    final HvvStay stay = trip.getStay();
    final HvvTrip.Phase phase = trip.getPhase(now);
    final boolean isStaying = stay != null && (phase == HvvTrip.Phase.STAY || phase == HvvTrip.Phase.BEFORE);
    if (stay != null)
    {
      final long leave = trip.isOnlyStay() ? stay.getUntil() : trip.getLeaveMillis();
      final String detail = stay.isOpen() ? getString(R.string.hvv_stop_open_text)
                                          : getString(R.string.hvv_step_leave_at, HvvTripText.time(context, leave));
      final TransitSource.Destination here = stay.getPlace();
      final View.OnClickListener onGoOn = v -> HvvTripService.wish(context, HvvTourGuide.Wish.goOn(here));
      final View.OnClickListener onLonger = v -> HvvTripService.wish(context, HvvTourGuide.Wish.stayLonger(here));
      final View row = HvvRows.stayRow(mSteps, HvvTripText.stayTitle(context, stay), detail, onGoOn,
                                       stay.isOpen() ? null : onLonger);
      if (isStaying)
        HvvRows.highlight(row);
      mSteps.addView(row);
    }
    addLegs(trip, !isStaying, now);
    for (HvvTour.Stop stop : tour.getStops())
    {
      // The bicycle can stay where it is, but the stations of a train belong to the way.
      final boolean canRemove = stop.mKind.isWanted() || stop.mKind == HvvTour.Kind.GET_BIKE;
      final View.OnClickListener onRemove = v -> HvvTripService.wish(context, HvvTourGuide.Wish.remove(stop.mPlace));
      mSteps.addView(HvvRows.stopRow(mSteps, stop, canRemove ? onRemove : null));
      if (stop.mOnward == null)
        continue;
      for (GtiLeg leg : stop.mOnward.getLegs())
        mSteps.addView(HvvRows.legRow(mSteps, leg, leg.isRide() ? 0 : -1, leg.getDurationMinutes(), null));
    }
  }

  /** @param marksStep whether to highlight the step the user is at. It isn't while they stay at a stop before. */
  private void addLegs(@NonNull HvvTrip trip, boolean marksStep, long now)
  {
    final List<GtiLeg> legs = trip.getLegs();
    final int current = trip.getCurrentLegIndex();
    int ride = 0;
    for (int i = 0; i < legs.size(); i++)
    {
      final GtiLeg leg = legs.get(i);
      final View row;
      if (leg.isRide())
      {
        row = HvvRows.legRow(mSteps, trip.getExpectedRide(ride), stopsPassed(trip, ride, leg, now), -1, null);
        HvvRows.addPart(row, trip.getPart(ride));
        ride++;
      }
      else
      {
        row = HvvRows.legRow(mSteps, leg, -1, trip.getWalkMinutes(leg), trip.getExitAt(i));
        if (i == current && HvvTripService.isOnWalk())
          HvvRows.addBlockedButton(row, v -> HvvTripService.goAround(requireContext()));
      }
      if (marksStep && i == current)
        HvvRows.highlight(row);
      mSteps.addView(row);
    }
  }

  /** How many of a ride's stops on the way the vehicle has passed. */
  private static int stopsPassed(@NonNull HvvTrip trip, int ride, @NonNull GtiLeg leg, long now)
  {
    final List<GtiLeg.Stop> stops = leg.getStops();
    if (stops == null)
      return 0;
    int passed = 0;
    for (int i = 0; i < stops.size(); i++)
    {
      if (trip.isStopPassed(ride, i, now))
        passed = i + 1;
    }
    return passed;
  }
}
