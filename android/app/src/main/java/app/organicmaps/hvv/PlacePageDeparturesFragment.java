package app.organicmaps.hvv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.widget.placepage.RouteInfo;
import app.organicmaps.util.UiUtils;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Live HVV departures for the stop shown in the place page, taken from Hochbahn's Geofox GTI.
 *
 * <p>The section sits in the place page preview, right under the lines that serve the stop. It looks for the GTI
 * station within a few hundred metres of the stop, lists the next departures with their delays and refreshes every
 * 30 seconds while it is on screen. Where GTI has no station it stays hidden. Tapping the header expands the list,
 * retries after an error or asks for the credentials; a long press always opens the credentials dialog.
 */
public class PlacePageDeparturesFragment extends Fragment implements Observer<MapObject>
{
  public static final String TAG = "HVV_DEPARTURES_FRAGMENT_TAG";

  private static final long REFRESH_INTERVAL_MS = 30_000;
  private static final long RATE_LIMIT_BACKOFF_MS = 120_000;
  private static final int ROWS_COLLAPSED = 4;
  private static final int ROWS_EXPANDED = 12;
  private static final int LOOK_AHEAD_MINUTES = 120;
  private static final float BADGE_CORNER_RADIUS_DP = 4;

  // Badge colours for lines that have no colour in OpenStreetMap.
  private static final int COLOR_U_BAHN = 0xFF1565C0;
  private static final int COLOR_S_BAHN = 0xFF2E7D32;
  private static final int COLOR_OTHER_TRAIN = 0xFF546E7A;
  private static final int COLOR_BUS = 0xFFC62828;
  private static final int COLOR_FERRY = 0xFF0277BD;
  private static final int COLOR_OTHER = 0xFF455A64;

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

  @Nullable
  private MapObject mStop;
  @Nullable
  private String mStopKey;
  /** Line colours from OpenStreetMap's route relations through the stop, keyed by line name. */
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
  private boolean mNeedsCredentials;
  private boolean mLoading;
  private boolean mExpanded;
  private boolean mStarted;
  /** Grows with every request and every change of stop, so that late answers for an old request are dropped. */
  private int mGeneration;

