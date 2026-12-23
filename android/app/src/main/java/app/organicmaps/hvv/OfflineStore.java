package app.organicmaps.hvv;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The timetables on the phone: the one that the build put into the app, and the newer ones that {@link OfflineUpdater}
 * has downloaded since. HVV publishes a timetable before it starts, and each day is planned with the newest one that
 * covers it. One timetable at a time is kept in memory.
 */
final class OfflineStore
{
  private static final String TAG = OfflineStore.class.getSimpleName();
  private static final String ASSET = "hvv_timetable.bin";
  private static final String FOLDER = "hvv_timetables";
  private static final String SUFFIX = ".bin";
  private static final String PARTIAL = "download.part";
  /** No timetable runs longer than this. */
  private static final int MAX_DAYS = 800;

  /** The timetable in the app. A build made without the feed has none. */
  interface Asset
  {
    @NonNull
    InputStream open() throws IOException;
  }

  private static final class Entry
  {
    @NonNull
    final OfflineTimetable.Header mHeader;
    /** The downloaded file, or null for the timetable in the app. */
    @Nullable
    final File mFile;

    Entry(@NonNull OfflineTimetable.Header header, @Nullable File file)
    {
      mHeader = header;
      mFile = file;
    }
  }

  @Nullable
  private static OfflineStore sInstance;

  @NonNull
  private final Asset mAsset;
  @NonNull
  private final File mFolder;
  // The headers have a lock of their own. A check on the main thread then never waits for a whole file to load.
  private final Object mEntriesLock = new Object();
  private final Object mLoadLock = new Object();
  /** The timetables that can be read, the one packed last first, or null before the first look. */
  @Nullable
  private List<Entry> mEntries;
  @Nullable
  private OfflineTimetable mLoaded;

  @VisibleForTesting
  OfflineStore(@NonNull Asset asset, @NonNull File folder)
  {
    mAsset = asset;
    mFolder = folder;
  }

  @NonNull
  static synchronized OfflineStore get(@NonNull Context context)
  {
    if (sInstance == null)
    {
      final Context app = context.getApplicationContext();
      // The files can be downloaded again, so they stay out of the phone's backups.
      sInstance = new OfflineStore(() -> app.getAssets().open(ASSET), new File(app.getNoBackupFilesDir(), FOLDER));
    }
    return sInstance;
  }

  /** The start of the timetable that covers the day of a moment, or null if none does. */
  @Nullable
  OfflineTimetable.Header header(long millis)
  {
    final Entry entry = pick(entries(), OfflineTimetable.dayOf(millis));
    return entry == null ? null : entry.mHeader;
  }

  /** The starts of all timetables on the phone, the one packed last first. */
  @NonNull
  List<OfflineTimetable.Header> headers()
  {
    final List<OfflineTimetable.Header> headers = new ArrayList<>();
    for (Entry entry : entries())
      headers.add(entry.mHeader);
    return headers;
  }

  /** The timetable that covers the day of a moment, or null if none does or it can't be read. */
  @WorkerThread
  @Nullable
  OfflineTimetable timetable(long millis)
  {
    synchronized (mLoadLock)
    {
      for (;;)
      {
        final Entry entry = pick(entries(), OfflineTimetable.dayOf(millis));
        if (entry == null)
          return null;
        if (mLoaded != null && mLoaded.mHeader.mPackedAtMillis == entry.mHeader.mPackedAtMillis)
          return mLoaded;
        mLoaded = null;
        final long started = System.currentTimeMillis();
        try (InputStream in = open(entry.mFile))
        {
          mLoaded = OfflineTimetable.read(in);
          Logger.i(TAG, "Read an offline timetable in " + (System.currentTimeMillis() - started) + " ms");
          return mLoaded;
        }
        catch (IOException | RuntimeException | OutOfMemoryError e)
        {
          Logger.e(TAG, "Could not read an offline timetable", e);
          // The next one that covers the day has its turn.
          drop(entry);
        }
      }
    }
  }

  /** The file that a download goes to before {@link #install} takes it in. */
  @WorkerThread
  @NonNull
  File partialFile() throws IOException
  {
    if (!mFolder.isDirectory() && !mFolder.mkdirs())
      throw new IOException("Could not make the folder for the timetables");
    return new File(mFolder, PARTIAL);
  }

  /** Takes in a downloaded timetable. One that can't be read to its end is refused with an exception. */
  @WorkerThread
  void install(@NonNull File partial) throws IOException
  {
    final long packedAt;
    try (InputStream in = new FileInputStream(partial))
    {
      packedAt = OfflineTimetable.read(in).mHeader.mPackedAtMillis;
    }
    if (!partial.renameTo(new File(mFolder, packedAt + SUFFIX)))
      throw new IOException("Could not rename the downloaded timetable");
    synchronized (mEntriesLock)
    {
      mEntries = null;
    }
  }

  /** Deletes what an aborted download has left, and the timetables that no day from now on is planned with. */
  @WorkerThread
  void clean(long nowMillis)
  {
    delete(new File(mFolder, PARTIAL));
    final List<Entry> entries = entries();
    final List<Entry> used = new ArrayList<>();
    final int today = OfflineTimetable.dayOf(nowMillis);
    for (int day = today; day < today + MAX_DAYS; day++)
      used.add(pick(entries, day));
    for (Entry entry : entries)
    {
      if (entry.mFile != null && !used.contains(entry))
        drop(entry);
    }
  }

  @NonNull
  private List<Entry> entries()
  {
    synchronized (mEntriesLock)
    {
      if (mEntries == null)
      {
        mEntries = new ArrayList<>();
        addEntry(null);
        final File[] files = mFolder.listFiles();
        for (File file : files == null ? new File[0] : files)
        {
          if (file.getName().endsWith(SUFFIX))
            addEntry(file);
        }
        Collections.sort(mEntries, (a, b) -> Long.compare(b.mHeader.mPackedAtMillis, a.mHeader.mPackedAtMillis));
      }
      return new ArrayList<>(mEntries);
    }
  }

  private void addEntry(@Nullable File file)
  {
    try (InputStream in = open(file))
    {
      mEntries.add(new Entry(OfflineTimetable.readHeader(new BufferedInputStream(in, 4096)), file));
    }
    catch (IOException | RuntimeException e)
    {
      // A build made without the feed has no timetable, and a file may have the format of an older version of the app.
      if (file != null)
        delete(file);
    }
  }

  private void drop(@NonNull Entry entry)
  {
    synchronized (mEntriesLock)
    {
      if (mEntries != null)
        mEntries.remove(entry);
    }
    if (entry.mFile != null)
      delete(entry.mFile);
  }

  private static void delete(@NonNull File file)
  {
    if (file.exists() && !file.delete())
      Logger.w(TAG, "Could not delete " + file.getName());
  }

  @NonNull
  private InputStream open(@Nullable File file) throws IOException
  {
    return file == null ? mAsset.open() : new FileInputStream(file);
  }

  @Nullable
  private static Entry pick(@NonNull List<Entry> entries, int day)
  {
    for (Entry entry : entries)
    {
      if (entry.mHeader.coversDay(day))
        return entry;
    }
    return null;
  }
}
