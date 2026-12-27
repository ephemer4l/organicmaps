package app.organicmaps.hvv;

import android.content.Context;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.ColorRes;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.util.UiUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * The card over the map while a connection is followed. It says in large letters what to do now, below that how much
 * time there is, and then which ride it is about. The color tells whether the user is in time. Tapping the words shows
 * on the map what they are about.
 */
@MainThread
final class HvvStepCard
{
  @NonNull
  private final View mCard;
  @NonNull
  private final View mColor;
  @NonNull
  private final TextView mTitle;
  @NonNull
  private final TextView mState;
  @NonNull
  private final View mAbout;
  @NonNull
  private final TextView mLine;
  @NonNull
  private final TextView mText;
  @NonNull
  private final View mGoOn;
  @NonNull
  private final View mAll;
  @NonNull
  private final View mMissed;
  @NonNull
  private final View mIsOff;
  @NonNull
  private final TextView mGetOff;
  @NonNull
  private final View mEnd;

  /**
   * @param onShowSteps shows the guide to the whole connection.
   * @param onShowWay shows on the map where to go, and where the vehicle is that comes there.
   */
  HvvStepCard(@NonNull View card, @NonNull Runnable onShowSteps, @NonNull Runnable onShowWay)
  {
    mCard = card;
    mColor = card.findViewById(R.id.hvv_step_color);
    mTitle = card.findViewById(R.id.hvv_step_title);
    mState = card.findViewById(R.id.hvv_step_state);
    mAbout = card.findViewById(R.id.hvv_step_about);
    mLine = card.findViewById(R.id.hvv_step_line);
    mText = card.findViewById(R.id.hvv_step_text);
    mGoOn = card.findViewById(R.id.hvv_step_go_on);
    mMissed = card.findViewById(R.id.hvv_step_missed);
    mAll = card.findViewById(R.id.hvv_step_all);
    mIsOff = card.findViewById(R.id.hvv_step_is_off);
    mGetOff = card.findViewById(R.id.hvv_step_get_off);
    mEnd = card.findViewById(R.id.hvv_step_end);
    card.findViewById(R.id.hvv_step_words).setOnClickListener(v -> onShowWay.run());
    mGoOn.setOnClickListener(v -> goOn());
    mMissed.setOnClickListener(v -> HvvTripService.sayMissedRide(card.getContext()));
    mIsOff.setOnClickListener(v -> HvvTripService.sayOff(card.getContext()));
    mGetOff.setOnClickListener(v -> {
      if (HvvTripService.isGettingOff())
        HvvTripService.stayOn(card.getContext());
      else
        HvvTripService.getOff(card.getContext());
    });
    mAll.setOnClickListener(v -> onShowSteps.run());
    mEnd.setOnClickListener(v -> askToEnd(card.getContext()));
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
    show(trip, HvvTripService.canGetOff(now), HvvTripService.isGettingOff(), now);
  }

  /**
   * @param canGetOff whether the user can get off the ride that they are on right away.
   * @param isGettingOff whether they are about to because they wanted to.
   */
  @VisibleForTesting
  void show(@Nullable HvvTrip trip, boolean canGetOff, boolean isGettingOff, long now)
  {
    UiUtils.showIf(trip != null, mCard);
    if (trip == null)
      return;
    final Context context = mCard.getContext();
    final HvvTripText.Card card = HvvTripText.card(context, trip, now);
    final HvvTrip.Urgency urgency = trip.getUrgency(now);
    setText(mTitle, card.mTitle);
    setText(mState, card.mState);
    mState.setTextColor(ContextCompat.getColor(context, textColorOf(urgency)));
    UiUtils.showIf(!card.mState.isEmpty(), mState);
    mColor.setBackgroundColor(ContextCompat.getColor(context, colorOf(urgency)));

    final String line = card.mRide == null ? null : card.mRide.getLine();
    if (line != null)
      HvvUi.styleBadge(mLine, line, HvvUi.colorOf(card.mRide, line));
    UiUtils.showIf(line != null, mLine);
    setText(mText, card.mText);
    UiUtils.showIf(line != null || !card.mText.isEmpty(), mAbout);

    // Once the ride after a stop has left, there is another button for somebody who is still there.
    UiUtils.showIf(trip.getStay() != null && !trip.isOnBoard(), mGoOn);
    // Four buttons in a row would be too small to read. The list of all steps can end the trip, too.
    final boolean canMiss = trip.canMissRide(now) && !isGettingOff;
    UiUtils.showIf(!isGettingOff, mAll);
    UiUtils.showIf(canMiss, mMissed);
    UiUtils.showIf(isGettingOff, mIsOff);
    mGetOff.setText(isGettingOff ? R.string.hvv_get_off_stay : R.string.hvv_get_off);
    UiUtils.showIf(canGetOff || isGettingOff, mGetOff);
    UiUtils.showIf(!canMiss || !canGetOff, mEnd);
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

  /** The same for letters. They have to be darker by day and lighter at night. */
  @ColorRes
  private static int textColorOf(@NonNull HvvTrip.Urgency urgency)
  {
    return switch (urgency)
    {
      case IN_TIME -> R.color.hvv_in_time_text;
      case TIGHT -> R.color.hvv_tight_text;
      case LATE -> R.color.hvv_late_text;
      case UNKNOWN -> R.color.hvv_time_unknown_text;
    };
  }

  /** The card is brought up to date every second, and most of its words stay the same. */
  private static void setText(@NonNull TextView view, @NonNull String text)
  {
    if (!text.contentEquals(view.getText()))
      view.setText(text);
  }
}
