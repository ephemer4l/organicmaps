package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;

/**
 * HVV's timetable for planning without internet. The build packs it from HVV's monthly GTFS feed with
 * .github/hvv/pack_timetable.py and puts it into the app's assets. A build without it plans offline with the app's
 * own routing alone.
 *
 * <p>Times count in seconds from the start of a service day. GTFS puts that twelve hours before the day's noon, and
 * the hour that daylight saving time adds or takes away falls in between. Trips after midnight belong to the day
 * before and have times past 24:00.
 *
 * <p>The file is big-endian, and each array comes whole after its length:
 *
 * <pre>
 * "HVVT", version, first day of the feed (days since 1970), number of days, packing time (ms), title, url, page
 * strings:    count, byte offsets[count + 1], byte length, UTF-8 bytes
 * stops:      count, latitude[], longitude[] (millionths of a degree), name[], platform[], station[]
 * stations:   count, name[], latitude[], longitude[]
 * lines:      count, short name[], long name[], GTFS route type[], colour[] (RGB or -1)
 * services:   count, bytes per service, one bit per day of the feed for each service
 * patterns:   count, line[], first stop[count + 1], number of stops, stops[], flags[] (bytes), first trip[count + 1]
 * profiles:   count, first offset[], number of offsets, arrival offsets[], departure offsets[] (16 bits)
 * trips:      count, start[], profile[], service[], headsign[]
 * footpaths:  first footpath[stops + 1], count, target stop[], seconds[] (16 bits)
 * "TVVH"
 * </pre>
 *
 * Strings are given by their index, or -1 for none. A pattern is a line's run along one list of stops. Its trips are
 * sorted by their start, and none of them overtakes another. A trip's times are its start plus the offsets of its
 * profile.
 */
final class OfflineTimetable
{
  private static final String TAG = OfflineTimetable.class.getSimpleName();
  static final String ASSET = "hvv_timetable.bin";
  private static final int VERSION = 1;
  static final ZoneId HAMBURG = ZoneId.of("Europe/Berlin");
  static final int NO_PICKUP = 1;
  static final int NO_DROP_OFF = 2;
  private static final int HALF_DAY_S = 12 * 60 * 60;

  /** The start of the file: the days the timetable covers and where it comes from. */
  static final class Header
  {
    /** The first day with trips, counted in days since 1970. */
    final int mFirstDay;
    final int mDayCount;
    final long mPackedAtMillis;
    @NonNull
    final String mTitle;
    @NonNull
    final String mUrl;
    /** The page of the dataset, or "" if the feed came from elsewhere. */
    @NonNull
    final String mPage;

    Header(int firstDay, int dayCount, long packedAtMillis, @NonNull String title, @NonNull String url,
           @NonNull String page)
    {
      mFirstDay = firstDay;
      mDayCount = dayCount;
      mPackedAtMillis = packedAtMillis;
      mTitle = title;
      mUrl = url;
      mPage = page;
    }

    /** Whether the timetable has trips on the day of a moment. */
    boolean covers(long millis)
    {
      final int day = dayOf(millis);
      return day >= mFirstDay && day < mFirstDay + mDayCount;
    }
  }

  // The header is read on its own. A check on the main thread then never waits for the whole file to load.
  private static final Object sHeaderLock = new Object();
  private static final Object sLoadLock = new Object();
  private static boolean sHeaderRead;
  @Nullable
  private static Header sHeader;
  @Nullable
  private static OfflineTimetable sLoaded;

  @NonNull
  final Header mHeader;
  private final int mFirstDay;
  private final int mDayCount;

  @NonNull
  private final String[] mStrings;
  final int[] mStopLat;
  final int[] mStopLon;
  final int[] mStopName;
  final int[] mStopPlatform;
  final int[] mStopStation;
  final int[] mStationName;
  final int[] mStationLat;
  final int[] mStationLon;
  final int[] mRouteShort;
  final int[] mRouteLong;
  final int[] mRouteType;
  final int[] mRouteColor;
  private final int mBytesPerService;
  private final byte[] mServiceBits;
  final int[] mPatternRoute;
  final int[] mPatternStopStart;
  final int[] mPatternStops;
  final byte[] mPatternFlags;
  final int[] mPatternTripStart;
  private final int[] mProfileStart;
  private final short[] mArrOffsets;
  private final short[] mDepOffsets;
  private final int[] mTripStart;
  final int[] mTripProfile;
  final int[] mTripService;
  final int[] mTripHeadsign;
  final int[] mFootStart;
  final int[] mFootTo;
  private final short[] mFootSecs;

