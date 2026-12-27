package app.organicmaps.hvv;

import android.content.Context;
import android.location.Location;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.location.LocationListener;
import java.util.ArrayList;
import java.util.List;

/**
 * Where the user has been in the last minutes, as far as the app had positions then. It tells whether they ride and
 * along which line. The positions stay in the memory only, and they are forgotten after a while.
 */
final class RecentTrack
{
  /** Positions older than this don't tell anything about now. */
  static final long KEPT_MS = 15 * 60_000;
  /** So many seconds lie between two of them at least. The last one is always there. */
  private static final long GAP_MS = 4_000;
  /** A ride shows in the positions of so many minutes before the last one. */
  private static final long RIDING_MS = 3 * 60_000;
  /** Few people ride a bicycle as fast as this, in meters per second, and every bus gets there between two stops. */
  private static final double RIDING_MPS = 7.5;
  private static final float GOOD_ACCURACY_M = 50;
  /** Two positions tell a speed if they lie this far apart in time. */
  private static final long SPEED_OVER_MS = 15_000;

  /** Where the user was at a time. */
  static final class Fix
  {
    final double mLat;
    final double mLon;
    final float mAccuracy;
    /** In meters per second, or NaN. */
    final float mSpeed;
    /** In degrees clockwise from north, or NaN. */
    final float mBearing;
    final long mTime;

    Fix(double lat, double lon, float accuracy, float speed, float bearing, long time)
    {
      mLat = lat;
      mLon = lon;
      mAccuracy = accuracy;
      mSpeed = speed;
      mBearing = bearing;
      mTime = time;
    }
  }

  private static final List<Fix> sFixes = new ArrayList<>();
  private static final LocationListener sListener =
      location -> add(sFixes, fixOf(location, System.currentTimeMillis()));

  private RecentTrack() {}

  /** Keeps the positions from now on. Doing it again changes nothing. */
  @MainThread
  static void keep(@NonNull Context context)
  {
    MwmApplication.from(context).getLocationHelper().addListener(sListener);
  }

  /** The positions of the last minutes, the oldest one first. */
  @MainThread
  @NonNull
  static List<Fix> get()
  {
    return new ArrayList<>(sFixes);
  }

  @NonNull
  private static Fix fixOf(@NonNull Location location, long now)
  {
    // The position that is there when the app starts can be an old one.
    return new Fix(location.getLatitude(), location.getLongitude(),
                   location.hasAccuracy() ? location.getAccuracy() : Float.MAX_VALUE,
                   location.hasSpeed() ? location.getSpeed() : Float.NaN,
                   location.hasBearing() ? location.getBearing() : Float.NaN, Math.min(now, location.getTime()));
  }

  /** Adds a position to a track. One that comes right after another takes its place. */
  static void add(@NonNull List<Fix> track, @NonNull Fix fix)
  {
    int n = track.size();
    if (n > 0 && fix.mTime <= track.get(n - 1).mTime)
      return;
    if (n > 1 && track.get(n - 1).mTime - track.get(n - 2).mTime < GAP_MS)
      track.remove(--n);
    track.add(fix);
    while (track.get(0).mTime < fix.mTime - KEPT_MS)
      track.remove(0);
  }

  /** Whether the user moved as fast as only a vehicle does shortly before the last position. */
  static boolean isRiding(@NonNull List<Fix> track)
  {
    final int n = track.size();
    for (int i = n - 1; i >= 0 && track.get(n - 1).mTime - track.get(i).mTime <= RIDING_MS; i--)
    {
      final Fix fix = track.get(i);
      if (fix.mAccuracy <= GOOD_ACCURACY_M && fix.mSpeed >= RIDING_MPS)
        return true;
      for (int j = i - 1; j >= 0 && fix.mTime - track.get(j).mTime <= RIDING_MS; j--)
      {
        final Fix before = track.get(j);
        final long millis = fix.mTime - before.mTime;
        final double meters = HvvDepartures.distanceMeters(before.mLat, before.mLon, fix.mLat, fix.mLon)
                            - before.mAccuracy - fix.mAccuracy;
        if (millis >= SPEED_OVER_MS && meters >= RIDING_MPS * millis / 1000)
          return true;
      }
    }
    return false;
  }
}
