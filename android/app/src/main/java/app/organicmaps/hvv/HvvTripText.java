package app.organicmaps.hvv;

import android.content.Context;
import android.content.res.Resources;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import app.organicmaps.R;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The words of the notifications while a connection is followed: a title that says what to do, and what comes next. */
final class HvvTripText
{
  private static final String SEPARATOR = " · ";

  /** A notification's title and text. */
  static final class Lines
  {
    @NonNull
    final String mTitle;
    @NonNull
    final String mText;

    Lines(@NonNull String title, @NonNull String text)
    {
      mTitle = title;
      mText = text;
    }
  }

  /** What the card over the map says. */
  static final class Card
  {
    /** What to do. */
    @NonNull
    final String mTitle;
    /** How much time there is for it, or what is wrong. */
    @NonNull
    final String mState;
    /** The ride that the text is about. Its badge stands in front of the text. */
    @Nullable
    final GtiLeg mRide;
    @NonNull
    final String mText;

    Card(@NonNull String title, @NonNull String state, @Nullable GtiLeg ride, @NonNull String text)
    {
      mTitle = title;
      mState = state;
      mRide = ride;
      mText = text;
    }
  }

  private HvvTripText() {}

  /** The step the user is on, for the notification that stays while following. */
  @NonNull
  static Lines describe(@NonNull Context context, @NonNull HvvTrip trip, long now)
  {
    final int ride = trip.getCurrentRide();
    final String distance = distanceLeft(context, trip, now);
    switch (trip.getPhase(now))
    {
    case STAY: return stayLines(context, trip);
    case BEFORE:
    {
      final HvvStay stay = trip.getStay();
      final String where = stay == null ? "" : stayTitle(context, stay);
      return new Lines(context.getString(R.string.hvv_step_leave_at, time(context, trip.getLeaveMillis())),
                       lines(where, leaveText(context, trip), vehicleText(context, trip, 0, now)));
    }
    case TO_STOP:
    {
      final GtiLeg next = trip.rideLeg(0);
      final String stop = next.getFromName();
      final String way = join(distance, spareText(context, trip, now));
      final String vehicle = vehicleText(context, trip, 0, now);
      if (trip.getLegs().get(0).isRide() || stop == null)
        return new Lines(takeTitle(context, next), lines(way, leavesText(context, next), vehicle));
      return new Lines(context.getString(R.string.hvv_step_walk_to, stop),
                       lines(way, lineLeavesText(context, next), vehicle));
    }
    case AT_STOP:
    {
      final GtiLeg next = trip.rideLeg(ride);
      final String stop = next.getFromName();
      if (trip.isLeftBehind())
        return new Lines(stop == null ? takeTitle(context, next) : context.getString(R.string.hvv_step_wait_at, stop),
                         leftBehindText(context, trip, next));
      return new Lines(takeTitle(context, next), lines(leavesText(context, next), partText(context, trip.getPart(ride)),
                                                       vehicleText(context, trip, ride, now)));
    }
    case RIDE:
    {
      final GtiLeg leg = trip.getExpectedRide(ride);
      String text = "";
      final String stop = leg.getToName();
      if (stop != null)
        text = context.getString(R.string.hvv_step_get_off_at, stop, time(context, leg.getArrivalMillis()));
      final int left = trip.getStopsLeft(ride, now);
      if (left > 0)
        text = join(text, context.getResources().getQuantityString(R.plurals.hvv_step_stops_left, left, left));
      return new Lines(rideTitle(context, leg), text);
    }
    case GET_OFF: return getOffLines(context, trip, ride, now);
    case CHANGE:
    {
      final Lines change = changeLines(context, trip, ride);
      return new Lines(change.mTitle, lines(join(distance, spareText(context, trip, now)), change.mText,
                                            vehicleText(context, trip, ride, now)));
    }
    case TO_DEST:
    {
      if (trip.isOpen())
        return new Lines(context.getString(R.string.hvv_step_searching), "");
      if (trip.isByBike())
        return bikeLines(context, trip, distance);
      final int last = trip.getRideCount() - 1;
      String text = join(distance, last < 0 ? "" : wayOut(context, trip, last, false));
      final long end = trip.getEndMillis();
      if (end != GtiLeg.UNKNOWN_TIME)
        text = join(text, context.getString(R.string.hvv_step_arrive_about, time(context, end)));
      return new Lines(context.getString(R.string.hvv_step_walk_to, trip.getDestName()), text);
    }
    case ARRIVED: return new Lines(context.getString(R.string.hvv_arrived_title), trip.getDestName());
    default:
    {
      if (trip.getEndProblem() != HvvTrip.Problem.MISSED || ride >= trip.getRideCount())
        return new Lines(context.getString(R.string.hvv_follow_channel), "");
      // Following only goes on after a missed ride while another connection is searched.
      final GtiLeg missed = trip.rideLeg(ride);
      return new Lines(
          context.getString(R.string.hvv_step_searching),
          context.getString(R.string.hvv_problem_missed, lineOf(missed), time(context, missed.getDepartureMillis())));
    }
    }
  }

