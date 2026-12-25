package app.organicmaps.hvv;

import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.widget.placepage.RouteInfo;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Live departures for the stop shown in the place page. In the HVV area they come from Hochbahn's Geofox GTI with a
 * login and from Transitous without one, and elsewhere from Transitous.
 *
 * <p>The section sits in the place page preview, right under the lines that serve the stop. It looks for the station
 * within a few hundred meters of the stop, lists the next departures with their delays and refreshes them while it
 * is on screen. Where the source has no station it stays hidden. Tapping the header expands the list, retries after
 * an error or asks for new credentials when GTI rejects them; a long press always opens the credentials dialog.
 *
 * <p>When the server can't be reached at a stop in the HVV area, tapping the header shows the departures from the
 * timetable in the app instead. They stay until the place page shows another stop.
 */
public class PlacePageDeparturesFragment extends Fragment implements Observer<MapObject>
{
  public static final String TAG = "HVV_DEPARTURES_FRAGMENT_TAG";

  private static final long RATE_LIMIT_BACKOFF_MS = 120_000;
  private static final int ROWS_COLLAPSED = 4;
  private static final int ROWS_EXPANDED = 12;
  private static final int LOOK_AHEAD_MINUTES = 120;

  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mRefreshTask = this::load;

  private PlacePageViewModel mViewModel;

  @Nullable
  private View mFrame;
  private TextView mTvTitle;
  private TextView mTvSubtitle;
  private ColorStateList mSubtitleColors;
  private ProgressBar mProgress;
  private ImageView mIvExpand;
  private LinearLayout mRows;
  private TextView mTvMessage;
  private TextView mTvCredit;

  /** Where the board comes from, chosen when the stop or the credentials change. */
  @Nullable
  private TransitSource mSource;
  @Nullable
  private MapObject mStop;
  @Nullable
  private String mStopKey;
  /** Line colors from OpenStreetMap's route relations through the stop, keyed by line name. */
  @NonNull
  private Map<String, Integer> mLineColors = new HashMap<>();
  @Nullable
  private GtiStation mStation;
  /** True once GTI has answered the station search for the current stop, whatever the answer was. */
  private boolean mStationSearched;
  @Nullable
  private List<GtiDeparture> mDepartures;
  private long mUpdatedAtMillis;
  @Nullable
  private GtiException mError;
  private boolean mLoading;
  private boolean mExpanded;
  private boolean mStarted;
  /** Grows with every request and every change of stop, so that late answers for an old request are dropped. */
  private int mGeneration;

  /** What a source has answered about a stop. */
  private static final class Board
  {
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

    private Board(@NonNull TransitSource source, @Nullable GtiStation station, boolean isSearched,
                  @Nullable List<GtiDeparture> departures, @Nullable GtiException error)
    {
      mSource = source;
      mStation = station;
      mIsSearched = isSearched;
      mDepartures = departures;
      mError = error;
    }

    /** @param known the station if it has been searched for already. */
    @WorkerThread
    @NonNull
    static Board ask(@NonNull TransitSource source, @NonNull String stopKey, double lat, double lon,
                     @NonNull String stopName, @Nullable GtiStation known, boolean isSearched)
    {
      GtiStation station = known;
      try
      {
        if (!isSearched)
          station = HvvDepartures.findStation(source, stopKey, lat, lon, stopName);
        final List<GtiDeparture> departures =
            station == null ? null : source.getDepartures(station, ROWS_EXPANDED, LOOK_AHEAD_MINUTES);
        return new Board(source, station, true, departures, null);
      }
      catch (GtiException e)
      {
        return new Board(source, station, isSearched || station != null, null, e);
      }
    }

    /** Whether somebody else has to be asked, because the source doesn't know the stop or fails on its side. */
    boolean isUseless()
    {
      if (mError == null)
        return mStation == null;
      return mError.getKind() != GtiException.Kind.AUTH && mError.getKind() != GtiException.Kind.NETWORK;
    }
  }

