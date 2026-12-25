package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The way of a ride's vehicle from its first stop to the one where the ride is left, with its latest times.
 *
 * <p>The sources don't tell where a vehicle is, only when it leaves a stop and gets to the next one. Its place is
 * calculated from that: between two stops it moves along the track at an even speed.
 */
final class HvvCourse
{
  /** Live times this old no longer tell where a vehicle is. */
  static final long FRESH_MS = 3 * 60_000;
  /** The vehicle stays on the map this long after it got to the last stop. */
  private static final long STAY_MS = 60_000;
  /** A line that passes the same place twice comes about this equally close to it both times. */
  private static final double SAME_PASS_M = 20;
  /** A vehicle this close to its way is on it, and this close to a stop it is at the stop. */
  private static final double ON_WAY_M = 60;
  private static final double AT_STOP_M = 30;
  /**
   * Where two parts of the way are about as close as this to each other, the time tells which one the vehicle is on.
   */
  private static final double SAME_PLACE_M = 25;
  /** A stop further than this from a track isn't on it. */
  private static final double ON_TRACK_M = 300;

  /** The track of a course between two of its stops, or beyond them. */
  static final class Track
  {
    final int mFrom;
    final int mTo;
    @NonNull
    final double[] mPath;

    /** @param path latitude and longitude pairs that pass the stops from one to the other in order. */
    Track(int from, int to, @NonNull double[] path)
    {
      mFrom = from;
      mTo = to;
      mPath = path;
    }
  }

  /** Where a vehicle is. */
  static final class Place
  {
    final double mLat;
    final double mLon;

    Place(double lat, double lon)
    {
      mLat = lat;
      mLon = lon;
    }
  }

  /** The way from one stop to the next as a part of a path. */
  private static final class Piece
  {
    @NonNull
    final HvvGeo.Path mPath;
    final double mBegin;
    final double mEnd;
    /** Whether the path is the vehicle's track rather than a straight line. */
    final boolean mIsTrack;

    Piece(@NonNull HvvGeo.Path path, double begin, double end, boolean isTrack)
    {
      mPath = path;
      mBegin = begin;
      mEnd = end;
      mIsTrack = isTrack;
    }

    @Nullable
    Place at(double part)
    {
      final double[] point = mPath.pointAt(mBegin + part * (mEnd - mBegin));
      return point == null ? null : new Place(point[0], point[1]);
    }
  }

  @NonNull
  private final List<GtiLeg.Stop> mStops;
  private final int mBoard;
  /** When the vehicle leaves each stop by the timetable. */
  @NonNull
  private final long[] mPlanned;
  private final boolean mLive;
  private final long mAskedAt;
  @NonNull
  private final List<Track> mTracks;
  /** The stop from which the track to the boarded one was searched in vain, or -1. */
  private final int mSearchedFrom;
  /** The way from each stop to the next, or null where either has no position. */
  @NonNull
  private final Piece[] mPieces;
  /** When the vehicle gets to each stop and when it leaves it, never earlier than at the stop before. */
  @NonNull
  private final long[] mArrive;
  @NonNull
  private final long[] mLeave;

  /**
   * @param stops all stops of the vehicle up to the one where the ride is left, with their latest times.
   * @param board the index of the stop where the ride is boarded.
   * @param planned when the vehicle leaves each of the stops by the timetable.
   * @param live whether the times are live ones, or only the timetable's.
   * @param askedAt when the source gave the times.
   */
  HvvCourse(@NonNull List<GtiLeg.Stop> stops, int board, @NonNull long[] planned, boolean live, long askedAt,
            @NonNull List<Track> tracks)
  {
    this(stops, board, planned, live, askedAt, tracks, -1);
  }

