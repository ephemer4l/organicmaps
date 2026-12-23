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
import app.organicmaps.R;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import app.organicmaps.sdk.hvv.HvvWalks;
import app.organicmaps.util.UiUtils;

/**
 * Following a connection on the map screen. A button at the top of the map shows the step the user is at and opens the
 * guide to the whole connection. The notification of following opens the guide too.
 */
public final class HvvFollowUi implements DefaultLifecycleObserver, HvvTripService.Listener
{
  /** The action of the intent that opens the app from the notification of following. */
  public static final String ACTION_SHOW_GUIDE = "app.organicmaps.hvv.SHOW_GUIDE";
  /** How often the button is brought up to date while nothing else changes it. */
  private static final long TICK_MS = 30_000;

  @NonNull
  private final MwmActivity mActivity;
  @NonNull
  private final View mButton;
  @NonNull
  private final TextView mLine;
  @NonNull
  private final TextView mText;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = new Runnable() {
    @Override
    public void run()
    {
      render();
      mHandler.postDelayed(this, TICK_MS);
    }
  };
  private boolean mWasFollowing;
  /** The guide was asked for before it could be shown: before following resumed, or before the activity started. */
  private boolean mGuidePending;

  /** Sets up the button and lets route planning use HVV's connections. Call once the activity has its views. */
  public HvvFollowUi(@NonNull MwmActivity activity)
  {
    mActivity = activity;
    mButton = activity.findViewById(R.id.hvv_follow_chip);
    mLine = mButton.findViewById(R.id.hvv_follow_chip_line);
    mText = mButton.findViewById(R.id.hvv_follow_chip_text);
    mButton.setOnClickListener(v -> showGuide());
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
    HvvTripService.resume(mActivity);
    // The map may have been made again after the connections were drawn.
    if (Map.isEngineCreated())
      HvvRouteLayer.nativeRestore();
    render();
    showPendingGuide();
    // A connection that was over by now has no guide to show later.
    mGuidePending = false;
  }

  /** Opens the guide if the app was opened from the notification of following. */
  public void onIntent(@Nullable Intent intent)
  {
    if (intent == null || !ACTION_SHOW_GUIDE.equals(intent.getAction()))
      return;
    // The guide opens only once, and an activity made again with the same intent doesn't open it again.
    intent.setAction(null);
    mGuidePending = true;
    showPendingGuide();
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    OfflineUpdater.checkIfDue(mActivity);
    HvvTripService.addListener(this);
    mWasFollowing = HvvTripService.isFollowing();
    render();
    mHandler.postDelayed(mTick, TICK_MS);
    // An activity brought back from the background gets the intent before it can show anything.
    showPendingGuide();
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    HvvTripService.removeListener(this);
    mHandler.removeCallbacks(mTick);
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
