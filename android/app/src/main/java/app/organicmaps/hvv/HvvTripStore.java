package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import app.organicmaps.sdk.util.log.Logger;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Keeps the followed connection in a file. Following then goes on when the app is opened again after Android ended its
 * process or the app crashed.
 */
final class HvvTripStore
{
  private static final String TAG = HvvTripStore.class.getSimpleName();
  private static final String FILE_NAME = "hvv_followed_trip.json";
  private static final int VERSION = 1;
  /** Somebody whom nobody saw getting to a stop isn't taken to be there any more this long after. */
  private static final long MAX_UNSEEN_MS = 3 * 60 * 60_000;

  /** A followed connection as it was saved. */
  static final class Saved
  {
    /** The connection to the next place, or null while the user stays at a stop without one. */
    @Nullable
    final GtiRoute mRoute;
    @NonNull
    final HvvTour mTour;
    /** The user's stay at the stop where the connection begins, or null. */
    @Nullable
    final HvvStay mStay;
    /** The id of the source the connection came from. That source can ask about its rides again. */
    @NonNull
    final String mSourceId;
    /** Whether the connection is made up like the mock's. */
    final boolean mMadeUp;

    Saved(@Nullable GtiRoute route, @NonNull HvvTour tour, @Nullable HvvStay stay, @NonNull String sourceId,
          boolean madeUp)
    {
      mRoute = route;
      mTour = tour;
      mStay = stay;
      mSourceId = sourceId;
      mMadeUp = madeUp;
    }

    /**
     * What there is to follow when the app is opened again. A connection that is over by then has most likely brought
     * the user to where it leads. If that is a stop on the way, they may still be there.
     *
     * @return what to follow, or null if there is nothing left.
     */
    @Nullable
    Saved at(long now)
    {
      if (mRoute == null)
        return mStay == null || mStay.isOver(now) ? null : this;
      final long end = mRoute.getEndMillis();
      if (end == GtiLeg.UNKNOWN_TIME || now <= end + HvvTrip.GIVE_UP_MS)
        return this;
      HvvStay stay = null;
      HvvTour tour = mTour;
      if (mStay != null)
        stay = mStay.until(0);
      else if (tour.hasStops())
      {
        final HvvTour.Stop stop = tour.getStops().get(0);
        stay = new HvvStay(stop.mPlace, stop.mKind, 0, end);
        tour = tour.withoutStop(0);
      }
      return stay == null || now > end + MAX_UNSEEN_MS ? null : new Saved(null, tour, stay, mSourceId, mMadeUp);
    }
  }

  private HvvTripStore() {}

  static void save(@NonNull Context context, @NonNull Saved saved)
  {
    try
    {
      final byte[] bytes = toJson(saved).toString().getBytes(StandardCharsets.UTF_8);
      // Written aside first, so that a process ending halfway leaves the old file whole.
      final File file = file(context);
      final File temp = new File(file.getPath() + ".tmp");
      try (OutputStream out = new FileOutputStream(temp))
      {
        out.write(bytes);
      }
      if (!temp.renameTo(file))
        Logger.w(TAG, "Could not keep the followed connection");
    }
    catch (IOException | JSONException e)
    {
      Logger.e(TAG, "Could not keep the followed connection", e);
    }
  }

  @Nullable
  static Saved load(@NonNull Context context)
  {
    final File file = file(context);
    if (!file.exists())
      return null;
    try (InputStream in = new FileInputStream(file))
    {
      final byte[] bytes = new byte[(int) file.length()];
      int read = 0;
      while (read < bytes.length)
      {
        final int n = in.read(bytes, read, bytes.length - read);
        if (n < 0)
          break;
        read += n;
      }
      return fromJson(new JSONObject(new String(bytes, 0, read, StandardCharsets.UTF_8)));
    }
    catch (IOException | JSONException | RuntimeException e)
    {
      Logger.e(TAG, "Could not read the followed connection", e);
      delete(context);
      return null;
    }
  }

  static void delete(@NonNull Context context)
  {
    final File file = file(context);
    if (file.exists() && !file.delete())
      Logger.w(TAG, "Could not delete the followed connection");
  }

  @VisibleForTesting
  @NonNull
  static JSONObject toJson(@NonNull Saved saved) throws JSONException
  {
    final JSONObject json = new JSONObject();
    json.put("version", VERSION);
    if (saved.mRoute != null)
      json.put("route", saved.mRoute.toJson());
    json.put("tour", saved.mTour.toJson());
    if (saved.mStay != null)
      json.put("stay", saved.mStay.toJson());
    json.put("source", saved.mSourceId);
    json.put("madeUp", saved.mMadeUp);
    return json;
  }

  @VisibleForTesting
  @Nullable
  static Saved fromJson(@NonNull JSONObject json) throws JSONException
  {
    if (json.optInt("version") != VERSION)
      return null;
    final JSONObject route = json.optJSONObject("route");
    final JSONObject tour = json.optJSONObject("tour");
    final JSONObject stay = json.optJSONObject("stay");
    if (route == null && stay == null)
      throw new JSONException("Neither a connection nor a stay");
    // Before there were stops on the way, the file only had the destination.
    return new Saved(route == null ? null : GtiRoute.fromSaved(route),
                     tour != null ? HvvTour.fromJson(tour)
                                  : HvvTour.to(TransitSource.Destination.fromJson(json.getJSONObject("destination"))),
                     stay == null ? null : HvvStay.fromJson(stay), json.getString("source"),
                     json.optBoolean("madeUp", false));
  }

  @NonNull
  private static File file(@NonNull Context context)
  {
    return new File(context.getFilesDir(), FILE_NAME);
  }
}