  /** Whether the place page should carry this section for the given object at all. */
  public static boolean isShownFor(@Nullable MapObject mapObject)
  {
    return mapObject != null && mapObject.isPublicTransportStop()
        && HvvDepartures.isInArea(mapObject.getLat(), mapObject.getLon());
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

    final View header = view.findViewById(R.id.hvv_departures_header);
    header.setOnClickListener(v -> onHeaderClicked());
    header.setOnLongClickListener(v -> {
      showCredentialsDialog();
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
    else if (mDepartures != null && mError == null && age < REFRESH_INTERVAL_MS)
    {
      // Back on screen shortly after the last update: show it and refresh on the usual schedule.
      render();
      scheduleRefresh(REFRESH_INTERVAL_MS - age);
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
    mStation = null;
    mStationSearched = false;
    mDepartures = null;
    mUpdatedAtMillis = 0;
    mError = null;
    mLoading = false;
    mExpanded = false;
    mLineColors = stop == null ? new HashMap<>() : readLineColors();
  }

  /** Reads the colours of the route relations through the stop that the place page has just opened. */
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

    final GtiCredentials credentials = GtiCredentials.load(requireContext());
    if (credentials == null)
    {
      mNeedsCredentials = true;
      mLoading = false;
      render();
      return;
    }
    mNeedsCredentials = false;
    mLoading = true;
    render();

    final int generation = ++mGeneration;
    final String stopKey = mStopKey;
    final double lat = mStop.getLat();
    final double lon = mStop.getLon();
    final String stopName = mStop.getTitle();
    final GtiStation knownStation = mStation;
    final boolean stationSearched = mStationSearched;
    final String language = HvvDepartures.gtiLanguage();
    HvvDepartures.execute(() -> {
      final GtiClient client = new GtiClient(credentials.getUser(), credentials.getPassword(), language);
      GtiStation station = knownStation;
      boolean searched = false;
      List<GtiDeparture> departures = null;
      GtiException error = null;
      try
      {
        if (!stationSearched)
        {
          station = HvvDepartures.findStation(client, stopKey, lat, lon, stopName);
          searched = true;
        }
        if (station != null)
          departures = client.getDepartures(station, ROWS_EXPANDED, LOOK_AHEAD_MINUTES);
      }
      catch (GtiException e)
      {
        error = e;
      }
      final GtiStation foundStation = station;
      final boolean foundSearched = searched;
      final List<GtiDeparture> foundDepartures = departures;
      final GtiException foundError = error;
      UiThread.run(() -> onLoaded(generation, foundStation, foundSearched, foundDepartures, foundError));
    });
  }

  private void onLoaded(int generation, @Nullable GtiStation station, boolean stationSearched,
                        @Nullable List<GtiDeparture> departures, @Nullable GtiException error)
  {
    if (generation != mGeneration || mFrame == null)
      return;

    mLoading = false;
    if (stationSearched)
    {
      mStation = station;
      mStationSearched = true;
    }
    if (error == null)
    {
      mError = null;
      if (departures != null)
      {
        mDepartures = departures;
        mUpdatedAtMillis = System.currentTimeMillis();
      }
    }
    else
    {
      mError = error;
    }
    render();

    if (!mStarted)
      return;
    if (error == null)
    {
      if (mStation != null)
        scheduleRefresh(REFRESH_INTERVAL_MS);
    }
    else if (error.getKind() == GtiException.Kind.RATE_LIMIT)
      scheduleRefresh(RATE_LIMIT_BACKOFF_MS);
    else if (error.getKind() != GtiException.Kind.AUTH)
      scheduleRefresh(REFRESH_INTERVAL_MS);
  }

  private void onHeaderClicked()
  {
    if (mNeedsCredentials || (mError != null && mError.getKind() == GtiException.Kind.AUTH))
      showCredentialsDialog();
    else if (mError == null && mDepartures != null && mDepartures.size() > ROWS_COLLAPSED)
    {
      mExpanded = !mExpanded;
      render();
    }
    else if (!mLoading)
      load();
  }

  private void render()
  {
    if (mFrame == null)
      return;
    // Hidden while there is no stop, and for good once GTI has said that it has no station near this one.
    if (mStop == null || (mStationSearched && mStation == null && mError == null))
    {
      UiUtils.hide(mFrame);
      return;
    }

    UiUtils.show(mFrame);
    mRows.removeAllViews();
    UiUtils.hide(mTvMessage, mIvExpand);
    UiUtils.showIf(mLoading && mDepartures == null, mProgress);

    if (mNeedsCredentials)
    {
      mTvTitle.setText(R.string.hvv_departures_setup);
      setSubtitle(getString(R.string.hvv_departures_setup_hint), false);
      return;
    }

    mTvTitle.setText(R.string.hvv_departures_title);
    if (mDepartures == null)
    {
      if (mError != null)
        setSubtitle(errorText(mError), true);
      else
        setSubtitle(mStation == null ? getString(R.string.hvv_departures_loading) : mStation.getName(), false);
      return;
    }

    final String stationName = mStation == null ? "" : mStation.getName();
    if (mError == null)
      setSubtitle(stationName, false);
    else
    {
      // Keep the last board on screen, but say how old it is.
      final String time = DateFormat.getTimeFormat(requireContext()).format(new Date(mUpdatedAtMillis));
      setSubtitle(getString(R.string.hvv_departures_stale, stationName, time), true);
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

  private void setSubtitle(@NonNull String text, boolean isError)
  {
    if (isError)
      mTvSubtitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.base_red));
    else
      mTvSubtitle.setTextColor(mSubtitleColors);
    UiUtils.setTextAndHideIfEmpty(mTvSubtitle, text);
  }

  @NonNull
  private String errorText(@NonNull GtiException error)
  {
    switch (error.getKind())
    {
    case AUTH: return getString(R.string.hvv_departures_error_auth);
    case RATE_LIMIT: return getString(R.string.hvv_departures_error_rate);
    case NETWORK: return getString(R.string.hvv_departures_error_network);
    default:
      final String message = error.getMessage();
      return getString(R.string.hvv_departures_error_server, message == null ? "?" : message);
    }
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

    final int color = lineColor(departure);
    final GradientDrawable badge = new GradientDrawable();
    badge.setCornerRadius(BADGE_CORNER_RADIUS_DP * getResources().getDisplayMetrics().density);
    badge.setColor(color);
    line.setBackground(badge);
    line.setTextColor(ColorUtils.calculateLuminance(color) > 0.5 ? Color.BLACK : Color.WHITE);
    line.setText(departure.getLine());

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

  /** The line's colour from OpenStreetMap if the stop's route relations have one, else a colour by vehicle type. */
  private int lineColor(@NonNull GtiDeparture departure)
  {
    final Integer osmColor = mLineColors.get(departure.getLine());
    if (osmColor != null)
      return osmColor;

    final String type = departure.getSimpleType();
    if ("SHIP".equals(type))
      return COLOR_FERRY;
    if ("BUS".equals(type))
      return COLOR_BUS;
    if ("TRAIN".equals(type))
    {
      final String line = departure.getLine();
      if (line.matches("U\\d+"))
        return COLOR_U_BAHN;
      if (line.matches("S\\d+"))
        return COLOR_S_BAHN;
      return COLOR_OTHER_TRAIN;
    }
    return COLOR_OTHER;
  }

  private void showCredentialsDialog()
  {
    final Context context = requireContext();
    final View view = LayoutInflater.from(context).inflate(R.layout.hvv_credentials_dialog, null);
    final EditText user = view.findViewById(R.id.hvv_credentials_user);
    final EditText password = view.findViewById(R.id.hvv_credentials_password);
    final TextView error = view.findViewById(R.id.hvv_credentials_error);
    final String savedUser = GtiCredentials.loadUser(context);
    if (savedUser != null)
      user.setText(savedUser);

    final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
                                                   .setTitle(R.string.hvv_credentials_title)
                                                   .setView(view)
                                                   .setPositiveButton(R.string.save, null)
                                                   .setNegativeButton(R.string.cancel, null);
    if (savedUser != null)
    {
      builder.setNeutralButton(R.string.delete, (dialog, which) -> {
        GtiCredentials.clear(context);
        onCredentialsChanged();
      });
    }
    final AlertDialog dialog = builder.show();
    // Attached after show() so that a failed check keeps the dialog open instead of closing it.
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      final String newUser = textOf(user).trim();
      final String newPassword = textOf(password);
      if (newUser.isEmpty() || newPassword.isEmpty())
      {
        UiUtils.setTextAndShow(error, context.getString(R.string.hvv_credentials_missing));
        return;
      }
      if (!GtiCredentials.save(context, newUser, newPassword))
      {
        UiUtils.setTextAndShow(error, context.getString(R.string.hvv_credentials_not_saved));
        return;
      }
      dialog.dismiss();
      onCredentialsChanged();
    });
  }

  @NonNull
  private static String textOf(@NonNull EditText field)
  {
    final Editable text = field.getText();
    return text == null ? "" : text.toString();
  }

  private void onCredentialsChanged()
  {
    mHandler.removeCallbacks(mRefreshTask);
    mGeneration++;
    mError = null;
    mDepartures = null;
    mUpdatedAtMillis = 0;
    mNeedsCredentials = false;
    mLoading = false;
    mExpanded = false;
    load();
    // load() returns early while the section is off screen; still show the new state.
    render();
  }
}
