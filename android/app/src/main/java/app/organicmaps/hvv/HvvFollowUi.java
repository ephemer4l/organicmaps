package app.organicmaps.hvv;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.hvv.HvvBikes;
import app.organicmaps.sdk.hvv.HvvRoads;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.hvv.HvvWalks;
import app.organicmaps.util.UiUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Following a connection on the map screen. A button at the top of the map shows the step the user is at and opens the
 * guide to the whole connection. The notification of following opens the guide too. The vehicle that the user waits
 * for moves on the map, and a second row of the button tells how far away it is.
 */
public final class HvvFollowUi implements DefaultLifecycleObserver, HvvTripService.Listener
{
  /** The action of the intent that opens the app from the notification of following. */
  public static final String ACTION_SHOW_GUIDE = "app.organicmaps.hvv.SHOW_GUIDE";
  /** How often the button is brought up to date while nothing else changes it. */
  private static final long TICK_MS = 30_000;
  /** How often the vehicles on the map move. */
  private static final long STEP_MS = 1_000;

  @NonNull
  private final MwmActivity mActivity;
  @NonNull
  private final View mButton;
  @NonNull
  private final TextView mLine;
  @NonNull
  private final TextView mText;
  @NonNull
  private final View mWay;
  @NonNull
  private final TextView mWayText;
  private final HvvVehicles mVehicles = new HvvVehicles();
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = new Runnable() {
    @Override
    public void run()
    {
      render();
      mHandler.postDelayed(this, TICK_MS);
    }
  };
  private final Runnable mStep = new Runnable() {
    @Override
    public void run()
    {
      moveVehicles();
      mHandler.postDelayed(this, STEP_MS);
    }
  };
  @NonNull
  private final MyPlacesUi mPlaces;
  /** The regular trip to follow as soon as the map is ready, or null. */
  @Nullable
  private String mPendingTrip;
  private boolean mIsMapReady;
  private boolean mWasFollowing;
  /** The guide was asked for before it could be shown: before following resumed, or before the activity started. */
  private boolean mGuidePending;

  /** Sets up the button and lets route planning use HVV's connections. Call once the activity has its views. */
  public HvvFollowUi(@NonNull MwmActivity activity)
  {
    mActivity = activity;
    mPlaces = new MyPlacesUi(activity);
    mButton = activity.findViewById(R.id.hvv_follow_chip);
    mLine = mButton.findViewById(R.id.hvv_follow_chip_line);
    mText = mButton.findViewById(R.id.hvv_follow_chip_text);
    mWay = mButton.findViewById(R.id.hvv_follow_chip_way);
    mWayText = mButton.findViewById(R.id.hvv_follow_chip_way_text);
    mButton.findViewById(R.id.hvv_follow_chip_step).setOnClickListener(v -> showGuide());
    mWay.setOnClickListener(v -> showWay());
    HvvPace.load(activity);
    final int margin = activity.getResources().getDimensionPixelSize(R.dimen.nav_frame_padding);
    ViewCompat.setOnApplyWindowInsetsListener(mButton, (view, insets) -> {
      final Insets bars =
          insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
      final ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
      if (params.topMargin != bars.top + margin)
      {
        params.topMargin = bars.top + margin;
        view.setLayoutParams(params);
      }
      return insets;
    });
    HvvTransitProvider.install(activity);
    activity.getLifecycle().addObserver(this);
  }

  /** Follows again a connection that was followed when the app's process ended. Call once the map is ready. */
  public void onMapReady()
  {
    HvvWalks.nativePrepare();
    HvvWalks.nativeSetPace(HvvPace.get());
    HvvBikes.nativePrepare();
    HvvBikePace.apply(mActivity);
    HvvBlocked.apply(mActivity);
    HvvRoads.nativePrepare();
    LightStore.prepare(mActivity, MwmApplication.from(mActivity).getLocationHelper().getSavedLocation());
    HvvTripService.resume(mActivity);
    mIsMapReady = true;
    followPendingTrip();
    // The map may have been made again after the connections were drawn.
    if (Map.isEngineCreated())
      HvvRouteLayer.nativeRestore();
    render();
    showPendingGuide();
    // A connection that was over by now has no guide to show later.
    mGuidePending = false;
    mPlaces.onMapReady();
  }

  /** Opens the guide if the app was opened from the notification of following. */
  public void onIntent(@Nullable Intent intent)
  {
    if (intent == null)
      return;
    mPlaces.onIntent(intent);
    if (RegularTripAlerts.ACTION_FOLLOW.equals(intent.getAction()))
    {
      intent.setAction(null);
      mPendingTrip = intent.getStringExtra(RegularTripReceiver.EXTRA_TRIP_ID);
      if (mIsMapReady)
        followPendingTrip();
      return;
    }
    if (!ACTION_SHOW_GUIDE.equals(intent.getAction()))
      return;
    // The guide opens only once, and an activity made again with the same intent doesn't open it again.
    intent.setAction(null);
    mGuidePending = true;
    showPendingGuide();
  }

