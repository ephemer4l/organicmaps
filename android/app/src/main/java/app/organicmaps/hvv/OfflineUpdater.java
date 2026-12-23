package app.organicmaps.hvv;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.BuildConfig;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Downloads new timetables for planning without internet. A workflow in the app's repository packs each timetable that
 * HVV publishes and puts it into a release there, next to a small file that describes it. The app looks at that file
 * once a day and downloads a timetable that is newer than the ones it has. Where data costs money, it only looks when
 * its own timetables end within days.
 */
final class OfflineUpdater
{
  private static final String TAG = OfflineUpdater.class.getSimpleName();
  private static final String RELEASE_URL =
      "https://github.com/ephemer4l/organicmaps/releases/download/hvv-timetable/";
  private static final String FILE = "hvv_timetable_v" + OfflineTimetable.VERSION;
  private static final long CHECK_INTERVAL_MS = 24 * 60 * 60_000L;
  /** After a look that failed, or was cut short, the next one waits this long. */
  private static final long RETRY_INTERVAL_MS = 60 * 60_000L;
  /** Without a timetable for the day this far ahead, the app looks for one on mobile data too. */
  private static final long NEEDED_AHEAD_MS = 3 * 24 * 60 * 60_000L;
  private static final int CONNECT_TIMEOUT_MS = 15_000;
  private static final int READ_TIMEOUT_MS = 30_000;
  private static final int MAX_INFO_BYTES = 64 * 1024;
  private static final long MAX_UNPACKED_BYTES = 256L * 1024 * 1024;
  private static final String PREFS_NAME = "hvv_timetable";
  private static final String PREF_CHECKED_AT = "checked_at";
  private static final String PREF_TRIED_AT = "tried_at";

  private static boolean sRunning;

  private OfflineUpdater() {}

  /** Looks for a newer timetable in the background if the last look was long enough ago. */
  @MainThread
  static void checkIfDue(@NonNull Context context)
  {
    final SharedPreferences prefs =
        context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    final long now = System.currentTimeMillis();
    if (sRunning || isWithin(prefs.getLong(PREF_CHECKED_AT, 0), CHECK_INTERVAL_MS, now)
        || isWithin(prefs.getLong(PREF_TRIED_AT, 0), RETRY_INTERVAL_MS, now) || !HvvNetwork.isConnected())
      return;
    final OfflineStore store = OfflineStore.get(context);
    if (HvvNetwork.isMetered(context) && store.header(now) != null && store.header(now + NEEDED_AHEAD_MS) != null)
      return;

    sRunning = true;
    prefs.edit().putLong(PREF_TRIED_AT, now).apply();
    new Thread(() -> {
      boolean done = false;
      try
      {
        store.clean(now);
        if (update(store, RELEASE_URL))
          store.clean(now);
        done = true;
      }
      catch (IOException | RuntimeException | OutOfMemoryError e)
      {
        Logger.w(TAG, "Could not bring the offline timetable up to date: " + e);
      }
      final boolean checked = done;
      UiThread.run(() -> {
        sRunning = false;
        if (checked)
          prefs.edit().putLong(PREF_CHECKED_AT, now).apply();
      });
    }, "hvv-timetable").start();
  }

  /** Whether a moment lies less than some time ago. One in the future comes from a clock that was wrong. */
  private static boolean isWithin(long then, long millis, long now)
  {
    return then <= now && now - then < millis;
  }

  /**
   * Downloads the timetable that is out if it is newer than the ones on the phone.
   *
   * @return whether there is a new timetable on the phone now.
   */
  @VisibleForTesting
  @WorkerThread
  static boolean update(@NonNull OfflineStore store, @NonNull String baseUrl) throws IOException
  {
    final String feed;
    final long packedAt;
    final String sha256;
    try
    {
      final JSONObject info = new JSONObject(readInfo(baseUrl + FILE + ".json"));
      feed = info.getString("feed");
      packedAt = info.getLong("packed_at");
      sha256 = info.getString("sha256");
    }
    catch (JSONException e)
    {
      throw new IOException("The description of the timetable can't be read", e);
    }
    if (!isNews(store.headers(), feed, packedAt))
      return false;

    final File partial = store.partialFile();
    final long started = System.currentTimeMillis();
    final String found = download(baseUrl + FILE + ".bin.gz", partial);
    if (!found.equalsIgnoreCase(sha256))
      throw new IOException("The timetable came with another content than announced");
    store.install(partial);
    Logger.i(TAG, "Downloaded a new timetable in " + (System.currentTimeMillis() - started) + " ms");
    return true;
  }

  /** Whether a timetable is packed later than all others and comes from another feed than each of them. */
  private static boolean isNews(@NonNull List<OfflineTimetable.Header> headers, @NonNull String feed, long packedAt)
  {
    for (OfflineTimetable.Header header : headers)
    {
      if (header.mPackedAtMillis >= packedAt || header.mUrl.equals(feed))
        return false;
    }
    return true;
  }

  @WorkerThread
  @NonNull
  private static String readInfo(@NonNull String url) throws IOException
  {
    final HttpURLConnection connection = open(url);
    try (InputStream in = connection.getInputStream())
    {
      final ByteArrayOutputStream out = new ByteArrayOutputStream();
      copy(in, out, MAX_INFO_BYTES);
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
    finally
    {
      connection.disconnect();
    }
  }

  /**
   * Downloads a compressed file and writes it unpacked.
   *
   * @return the SHA-256 of the compressed file in hexadecimal.
   */
  @WorkerThread
  @NonNull
  private static String download(@NonNull String url, @NonNull File file) throws IOException
  {
    final MessageDigest digest;
    try
    {
      digest = MessageDigest.getInstance("SHA-256");
    }
    catch (NoSuchAlgorithmException e)
    {
      throw new IOException(e);
    }
    final HttpURLConnection connection = open(url);
    try (InputStream raw = new DigestInputStream(connection.getInputStream(), digest);
         OutputStream out = new FileOutputStream(file))
    {
      copy(new GZIPInputStream(raw, 1 << 16), out, MAX_UNPACKED_BYTES);
      // The hash takes in every byte of the file, also any that come after the packed data.
      copy(raw, new ByteArrayOutputStream(), MAX_INFO_BYTES);
    }
    finally
    {
      connection.disconnect();
    }
    final StringBuilder hex = new StringBuilder();
    for (byte b : digest.digest())
      hex.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
    return hex.toString();
  }

  @WorkerThread
  @NonNull
  private static HttpURLConnection open(@NonNull String url) throws IOException
  {
    final HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
    connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
    connection.setReadTimeout(READ_TIMEOUT_MS);
    connection.setUseCaches(false);
    connection.setRequestProperty("User-Agent", "OrganicMaps-HVV/" + BuildConfig.VERSION_NAME);
    // The timetable is compressed already, and the hash is that of the file as it is.
    connection.setRequestProperty("Accept-Encoding", "identity");
    final int status = connection.getResponseCode();
    if (status != HttpURLConnection.HTTP_OK)
    {
      connection.disconnect();
      throw new IOException("HTTP " + status + " for " + url);
    }
    return connection;
  }

  private static void copy(@NonNull InputStream in, @NonNull OutputStream out, long maxBytes) throws IOException
  {
    final byte[] buffer = new byte[1 << 16];
    long total = 0;
    for (int n = in.read(buffer); n >= 0; n = in.read(buffer))
    {
      total += n;
      if (total > maxBytes)
        throw new IOException("More data than expected");
      out.write(buffer, 0, n);
    }
  }
}
