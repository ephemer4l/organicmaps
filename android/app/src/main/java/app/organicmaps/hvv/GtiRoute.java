package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiPredicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One connection that GTI's getRoute found, which GTI calls a schedule: its legs one after another. */
public final class GtiRoute
{
  /**
   * The user would rather be there this much later than change once more. So they walk a while from the stop of a line
   * that they are on already, and a connection with more changes has to be a good deal faster to be the better one.
   */
  static final long CHANGE_COST_MS = 12 * 60_000;
  /**
   * A walk from one station to another bothers less than a change, but it does bother. It counts as this much longer
   * than it takes, so that nobody walks a quarter of an hour to be there a minute earlier.
   */
  static final double WALK_COST = 0.3;
  /** Somebody would rather be there this much later than hurry to the first ride. */
  static final long HURRY_COST_MS = 10 * 60_000;
  /** Walking faster to make up for less than this is no hurry. */
  static final long NO_HURRY_MS = 20_000;
  /** The way from one vehicle to the next is a part of the change up to this length, in meters. */
  private static final double CHANGE_WALK_M = 350;

  @NonNull
  private final List<GtiLeg> mLegs;
  /** GTI's own figure for the travel time in minutes, or -1. */
  private final int mTimeMinutes;
  private final long mCost;
  private final boolean mNeedsHurry;

  public GtiRoute(@NonNull List<GtiLeg> legs, int timeMinutes)
  {
    this(legs, timeMinutes, false);
  }

  private GtiRoute(@NonNull List<GtiLeg> legs, int timeMinutes, boolean needsHurry)
  {
    mLegs = Collections.unmodifiableList(new ArrayList<>(legs));
    mTimeMinutes = timeMinutes;
    mCost = costOf(mLegs);
    mNeedsHurry = needsHurry;
  }

  private static long costOf(@NonNull List<GtiLeg> legs)
  {
    double cost = 0;
    double walk = 0;
    boolean hasRidden = false;
    for (GtiLeg leg : legs)
    {
      if (!leg.isRide())
      {
        walk += hasRidden ? new HvvGeo.Path(leg.getPath()).length() : 0;
        continue;
      }
      if (hasRidden)
        cost += CHANGE_COST_MS + walkCost(walk);
      hasRidden = true;
      walk = 0;
    }
    return Math.round(cost);
  }

  /** What a walk between two rides costs besides its time, in milliseconds. */
  static double walkCost(double meters)
  {
    return meters <= CHANGE_WALK_M ? 0 : meters / HvvPace.get() * 1000 * WALK_COST;
  }

  /**
   * Reads one entry of the "schedules" or "realtimeSchedules" array of a getRoute response.
   *
   * @return the connection, or null if none of its legs can be read.
   */
  @Nullable
  static GtiRoute fromJson(@NonNull JSONObject json)
  {
    final JSONArray elements = json.optJSONArray("scheduleElements");
    if (elements == null)
      return null;
    final List<GtiLeg> legs = new ArrayList<>();
    for (int i = 0; i < elements.length(); i++)
    {
      final JSONObject element = elements.optJSONObject(i);
      final GtiLeg leg = element == null ? null : GtiLeg.fromJson(element);
      if (leg != null)
        legs.add(leg);
    }
    if (legs.isEmpty())
      return null;
    return new GtiRoute(legs, json.isNull("time") ? -1 : json.optInt("time", -1));
  }

  /** The same connection with other versions of its legs. */
  @NonNull
  GtiRoute withLegs(@NonNull List<GtiLeg> legs)
  {
    return new GtiRoute(legs, mTimeMinutes, mNeedsHurry);
  }

  /** The same connection with a first walk for which the user has to be faster than they usually are. */
  @NonNull
  GtiRoute inHurry(@NonNull List<GtiLeg> legs)
  {
    return new GtiRoute(legs, mTimeMinutes, true);
  }

  /** Whether the user only catches the first ride if they walk faster than they usually do. */
  boolean needsHurry()
  {
    return mNeedsHurry;
  }

