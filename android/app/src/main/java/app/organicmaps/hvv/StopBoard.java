package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.List;

/** The next departures at a stop as a source has told them, or why it hasn't. */
final class StopBoard
{
  private static final String TAG = StopBoard.class.getSimpleName();

  @NonNull
  final TransitSource mSource;
  @Nullable
  final GtiStation mStation;
  /** Whether the source has told which station the stop belongs to, or that it has none there. */
  final boolean mIsSearched;
  @Nullable
  final List<GtiDeparture> mDepartures;
  @Nullable
  final GtiException mError;

  private StopBoard(@NonNull TransitSource source, @Nullable GtiStation station, boolean isSearched,
                    @Nullable List<GtiDeparture> departures, @Nullable GtiException error)
  {
    mSource = source;
    mStation = station;
    mIsSearched = isSearched;
    mDepartures = departures;
    mError = error;
  }

  /**
   * Asks a source for the departures at a stop.
   *
   * @param count how many departures at most.
   * @param minutes how far ahead they may leave.
   */
  @WorkerThread
  @NonNull
  static StopBoard ask(@NonNull TransitSource source, @NonNull String stopKey, double lat, double lon,
                       @NonNull String stopName, int count, int minutes)
  {
    return ask(source, stopKey, lat, lon, stopName, null, false, count, minutes);
  }

  /** @param known the station if it has been searched for already. */
  @WorkerThread
  @NonNull
  static StopBoard ask(@NonNull TransitSource source, @NonNull String stopKey, double lat, double lon,
                       @NonNull String stopName, @Nullable GtiStation known, boolean isSearched, int count, int minutes)
  {
    GtiStation station = known;
    try
    {
      if (!isSearched)
        station = HvvDepartures.findStation(source, stopKey, lat, lon, stopName);
      return new StopBoard(source, station, true,
                           station == null ? null : source.getDepartures(station, count, minutes), null);
    }
    catch (GtiException e)
    {
      return new StopBoard(source, station, isSearched || station != null, null, e);
    }
    catch (RuntimeException e)
    {
      // An answer that the parsers didn't expect must not take the app down.
      Logger.e(TAG, "Could not find out what leaves at a stop", e);
      return new StopBoard(source, station, isSearched || station != null, null,
                           new GtiException(GtiException.Kind.SERVER, String.valueOf(e.getMessage()), e));
    }
  }

  /**
   * The same with live times. A city doesn't have to know every stop, or any departures at all, and Transitous stands
   * in for it then.
   */
  @WorkerThread
  @NonNull
  static StopBoard askLive(@NonNull TransitSource source, @NonNull String stopKey, double lat, double lon,
                           @NonNull String stopName, @Nullable GtiStation known, boolean isSearched, int count,
                           int minutes)
  {
    final StopBoard board = ask(source, stopKey, lat, lon, stopName, known, isSearched, count, minutes);
    return TransitSource.isCity(source) && board.isUseless()
      ? ask(TransitSource.transitous(), stopKey, lat, lon, stopName, count, minutes)
      : board;
  }

  /** Whether the server can't be reached, so that the timetable on the phone has to do. */
  boolean isUnreachable()
  {
    return mError != null && mError.getKind() == GtiException.Kind.NETWORK;
  }

  /** Whether somebody else has to be asked, because the source doesn't know the stop or fails on its side. */
  boolean isUseless()
  {
    if (mError == null)
      return mStation == null;
    return mError.getKind() != GtiException.Kind.AUTH && !isUnreachable();
  }
}