  /** Follows the connection that the notification of a regular trip told about, and shows its guide. */
  private void followPendingTrip()
  {
    final String id = mPendingTrip;
    mPendingTrip = null;
    if (id == null)
      return;
    RegularTripAlerts.cancel(mActivity, id);
    final HvvTripStore.Saved found = RegularTrips.getTold(mActivity, id);
    if (found == null || !HvvTripService.follow(mActivity, found))
      return;
    mGuidePending = true;
    showPendingGuide();
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    OfflineUpdater.checkIfDue(mActivity);
    AppUpdateWork.schedule(mActivity);
    HvvTripService.addListener(this);
    HvvTripService.setWatched(mActivity, true);
    mWasFollowing = HvvTripService.isFollowing();
    render();
    mHandler.postDelayed(mTick, TICK_MS);
    mHandler.postDelayed(mStep, STEP_MS);
    // An activity brought back from the background gets the intent before it can show anything.
    showPendingGuide();
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    HvvTripService.removeListener(this);
    HvvTripService.setWatched(mActivity, false);
    mHandler.removeCallbacks(mTick);
    mHandler.removeCallbacks(mStep);
    // They would stand still where they are until the map is back.
    mVehicles.clear();
    AppUpdateWork.installSoon(mActivity);
  }

  @Override
  public void onDestroy(@NonNull LifecycleOwner owner)
  {
    mPlaces.onDestroy();
  }

  @Override
  public void onFollowingChanged()
  {
    final boolean following = HvvTripService.isFollowing();
    // Android 13 and later only show the alerts with the user's permission.
    if (following && !mWasFollowing)
      mActivity.requestPostNotificationsPermission();
    mWasFollowing = following;
    render();
  }

  /** Moves the vehicles on the map to where they are now, and tells how far away the one is that the user waits for. */
  private void moveVehicles()
  {
    final HvvTrip trip = HvvTripService.getTrip();
    final long now = System.currentTimeMillis();
    mVehicles.update(trip, now);
    if (trip != null)
      renderWay(trip, now);
  }

  private void renderWay(@NonNull HvvTrip trip, long now)
  {
    final int ride = trip.getAwaitedRide(now);
    final String vehicle = ride < 0 ? "" : HvvTripText.vehicleRow(mActivity, trip, ride, now);
    final String text = HvvTripText.join(HvvTripText.spareText(mActivity, trip, now), vehicle);
    if (!text.contentEquals(mWayText.getText()))
      mWayText.setText(text);
    UiUtils.showIf(!text.isEmpty(), mWay);
  }

  /** Moves the map so that it shows the stop to go to, the vehicle that comes there and the user. */
  private void showWay()
  {
    final HvvTrip trip = HvvTripService.getTrip();
    if (trip == null || !Map.isEngineCreated())
      return;
    final long now = System.currentTimeMillis();
    final int awaited = trip.getAwaitedRide(now);
    final int ride = awaited >= 0 ? awaited : trip.getCurrentRide();
    final List<double[]> places = new ArrayList<>();
    places.add(mVehicles.getPlace(ride));
    places.add(ride < trip.getRideCount() ? trip.boardingPoint(ride) : null);
    places.add(trip.getSearchPosition(now));
    final double[] latLons = new double[2 * places.size()];
    int count = 0;
    for (double[] place : places)
    {
      if (place == null)
        continue;
      latLons[count++] = place[0];
      latLons[count++] = place[1];
    }
    if (count > 0)
      HvvRouteLayer.nativeFrame(Arrays.copyOf(latLons, count));
  }

  private void render()
  {
    final HvvTrip trip = HvvTripService.getTrip();
    if (trip == null)
    {
      UiUtils.hide(mButton);
      return;
    }
    final long now = System.currentTimeMillis();
    mText.setText(HvvTripText.describe(mActivity, trip, now).mTitle);
    final int ride = trip.getCurrentRide();
    final GtiLeg leg = ride < trip.getRideCount() ? trip.rideLeg(ride) : null;
    final String line = leg == null ? null : leg.getLine();
    if (leg != null && line != null)
    {
      HvvUi.styleBadge(mLine, line, HvvUi.colorOf(leg, line));
      UiUtils.show(mLine);
    }
    else
      UiUtils.hide(mLine);
    renderWay(trip, now);
    UiUtils.show(mButton);
  }

  private void showPendingGuide()
  {
    if (!mGuidePending || !HvvTripService.isFollowing() || mActivity.getSupportFragmentManager().isStateSaved())
      return;
    mGuidePending = false;
    showGuide();
  }

  private void showGuide()
  {
    final FragmentManager manager = mActivity.getSupportFragmentManager();
    if (manager.isStateSaved() || manager.findFragmentByTag(HvvGuideFragment.TAG) != null)
      return;
    new HvvGuideFragment().show(manager, HvvGuideFragment.TAG);
  }
}