  /**
   * The same connection for somebody who walks at another pace than the one that it was planned for. To be in time for
   * the first ride, they set off earlier or later, and they get to where the other walks lead later or earlier.
   *
   * @return the connection, or null if they are too slow for one of its changes.
   */
  @Nullable
  GtiRoute atPace(double planned, double pace)
  {
    final List<GtiLeg> legs = new ArrayList<>(mLegs);
    int first = 0;
    while (first < legs.size() && !legs.get(first).isRide())
      first++;
    if (first == legs.size())
      first = 0;
    long shift = 0;
    for (int i = first - 1; i >= 0; i--)
    {
      final long more = moreMillis(legs.get(i), planned, pace);
      legs.set(i, retimed(legs.get(i), more, false).shiftedBy(-shift));
      shift += more;
    }
    shift = 0;
    for (int i = first; i < legs.size(); i++)
    {
      final GtiLeg leg = legs.get(i);
      if (leg.isRide())
      {
        final long there = i == 0 ? GtiLeg.UNKNOWN_TIME : legs.get(i - 1).getArrivalMillis();
        if (shift > 0 && there != GtiLeg.UNKNOWN_TIME && leg.getDepartureMillis() != GtiLeg.UNKNOWN_TIME
            && there > leg.getDepartureMillis() + NO_HURRY_MS)
          return null;
        shift = 0;
        continue;
      }
      final long more = moreMillis(leg, planned, pace);
      legs.set(i, retimed(leg, more, true).shiftedBy(shift));
      shift += more;
    }
    return withLegs(legs);
  }

  /** How much longer a walk takes at another pace than planned. Stairs and the like take as long as before. */
  private static long moreMillis(@NonNull GtiLeg walk, double planned, double pace)
  {
    if (walk.getDepartureMillis() == GtiLeg.UNKNOWN_TIME || walk.getArrivalMillis() == GtiLeg.UNKNOWN_TIME)
      return 0;
    final long millis = walk.getArrivalMillis() - walk.getDepartureMillis();
    final double more = new HvvGeo.Path(walk.getPath()).length() * (1 / pace - 1 / planned) * 1000;
    return Math.max(-Math.max(0, millis), Math.round(more / 1000) * 1000);
  }

  @NonNull
  private static GtiLeg retimed(@NonNull GtiLeg walk, long more, boolean fromBegin)
  {
    final long millis = walk.getArrivalMillis() - walk.getDepartureMillis();
    return more == 0 ? walk : walk.withWay(walk.getPath(), (millis + more) / 1000, fromBegin);
  }

  /** Writes the connection as JSON for the file that keeps a followed connection. */
  @NonNull
  JSONObject toJson() throws JSONException
  {
    final JSONArray legs = new JSONArray();
    for (GtiLeg leg : mLegs)
      legs.put(leg.toJson());
    final JSONObject json = new JSONObject();
    json.put("legs", legs);
    json.put("time", mTimeMinutes);
    return json;
  }

  /** Reads a connection that {@link #toJson} wrote. */
  @NonNull
  static GtiRoute fromSaved(@NonNull JSONObject json) throws JSONException
  {
    final JSONArray savedLegs = json.getJSONArray("legs");
    final List<GtiLeg> legs = new ArrayList<>();
    for (int i = 0; i < savedLegs.length(); i++)
      legs.add(GtiLeg.fromSaved(savedLegs.getJSONObject(i)));
    if (legs.isEmpty())
      throw new JSONException("A connection without legs");
    return new GtiRoute(legs, json.optInt("time", -1));
  }

  @NonNull
  public List<GtiLeg> getLegs()
  {
    return mLegs;
  }

  @NonNull
  public List<GtiLeg> getRides()
  {
    final List<GtiLeg> rides = new ArrayList<>();
    for (GtiLeg leg : mLegs)
    {
      if (leg.isRide())
        rides.add(leg);
    }
    return rides;
  }

  /** When to set off: the expected departure of the first leg that has a time, or {@link GtiLeg#UNKNOWN_TIME}. */
  public long getStartMillis()
  {
    for (GtiLeg leg : mLegs)
    {
      if (leg.getDepartureMillis() != GtiLeg.UNKNOWN_TIME)
        return leg.getDepartureMillis();
    }
    return GtiLeg.UNKNOWN_TIME;
  }

  /** The expected arrival of the last leg that has a time, or {@link GtiLeg#UNKNOWN_TIME}. */
  public long getEndMillis()
  {
    for (int i = mLegs.size() - 1; i >= 0; i--)
    {
      final long arrival = mLegs.get(i).getArrivalMillis();
      if (arrival != GtiLeg.UNKNOWN_TIME)
        return arrival;
    }
    return GtiLeg.UNKNOWN_TIME;
  }

  /** The travel time in minutes, or -1 if it is unknown. */
  public int getDurationMinutes()
  {
    final long start = getStartMillis();
    final long end = getEndMillis();
    if (start != GtiLeg.UNKNOWN_TIME && end != GtiLeg.UNKNOWN_TIME && end >= start)
      return (int) ((end - start) / 60_000);
    return mTimeMinutes;
  }