  /** The step for the card over the map, which has room for less but can show the badge of a line. */
  @NonNull
  static Card card(@NonNull Context context, @NonNull HvvTrip trip, long now)
  {
    final int ride = trip.getCurrentRide();
    final Lines step = describe(context, trip, now);
    final Card card;
    switch (trip.getPhase(now))
    {
    case STAY:
    {
      final HvvStay stay = trip.getStay();
      if (stay == null || stay.hasSetOff() || stay.isOpen())
        return new Card(step.mTitle, "", null, step.mText);
      return new Card(step.mTitle, context.getString(R.string.hvv_step_leave_at, time(context, stay.getUntil())), null,
                      context.getString(R.string.hvv_stop_searching_on));
    }
    case BEFORE:
    {
      final String state = inMinutes(context, trip.getMinutesLeft(now));
      if (trip.isByBike() || trip.getRideCount() == 0)
        return new Card(step.mTitle, state, null, leaveText(context, trip));
      card = new Card(step.mTitle, state, trip.rideLeg(0), towardText(context, trip.rideLeg(0)));
      break;
    }
    case TO_STOP:
    {
      final GtiLeg next = trip.rideLeg(0);
      card = new Card(step.mTitle, spareOrDeparture(context, trip, next, now), next, towardText(context, next));
      break;
    }
    case AT_STOP:
    {
      if (trip.isLeftBehind())
        return new Card(step.mTitle, step.mText, null, "");
      final GtiLeg next = trip.rideLeg(ride);
      card = new Card(
          step.mTitle, join(inMinutes(context, trip.getMinutesLeft(now)), vehicleText(context, trip, ride, now)), next,
          lines(join(context.getString(R.string.hvv_card_leaves_at, time(context, next.getDepartureMillis())),
                     next.getPlatform()),
                partText(context, trip.getPart(ride))));
      break;
    }
    case RIDE: card = rideCard(context, trip, ride, stopsLeftText(context, trip, ride, now)); break;
    case GET_OFF: card = rideCard(context, trip, ride, whereText(context, trip, ride, now)); break;
    case CHANGE:
    {
      final GtiLeg next = trip.rideLeg(ride);
      card = new Card(
          context.getString(R.string.hvv_step_change_to_line, lineOf(next)), spareOrDeparture(context, trip, next, now),
          next,
          lines(towardText(context, next), changeText(context, trip, ride), partText(context, trip.getPart(ride))));
      break;
    }
    case TO_DEST:
      return trip.isOpen() ? new Card(step.mTitle, "", null, "") : goalCard(context, trip, step.mTitle, now);
    case ARRIVED: return new Card(step.mTitle, "", null, step.mText);
    default: return new Card(step.mTitle, step.mText, null, "");
    }
    final String risk = riskText(context, trip);
    return risk.isEmpty() ? card : new Card(card.mTitle, risk, card.mRide, card.mText);
  }

  /** On a ride, the user has to know where to get off, and what comes then. */
  @NonNull
  private static Card rideCard(@NonNull Context context, @NonNull HvvTrip trip, int ride, @NonNull String state)
  {
    final GtiLeg leg = trip.getExpectedRide(ride);
    final String stop = leg.getToName();
    final String title =
        stop == null ? rideTitle(context, leg) : context.getString(R.string.hvv_step_get_off_at_stop, stop);
    if (ride + 1 >= trip.getRideCount())
      return new Card(title, state, null, thenText(context, trip, ride));
    final GtiLeg next = trip.rideLeg(ride + 1);
    final String departure = time(context, next.getDepartureMillis());
    final String text = next.getDirection() == null
                          ? context.getString(R.string.hvv_card_then_at, departure)
                          : context.getString(R.string.hvv_card_then_toward_at, next.getDirection(), departure);
    return new Card(
        title, state, next,
        join(text, isSamePlatform(trip.walkAfter(ride)) ? context.getString(R.string.hvv_step_same_platform) : ""));
  }

