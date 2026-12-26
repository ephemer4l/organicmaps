package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.ColorRes;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.util.UiUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * The card over the map while a connection is followed. It says in large letters what to do now, below that what comes
 * next, and beside it how many minutes are left. The stripe at its side tells by its color whether the user is in time.
 * Somebody who wants to see more of the map can fold it, and then only the first line is left.
 */
@MainThread
final class HvvStepCard
{
  private static final String PREFS_NAME = "hvv_step_card";
  private static final String PREF_FOLDED = "Folded";
  private static final int MAX_TITLE_LINES = 3;

  @NonNull
  private final View mCard;
  @NonNull
  private final View mColor;
  @NonNull
  private final TextView mTitle;
  @NonNull
  private final LinearLayout mLeft;
  @NonNull
  private final TextView mLine;
  @NonNull
  private final ImageView mIcon;
  @NonNull
  private final TextView mMinutes;
  @NonNull
  private final View mUnfold;
  @NonNull
  private final View mAbout;
  @NonNull
  private final TextView mText;
  @NonNull
  private final View mShow;
  @NonNull
  private final View mGoOn;
  @NonNull
  private final View mMissed;
  @NonNull
  private final View mButtons;
  private boolean mIsFolded;

  /**
   * @param onShowSteps shows the guide to the whole connection.
   * @param onShowVehicle shows on the map where the vehicle is that comes next.
   */
  HvvStepCard(@NonNull View card, @NonNull Runnable onShowSteps, @NonNull Runnable onShowVehicle)
  {
    mCard = card;
    mColor = card.findViewById(R.id.hvv_step_color);
    mTitle = card.findViewById(R.id.hvv_step_title);
    mLeft = card.findViewById(R.id.hvv_step_left);
    mLine = card.findViewById(R.id.hvv_step_line);
    mIcon = card.findViewById(R.id.hvv_step_icon);
    mMinutes = card.findViewById(R.id.hvv_step_minutes);
    mUnfold = card.findViewById(R.id.hvv_step_unfold);
    mAbout = card.findViewById(R.id.hvv_step_about);
    mText = card.findViewById(R.id.hvv_step_text);
    mShow = card.findViewById(R.id.hvv_step_show);
    mGoOn = card.findViewById(R.id.hvv_step_go_on);
    mMissed = card.findViewById(R.id.hvv_step_missed);
    mButtons = card.findViewById(R.id.hvv_step_buttons);
    card.findViewById(R.id.hvv_step_words).setOnClickListener(v -> {
      if (mIsFolded)
        fold(false);
      else
        onShowSteps.run();
    });
    mShow.setOnClickListener(v -> onShowVehicle.run());
    mGoOn.setOnClickListener(v -> goOn());
    mMissed.setOnClickListener(v -> HvvTripService.sayMissedRide(card.getContext()));
    card.findViewById(R.id.hvv_step_all).setOnClickListener(v -> onShowSteps.run());
    card.findViewById(R.id.hvv_step_end).setOnClickListener(v -> askToEnd(card.getContext()));
    card.findViewById(R.id.hvv_step_fold).setOnClickListener(v -> fold(true));
    mIsFolded = prefs(card.getContext()).getBoolean(PREF_FOLDED, false);
    applyFold();
  }