  private HvvCourse(@NonNull List<GtiLeg.Stop> stops, int board, @NonNull long[] planned, boolean live, long askedAt,
                    @NonNull List<Track> tracks, int searchedFrom)
  {
    mStops = Collections.unmodifiableList(new ArrayList<>(stops));
    mBoard = board;
    mPlanned = planned;
    mLive = live;
    mAskedAt = askedAt;
    mTracks = Collections.unmodifiableList(new ArrayList<>(tracks));
    mSearchedFrom = searchedFrom;
    mPieces = makePieces(mStops, mTracks);
    mArrive = new long[mStops.size()];
    mLeave = new long[mStops.size()];
    setTimes();
  }

  /** The same course with one more track. */
  @NonNull
  HvvCourse withTrack(@NonNull Track track)
  {
    final List<Track> tracks = new ArrayList<>(mTracks);
    tracks.add(track);
    return new HvvCourse(mStops, mBoard, mPlanned, mLive, mAskedAt, tracks, mSearchedFrom);
  }

  /** The same course, which remembers that no track was found from a stop to the boarded one. */
  @NonNull
  HvvCourse withoutTrackFrom(int stop)
  {
    return new HvvCourse(mStops, mBoard, mPlanned, mLive, mAskedAt, mTracks, stop);
  }

  /** The same course with what was found out about the tracks before, if it has the same stops as then. */
  @NonNull
  HvvCourse withTracksOf(@Nullable HvvCourse earlier)
  {
    if (earlier == null || earlier.mBoard != mBoard || earlier.mStops.size() != mStops.size())
      return this;
    for (int i = 0; i < mStops.size(); i++)
    {
      if (!Objects.equals(earlier.mStops.get(i).getName(), mStops.get(i).getName()))
        return this;
    }
    final List<Track> tracks = new ArrayList<>(earlier.mTracks);
    tracks.addAll(mTracks);
    // Tracks that are there twice are only looked at once, but a course asked for all day would gather them.
    return new HvvCourse(mStops, mBoard, mPlanned, mLive, mAskedAt, distinct(tracks), earlier.mSearchedFrom);
  }

  @NonNull
  List<GtiLeg.Stop> getStops()
  {
    return mStops;
  }

  /** The index of the stop where the ride is boarded. */
  int getBoard()
  {
    return mBoard;
  }

  /** When the vehicle leaves a stop by the timetable. */
  long getPlannedMillis(int stop)
  {
    return mPlanned[stop];
  }

  /** Whether the place of the vehicle comes from recent live times, and not from the timetable or from old ones. */
  boolean isLive(long now)
  {
    return mLive && now - mAskedAt <= FRESH_MS;
  }

  /** Whether the times are recent live ones that the source was asked for at a moment or later. */
  boolean isLiveSince(long millis, long now)
  {
    return isLive(now) && mAskedAt >= millis;
  }

  /** Where the vehicle is, or null before it sets off, after its last stop, or where a stop has no position. */
  @Nullable
  Place locate(long now)
  {
    final int last = mStops.size() - 1;
    if (last < 1 || mLeave[0] == GtiLeg.UNKNOWN_TIME || now < mLeave[0] || now > mArrive[last] + STAY_MS)
      return null;
    final int stop = lastStop(now);
    if (stop == last)
      return mPieces[last - 1] == null ? null : mPieces[last - 1].at(1);
    if (mPieces[stop] == null)
      return null;
    if (now <= mLeave[stop])
      return mPieces[stop].at(0);
    return mPieces[stop].at((double) (now - mLeave[stop]) / (mArrive[stop + 1] - mLeave[stop]));
  }

  /**
   * How many stops the vehicle still has to go to the one where the ride is boarded, or 0 while it is there. It is -1
   * before the vehicle sets off, once it has left the stop, and for a ride from the vehicle's first stop.
   */
  int getStopsAway(long now)
  {
    if (mBoard == 0 || mLeave[0] == GtiLeg.UNKNOWN_TIME || now < mLeave[0] || now >= mLeave[mBoard])
      return -1;
    return mBoard - lastStop(now);
  }