  /** Whether the place page should carry this section for the given object at all. */
  public static boolean isShownFor(@Nullable MapObject mapObject)
  {
    return mapObject != null && mapObject.isPublicTransportStop();
  }

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    mViewModel = new ViewModelProvider(requireActivity()).get(PlacePageViewModel.class);
    return inflater.inflate(R.layout.hvv_place_page_departures, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    mFrame = view;
    mTvTitle = view.findViewById(R.id.hvv_departures_title);
    mTvSubtitle = view.findViewById(R.id.hvv_departures_subtitle);
    mSubtitleColors = mTvSubtitle.getTextColors();
    mProgress = view.findViewById(R.id.hvv_departures_progress);
    mIvExpand = view.findViewById(R.id.hvv_departures_expand);
    mRows = view.findViewById(R.id.hvv_departures_rows);
    mTvMessage = view.findViewById(R.id.hvv_departures_message);
    mTvCredit = view.findViewById(R.id.hvv_departures_credit);
    mTvCredit.setOnClickListener(v -> {
      if (mSource != null)
        Utils.openUrl(requireContext(), mSource.getCreditUrl());
    });

    final View header = view.findViewById(R.id.hvv_departures_header);
    header.setOnClickListener(v -> onHeaderClicked());
    header.setOnLongClickListener(v -> {
      changeCredentials();
      return true;
    });
    render();
  }

  @Override
  public void onDestroyView()
  {
    super.onDestroyView();
    mFrame = null;
  }

  @Override
  public void onStart()
  {
    super.onStart();
    mStarted = true;
    mViewModel.getMapObject().observe(requireActivity(), this);
  }

  @Override
  public void onStop()
  {
    super.onStop();
    mStarted = false;
    mViewModel.getMapObject().removeObserver(this);
    mHandler.removeCallbacks(mRefreshTask);
    // Answers that arrive while the section is off screen are dropped; onStart asks again.
    mGeneration++;
    mLoading = false;
  }

  @Override
  public void onChanged(@Nullable MapObject mapObject)
  {
    if (mapObject == null)
      return;
    if (!isShownFor(mapObject))
    {
      // The place page removes this section for other objects; until it has done so, show nothing.
      resetStop(null, null);
      render();
      return;
    }

    final String key = HvvDepartures.stopKey(mapObject);
    if (key.equals(mStopKey))
      mStop = mapObject;
    else
      resetStop(mapObject, key);

    final long age = System.currentTimeMillis() - mUpdatedAtMillis;
    if (mLoading)
      render();
    else if (mDepartures != null && mError == null && age < refreshIntervalMs())
    {
      // Back on screen shortly after the last update: show it and refresh on the usual schedule.
      render();
      scheduleRefresh(refreshIntervalMs() - age);
    }
    else
      load();
  }

  private void resetStop(@Nullable MapObject stop, @Nullable String key)
  {
    mHandler.removeCallbacks(mRefreshTask);
    mGeneration++;
    mStop = stop;
    mStopKey = key;
    mSource = null;
    mStation = null;
    mStationSearched = false;
    mDepartures = null;
    mUpdatedAtMillis = 0;
    mError = null;
    mLoading = false;
    mExpanded = false;
    mLineColors = stop == null ? new HashMap<>() : readLineColors();
  }

  /** Reads the colors of the route relations through the stop that the place page has just opened. */
  @NonNull
  private static Map<String, Integer> readLineColors()
  {
    final Map<String, Integer> colors = new HashMap<>();
    final RouteInfo[] routes = Framework.nativeGetActiveObjectRoutes();
    if (routes == null)
      return colors;
    for (RouteInfo route : routes)
    {
      if (route.hasColor() && !route.getRef().isEmpty())
        colors.put(route.getRef(), route.getColor());
    }
    return colors;
  }

  private long refreshIntervalMs()
  {
    return mSource == null ? RATE_LIMIT_BACKOFF_MS : mSource.getRefreshIntervalMs();
  }

  private void scheduleRefresh(long delayMillis)
  {
    mHandler.removeCallbacks(mRefreshTask);
    mHandler.postDelayed(mRefreshTask, Math.max(0, delayMillis));
  }

