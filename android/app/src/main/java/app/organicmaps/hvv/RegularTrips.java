package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The trips that the user makes every week, and what is known about the next time of each. They stay on the phone. */
final class RegularTrips
{
  private static final String TAG = RegularTrips.class.getSimpleName();
  private static final String PREFS_NAME = "regular_trips";
  private static final String PREF_TRIPS = "trips";
  /** These two are followed by the id of the trip. */
  private static final String PREF_RUN = "run_";
  private static final String PREF_TOLD = "told_";

  /** Runs on the main thread when a trip has changed, or null. Only the open sheet listens. */
  @Nullable
  private static Runnable sListener;

  private RegularTrips() {}

  @MainThread
  static void setListener(@Nullable Runnable listener)
  {
    sListener = listener;
  }

  @NonNull
  static synchronized List<RegularTrip> get(@NonNull Context context)
  {
    final List<RegularTrip> trips = new ArrayList<>();
    final String json = prefs(context).getString(PREF_TRIPS, null);
    if (json == null)
      return trips;
    try
    {
      final JSONArray array = new JSONArray(json);
      for (int i = 0; i < array.length(); i++)
      {
        final RegularTrip trip = RegularTrip.fromJson(array.optJSONObject(i));
        if (trip != null)
          trips.add(trip);
      }
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not read the regular trips", e);
    }
    return trips;
  }

  @Nullable
  static RegularTrip byId(@NonNull Context context, @Nullable String id)
  {
    for (RegularTrip trip : get(context))
    {
      if (trip.mId.equals(id))
        return trip;
    }
    return null;
  }

  /** Where a trip begins, or null if that place is gone. */
  @Nullable
  static MyPlace getFrom(@NonNull Context context, @NonNull RegularTrip trip)
  {
    return trip.mOnce != null ? trip.mOnce.mFrom : MyPlaces.byId(context, trip.mFromId);
  }

  /** Where a trip leads, or null if that place is gone. */
  @Nullable
  static MyPlace getTo(@NonNull Context context, @NonNull RegularTrip trip)
  {
    return trip.mOnce != null ? trip.mOnce.mTo : MyPlaces.byId(context, trip.mToId);
  }

  /** Adds a trip, or replaces the one with the same id, and looks at its next time right away. */
  static void put(@NonNull Context context, @NonNull RegularTrip trip)
  {
    final List<RegularTrip> trips = get(context);
    int index = 0;
    while (index < trips.size() && !trips.get(index).mId.equals(trip.mId))
      index++;
    if (index < trips.size())
      trips.set(index, trip);
    else
      trips.add(trip);
    // What was known may not hold for the trip as it is now.
    store(context, trips, trip.mId);
    RegularTripAlerts.cancel(context, trip.mId);
    if (trip.mIsOn)
      RegularTripWork.look(context, trip.mId);
    else
      RegularTripReceiver.cancel(context, trip.mId);
  }

  static void remove(@NonNull Context context, @NonNull String id)
  {
    forget(context, id);
    prefs(context).edit().remove(PREF_TOLD + id).apply();
    RegularTripAlerts.cancel(context, id);
  }

  /** Removes a trip that is over. Its notification goes away by itself. */
  static void forget(@NonNull Context context, @NonNull String id)
  {
    final List<RegularTrip> trips = new ArrayList<>();
    for (RegularTrip trip : get(context))
    {
      if (!trip.mId.equals(id))
        trips.add(trip);
    }
    store(context, trips, id);
    RegularTripReceiver.cancel(context, id);
  }

  /** Looks again at the trips from or to a place that has moved. Without the place, they go too. */
  static void onPlaceChanged(@NonNull Context context, @NonNull String placeId)
  {
    final boolean isGone = MyPlaces.byId(context, placeId) == null;
    for (RegularTrip trip : get(context))
    {
      if (!trip.mFromId.equals(placeId) && !trip.mToId.equals(placeId))
        continue;
      if (isGone)
        remove(context, trip.mId);
      else
        put(context, trip);
    }
  }

  private static synchronized void store(@NonNull Context context, @NonNull List<RegularTrip> trips,
                                         @NonNull String changedId)
  {
    final JSONArray array = new JSONArray();
    try
    {
      for (RegularTrip trip : trips)
        array.put(trip.toJson());
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not store the regular trips", e);
      return;
    }
    prefs(context).edit().putString(PREF_TRIPS, array.toString()).remove(PREF_RUN + changedId).apply();
    notifyListener();
  }

  /** What is known about a trip. It may be about a time that is over by now. */
  @NonNull
  static synchronized RegularTripRun getRun(@NonNull Context context, @NonNull String id)
  {
    final String json = prefs(context).getString(PREF_RUN + id, null);
    try
    {
      return json == null ? RegularTripRun.begin() : RegularTripRun.fromJson(new JSONObject(json));
    }
    catch (JSONException | RuntimeException e)
    {
      Logger.e(TAG, "Could not read what is known about a trip", e);
      return RegularTripRun.begin();
    }
  }

  /** Keeps what is known, unless the trip has been changed or removed in the meantime. */
  static synchronized boolean putRun(@NonNull Context context, @NonNull RegularTrip trip, @NonNull RegularTripRun run)
  {
    try
    {
      final RegularTrip current = byId(context, trip.mId);
      if (current == null || !current.toJson().toString().equals(trip.toJson().toString()))
        return false;
      prefs(context).edit().putString(PREF_RUN + trip.mId, run.toJson().toString()).apply();
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not store what is known about a trip", e);
    }
    notifyListener();
    return true;
  }

  /** Keeps the connection that the user has been told about, since they can still follow it once the trip is over. */
  static synchronized void putTold(@NonNull Context context, @NonNull String id, @NonNull HvvTripStore.Saved told)
  {
    try
    {
      prefs(context).edit().putString(PREF_TOLD + id, HvvTripStore.toJson(told).toString()).apply();
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not store the connection of a trip", e);
    }
  }

  /** The connection that the notification of a trip tells about, or null. */
  @Nullable
  static synchronized HvvTripStore.Saved getTold(@NonNull Context context, @NonNull String id)
  {
    final String json = prefs(context).getString(PREF_TOLD + id, null);
    try
    {
      return json == null ? null : HvvTripStore.fromJson(new JSONObject(json));
    }
    catch (JSONException | RuntimeException e)
    {
      Logger.e(TAG, "Could not read the connection of a trip", e);
      return null;
    }
  }

  private static void notifyListener()
  {
    UiThread.run(() -> {
      if (sListener != null)
        sListener.run();
    });
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