  /** Asks whether to end the trip, so that nobody loses it by a tap in the wrong place. */
  static void askToEnd(@NonNull Context context)
  {
    final HvvTour tour = HvvTripService.getTour();
    if (tour == null)
      return;
    new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
        .setMessage(context.getString(R.string.hvv_trip_end_ask, tour.getGoal().mName))
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.hvv_follow_stop, (dialog, which) -> HvvTripService.stop(context))
        .show();
  }

  /** Shows the step that the user is at. Without a connection, there is no card. */
  void show(@Nullable HvvTrip trip, long now)
  {
    UiUtils.showIf(trip != null, mCard);
    if (trip == null)
      return;
    final Context context = mCard.getContext();
    final HvvTripText.Lines lines = HvvTripText.card(context, trip, now);
    setText(mTitle, lines.mTitle);
    setText(mText, lines.mText);
    mColor.setBackgroundColor(ContextCompat.getColor(context, colorOf(trip.getUrgency(now))));
    showMinutes(trip, now);
    UiUtils.showIf(!mIsFolded && trip.getStay() != null, mGoOn);
    UiUtils.showIf(!mIsFolded && trip.canMissRide(now), mMissed);
    final boolean hasWay = trip.getAwaitedRide(now) >= 0 || trip.getSpareMillis(now) != GtiLeg.UNKNOWN_TIME;
    UiUtils.showIf(hasWay, mShow);
    UiUtils.showIf(!mIsFolded && (hasWay || !lines.mText.isEmpty()), mAbout);
  }

  private void fold(boolean isFolded)
  {
    mIsFolded = isFolded;
    prefs(mCard.getContext()).edit().putBoolean(PREF_FOLDED, isFolded).apply();
    applyFold();
    show(HvvTripService.getTrip(), System.currentTimeMillis());
  }

  /** Gives the first line its look, large or small. What is below it depends on the step too. */
  private void applyFold()
  {
    final int size = mIsFolded ? R.dimen.text_size_body_2 : R.dimen.text_size_headline;
    mTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, mCard.getResources().getDimension(size));
    mTitle.setMaxLines(mIsFolded ? 1 : MAX_TITLE_LINES);
    mLeft.setOrientation(mIsFolded ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
    UiUtils.showIf(mIsFolded, mUnfold);
    UiUtils.showIf(!mIsFolded, mButtons);
  }

  /** The minutes left, below the line that they are about, or below what stands for the way. */
  private void showMinutes(@NonNull HvvTrip trip, long now)
  {
    final Context context = mCard.getContext();
    final HvvTrip.Phase phase = trip.getPhase(now);
    final boolean isOwnWay = phase == HvvTrip.Phase.TO_STOP || phase == HvvTrip.Phase.TO_DEST;
    final int ride = trip.getCurrentRide();
    final boolean isRide = phase == HvvTrip.Phase.AT_STOP || phase == HvvTrip.Phase.RIDE
                        || phase == HvvTrip.Phase.GET_OFF || phase == HvvTrip.Phase.CHANGE;
    final GtiLeg leg = isRide && ride < trip.getRideCount() ? trip.rideLeg(ride) : null;
    final String line = leg == null ? null : leg.getLine();
    if (leg != null && line != null)
      HvvUi.styleBadge(mLine, line, HvvUi.colorOf(leg, line));
    UiUtils.showIf(line != null, mLine);
    if (isOwnWay)
      mIcon.setImageResource(trip.isByBike() ? HvvRows.BIKE_ICON : HvvRows.WALK_ICON);
    UiUtils.showIf(isOwnWay, mIcon);

    final int minutes = trip.getMinutesLeft(now);
    setText(mMinutes, minutes < 0    ? ""
                      : minutes == 0 ? context.getString(R.string.hvv_departures_now)
                                     : HvvTripText.minutesText(context, minutes));
    UiUtils.showIf(minutes >= 0, mMinutes);
  }

  /** The user is done at a stop on the way. */
  private void goOn()
  {
    final HvvTrip trip = HvvTripService.getTrip();
    final HvvStay stay = trip == null ? null : trip.getStay();
    if (stay != null)
      HvvTripService.wish(mCard.getContext(), HvvTourGuide.Wish.goOn(stay.getPlace()));
  }

  @ColorRes
  private static int colorOf(@NonNull HvvTrip.Urgency urgency)
  {
    return switch (urgency)
    {
      case IN_TIME -> R.color.hvv_in_time;
      case TIGHT -> R.color.hvv_tight;
      case LATE -> R.color.hvv_late;
      case UNKNOWN -> R.color.hvv_time_unknown;
    };
  }

  /** The card is brought up to date every second, and most of its words stay the same. */
  private static void setText(@NonNull TextView view, @NonNull String text)
  {
    if (!text.contentEquals(view.getText()))
      view.setText(text);
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