  private void load()
  {
    mHandler.removeCallbacks(mRefreshTask);
    if (!mStarted || mStop == null || mStopKey == null || !isAdded())
      return;

    if (mSource == null)
      mSource = TransitSource.forPlace(requireContext(), mStop.getLat(), mStop.getLon());
    mLoading = true;
    render();

    final int generation = ++mGeneration;
    final String stopKey = mStopKey;
    final double lat = mStop.getLat();
    final double lon = mStop.getLon();
    final String stopName = mStop.getTitle();
    final GtiStation knownStation = mStation;
    final boolean stationSearched = mStationSearched;
    final TransitSource source = mSource;
    HvvDepartures.execute(() -> {
      Board board = Board.ask(source, stopKey, lat, lon, stopName, knownStation, stationSearched);
      // A city doesn't have to know every stop, or any departures at all.
      if (TransitSource.isCity(source) && board.isUseless())
        board = Board.ask(TransitSource.transitous(), stopKey, lat, lon, stopName, null, false);
      final Board found = board;
      UiThread.run(() -> onLoaded(generation, found));
    });
  }

  private void onLoaded(int generation, @NonNull Board board)
  {
    if (generation != mGeneration || mFrame == null)
      return;

    mLoading = false;
    mSource = board.mSource;
    mStation = board.mStation;
    mStationSearched = board.mIsSearched;
    mError = board.mError;
    if (board.mDepartures != null)
    {
      mDepartures = board.mDepartures;
      mUpdatedAtMillis = System.currentTimeMillis();
    }
    render();

    if (!mStarted)
      return;
    if (mError == null)
    {
      if (mStation != null)
        scheduleRefresh(refreshIntervalMs());
    }
    else if (mError.getKind() == GtiException.Kind.RATE_LIMIT)
      scheduleRefresh(RATE_LIMIT_BACKOFF_MS);
    else if (mError.getKind() != GtiException.Kind.AUTH)
      scheduleRefresh(refreshIntervalMs());
  }

  private void onHeaderClicked()
  {
    if (mError != null && mError.getKind() == GtiException.Kind.AUTH)
      changeCredentials();
    else if (mError == null && mDepartures != null && mDepartures.size() > ROWS_COLLAPSED)
    {
      mExpanded = !mExpanded;
      render();
    }
    else if (canShowTimetable())
      showTimetable();
    else if (!mLoading)
      load();
  }

  private void changeCredentials()
  {
    if (mStop != null)
      HvvCredentialsDialog.show(requireContext(), mStop.getLat(), mStop.getLon(), this::onCredentialsChanged);
  }

  /** Whether the board shows the timetable in the app. */
  private boolean isOffline()
  {
    return mSource != null && OfflineSource.ID.equals(mSource.getId());
  }

  /** Whether the server couldn't be reached at a stop where the timetable in the app has the departures. */
  private boolean canShowTimetable()
  {
    return mStop != null && mError != null && mError.getKind() == GtiException.Kind.NETWORK && !isOffline()
        && OfflineSource.hasDepartures(requireContext(), mStop.getLat(), mStop.getLon());
  }

  /** Shows the departures from the timetable in the app. The search for the station starts over in it. */
  private void showTimetable()
  {
    mHandler.removeCallbacks(mRefreshTask);
    mGeneration++;
    mSource = TransitSource.offline(requireContext());
    mStation = null;
    mStationSearched = false;
    mDepartures = null;
    mUpdatedAtMillis = 0;
    mError = null;
    mLoading = false;
    mExpanded = false;
    load();
    render();
  }