  /** The way to the goal, or to a train on the user's own bicycle. */
  @NonNull
  private static Card goalCard(@NonNull Context context, @NonNull HvvTrip trip, @NonNull String title, long now)
  {
    final String distance = distanceLeft(context, trip, now);
    final long spare = trip.getSpareForTrain();
    if (trip.isByBike() && spare != GtiLeg.UNKNOWN_TIME)
    {
      final GtiLeg train = getTrain(trip);
      return new Card(title, spareText(context, spare), train, train == null ? distance : towardText(context, train));
    }
    final int minutes = trip.getMinutesLeft(now);
    final long end = trip.getEndMillis();
    final int last = trip.getRideCount() - 1;
    return new Card(
        title,
        join(minutes < 0 ? "" : minutesText(context, minutes),
             end == GtiLeg.UNKNOWN_TIME ? "" : context.getString(R.string.hvv_there_at, time(context, end))),
        null, join(distance, last < 0 || trip.isByBike() ? "" : wayOut(context, trip, last, false)));
  }

  /** How much time the user has to spare on their way to a ride, or when it leaves if that isn't known. */
  @NonNull
  private static String spareOrDeparture(@NonNull Context context, @NonNull HvvTrip trip, @NonNull GtiLeg ride,
                                         long now)
  {
    final String spare = spareText(context, trip, now);
    if (!spare.isEmpty() || ride.getDepartureMillis() == GtiLeg.UNKNOWN_TIME)
      return spare;
    final int minutes = (int) (Math.max(0, ride.getDepartureMillis() - now) / 60_000);
    return minutes == 0 ? context.getString(R.string.hvv_card_leaves_now)
                        : context.getString(R.string.hvv_card_leaves_in, minutes);
  }

  /** For example "in 4 min", or nothing if that isn't known. */
  @NonNull
  private static String inMinutes(@NonNull Context context, int minutes)
  {
    if (minutes < 0)
      return "";
    return minutes == 0 ? context.getString(R.string.hvv_departures_now)
                        : context.getString(R.string.hvv_connections_leave_in, minutes);
  }

  /** For example "3 stops left · 6 min". */
  @NonNull
  private static String stopsLeftText(@NonNull Context context, @NonNull HvvTrip trip, int ride, long now)
  {
    final int left = trip.getStopsLeft(ride, now);
    final int minutes = trip.getMinutesLeft(now);
    return join(left <= 0 ? "" : context.getResources().getQuantityString(R.plurals.hvv_step_stops_left, left, left),
                minutes < 0 ? "" : minutesText(context, minutes));
  }

  /** For example "toward Barmbek leaves at 14:39 · Gleis 2", behind the badge of the line. */
  @NonNull
  private static String towardText(@NonNull Context context, @NonNull GtiLeg ride)
  {
    final String departure = time(context, ride.getDepartureMillis());
    final String text = ride.getDirection() == null
                          ? context.getString(R.string.hvv_card_leaves_at, departure)
                          : context.getString(R.string.hvv_card_toward_leaves_at, ride.getDirection(), departure);
    return join(text, ride.getPlatform());
  }

  /** What is wrong with the rides that are left, or nothing. */
  @NonNull
  private static String riskText(@NonNull Context context, @NonNull HvvTrip trip)
  {
    final int ride = trip.getCurrentRide();
    for (int i = ride; i < trip.getRideCount(); i++)
    {
      final GtiLeg leg = trip.rideLeg(i);
      if (leg.isCancelled())
        return context.getString(R.string.hvv_problem_cancelled, lineOf(leg), time(context, leg.getDepartureMillis()));
    }
    if (!trip.isOnBoard() || trip.getChangeMarginMillis(ride) >= 0)
      return "";
    final GtiLeg next = trip.rideLeg(ride + 1);
    return context.getString(R.string.hvv_problem_change, lineOf(next), time(context, next.getDepartureMillis()));
  }

  /** For example "24 min" or "1:05 h", for where there is little room. */
  @NonNull
  static String minutesText(@NonNull Context context, int minutes)
  {
    return minutes < 60 ? context.getString(R.string.hvv_stop_minutes, minutes)
                        : context.getString(R.string.hvv_mode_hours, minutes / 60, minutes % 60);
  }

  /** A ride on the user's own bicycle: how far it is, and whether they get to the train in time. */
  @NonNull
  private static Lines bikeLines(@NonNull Context context, @NonNull HvvTrip trip, @NonNull String distance)
  {
    final String title = context.getString(R.string.hvv_step_ride_to, trip.getDestName());
    final long spare = trip.getSpareForTrain();
    if (spare != GtiLeg.UNKNOWN_TIME)
      return new Lines(title, lines(join(distance, spareText(context, spare)), trainText(context, trip)));
    final long end = trip.getEndMillis();
    final String arrive =
        end == GtiLeg.UNKNOWN_TIME ? "" : context.getString(R.string.hvv_step_arrive_about, time(context, end));
    return new Lines(title, join(distance, arrive));
  }

