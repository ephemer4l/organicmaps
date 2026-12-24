package app.organicmaps.hvv;

import android.graphics.Color;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.hvv.HvvRouteLayer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The vehicles of the followed connection on the map. Each is a badge with its line's name, filled with the line's
 * color while live times tell where it is, and white where only the timetable or old times do.
 */
@MainThread
final class HvvVehicles
{
  /** New live times move a badge by this part of the way every second, so that it glides and doesn't jump. */
  private static final double GLIDE = 0.5;
  /** Further than this a badge does jump. */
  private static final double JUMP_M = 1_000;
  /** Moving a badge by less than this isn't worth drawing. */
  private static final double STILL_M = 0.5;

  private static final class Badge
  {
    final int mRide;
    @NonNull
    final String mTripId;
    @NonNull
    final String mLine;
    /** The colors of the patch, the outline and the text. */
    @NonNull
    final int[] mColors;
    double mLat;
    double mLon;

    Badge(int ride, @NonNull String tripId, @NonNull String line, @NonNull int[] colors, double lat, double lon)
    {
      mRide = ride;
      mTripId = tripId;
      mLine = line;
      mColors = colors;
      mLat = lat;
      mLon = lon;
    }

    boolean looksLike(@NonNull Badge other)
    {
      return mLine.equals(other.mLine) && Arrays.equals(mColors, other.mColors)
          && HvvDepartures.distanceMeters(mLat, mLon, other.mLat, other.mLon) < STILL_M;
    }
  }

  @NonNull
  private List<Badge> mShown = new ArrayList<>();
  /** Whether the map shows what is above. It may still have badges from an activity before this one. */
  private boolean mIsDrawn;

  /** Moves the badges to where the vehicles are now. Call about once a second while the map is visible. */
  void update(@Nullable HvvTrip trip, long now)
  {
    if (!Map.isEngineCreated())
      return;
    final List<Badge> badges = new ArrayList<>();
    for (int k = trip == null ? 0 : trip.getCurrentRide(); trip != null && k < trip.getRideCount(); k++)
    {
      final Badge badge = trip.isVehicleShown(k, now) ? badgeOf(trip.rideLeg(k), k, now) : null;
      if (badge != null)
        badges.add(badge);
    }
    if (!mIsDrawn || !isSame(badges))
      draw(badges);
  }

  /** Takes the badges off the map. */
  void clear()
  {
    if (Map.isEngineCreated())
      draw(new ArrayList<>());
  }

  /** Where a vehicle's badge is, or null if it has none. */
  @Nullable
  double[] getPlace(int ride)
  {
    for (Badge badge : mShown)
    {
      if (badge.mRide == ride)
        return new double[] {badge.mLat, badge.mLon};
    }
    return null;
  }

  @Nullable
  private Badge badgeOf(@NonNull GtiLeg ride, int index, long now)
  {
    final HvvCourse course = ride.getCourse();
    final HvvCourse.Place place = course == null ? null : course.locate(now);
    final String line = ride.getLine();
    if (place == null || line == null || line.isEmpty())
      return null;
    final String tripId = ride.getTripId() == null ? "" : ride.getTripId();
    double lat = place.mLat;
    double lon = place.mLon;
    for (Badge before : mShown)
    {
      if (!before.mTripId.equals(tripId) || HvvDepartures.distanceMeters(before.mLat, before.mLon, lat, lon) > JUMP_M)
        continue;
      lat = before.mLat + GLIDE * (lat - before.mLat);
      lon = before.mLon + GLIDE * (lon - before.mLon);
      break;
    }
    return new Badge(index, tripId, line, colorsOf(HvvUi.colorOf(ride, line), course.isLive(now)), lat, lon);
  }

  @NonNull
  private static int[] colorsOf(int color, boolean live)
  {
    final int opaque = 0xFF000000 | color;
    final boolean isLight = ColorUtils.calculateLuminance(opaque) > 0.5;
    if (live)
      return new int[] {opaque, isLight ? Color.BLACK : Color.WHITE, isLight ? Color.BLACK : Color.WHITE};
    // A light color is hard to read on white.
    return new int[] {Color.WHITE, opaque, isLight ? Color.BLACK : opaque};
  }

  private boolean isSame(@NonNull List<Badge> badges)
  {
    if (badges.size() != mShown.size())
      return false;
    for (int i = 0; i < badges.size(); i++)
    {
      if (!badges.get(i).looksLike(mShown.get(i)))
        return false;
    }
    return true;
  }

  private void draw(@NonNull List<Badge> badges)
  {
    final double[] latLons = new double[2 * badges.size()];
    final String[] lines = new String[badges.size()];
    final int[] colors = new int[3 * badges.size()];
    for (int i = 0; i < badges.size(); i++)
    {
      final Badge badge = badges.get(i);
      latLons[2 * i] = badge.mLat;
      latLons[2 * i + 1] = badge.mLon;
      lines[i] = badge.mLine;
      System.arraycopy(badge.mColors, 0, colors, 3 * i, 3);
    }
    HvvRouteLayer.nativeShowVehicles(latLons, lines, colors);
    mShown = badges;
    mIsDrawn = true;
  }
}
