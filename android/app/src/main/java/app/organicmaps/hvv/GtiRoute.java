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

  @NonNull
  private final List<GtiLeg> mLegs;
  /** GTI's own figure for the travel time in minutes, or -1. */
  private final int mTimeMinutes;

  public GtiRoute(@NonNull List<GtiLeg> legs, int timeMinutes)
  {
    mLegs = Collections.unmodifiableList(new ArrayList<>(legs));
    mTimeMinutes = timeMinutes;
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
    return new GtiRoute(legs, mTimeMinutes);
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

  /** When the user is there, later by the cost of each change. The best connection has the earliest of these times. */
  long getWeighedEnd()
  {
    return weighedEnd(this, getChanges());
  }

  /** When the user sets off, earlier by the cost of each change. To be there by a time, the latest one is the best. */
  long getWeighedStart()
  {
    return weighedStart(this, getChanges());
  }

  /** A connection without times is the worst. */
  static long weighedEnd(@NonNull GtiRoute route, int changes)
  {
    final long end = route.getEndMillis();
    return end == GtiLeg.UNKNOWN_TIME ? Long.MAX_VALUE : end + changes * CHANGE_COST_MS;
  }

  static long weighedStart(@NonNull GtiRoute route, int changes)
  {
    final long start = route.getStartMillis();
    return start == GtiLeg.UNKNOWN_TIME ? Long.MIN_VALUE : start - changes * CHANGE_COST_MS;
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
   * saves enough time in total to be worth the changes that it has more.
   */
  static boolean isBeaten(long start, long end, int changes, long otherStart, long otherEnd, int otherChanges)
  {
    if (otherStart < start || otherEnd > end)
      return false;
    return otherStart - start + end - otherEnd >= (otherChanges - changes) * CHANGE_COST_MS;
  }

  /** The same for two connections. One that is canceled or has no times beats none and isn't beaten. */
  static boolean isBeaten(@NonNull GtiRoute route, int changes, @NonNull GtiRoute other, int otherChanges)
  {
    for (GtiRoute each : new GtiRoute[] {route, other})
    {
      if (each.isCancelled() || each.getStartMillis() == GtiLeg.UNKNOWN_TIME
          || each.getEndMillis() == GtiLeg.UNKNOWN_TIME)
        return false;
    }
    return isBeaten(route.getStartMillis(), route.getEndMillis(), changes, other.getStartMillis(), other.getEndMillis(),
                    otherChanges);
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
    List<GtiRoute> best = withoutBeaten(routes, (a, b) -> isBeaten(a, a.getChanges(), b, b.getChanges()));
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