  /** The train that the user rides to on their bicycle, such as "U3 toward Barmbek leaves at 14:39", or nothing. */
  @NonNull
  private static String trainText(@NonNull Context context, @NonNull HvvTrip trip)
  {
    final GtiLeg train = getTrain(trip);
    return train == null ? "" : lineLeavesText(context, train);
  }

  @Nullable
  private static GtiLeg getTrain(@NonNull HvvTrip trip)
  {
    final HvvTour.Stop stop = trip.getNextStop();
    final List<GtiLeg> rides = stop == null || stop.mOnward == null ? new ArrayList<>() : stop.mOnward.getRides();
    return rides.isEmpty() ? null : rides.get(0);
  }

  /** Where the user stays, or what they do there with their bicycle. */
  @NonNull
  static String stayTitle(@NonNull Context context, @NonNull HvvStay stay)
  {
    return context.getString(stayTitle(stay.getKind()), stay.getPlace().mName);
  }

  /** The name of a stop on the way, or what the user does there with their bicycle. */
  @NonNull
  static String stopTitle(@NonNull Context context, @NonNull HvvTour.Stop stop)
  {
    return stop.mKind.isWanted() ? stop.mPlace.mName : context.getString(stayTitle(stop.mKind), stop.mPlace.mName);
  }

  @StringRes
  private static int stayTitle(@NonNull HvvTour.Kind kind)
  {
    return switch (kind)
    {
      case LOCK_BIKE -> R.string.hvv_bike_lock_at;
      case GET_BIKE -> R.string.hvv_bike_get_at;
      case BOARD_WITH_BIKE -> R.string.hvv_bike_board_at;
      case ALIGHT_WITH_BIKE -> R.string.hvv_bike_alight_at;
      default -> R.string.hvv_stop_at;
    };
  }

  /** A stay at a stop on the way, as long as there is no connection to go on with. */
  @NonNull
  private static Lines stayLines(@NonNull Context context, @NonNull HvvTrip trip)
  {
    final HvvStay stay = trip.getStay();
    if (stay == null)
      return new Lines(context.getString(R.string.hvv_follow_channel), "");
    if (stay.hasSetOff())
      return new Lines(context.getString(R.string.hvv_stop_searching_on), trip.getDestName());
    final String title = stayTitle(context, stay);
    if (stay.isOpen())
      return new Lines(title, context.getString(R.string.hvv_stop_open_text));
    return new Lines(title, lines(context.getString(R.string.hvv_step_leave_at, time(context, stay.getUntil())),
                                  context.getString(R.string.hvv_stop_searching_on)));
  }

  /** The alert for getting to a stop on the way: where the user is, and when and how to go on. */
  @NonNull
  static Lines atStop(@NonNull Context context, @NonNull HvvTrip trip, long now)
  {
    if (trip.isOnlyStay() || trip.getStay() == null)
      return describe(context, trip, now);
    return new Lines(stayTitle(context, trip.getStay()),
                     lines(context.getString(R.string.hvv_step_leave_at, time(context, trip.getLeaveMillis())),
                           leaveText(context, trip)));
  }

  /**
   * What has come of something that the user asked for about the stops: when they get to the goal now, and how much
   * later that is, or when they leave.
   */
  @NonNull
  static String fulfilled(@NonNull Context context, @NonNull HvvTourGuide.Wish wish, @NonNull HvvTrip trip,
                          long goalBefore, long goalNow)
  {
    if (wish.mKind == HvvTourGuide.Wish.Kind.STAY_LONGER)
      return context.getString(R.string.hvv_step_leave_at, time(context, trip.getLeaveMillis()));
    final String added =
        wish.mKind == HvvTourGuide.Wish.Kind.ADD ? context.getString(R.string.hvv_stop_added, wish.mPlace.mName) : "";
    if (goalNow == GtiLeg.UNKNOWN_TIME)
      return added;
    final String arrive = context.getString(R.string.hvv_step_arrive_about, time(context, goalNow));
    final long later = goalBefore == GtiLeg.UNKNOWN_TIME ? 0 : (goalNow - goalBefore) / 60_000;
    return lines(added, later > 0 ? join(arrive, context.getString(R.string.hvv_replan_later, (int) later)) : arrive);
  }

  /** How long the user stays at a stop, as in "10 min" or "2 h". */
  @NonNull
  static String stayText(@NonNull Context context, int minutes)
  {
    if (minutes == HvvTour.OPEN)
      return context.getString(R.string.hvv_stop_open);
    if (minutes >= 60 && minutes % 60 == 0)
      return context.getString(R.string.hvv_stop_hours, minutes / 60);
    return context.getString(R.string.hvv_stop_minutes, minutes);
  }

