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

  /** A followed connection as it was saved. */
  static final class Saved
  {
    @NonNull
    final GtiRoute mRoute;
    @NonNull
    final TransitSource.Destination mDestination;
    /** The id of the source the connection came from. That source can ask about its rides again. */
    @NonNull
    final String mSourceId;
    /** Whether the connection is made up like the mock's. */
    final boolean mMadeUp;

    Saved(@NonNull GtiRoute route, @NonNull TransitSource.Destination destination, @NonNull String sourceId,
          boolean madeUp)
    {
      mRoute = route;
      mDestination = destination;
      mSourceId = sourceId;
      mMadeUp = madeUp;
    }
  }

  private HvvTripStore() {}

  static void save(@NonNull Context context, @NonNull GtiRoute route, @NonNull TransitSource.Destination destination,
                   @NonNull String sourceId, boolean madeUp)
  {
    try
    {
      final byte[] bytes =
          toJson(route, destination, sourceId, madeUp).toString().getBytes(StandardCharsets.UTF_8);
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
  static JSONObject toJson(@NonNull GtiRoute route, @NonNull TransitSource.Destination destination,
                           @NonNull String sourceId, boolean madeUp) throws JSONException
  {
    final JSONObject dest = new JSONObject();
    dest.put("key", destination.mKey);
    dest.put("lat", destination.mLat);
    dest.put("lon", destination.mLon);
    dest.put("name", destination.mName);
    dest.put("isStop", destination.mIsStop);
    final JSONObject json = new JSONObject();
    json.put("version", VERSION);
    json.put("route", route.toJson());
    json.put("destination", dest);
    json.put("source", sourceId);
    json.put("madeUp", madeUp);
    return json;
  }

  @VisibleForTesting
  @Nullable
  static Saved fromJson(@NonNull JSONObject json) throws JSONException
  {
    if (json.optInt("version") != VERSION)
      return null;
    final JSONObject dest = json.getJSONObject("destination");
    return new Saved(GtiRoute.fromSaved(json.getJSONObject("route")),
                     new TransitSource.Destination(dest.getString("key"), dest.getDouble("lat"),
                                                   dest.getDouble("lon"), dest.getString("name"),
                                                   dest.optBoolean("isStop", false)),
                     json.getString("source"), json.optBoolean("madeUp", false));
  }

  @NonNull
  private static File file(@NonNull Context context)
  {
    return new File(context.getFilesDir(), FILE_NAME);
  }
}