  // Built after reading: the patterns through each stop with the stop's position in them, the footpaths into each
  // stop, and the stops of each station.
  final int[] mStopPatternStart;
  final int[] mStopPatterns;
  final int[] mStopPatternPos;
  final int[] mFootInStart;
  final int[] mFootInFrom;
  private final short[] mFootInSecs;
  final int[] mStationStopStart;
  final int[] mStationStops;

  @Nullable
  private DayView mDayView;

  /**
   * The start of the timetable that this build carries. It is read once.
   *
   * @return the header, or null if the build has no timetable or it can't be read.
   */
  @Nullable
  static Header header(@NonNull Context context)
  {
    synchronized (sHeaderLock)
    {
      if (!sHeaderRead)
      {
        sHeaderRead = true;
        try (InputStream in = context.getAssets().open(ASSET))
        {
          sHeader = readHeader(new DataInputStream(new BufferedInputStream(in, 4096)));
        }
        catch (IOException | RuntimeException e)
        {
          // A build made without the feed has no file.
          sHeader = null;
        }
      }
      return sHeader;
    }
  }

  /** Whether this build carries a timetable. */
  static boolean isAvailable(@NonNull Context context)
  {
    return header(context) != null;
  }

  /**
   * The timetable, read from the assets the first time it is needed.
   *
   * @return the timetable, or null if this build has none or it can't be read.
   */
  @WorkerThread
  @Nullable
  static OfflineTimetable get(@NonNull Context context)
  {
    synchronized (sLoadLock)
    {
      if (sLoaded == null && header(context) != null)
      {
        final long started = System.currentTimeMillis();
        try (InputStream in = context.getAssets().open(ASSET))
        {
          sLoaded = read(in);
          Logger.i(TAG, "Read the offline timetable in " + (System.currentTimeMillis() - started) + " ms");
        }
        catch (IOException | RuntimeException e)
        {
          Logger.e(TAG, "Could not read the offline timetable", e);
          synchronized (sHeaderLock)
          {
            sHeader = null;
          }
        }
      }
      return sLoaded;
    }
  }

  @VisibleForTesting
  @NonNull
  static OfflineTimetable read(@NonNull InputStream input) throws IOException
  {
    return new OfflineTimetable(new DataInputStream(new BufferedInputStream(input, 1 << 16)));
  }

  @NonNull
  private static Header readHeader(@NonNull DataInputStream in) throws IOException
  {
    final byte[] magic = new byte[4];
    in.readFully(magic);
    if (!"HVVT".equals(new String(magic, StandardCharsets.US_ASCII)))
      throw new IOException("Not an offline timetable");
    final int version = in.readInt();
    if (version != VERSION)
      throw new IOException("Offline timetable version " + version + " is not " + VERSION);
    final int firstDay = in.readInt();
    final int dayCount = in.readInt();
    final long packedAt = in.readLong();
    final String title = readText(in);
    final String url = readText(in);
    final String page = readText(in);
    return new Header(firstDay, dayCount, packedAt, title, url, page);
  }

