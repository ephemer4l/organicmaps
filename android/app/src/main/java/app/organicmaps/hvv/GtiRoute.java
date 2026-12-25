package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One connection that GTI's getRoute found, which GTI calls a schedule: its legs one after another. */
public final class GtiRoute
{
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
