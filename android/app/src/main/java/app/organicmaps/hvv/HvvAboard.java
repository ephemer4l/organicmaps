package app.organicmaps.hvv;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.util.UiUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;

/**
 * The bus or train that the user is on while they plan. The way then begins with that vehicle, and not with a walk from
 * wherever it is right now. Once the user has moved along a line for a while, route planning asks whether they are on
 * it. Nothing depends on the answer. Whoever is below the ground, or was never asked, can also say it themselves.
 */
@MainThread
final class HvvAboard
{
  private static final String TAG = HvvAboard.class.getSimpleName();

  private interface Finder
  {
    @NonNull
    List<OfflineVehicles.Vehicle> find(@NonNull OfflineTimetable table, @NonNull List<RecentTrack.Fix> track, long now);
  }

  private interface Taker
  {
    @MainThread
    void take(@NonNull List<OfflineVehicles.Vehicle> vehicles);
  }

  /** What the user has said that they are on, or null. */
  @Nullable
  private static OfflineVehicles.Vehicle sVehicle;
  /** What they seem to be on, the most likely vehicle first. */
  @NonNull
  private static List<OfflineVehicles.Vehicle> sLikely = new ArrayList<>();
  /** Whether the way that is planned begins where the user is. */
  private static boolean sIsFromHere;
  private static boolean sIsLooking;
  private static boolean sIsChoosing;

  private HvvAboard() {}

  /** Tells whether the way that is planned begins where the user is. Nobody is on a vehicle anywhere else. */
  static void setFromHere(boolean isFromHere)
  {
    if (!isFromHere)
      reset();
    sIsFromHere = isFromHere;
  }

  /** Forgets the vehicle. The next time that route planning opens, the user may have left it. */
  static void reset()
  {
    sIsFromHere = false;
    sVehicle = null;
    sLikely = new ArrayList<>();
  }

  /** Whether the way can begin on a vehicle. The timetable on the phone has to know it. */
  static boolean isPossible(@NonNull Context context)
  {
    final double lat = HvvConnections.getFromLat();
    final double lon = HvvConnections.getFromLon();
    final BikeUse bike = HvvConnections.getBikeUse();
    return sIsFromHere && HvvConnections.getTimeMillis() == 0 && (bike == BikeUse.NONE || bike == BikeUse.PICK_UP)
 && OfflineSource.canPlan(context, lat, lon, lat, lon, 0);
  }

  /** What the user has said that they are on, or null. */
  @Nullable
  static OfflineVehicles.Vehicle getVehicle()
  {
    return sVehicle;
  }

  /** The same for a way that is planned now, as late as the user's position shows it to be. */
  @Nullable
  static OfflineVehicles.Vehicle getVehicle(@NonNull Context context, long now)
  {
    if (sVehicle == null || !isPossible(context))
      return null;
    sVehicle = sVehicle.seenAt(RecentTrack.get());
    // Nobody stays on it at the end of its line.
    if (sVehicle.getRide(now, HvvDepartures.gtiLanguage()) == null)
      sVehicle = null;
    return sVehicle;
  }

  /** What the user seems to be on, the most likely vehicle first. It is empty once they have said it. */
  @NonNull
  static List<OfflineVehicles.Vehicle> getLikely()
  {
    return sVehicle == null ? sLikely : new ArrayList<>();
  }

  /** Looks what the user seems to be on, and tells those who show the connections if that has changed. */
  static void look(@NonNull Context context)
  {
    if (sIsLooking || sVehicle != null)
      return;
    if (!isPossible(context) || !RecentTrack.isRiding(RecentTrack.get()))
    {
      setLikely(new ArrayList<>());
      return;
    }
    sIsLooking = true;
    find(context, OfflineVehicles::findLikely, vehicles -> {
      sIsLooking = false;
      setLikely(vehicles);
    });
  }

  private static void setLikely(@NonNull List<OfflineVehicles.Vehicle> vehicles)
  {
    boolean isSame = vehicles.size() == sLikely.size();
    for (int i = 0; isSame && i < vehicles.size(); i++)
      isSame = vehicles.get(i).isSame(sLikely.get(i));
    sLikely = vehicles;
    if (!isSame)
      HvvConnections.notifyListeners();
  }