  public int getChanges()
  {
    return Math.max(0, getRides().size() - 1);
  }

  /** How much later the user would rather be there than change as often and walk as far between the rides. */
  long getCost()
  {
    return mCost;
  }

  /** When the user is there, later by the cost of the changes. The best connection has the earliest of these times. */
  long getWeighedEnd()
  {
    return weighedEnd(this, mCost);
  }

  /** When the user sets off, earlier by the cost of the changes. To be there by a time, the latest one is the best. */
  long getWeighedStart()
  {
    return weighedStart(this, mCost);
  }

  /** A connection without times is the worst. */
  static long weighedEnd(@NonNull GtiRoute route, long cost)
  {
    final long end = route.getEndMillis();
    return end == GtiLeg.UNKNOWN_TIME ? Long.MAX_VALUE : end + cost;
  }

  static long weighedStart(@NonNull GtiRoute route, long cost)
  {
    final long start = route.getStartMillis();
    return start == GtiLeg.UNKNOWN_TIME ? Long.MIN_VALUE : start - cost;
  }

  /**
   * Compares two connections. The better one comes first, and a canceled one comes last.
   *
   * @param arriveBy whether the user wants to be there by a time, so that the one that leaves last is the best.
   */
  static int compare(@NonNull GtiRoute a, @NonNull GtiRoute b, boolean arriveBy)
  {
    final int byChance = Boolean.compare(a.isCancelled(), b.isCancelled());
    if (byChance != 0)
      return byChance;
    return arriveBy ? Long.compare(b.getWeighedStart(), a.getWeighedStart())
                    : Long.compare(a.getWeighedEnd(), b.getWeighedEnd());
  }

  /**
   * Whether nobody would take a connection because of another one, which leaves no earlier, gets there no later, and
   * saves enough time in total to be worth what it costs more.
   */
  static boolean isBeaten(long start, long end, long cost, long otherStart, long otherEnd, long otherCost)
  {
    if (otherStart < start || otherEnd > end)
      return false;
    return otherStart - start + end - otherEnd >= otherCost - cost;
  }

  /** The same for two connections. One that is canceled or has no times beats none and isn't beaten. */
  static boolean isBeaten(@NonNull GtiRoute route, long cost, @NonNull GtiRoute other, long otherCost)
  {
    for (GtiRoute each : new GtiRoute[] {route, other})
    {
      if (each.isCancelled() || each.getStartMillis() == GtiLeg.UNKNOWN_TIME
          || each.getEndMillis() == GtiLeg.UNKNOWN_TIME)
        return false;
    }
    return isBeaten(route.getStartMillis(), route.getEndMillis(), cost, other.getStartMillis(), other.getEndMillis(),
                    otherCost);
  }

  /**
   * Leaves out what something else in a list beats. Of two that are the same, the first one stays.
   *
   * @param isBeaten whether the second one beats the first one.
   */
  @NonNull
  static <T> List<T> withoutBeaten(@NonNull List<T> all, @NonNull BiPredicate<T, T> isBeaten)
  {
    final List<T> kept = new ArrayList<>();
    for (int i = 0; i < all.size(); i++)
    {
      boolean isKept = true;
      for (int j = 0; j < all.size() && isKept; j++)
        isKept = i == j || !isBeaten.test(all.get(i), all.get(j)) || (i < j && isBeaten.test(all.get(j), all.get(i)));
      if (isKept)
        kept.add(all.get(i));
    }
    return kept;
  }

  /** Picks the best ones of the connections that a source has found, and puts them in the order that they leave in. */
  @NonNull
  static List<GtiRoute> pickBest(@NonNull List<GtiRoute> routes, int count, boolean arriveBy)
  {
    List<GtiRoute> best = withoutBeaten(routes, (a, b) -> isBeaten(a, a.mCost, b, b.mCost));
    Collections.sort(best, (a, b) -> compare(a, b, arriveBy));
    if (best.size() > count)
      best = new ArrayList<>(best.subList(0, count));
    Collections.sort(best, (a, b) -> Long.compare(sortKey(a.getStartMillis()), sortKey(b.getStartMillis())));
    return best;
  }

  private static long sortKey(long time)
  {
    return time == GtiLeg.UNKNOWN_TIME ? Long.MAX_VALUE : time;
  }

  /** True if one of the rides has been canceled. */
  public boolean isCancelled()
  {
    for (GtiLeg leg : mLegs)
    {
      if (leg.isRide() && leg.isCancelled())
        return true;
    }
    return false;
  }
}