  /** The way of a ride's vehicle from where the ride is boarded to where it is left, or null without a line. */
  @Nullable
  static HvvCourse ofRide(@NonNull GtiLeg ride)
  {
    final double[] path = ride.getPath();
    final int n = path.length;
    if (n < 4)
      return null;
    final List<GtiLeg.Stop> stops = new ArrayList<>();
    stops.add(new GtiLeg.Stop(ride.getFromName(), ride.getFromStopId(), path[0], path[1], GtiLeg.UNKNOWN_TIME,
                              ride.getDepartureMillis()));
    if (ride.getStops() != null)
      stops.addAll(ride.getStops());
    stops.add(new GtiLeg.Stop(ride.getToName(), ride.getToStopId(), path[n - 2], path[n - 1], ride.getArrivalMillis(),
                              GtiLeg.UNKNOWN_TIME));
    final long[] planned = new long[stops.size()];
    Arrays.fill(planned, GtiLeg.UNKNOWN_TIME);
    return new HvvCourse(stops, 0, planned, false, 0, Collections.singletonList(new Track(0, stops.size() - 1, path)));
  }

  /**
   * How much later than by its times the vehicle is at a place, or a negative number if it is there earlier.
   *
   * @param at when it is there.
   * @param from the first stop that it can come from there.
   * @return the difference in milliseconds, or null for a place that isn't on its way.
   */
  @Nullable
  Long getLateness(double lat, double lon, long at, int from)
  {
    if (mLeave.length == 0 || mLeave[0] == GtiLeg.UNKNOWN_TIME)
      return null;
    double closest = ON_WAY_M;
    Long best = null;
    // The first round only finds out how close the way comes.
    for (int round = 0; round < 2; round++)
    {
      for (int i = Math.max(0, from); i < mPieces.length; i++)
      {
        final Piece piece = mPieces[i];
        final HvvGeo.Projection place = piece == null ? null : piece.mPath.project(lat, lon, piece.mBegin, piece.mEnd);
        if (place == null || place.mDistance > closest + (round == 0 ? 0 : SAME_PLACE_M))
          continue;
        if (round == 0)
        {
          closest = place.mDistance;
          continue;
        }
        final long late = latenessOn(i, place.mAlong, at);
        if (place.mDistance <= ON_WAY_M && (best == null || Math.abs(late) < Math.abs(best)))
          best = late;
      }
    }
    return best;
  }

  private long latenessOn(int stop, double along, long at)
  {
    final Piece piece = mPieces[stop];
    if (along - piece.mBegin <= AT_STOP_M)
      return latenessAt(stop, at);
    if (piece.mEnd - along <= AT_STOP_M)
      return latenessAt(stop + 1, at);
    final double part = (along - piece.mBegin) / (piece.mEnd - piece.mBegin);
    return at - mLeave[stop] - Math.round(part * (mArrive[stop + 1] - mLeave[stop]));
  }

  /** At a stop, the vehicle is in time from when it gets there until it leaves. */
  private long latenessAt(int stop, long at)
  {
    // Nobody looks at how early it comes to where the ride begins.
    if (stop == mBoard || at > mLeave[stop])
      return Math.max(0, at - mLeave[stop]);
    return Math.min(0, at - mArrive[stop]);
  }

  /** The last stop that the vehicle has got to, which is the first one before it sets off. */
  int lastStop(long now)
  {
    int stop = 0;
    while (stop + 1 < mStops.size() && now >= mArrive[stop + 1])
      stop++;
    return stop;
  }

  /** Whether the track is known all the way from a stop to the one where the ride is boarded. */
  boolean hasTrackFrom(int stop)
  {
    for (int i = stop; i < mBoard; i++)
    {
      if (mPieces[i] == null || !mPieces[i].mIsTrack)
        return false;
    }
    return true;
  }

  /** The stop from which the track to the boarded one was searched in vain, or -1. */
  int getSearchedFrom()
  {
    return mSearchedFrom;
  }

