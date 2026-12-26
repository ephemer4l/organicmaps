package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;
import app.organicmaps.BuildConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Asks the server where Hamburg publishes what its traffic lights show. Every change comes there about two seconds
 * later.
 */
@WorkerThread
final class LightSource
{
  /** What a light has shown lately. */
  static final class History
  {
    @NonNull
    private final long[] mTimes;
    @NonNull
    private final int[] mStates;
    @NonNull
    private final long[] mCycles;

    History(@NonNull long[] times, @NonNull int[] states, @NonNull long[] cycles)
    {
      mTimes = times;
      mStates = states;
      mCycles = cycles;
    }

    @NonNull
    LightForecast toForecast()
    {
      return new LightForecast(mTimes, mStates, mCycles);
    }

    /** The same with what came after it. */
    @NonNull
    History with(@NonNull History later)
    {
      final int times = countBefore(mTimes, later.mTimes);
      final int cycles = countBefore(mCycles, later.mCycles);
      final int[] states = Arrays.copyOf(mStates, times + later.mStates.length);
      System.arraycopy(later.mStates, 0, states, times, later.mStates.length);
      return new History(join(mTimes, times, later.mTimes), states, join(mCycles, cycles, later.mCycles));
    }

    private static int countBefore(@NonNull long[] times, @NonNull long[] later)
    {
      int count = times.length;
      while (later.length > 0 && count > 0 && times[count - 1] >= later[0])
        count--;
      return count;
    }

    @NonNull
    private static long[] join(@NonNull long[] times, int count, @NonNull long[] later)
    {
      final long[] result = Arrays.copyOf(times, count + later.length);
      System.arraycopy(later, 0, result, count, later.length);
      return result;
    }
  }

  private static final String SERVER = "https://tld.iot.hamburg.de/v1.1/";
  /** The lanes that bicycles ride on, in the words of the city. */
  private static final String[] LANES = {"Radfahrer", "KFZ/Radfahrer", "KFZ/Bus/Radfahrer"};
  private static final int PAGE_SIZE = 200;
  private static final int MAX_PAGES = 200;
  /** An hour or two of most lights. */
  private static final int CHANGES = 240;
  private static final int CYCLES = 60;
  /** What can have come since the last look at a light. */
  private static final int NEW_CHANGES = 8;
  private static final int NEW_CYCLES = 2;
  private static final int CONNECT_TIMEOUT_MS = 8_000;
  private static final int READ_TIMEOUT_MS = 20_000;
  private static final long MAX_ANSWER_BYTES = 20 * 1024 * 1024;

  /** The server's clock is between this much and that much ahead of the phone's, or nothing is known yet. */
  private static long sMinAhead = Long.MIN_VALUE;
  private static long sMaxAhead = Long.MAX_VALUE;

  private LightSource() {}

  /** Downloads the list of all lights that bicycles go by. */
  @NonNull
  static LightList loadAll() throws IOException, JSONException
  {
    final List<LightList.Light> lights = new ArrayList<>();
    for (String lane : LANES)
    {
      String url = SERVER + "Things?$top=" + PAGE_SIZE + "&$select=id&$filter=properties/laneType eq '" + lane
                 + "'&$expand=Locations($select=location),Datastreams($select=id,properties)";
      for (int page = 0; url != null && url.startsWith(SERVER) && page < MAX_PAGES; page++)
        url = LightList.addPage(new JSONObject(get(url)), lights);
    }
    if (lights.isEmpty())
      throw new IOException("There are no traffic lights in the answer");
    return new LightList(lights);
  }

  /** What a light has shown in the last hour or two. */
  @NonNull
  static History load(@NonNull LightList.Light light) throws IOException, JSONException
  {
    return load(light, CHANGES, CYCLES);
  }

  /** What a light has shown since the last look at it. */
  @NonNull
  static History loadNew(@NonNull LightList.Light light) throws IOException, JSONException
  {
    return load(light, NEW_CHANGES, NEW_CYCLES);
  }

  @NonNull
  private static History load(@NonNull LightList.Light light, int changes, int cycles) throws IOException, JSONException
  {
    final JSONArray shown = getLast(light.mChanges, changes);
    final long[] times = readTimes(shown);
    final int[] states = new int[times.length];
    for (int i = 0; i < states.length; i++)
      states[i] = shown.getJSONObject(shown.length() - 1 - i).getInt("result");
    return new History(times, states, light.mCycles == 0 ? new long[0] : readTimes(getLast(light.mCycles, cycles)));
  }

  /** The last observations of a stream, from the newest one on. */
  @NonNull
  private static JSONArray getLast(int stream, int count) throws IOException, JSONException
  {
    return new JSONObject(get(SERVER + "Datastreams(" + stream
                              + ")/Observations?$select=phenomenonTime,result&$orderby="
                              + "phenomenonTime desc&$top=" + count))
        .getJSONArray("value");
  }

  /** When the observations were made, from the oldest one on. */
  @NonNull
  static long[] readTimes(@NonNull JSONArray observations) throws JSONException
  {
    final long[] times = new long[observations.length()];
    for (int i = 0; i < times.length; i++)
    {
      final String time = observations.getJSONObject(times.length - 1 - i).getString("phenomenonTime");
      try
      {
        times[i] = Instant.parse(time).toEpochMilli();
      }
      catch (DateTimeException e)
      {
        throw new JSONException("Not a time: " + time);
      }
    }
    return times;
  }

  /** What time it is on the server's clock. The phone's can be some seconds off. */
  static synchronized long now()
  {
    final long now = System.currentTimeMillis();
    return sMinAhead == Long.MIN_VALUE ? now : now + (sMinAhead + sMaxAhead) / 2;
  }

  /**
   * Compares the clocks. The server names a whole second, so each answer only narrows the difference down.
   *
   * @param date the server's time at some moment between the two others.
   */
  static synchronized void compareClocks(long sent, long received, long date)
  {
    final long min = date - received;
    final long max = date + 1_000 - sent;
    final boolean fits = sMinAhead != Long.MIN_VALUE && min <= sMaxAhead && max >= sMinAhead;
    sMinAhead = fits ? Math.max(sMinAhead, min) : min;
    sMaxAhead = fits ? Math.min(sMaxAhead, max) : max;
  }

  @NonNull
  private static String get(@NonNull String url) throws IOException
  {
    final HttpURLConnection connection =
        (HttpURLConnection) URI.create(url.replace(" ", "%20")).toURL().openConnection();
    connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
    connection.setReadTimeout(READ_TIMEOUT_MS);
    connection.setUseCaches(false);
    connection.setRequestProperty(
        "User-Agent", "OrganicMaps-HVV/" + BuildConfig.VERSION_NAME + " (https://github.com/ephemer4l/organicmaps)");
    final long sent = System.currentTimeMillis();
    final int status = connection.getResponseCode();
    if (status != HttpURLConnection.HTTP_OK)
    {
      connection.disconnect();
      throw new IOException("HTTP " + status + " for " + url);
    }
    final long date = connection.getHeaderFieldDate("Date", 0);
    if (date != 0)
      compareClocks(sent, System.currentTimeMillis(), date);
    // The connection stays open for the next question, as long as all of the answer is read.
    try (InputStream in = connection.getInputStream())
    {
      final ByteArrayOutputStream out = new ByteArrayOutputStream();
      HvvDownload.copy(in, out, MAX_ANSWER_BYTES);
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
  }
}