  /** The words of an alert. */
  @NonNull
  static Lines describe(@NonNull Context context, @NonNull HvvTrip trip, @NonNull HvvTrip.Event event, long now)
  {
    switch (event.mAlert)
    {
    case LEAVE: return new Lines(context.getString(R.string.hvv_alert_leave), leaveText(context, trip));
    case GET_OFF: return getOffLines(context, trip, event.mRide, now);
    case CHANGE: return changeLines(context, trip, event.mRide);
    case ARRIVED: return new Lines(context.getString(R.string.hvv_arrived_title), trip.getDestName());
    default: return problemLines(context, trip, event, now);
    }
  }

  /** The alert for a problem that no connection can be searched for yet, because there is no network. */
  @NonNull
  static Lines waiting(@NonNull Context context, @NonNull HvvTrip.Event event, @NonNull Lines problem)
  {
    final String wait = context.getString(R.string.hvv_problem_waiting);
    // The words for the others only say to plan again.
    final boolean says = event.mProblem == HvvTrip.Problem.CHANGE_AT_RISK
                      || (event.mProblem == HvvTrip.Problem.TOO_LATE
                          && !problem.mText.equals(context.getString(R.string.hvv_problem_search_again)));
    return new Lines(problem.mTitle, says ? problem.mText + "\n" + wait : wait);
  }

  /**
   * The alert for a problem after which another connection is followed: the problem, the new first step, and when
   * the new connection arrives.
   *
   * @param stayOn whether the new connection keeps the user on the vehicle they are on.
   * @param plannedEnd when the connection given up was to arrive, or {@link GtiLeg#UNKNOWN_TIME}.
   * @param offline whether the new connection comes from the timetable in the app because there is no network.
   */
  @NonNull
  static Lines replanned(@NonNull Context context, @NonNull Lines problem, @NonNull HvvTrip next, boolean stayOn,
                         long plannedEnd, boolean offline, long now)
  {
    final Lines step = stayOn && next.getCurrentRide() < next.getRideCount() ? stayOnLines(context, next)
                                                                             : describe(context, next, now);
    final StringBuilder text = new StringBuilder(context.getString(R.string.hvv_rerouted_text));
    text.append('\n').append(step.mTitle);
    if (!step.mText.isEmpty())
      text.append('\n').append(step.mText);
    final long end = next.getEndMillis();
    if (end != GtiLeg.UNKNOWN_TIME)
    {
      String arrive = context.getString(R.string.hvv_step_arrive_about, time(context, end));
      final long later = plannedEnd == GtiLeg.UNKNOWN_TIME ? 0 : (end - plannedEnd) / 60_000;
      if (later > 0)
        arrive = join(arrive, context.getString(R.string.hvv_replan_later, (int) later));
      text.append('\n').append(arrive);
    }
    if (offline)
      text.append('\n').append(context.getString(R.string.hvv_replan_offline));
    return new Lines(problem.mTitle, text.toString());
  }

  /** Staying on the vehicle the user is on: up to which stop, and what to do there. */
  @NonNull
  private static Lines stayOnLines(@NonNull Context context, @NonNull HvvTrip trip)
  {
    final int ride = trip.getCurrentRide();
    final GtiLeg leg = trip.rideLeg(ride);
    final String stop = leg.getToName();
    final String title = stop == null ? rideTitle(context, leg)
                                      : context.getString(R.string.hvv_step_stay_on, lineOf(leg), stop);
    return new Lines(title, thenText(context, trip, ride));
  }

  /**
   * Where the vehicle of a ride is, for example "2 stops away · 3 min late". It is empty where nobody knows and before
   * the vehicle has set off.
   */
  @NonNull
  static String vehicleText(@NonNull Context context, @NonNull HvvTrip trip, int ride, long now)
  {
    return vehicleText(context, trip, ride, null, now);
  }

  /**
   * The same with the name of the line in front, for where nothing else tells which vehicle is meant. The one to
   * change to is told from the stop where it is boarded, as in "U3: 4 stops from Barmbek".
   */
  @NonNull
  static String vehicleRow(@NonNull Context context, @NonNull HvvTrip trip, int ride, long now)
  {
    final GtiLeg leg = trip.rideLeg(ride);
    final String text = vehicleText(context, trip, ride, trip.isOnBoard() ? leg.getFromName() : null, now);
    return text.isEmpty() ? "" : context.getString(R.string.hvv_vehicle_row, lineOf(leg), text);
  }