  /** Follows the tracks from stop to stop, and joins the stops that none passes by straight lines. */
  @NonNull
  private static Piece[] makePieces(@NonNull List<GtiLeg.Stop> stops, @NonNull List<Track> tracks)
  {
    final Piece[] pieces = new Piece[Math.max(0, stops.size() - 1)];
    for (Track track : tracks)
    {
      final HvvGeo.Path path = new HvvGeo.Path(track.mPath);
      double seen = 0;
      double begin = Double.NaN;
      for (int i = track.mFrom; i <= Math.min(track.mTo, stops.size() - 1); i++)
      {
        final GtiLeg.Stop stop = stops.get(i);
        final HvvGeo.Projection at =
            stop.hasPosition() ? path.projectFirst(stop.getLat(), stop.getLon(), seen, SAME_PASS_M) : null;
        final double end = at == null || at.mDistance > ON_TRACK_M ? Double.NaN : at.mAlong;
        if (!Double.isNaN(end))
          seen = end;
        if (i > track.mFrom && pieces[i - 1] == null && !Double.isNaN(begin) && !Double.isNaN(end))
          pieces[i - 1] = new Piece(path, begin, end, true);
        begin = end;
      }
    }
    for (int i = 0; i < pieces.length; i++)
    {
      final GtiLeg.Stop from = stops.get(i);
      final GtiLeg.Stop to = stops.get(i + 1);
      if (pieces[i] != null || !from.hasPosition() || !to.hasPosition())
        continue;
      final HvvGeo.Path line = new HvvGeo.Path(new double[] {from.getLat(), from.getLon(), to.getLat(), to.getLon()});
      pieces[i] = new Piece(line, 0, line.length(), false);
    }
    return pieces;
  }

  /**
   * Sets when the vehicle gets to each stop and leaves it. The timetables count in whole minutes, so a vehicle often
   * seems to get to a stop the moment it leaves the one before. Such stops share the time up to the next later one by
   * how far they are apart.
   */
  private void setTimes()
  {
    final int count = mStops.size();
    long last = GtiLeg.UNKNOWN_TIME;
    for (int i = 0; i < count; i++)
    {
      final GtiLeg.Stop stop = mStops.get(i);
      final long arrival =
          stop.getArrivalMillis() != GtiLeg.UNKNOWN_TIME ? stop.getArrivalMillis() : stop.getDepartureMillis();
      // An unknown time is earlier than any other, so it becomes the last one that is known.
      mArrive[i] = Math.max(arrival, last);
      mLeave[i] = Math.max(stop.getLeaveMillis(), mArrive[i]);
      last = mLeave[i];
    }
    if (count == 0 || mLeave[0] == GtiLeg.UNKNOWN_TIME)
      return;

    int i = 0;
    while (i + 1 < count)
    {
      final long start = mLeave[i];
      if (mArrive[i + 1] > start)
      {
        i++;
        continue;
      }
      // The stops from this one to the one at the end all have the same time.
      int end = i + 1;
      while (end + 1 < count && mLeave[end] == start && mArrive[end + 1] == start)
        end++;
      final boolean waits = mLeave[end] > start;
      if (!waits && end + 1 == count)
        return;
      final int next = waits ? end : end + 1;
      final long until = waits ? mLeave[end] : mArrive[next];
      final double way = metersBetween(i, next);
      for (int k = i + 1; k <= end; k++)
      {
        final double part = way > 0 ? metersBetween(i, k) / way : (double) (k - i) / (next - i);
        mArrive[k] = start + Math.round((until - start) * part);
        mLeave[k] = Math.max(mLeave[k], mArrive[k]);
      }
      i = next;
    }
  }

  private double metersBetween(int from, int to)
  {
    double meters = 0;
    for (int i = from; i < to; i++)
      meters += mPieces[i] == null ? 0 : mPieces[i].mEnd - mPieces[i].mBegin;
    return meters;
  }

  @NonNull
  private static List<Track> distinct(@NonNull List<Track> tracks)
  {
    final List<Track> kept = new ArrayList<>();
    for (Track track : tracks)
    {
      boolean known = false;
      for (Track other : kept)
        known |= other.mFrom == track.mFrom && other.mTo == track.mTo && Arrays.equals(other.mPath, track.mPath);
      if (!known)
        kept.add(track);
    }
    return kept;
  }
}