  private static void find(@NonNull Context context, @NonNull Finder finder, @NonNull Taker taker)
  {
    final Context app = context.getApplicationContext();
    final List<RecentTrack.Fix> track = RecentTrack.get();
    HvvConnections.onTimetable(() -> {
      List<OfflineVehicles.Vehicle> vehicles = new ArrayList<>();
      try
      {
        final long now = System.currentTimeMillis();
        final OfflineTimetable table = OfflineStore.get(app).timetable(now);
        if (table != null)
          vehicles = finder.find(table, track, now);
      }
      catch (RuntimeException e)
      {
        // The way can still begin where the user is.
        Logger.e(TAG, "Could not find out what the user is on", e);
      }
      final List<OfflineVehicles.Vehicle> found = vehicles;
      UiThread.run(() -> taker.take(found));
    });
  }

  /** The user is on the only vehicle that they seem to be on, or says on which one they are. */
  static void onAsked(@NonNull Context context, @NonNull Runnable onChosen)
  {
    if (sVehicle != null || sLikely.size() != 1)
    {
      choose(context, onChosen);
      return;
    }
    sVehicle = sLikely.get(0);
    onChosen.run();
  }

  /**
   * Lets the user say what they are on.
   *
   * @param onChosen runs if that has changed.
   */
  static void choose(@NonNull Context context, @NonNull Runnable onChosen)
  {
    // A second tap must not bring up a second list.
    if (sIsChoosing)
      return;
    sIsChoosing = true;
    find(context, OfflineVehicles::findAll, vehicles -> {
      sIsChoosing = false;
      // They may have closed route planning or the whole app meanwhile.
      if (sIsFromHere && HvvUi.canShowDialog(context))
        show(context, vehicles, onChosen);
    });
  }

  private static void show(@NonNull Context context, @NonNull List<OfflineVehicles.Vehicle> vehicles,
                           @NonNull Runnable onChosen)
  {
    final MaterialAlertDialogBuilder dialog =
        new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
            .setTitle(vehicles.isEmpty() ? R.string.hvv_aboard_none : R.string.hvv_aboard_title)
            .setNegativeButton(R.string.close, null);
    if (vehicles.isEmpty())
      dialog.setMessage(R.string.hvv_aboard_none_text);
    else
      dialog.setAdapter(new Rows(context, vehicles), (view, which) -> {
        sVehicle = vehicles.get(which);
        onChosen.run();
      });
    if (sVehicle != null)
      dialog.setNeutralButton(R.string.hvv_aboard_not, (view, which) -> {
        sVehicle = null;
        onChosen.run();
      });
    dialog.show();
  }

  /** The vehicles with their lines, where they go, and the stop that they come to next. */
  private static final class Rows extends ArrayAdapter<OfflineVehicles.Vehicle>
  {
    Rows(@NonNull Context context, @NonNull List<OfflineVehicles.Vehicle> vehicles)
    {
      super(context, R.layout.hvv_departure_row, vehicles);
    }

    @NonNull
    @Override
    public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent)
    {
      final View row = convertView != null
                         ? convertView
                         : LayoutInflater.from(getContext()).inflate(R.layout.hvv_departure_row, parent, false);
      fill(row, getItem(position), System.currentTimeMillis());
      return row;
    }
  }

  private static void fill(@NonNull View row, @Nullable OfflineVehicles.Vehicle vehicle, long now)
  {
    final Context context = row.getContext();
    final GtiLeg ride = vehicle == null ? null : vehicle.getRide(now, HvvDepartures.gtiLanguage());
    final TextView badge = row.findViewById(R.id.hvv_line);
    UiUtils.showIf(ride != null, badge);
    UiUtils.hide(row.findViewById(R.id.hvv_time), row.findViewById(R.id.hvv_delay));
    ((TextView) row.findViewById(R.id.hvv_direction)).setText(ride == null ? "" : ride.getDirection());
    if (ride == null)
      return;
    final String line = String.valueOf(ride.getLine());
    HvvUi.styleBadge(badge, line, HvvUi.colorOf(ride, line));
    final String boardedAt = vehicle.getBoardedAt();
    final List<GtiLeg.Stop> stops = ride.getStops();
    final String next = stops == null || stops.isEmpty() ? ride.getToName() : stops.get(0).getName();
    final String detail = boardedAt == null ? context.getString(R.string.hvv_aboard_next_stop, next)
                                            : context.getString(R.string.hvv_aboard_left_at, boardedAt,
                                                                HvvUi.formatTime(context, vehicle.getBoardedMillis()));
    UiUtils.setTextAndShow(row.findViewById(R.id.hvv_platform), detail);
  }
}