  private OfflineTimetable(@NonNull DataInputStream in) throws IOException
  {
    mHeader = readHeader(in);
    mFirstDay = mHeader.mFirstDay;
    mDayCount = mHeader.mDayCount;

    final int stringCount = in.readInt();
    final int[] offsets = readInts(in, stringCount + 1);
    final byte[] blob = new byte[in.readInt()];
    in.readFully(blob);
    mStrings = new String[stringCount];
    for (int i = 0; i < stringCount; i++)
      mStrings[i] = new String(blob, offsets[i], offsets[i + 1] - offsets[i], StandardCharsets.UTF_8);

    final int stops = in.readInt();
    mStopLat = readInts(in, stops);
    mStopLon = readInts(in, stops);
    mStopName = readInts(in, stops);
    mStopPlatform = readInts(in, stops);
    mStopStation = readInts(in, stops);

    final int stations = in.readInt();
    mStationName = readInts(in, stations);
    mStationLat = readInts(in, stations);
    mStationLon = readInts(in, stations);

    final int routes = in.readInt();
    mRouteShort = readInts(in, routes);
    mRouteLong = readInts(in, routes);
    mRouteType = readInts(in, routes);
    mRouteColor = readInts(in, routes);

    final int services = in.readInt();
    mBytesPerService = in.readInt();
    mServiceBits = new byte[services * mBytesPerService];
    in.readFully(mServiceBits);

    final int patterns = in.readInt();
    mPatternRoute = readInts(in, patterns);
    mPatternStopStart = readInts(in, patterns + 1);
    final int patternStops = in.readInt();
    mPatternStops = readInts(in, patternStops);
    mPatternFlags = new byte[patternStops];
    in.readFully(mPatternFlags);
    mPatternTripStart = readInts(in, patterns + 1);

    final int profiles = in.readInt();
    mProfileStart = readInts(in, profiles);
    final int offsetCount = in.readInt();
    mArrOffsets = readShorts(in, offsetCount);
    mDepOffsets = readShorts(in, offsetCount);

    final int trips = in.readInt();
    mTripStart = readInts(in, trips);
    mTripProfile = readInts(in, trips);
    mTripService = readInts(in, trips);
    mTripHeadsign = readInts(in, trips);

    mFootStart = readInts(in, stops + 1);
    final int footpaths = in.readInt();
    mFootTo = readInts(in, footpaths);
    mFootSecs = readShorts(in, footpaths);

    final byte[] end = new byte[4];
    in.readFully(end);
    if (!"TVVH".equals(new String(end, StandardCharsets.US_ASCII)))
      throw new IOException("The offline timetable is cut off");

    // The patterns through each stop.
    mStopPatternStart = new int[stops + 1];
    for (int s : mPatternStops)
      mStopPatternStart[s + 1]++;
    for (int s = 0; s < stops; s++)
      mStopPatternStart[s + 1] += mStopPatternStart[s];
    mStopPatterns = new int[patternStops];
    mStopPatternPos = new int[patternStops];
    final int[] fill = Arrays.copyOf(mStopPatternStart, stops);
    for (int p = 0; p < patterns; p++)
    {
      for (int i = mPatternStopStart[p]; i < mPatternStopStart[p + 1]; i++)
      {
        final int at = fill[mPatternStops[i]]++;
        mStopPatterns[at] = p;
        mStopPatternPos[at] = i - mPatternStopStart[p];
      }
    }

    // The footpaths into each stop, for planning backwards from the destination.
    mFootInStart = new int[stops + 1];
    for (int to : mFootTo)
      mFootInStart[to + 1]++;
    for (int s = 0; s < stops; s++)
      mFootInStart[s + 1] += mFootInStart[s];
    mFootInFrom = new int[footpaths];
    mFootInSecs = new short[footpaths];
    final int[] fillIn = Arrays.copyOf(mFootInStart, stops);
    for (int s = 0; s < stops; s++)
    {
      for (int f = mFootStart[s]; f < mFootStart[s + 1]; f++)
      {
        final int at = fillIn[mFootTo[f]]++;
        mFootInFrom[at] = s;
        mFootInSecs[at] = mFootSecs[f];
      }
    }

    // The stops of each station, for the departure boards.
    mStationStopStart = new int[stations + 1];
    for (int station : mStopStation)
      mStationStopStart[station + 1]++;
    for (int t = 0; t < stations; t++)
      mStationStopStart[t + 1] += mStationStopStart[t];
    mStationStops = new int[stops];
    final int[] fillStation = Arrays.copyOf(mStationStopStart, stations);
    for (int s = 0; s < stops; s++)
      mStationStops[fillStation[mStopStation[s]]++] = s;
  }