  @NonNull
  private static String vehicleText(@NonNull Context context, @NonNull HvvTrip trip, int ride, @Nullable String stop,
                                    long now)
  {
    if (!trip.isVehicleShown(ride, now))
      return "";
    final GtiLeg leg = trip.rideLeg(ride);
    final HvvCourse course = leg.getCourse();
    final int away = course == null ? -1 : course.getStopsAway(now);
    if (away < 0)
      return "";
    final Resources resources = context.getResources();
    final String text;
    if (away == 0)
      text = stop == null ? context.getString(R.string.hvv_vehicle_here)
                          : context.getString(R.string.hvv_vehicle_here_at, stop);
    else
      text = stop == null ? resources.getQuantityString(R.plurals.hvv_vehicle_stops_away, away, away)
                          : resources.getQuantityString(R.plurals.hvv_vehicle_stops_from, away, away, stop);
    if (!course.isLive(now))
      return join(text, context.getString(R.string.hvv_vehicle_not_live));
    final int late = leg.getDepartureDelayMinutes();
    return late > 0 ? join(text, context.getString(R.string.hvv_vehicle_late, late)) : text;
  }

  /** Whether the user gets to the next stop in time at the pace they walk, as in "3 min to spare", or nothing. */
  @NonNull
  static String spareText(@NonNull Context context, @NonNull HvvTrip trip, long now)
  {
    final long spare = trip.getSpareMillis(now);
    return spare == GtiLeg.UNKNOWN_TIME ? "" : spareText(context, spare);
  }

  @NonNull
  private static String spareText(@NonNull Context context, long spare)
  {
    if (spare < 0)
      return context.getString(R.string.hvv_step_too_slow, (int) ((59_999 - spare) / 60_000));
    final int minutes = (int) (spare / 60_000);
    return minutes == 0 ? context.getString(R.string.hvv_step_just_in_time)
                        : context.getString(R.string.hvv_step_to_spare, minutes);
  }

  /** A distance to walk rounded as a person would say it. */
  @NonNull
  static String formatDistance(@NonNull Context context, double meters)
  {
    if (meters < 995)
      return context.getString(R.string.hvv_distance_m, (int) (Math.round(Math.max(0, meters) / 10.0) * 10));
    return context.getString(R.string.hvv_distance_km, String.format(Locale.getDefault(), "%.1f", meters / 1000));
  }

  @NonNull
  private static String distanceLeft(@NonNull Context context, @NonNull HvvTrip trip, long now)
  {
    final double meters = trip.getWalkLeftMeters(now);
    return Double.isNaN(meters) ? "" : context.getString(R.string.hvv_step_distance_left,
                                                          formatDistance(context, meters));
  }

  @NonNull
  private static Lines getOffLines(@NonNull Context context, @NonNull HvvTrip trip, int ride, long now)
  {
    final GtiLeg leg = trip.rideLeg(ride);
    final String stop = leg.getToName();
    final String title = stop == null ? context.getString(R.string.hvv_alert_get_off)
                                      : context.getString(R.string.hvv_step_get_off_at_stop, stop);
    return new Lines(title, lines(whereText(context, trip, ride, now), thenText(context, trip, ride)));
  }

  /** The alert comes as the vehicle gets to the stop before the one to get off at, so it says which stop that is. */
  @NonNull
  private static String whereText(@NonNull Context context, @NonNull HvvTrip trip, int ride, long now)
  {
    final List<GtiLeg.Stop> stops = trip.rideLeg(ride).getStops();
    if (stops == null || stops.isEmpty())
      return "";
    if (trip.isStopPassed(ride, stops.size() - 1, now))
      return context.getString(R.string.hvv_step_next_stop);
    final String before = stops.get(stops.size() - 1).getName();
    return before == null ? "" : context.getString(R.string.hvv_step_stop_after, before);
  }

  /** What to do after getting off a ride. */
  @NonNull
  private static String thenText(@NonNull Context context, @NonNull HvvTrip trip, int ride)
  {
    if (ride + 1 < trip.getRideCount())
    {
      final GtiLeg next = trip.rideLeg(ride + 1);
      final String line = lineOf(next);
      final GtiLeg walk = trip.walkAfter(ride);
      if (walk != null && "CHANGE_SAME_PLATFORM".equals(walk.getType()))
        return context.getString(R.string.hvv_step_then_change_same_platform, line);
      final String stop = next.getFromName();
      final String change = stop == null ? context.getString(R.string.hvv_step_then_change_line, line)
                                         : context.getString(R.string.hvv_step_then_change, line, stop);
      final String exit = trip.getExitAfter(ride);
      return exit == null ? change : change + "\n" + context.getString(R.string.hvv_step_take_exit, exit);
    }
    if (trip.isOpen())
      return context.getString(R.string.hvv_get_off_searching);
    final String wayOut = wayOut(context, trip, ride, true);
    if (!wayOut.isEmpty())
      return wayOut;
    return context.getString(R.string.hvv_step_arrive_at, time(context, trip.getExpectedRide(ride).getArrivalMillis()));
  }