  private void render()
  {
    if (mFrame == null)
      return;
    // Hidden while there is no stop, and for good once the source has said that it has no station near this one.
    if (mStop == null || (mStationSearched && mStation == null && mError == null))
    {
      UiUtils.hide(mFrame);
      return;
    }

    UiUtils.show(mFrame);
    mRows.removeAllViews();
    UiUtils.hide(mTvMessage, mIvExpand);
    UiUtils.showIf(mLoading && mDepartures == null, mProgress);
    // The sources ask to be credited wherever their data is shown.
    if (mDepartures != null && mSource != null)
      UiUtils.setTextAndShow(mTvCredit, getString(R.string.hvv_data_credit, mSource.getCreditName()));
    else
      UiUtils.hide(mTvCredit);

    mTvTitle.setText(R.string.hvv_departures_title);
    if (mDepartures == null)
    {
      if (mError != null)
        setSubtitle(canShowTimetable() ? getString(R.string.hvv_departures_error_offline)
                                       : HvvUi.errorText(requireContext(), mError), true);
      else if (mStation == null)
        setSubtitle(getString(isOffline() ? R.string.hvv_departures_loading_offline : R.string.hvv_departures_loading),
                    false);
      else
        setSubtitle(stationText(), false);
      return;
    }

    if (mError == null)
      setSubtitle(stationText(), false);
    else
    {
      // Keep the last board on screen, but say how old it is.
      final String stationName = mStation == null ? "" : mStation.getName();
      final String time = DateFormat.getTimeFormat(requireContext()).format(new Date(mUpdatedAtMillis));
      setSubtitle(getString(canShowTimetable() ? R.string.hvv_departures_stale_offline : R.string.hvv_departures_stale,
                            stationName, time), true);
    }

    if (mDepartures.isEmpty())
    {
      UiUtils.setTextAndShow(mTvMessage, getString(R.string.hvv_departures_empty));
      return;
    }

    final int count = Math.min(mDepartures.size(), mExpanded ? ROWS_EXPANDED : ROWS_COLLAPSED);
    final LayoutInflater inflater = LayoutInflater.from(requireContext());
    for (int i = 0; i < count; i++)
      mRows.addView(createRow(inflater, mDepartures.get(i)));

    if (mDepartures.size() > ROWS_COLLAPSED)
    {
      mIvExpand.setImageResource(mExpanded ? R.drawable.ic_expand_less : R.drawable.ic_expand_more);
      UiUtils.show(mIvExpand);
    }
  }

  /** The station's name, marked when the departures come from the timetable in the app. */
  @NonNull
  private String stationText()
  {
    final String name = mStation == null ? "" : mStation.getName();
    return isOffline() ? getString(R.string.hvv_departures_offline, name) : name;
  }

  private void setSubtitle(@NonNull String text, boolean isError)
  {
    if (isError)
      mTvSubtitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.base_red));
    else
      mTvSubtitle.setTextColor(mSubtitleColors);
    UiUtils.setTextAndHideIfEmpty(mTvSubtitle, text);
  }

  @NonNull
  private View createRow(@NonNull LayoutInflater inflater, @NonNull GtiDeparture departure)
  {
    final View row = inflater.inflate(R.layout.hvv_departure_row, mRows, false);
    final TextView line = row.findViewById(R.id.hvv_line);
    final TextView direction = row.findViewById(R.id.hvv_direction);
    final TextView platform = row.findViewById(R.id.hvv_platform);
    final TextView time = row.findViewById(R.id.hvv_time);
    final TextView delay = row.findViewById(R.id.hvv_delay);

    HvvUi.styleBadge(line, departure.getLine(), lineColor(departure));
    direction.setText(departure.getDirection() == null ? "" : departure.getDirection());
    UiUtils.setTextAndHideIfEmpty(platform, departure.getPlatform());

    if (departure.isCancelled())
    {
      direction.setPaintFlags(direction.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
      time.setText(R.string.hvv_departures_cancelled);
      time.setTextColor(ContextCompat.getColor(requireContext(), R.color.base_red));
      UiUtils.hide(delay);
      return row;
    }

    final int minutes = departure.getExpectedMinutes();
    time.setText(minutes <= 0 ? getString(R.string.hvv_departures_now)
                               : getString(R.string.hvv_departures_minutes, minutes));
    final int delayMinutes = departure.getDelayMinutes();
    if (delayMinutes > 0)
      UiUtils.setTextAndShow(delay, getString(R.string.hvv_departures_delay, delayMinutes));
    else
      UiUtils.hide(delay);
    return row;
  }

  /**
   * The line's color from the source if it gives one, then from OpenStreetMap if the stop's route relations have
   * one, else HVV's or one by type.
   */
  private int lineColor(@NonNull GtiDeparture departure)
  {
    if (departure.getColor() != 0)
      return departure.getColor();
    final Integer osmColor = mLineColors.get(departure.getLine());
    if (osmColor != null)
      return osmColor;
    return HvvUi.lineColor(departure.getLine(), departure.getSimpleType());
  }

  private void onCredentialsChanged()
  {
    mHandler.removeCallbacks(mRefreshTask);
    mGeneration++;
    mSource = null;
    mStation = null;
    mStationSearched = false;
    mError = null;
    mDepartures = null;
    mUpdatedAtMillis = 0;
    mLoading = false;
    mExpanded = false;
    load();
    // load() returns early while the section is off screen; still show the new state.
    render();
  }
}