  @NonNull
  private static String readText(@NonNull DataInputStream in) throws IOException
  {
    final byte[] bytes = new byte[in.readInt()];
    in.readFully(bytes);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  @NonNull
  private static int[] readInts(@NonNull DataInputStream in, int count) throws IOException
  {
    final byte[] bytes = new byte[count * 4];
    in.readFully(bytes);
    final int[] values = new int[count];
    ByteBuffer.wrap(bytes).asIntBuffer().get(values);
    return values;
  }

  @NonNull
  private static short[] readShorts(@NonNull DataInputStream in, int count) throws IOException
  {
    final byte[] bytes = new byte[count * 2];
    in.readFully(bytes);
    final short[] values = new short[count];
    ByteBuffer.wrap(bytes).asShortBuffer().get(values);
    return values;
  }

  @Nullable
  String string(int index)
  {
    return index < 0 ? null : mStrings[index];
  }

  int stopCount()
  {
    return mStopLat.length;
  }

  double stopLat(int stop)
  {
    return mStopLat[stop] / 1e6;
  }

  double stopLon(int stop)
  {
    return mStopLon[stop] / 1e6;
  }

  int stationCount()
  {
    return mStationName.length;
  }

  double stationLat(int station)
  {
    return mStationLat[station] / 1e6;
  }

  double stationLon(int station)
  {
    return mStationLon[station] / 1e6;
  }

  int patternCount()
  {
    return mPatternRoute.length;
  }

  int patternLength(int pattern)
  {
    return mPatternStopStart[pattern + 1] - mPatternStopStart[pattern];
  }

  int patternStop(int pattern, int position)
  {
    return mPatternStops[mPatternStopStart[pattern] + position];
  }

  int patternFlags(int pattern, int position)
  {
    return mPatternFlags[mPatternStopStart[pattern] + position];
  }

  int footSeconds(int footpath)
  {
    return mFootSecs[footpath] & 0xFFFF;
  }

  int footInSeconds(int footpath)
  {
    return mFootInSecs[footpath] & 0xFFFF;
  }

  /** Whether a service runs on a day, counted in days since 1970. */
  boolean runsOn(int service, int day)
  {
    final int d = day - mFirstDay;
    if (d < 0 || d >= mDayCount)
      return false;
    return (mServiceBits[service * mBytesPerService + (d >> 3)] >> (d & 7) & 1) != 0;
  }

  /** The day of a moment in Hamburg, in days since 1970. */
  static int dayOf(long millis)
  {
    return (int) Instant.ofEpochMilli(millis).atZone(HAMBURG).toLocalDate().toEpochDay();
  }

  /** Where the times of a service day count from: twelve hours before its noon, in seconds since 1970. */
  static long dayOrigin(int day)
  {
    return LocalDate.ofEpochDay(day).atTime(12, 0).atZone(HAMBURG).toEpochSecond() - HALF_DAY_S;
  }

  /** Whether the timetable has trips on the day of a moment. */
  boolean covers(long millis)
  {
    return mHeader.covers(millis);
  }

  /**
   * The trips that run around a day, sorted pattern by pattern. The trips of the day before run on past midnight,
   * and a search late in the evening needs those of the day after. So a view takes in all three days, and its times
   * count in seconds from the start of the day before.
   */
  static final class DayView
  {
    final int mDay;
    /** Where the times count from, in seconds since 1970. */
    final long mBase;
    final int[] mPatternStart;
    final int[] mStart;
    final int[] mTrip;

    DayView(int day, long base, int[] patternStart, int[] start, int[] trip)
    {
      mDay = day;
      mBase = base;
      mPatternStart = patternStart;
      mStart = start;
      mTrip = trip;
    }
  }

  /** The trips around a day. The view asked for last is kept. */
  @NonNull
  synchronized DayView dayView(int day)
  {
    if (mDayView != null && mDayView.mDay == day)
      return mDayView;
    final long base = dayOrigin(day - 1);
    final int[] shift = {0, (int) (dayOrigin(day) - base), (int) (dayOrigin(day + 1) - base)};
    final int patterns = patternCount();
    final int[] patternStart = new int[patterns + 1];
    int total = 0;
    long[] sorted = new long[1024];
    int[] start = new int[1 << 16];
    int[] trip = new int[1 << 16];
    for (int p = 0; p < patterns; p++)
    {
      int n = 0;
      for (int t = mPatternTripStart[p]; t < mPatternTripStart[p + 1]; t++)
      {
        for (int k = 0; k < 3; k++)
        {
          if (!runsOn(mTripService[t], day - 1 + k))
            continue;
          if (n == sorted.length)
            sorted = Arrays.copyOf(sorted, n * 2);
          sorted[n++] = ((long) (mTripStart[t] + shift[k]) << 32) | t;
        }
      }
      Arrays.sort(sorted, 0, n);
      if (total + n > start.length)
      {
        final int size = Math.max(start.length * 2, total + n);
        start = Arrays.copyOf(start, size);
        trip = Arrays.copyOf(trip, size);
      }
      for (int i = 0; i < n; i++)
      {
        start[total + i] = (int) (sorted[i] >>> 32);
        trip[total + i] = (int) sorted[i];
      }
      total += n;
      patternStart[p + 1] = total;
    }
    mDayView = new DayView(day, base, patternStart, Arrays.copyOf(start, total), Arrays.copyOf(trip, total));
    return mDayView;
  }

  /** When a trip of a day view leaves a stop of its pattern, in seconds from the view's base. */
  int departure(@NonNull DayView view, int instance, int position)
  {
    final int profile = mTripProfile[view.mTrip[instance]];
    return view.mStart[instance] + (mDepOffsets[mProfileStart[profile] + position] & 0xFFFF);
  }

  /** When a trip of a day view gets to a stop of its pattern, in seconds from the view's base. */
  int arrival(@NonNull DayView view, int instance, int position)
  {
    final int profile = mTripProfile[view.mTrip[instance]];
    return view.mStart[instance] + (mArrOffsets[mProfileStart[profile] + position] & 0xFFFF);
  }
}