  /**
   * How to leave the station after the last ride: by its exit, toward a street, or just how far it is to walk.
   *
   * @param then whether the words follow getting off, as in "Then take the exit …".
   */
  @NonNull
  private static String wayOut(@NonNull Context context, @NonNull HvvTrip trip, int ride, boolean then)
  {
    final GtiLeg walk = trip.walkAfter(ride);
    if (walk == null)
      return "";
    final String exit = trip.getExitAfter(ride);
    if (exit != null)
      return context.getString(then ? R.string.hvv_step_then_exit : R.string.hvv_step_take_exit, exit);
    final String street = walk.getStreetName();
    if (street != null)
      return context.getString(then ? R.string.hvv_step_then_head_for : R.string.hvv_step_head_for, street);
    final int minutes = trip.getWalkMinutes(walk);
    if (then && minutes > 0)
      return context.getString(R.string.hvv_step_then_walk, minutes, trip.getDestName());
    return "";
  }

  @NonNull
  private static Lines changeLines(@NonNull Context context, @NonNull HvvTrip trip, int ride)
  {
    final GtiLeg next = trip.rideLeg(ride);
    final String direction = next.getDirection();
    final String title = direction == null ? context.getString(R.string.hvv_step_change_to_line, lineOf(next))
                                           : context.getString(R.string.hvv_step_change_to, lineOf(next), direction);
    final String way = changeText(context, trip, ride);
    final String leaves = leavesText(context, next);
    final boolean isHere = ride > 0 && isSamePlatform(trip.walkAfter(ride - 1));
    return new Lines(title,
                     lines(isHere ? join(leaves, way) : lines(leaves, way), partText(context, trip.getPart(ride))));
  }

  /** The way between two rides, or that there is none. Within a station, the platform says enough. */
  @NonNull
  private static String changeText(@NonNull Context context, @NonNull HvvTrip trip, int ride)
  {
    final GtiLeg walk = ride > 0 ? trip.walkAfter(ride - 1) : null;
    if (walk == null)
      return "";
    if (isSamePlatform(walk))
      return context.getString(R.string.hvv_step_same_platform);
    final String exit = trip.getExitAfter(ride - 1);
    final int minutes = trip.getWalkMinutes(walk);
    final String stop = trip.rideLeg(ride).getFromName();
    if (stop != null && stop.equals(trip.rideLeg(ride - 1).getToName()))
      return "";
    return lines(
        exit == null ? "" : context.getString(R.string.hvv_step_take_exit, exit),
        minutes <= 0 || stop == null ? "" : context.getString(R.string.hvv_step_walk_minutes_to, minutes, stop));
  }

  private static boolean isSamePlatform(@Nullable GtiLeg walk)
  {
    return walk != null && "CHANGE_SAME_PLATFORM".equals(walk.getType());
  }

  /** Where on the train to get on, or nothing if that isn't known. */
  @NonNull
  static String partText(@NonNull Context context, @Nullable HvvPlatforms.Part part)
  {
    if (part == null)
      return "";
    return context.getString(switch (part) {
      case FRONT -> R.string.hvv_step_get_on_front;
      case MIDDLE -> R.string.hvv_step_get_on_middle;
      case BACK -> R.string.hvv_step_get_on_back;
    });
  }

  @NonNull
  private static Lines problemLines(@NonNull Context context, @NonNull HvvTrip trip, @NonNull HvvTrip.Event event,
                                    long now)
  {
    final GtiLeg leg = trip.rideLeg(event.mRide);
    final String line = lineOf(leg);
    final String departure = time(context, leg.getDepartureMillis());
    switch (event.mProblem)
    {
    case CANCELLED:
      return new Lines(context.getString(R.string.hvv_problem_cancelled, line, departure),
                       context.getString(R.string.hvv_problem_search_again));
    case CHANGE_AT_RISK:
    {
      final GtiLeg before = trip.getExpectedRide(event.mRide - 1);
      return new Lines(context.getString(R.string.hvv_problem_change, line, departure),
                       context.getString(R.string.hvv_problem_change_text, lineOf(before),
                                         time(context, before.getArrivalMillis())));
    }
    case TOO_LATE:
    {
      final double meters = trip.getDistanceLeftMeters(now);
      final String stop = leg.getFromName();
      final String text = Double.isNaN(meters) || stop == null
                            ? context.getString(R.string.hvv_problem_search_again)
                            : context.getString(R.string.hvv_problem_too_late_text, formatDistance(context, meters),
                                                stop);
      return new Lines(context.getString(R.string.hvv_problem_too_late, line, departure), text);
    }
    case LEFT_BEHIND:
      return new Lines(leftBehindText(context, trip, leg), context.getString(R.string.hvv_problem_search_again));
    default:
      return new Lines(context.getString(R.string.hvv_problem_missed, line, departure),
                       context.getString(R.string.hvv_problem_missed_text));
    }
  }

  /** The user is still at the stop: they missed the ride, or it hasn't come. */
  @NonNull
  private static String leftBehindText(@NonNull Context context, @NonNull HvvTrip trip, @NonNull GtiLeg ride)
  {
    return context.getString(trip.hasLeftForSure() ? R.string.hvv_problem_missed : R.string.hvv_problem_left_behind,
                             lineOf(ride), time(context, ride.getDepartureMillis()));
  }

  /** Before leaving: the walk to the first stop, and the ride from there. */
  @NonNull
  private static String leaveText(@NonNull Context context, @NonNull HvvTrip trip)
  {
    if (trip.isByBike())
      return lines(context.getString(R.string.hvv_step_ride_minutes_to, trip.getLegs().get(0).getDurationMinutes(),
                                     trip.getDestName()),
                   trainText(context, trip));
    if (trip.getRideCount() == 0)
      return context.getString(R.string.hvv_step_walk_to, trip.getDestName());
    final GtiLeg first = trip.rideLeg(0);
    final List<GtiLeg> legs = trip.getLegs();
    final GtiLeg walk = legs.get(0).isRide() ? null : legs.get(0);
    final String stop = first.getFromName();
    final int minutes = walk == null ? -1 : trip.getWalkMinutes(walk);
    if (stop == null || minutes <= 0)
      return lineLeavesText(context, first);
    return context.getString(R.string.hvv_step_walk_minutes_to, minutes, stop) + "\n" + lineLeavesText(context, first);
  }

  @NonNull
  private static String takeTitle(@NonNull Context context, @NonNull GtiLeg ride)
  {
    final String direction = ride.getDirection();
    return direction == null ? context.getString(R.string.hvv_step_take_line, lineOf(ride))
                             : context.getString(R.string.hvv_step_take, lineOf(ride), direction);
  }

  @NonNull
  private static String rideTitle(@NonNull Context context, @NonNull GtiLeg ride)
  {
    final String direction = ride.getDirection();
    return direction == null ? lineOf(ride) : context.getString(R.string.hvv_step_ride, lineOf(ride), direction);
  }

  /** For example "U3 toward Barmbek leaves at 14:39 · Gleis 2". */
  @NonNull
  static String lineLeavesText(@NonNull Context context, @NonNull GtiLeg ride)
  {
    final String direction = ride.getDirection();
    final String departure = time(context, ride.getDepartureMillis());
    final String text = direction == null
                          ? context.getString(R.string.hvv_step_line_only_leaves_at, lineOf(ride), departure)
                          : context.getString(R.string.hvv_step_line_leaves_at, lineOf(ride), direction, departure);
    return join(text, ride.getPlatform());
  }

  /** For example "Leaves at 14:39 · Gleis 2". */
  @NonNull
  private static String leavesText(@NonNull Context context, @NonNull GtiLeg ride)
  {
    return join(context.getString(R.string.hvv_step_leaves_at, time(context, ride.getDepartureMillis())),
                ride.getPlatform());
  }

  @NonNull
  private static String lineOf(@NonNull GtiLeg ride)
  {
    final String line = ride.getLine();
    return line == null ? "" : line;
  }

  @NonNull
  static String time(@NonNull Context context, long millis)
  {
    return millis == GtiLeg.UNKNOWN_TIME ? "?" : HvvUi.formatTime(context, millis);
  }

  /** The texts that say something, each on a line of its own. */
  @NonNull
  private static String lines(@NonNull String... texts)
  {
    final StringBuilder result = new StringBuilder();
    for (String text : texts)
    {
      if (!text.isEmpty())
        result.append(result.length() == 0 ? "" : "\n").append(text);
    }
    return result.toString();
  }

  @NonNull
  static String join(@NonNull String first, @Nullable String second)
  {
    if (second == null || second.isEmpty())
      return first;
    return first.isEmpty() ? second : first + SEPARATOR + second;
  }
}
