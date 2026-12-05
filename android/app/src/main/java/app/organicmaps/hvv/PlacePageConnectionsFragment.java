package app.organicmaps.hvv;

import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.location.Location;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * HVV connections from the user's position to the place shown in the place page, found with Hochbahn's Geofox GTI
 * when there is a login and with Transitous when there isn't.
 *
 * <p>The section sits in the place page preview of every place in the HVV area and only searches when its header is
 * tapped. It lists the next connections. Tapping one draws it on the map and lists its legs, and tapping it again
 * removes it from the map. The connection on the map can be followed from a row under it. A long press on the header
 * opens the credentials dialog.
 */
public class PlacePageConnectionsFragment extends Fragment implements Observer<MapObject>, HvvConnections.Listener
{
  public static final String TAG = "HVV_CONNECTIONS_FRAGMENT_TAG";

  /** How often the "in 4 min" figures are brought up to date while the section is on screen. */
  private static final long TICK_MS = 30_000;
  private static final int MAX_BADGES = 5;
  /** A connection that left longer ago than this gets no "in … min". */
  private static final long DEPARTED_SLACK_MS = 60_000;
  private static final String SEPARATOR = " · ";

  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = new Runnable() {
    @Override
    public void run()
    {
      render();
      mHandler.postDelayed(this, TICK_MS);
    }
  };

  private PlacePageViewModel mViewModel;

  @Nullable
  private View mFrame;
  private TextView mTvSubtitle;
  private ColorStateList mSubtitleColors;
  private ProgressBar mProgress;
  private LinearLayout mRows;
  private TextView mTvMessage;
  private TextView mTvCredit;

  @Nullable
  private MapObject mPlace;
  @Nullable
  private String mPlaceKey;
  /** Why the last tap did not start a search, such as an unknown position, or 0. */
  @StringRes
  private int mNotice;

  /** Whether the place page should carry this section for the given object at all. */
  public static boolean isShownFor(@Nullable MapObject mapObject)
  {
    return mapObject != null && !mapObject.isMyPosition() && !mapObject.isTrack() && !mapObject.isTrackRecording()
        && HvvDepartures.isInArea(mapObject.getLat(), mapObject.getLon());
  }

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    mViewModel = new ViewModelProvider(requireActivity()).get(PlacePageViewModel.class);
    return inflater.inflate(R.layout.hvv_place_page_connections, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    mFrame = view;
    mTvSubtitle = view.findViewById(R.id.hvv_connections_subtitle);
    mSubtitleColors = mTvSubtitle.getTextColors();
    mProgress = view.findViewById(R.id.hvv_connections_progress);
    mRows = view.findViewById(R.id.hvv_connections_rows);
    mTvMessage = view.findViewById(R.id.hvv_connections_message);
    mTvCredit = view.findViewById(R.id.hvv_connections_credit);
    mTvCredit.setOnClickListener(v -> {
      final String url = HvvConnections.getCreditUrl();
      if (url != null)
        Utils.openUrl(requireContext(), url);
    });

    final View header = view.findViewById(R.id.hvv_connections_header);
    header.setOnClickListener(v -> onHeaderClicked());
    header.setOnLongClickListener(v -> {
      HvvCredentialsDialog.show(requireContext(), this::onCredentialsChanged);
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
    mViewModel.getMapObject().observe(requireActivity(), this);
    HvvConnections.addListener(this);
    mHandler.postDelayed(mTick, TICK_MS);
  }

  @Override
  public void onStop()
  {
    super.onStop();
    mViewModel.getMapObject().removeObserver(this);
    HvvConnections.removeListener(this);
    mHandler.removeCallbacks(mTick);
  }

  @Override
  public void onChanged(@Nullable MapObject mapObject)
  {
    if (mapObject == null)
      return;
    if (!isShownFor(mapObject))
    {
      // The place page removes this section for other objects; until it has done so, show nothing.
      mPlace = null;
      mPlaceKey = null;
      render();
      return;
    }

    final String key = HvvDepartures.stopKey(mapObject);
    if (!key.equals(mPlaceKey))
      mNotice = 0;
    mPlace = mapObject;
    mPlaceKey = key;
    render();
  }

  @Override
  public void onConnectionsChanged()
  {
    render();
  }

  private void onHeaderClicked()
  {
    if (mPlace == null || (HvvConnections.isFor(mPlaceKey) && HvvConnections.isLoading()))
      return;
    final GtiException error = HvvConnections.isFor(mPlaceKey) ? HvvConnections.getError() : null;
    if (error != null && error.getKind() == GtiException.Kind.AUTH)
      HvvCredentialsDialog.show(requireContext(), this::onCredentialsChanged);
    else
      search();
  }

  /** Searches right away with the new credentials, since the tap that asked for them was meant to search. */
  private void onCredentialsChanged()
  {
    if (isAdded() && mPlace != null)
      search();
  }

  private void search()
  {
    final MapObject place = mPlace;
    final String placeKey = mPlaceKey;
    if (place == null || placeKey == null)
      return;

    final Location location = MwmApplication.from(requireContext()).getLocationHelper().getSavedLocation();
    if (location == null)
      mNotice = R.string.hvv_connections_no_location;
    else if (!HvvDepartures.isInArea(location.getLatitude(), location.getLongitude()))
      mNotice = R.string.hvv_connections_outside;
    else
    {
      mNotice = 0;
      final TransitSource.Destination to = new TransitSource.Destination(
          placeKey, place.getLat(), place.getLon(), place.getTitle(), place.isPublicTransportStop());
      // The search reports back through onConnectionsChanged().
      HvvConnections.search(TransitSource.current(requireContext()), to, location.getLatitude(),
                            location.getLongitude());
      return;
    }
    render();
  }

  private void render()
  {
    if (mFrame == null)
      return;
    if (mPlace == null)
    {
      UiUtils.hide(mFrame);
      return;
    }

    UiUtils.show(mFrame);
    mRows.removeAllViews();
    UiUtils.hide(mTvMessage, mTvCredit);

    final boolean ours = HvvConnections.isFor(mPlaceKey);
    final boolean loading = ours && HvvConnections.isLoading();
    final List<GtiRoute> routes = ours ? HvvConnections.getRoutes() : null;
    final GtiException error = ours ? HvvConnections.getError() : null;
    UiUtils.showIf(loading, mProgress);

    if (mNotice != 0)
      setSubtitle(getString(mNotice), true);
    else if (loading)
      setSubtitle(getString(R.string.hvv_connections_loading), false);
    else if (error != null)
      setSubtitle(errorText(error), true);
    else if (routes != null)
    {
      final Date searchedAt = new Date(HvvConnections.getSearchedAtMillis());
      final String time = DateFormat.getTimeFormat(requireContext()).format(searchedAt);
      setSubtitle(getString(R.string.hvv_connections_from_here_at, time), false);
    }
    else
      setSubtitle(getString(R.string.hvv_connections_from_here), false);

    if (routes == null)
      return;
    // The sources ask to be credited wherever their data is shown.
    final String creditName = HvvConnections.getCreditName();
    if (creditName != null)
      UiUtils.setTextAndShow(mTvCredit, getString(R.string.hvv_data_credit, creditName));
    if (routes.isEmpty())
    {
      UiUtils.setTextAndShow(mTvMessage, getString(R.string.hvv_connections_none));
      return;
    }

    // While a connection is on the map, it stands alone with its legs under it.
    final int selected = HvvConnections.getSelected();
    final LayoutInflater inflater = LayoutInflater.from(requireContext());
    for (int i = 0; i < routes.size(); i++)
    {
      if (selected >= 0 && i != selected)
        continue;
      mRows.addView(createConnectionRow(inflater, routes.get(i), i, i == selected));
      if (i == selected)
      {
        mRows.addView(createFollowRow(inflater, routes.get(i)));
        for (GtiLeg leg : routes.get(i).getLegs())
          mRows.addView(createLegRow(inflater, leg));
      }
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
    case NO_ROUTE: return getString(R.string.hvv_connections_none);
    case RATE_LIMIT: return getString(R.string.hvv_connections_error_rate);
    default: return HvvUi.errorText(requireContext(), error);
    }
  }

  @NonNull
  private View createConnectionRow(@NonNull LayoutInflater inflater, @NonNull GtiRoute route, int index,
                                   boolean selected)
  {
    final View row = inflater.inflate(R.layout.hvv_connection_row, mRows, false);
    final LinearLayout badges = row.findViewById(R.id.hvv_connection_badges);
    final TextView summary = row.findViewById(R.id.hvv_connection_summary);
    final TextView leave = row.findViewById(R.id.hvv_connection_leave);
    final TextView delay = row.findViewById(R.id.hvv_connection_delay);
    final ImageView chevron = row.findViewById(R.id.hvv_connection_chevron);

    final List<GtiLeg> rides = route.getRides();
    for (int i = 0; i < Math.min(rides.size(), MAX_BADGES); i++)
    {
      final GtiLeg ride = rides.get(i);
      final String line = ride.getLine();
      if (line == null)
        continue;
      final TextView badge = (TextView) inflater.inflate(R.layout.hvv_line_badge, badges, false);
      HvvUi.styleBadge(badge, line, HvvUi.colorOf(ride, line));
      badges.addView(badge);
    }
    // A connection on foot only, which GTI suggests when the place is close by.
    UiUtils.showIf(rides.isEmpty(), row.findViewById(R.id.hvv_connection_walk));

    summary.setText(summaryText(route));
    if (route.isCancelled())
    {
      leave.setText(R.string.hvv_departures_cancelled);
      leave.setTextColor(ContextCompat.getColor(requireContext(), R.color.base_red));
    }
    else
      UiUtils.setTextAndHideIfEmpty(leave, leaveText(route.getStartMillis()));

    final int delayMinutes = rides.isEmpty() ? 0 : rides.get(0).getDepartureDelayMinutes();
    if (delayMinutes > 0 && !route.isCancelled())
      UiUtils.setTextAndShow(delay, getString(R.string.hvv_departures_delay, delayMinutes));

    chevron.setImageResource(selected ? R.drawable.ic_expand_less : R.drawable.ic_expand_more);
    row.setOnClickListener(v -> HvvConnections.toggle(index));
    return row;
  }

  @NonNull
  private View createFollowRow(@NonNull LayoutInflater inflater, @NonNull GtiRoute route)
  {
    final View row = inflater.inflate(R.layout.hvv_follow_row, mRows, false);
    final boolean following = HvvTripService.isFollowing(route);
    final ImageView icon = row.findViewById(R.id.hvv_follow_icon);
    final TextView text = row.findViewById(R.id.hvv_follow_text);
    icon.setImageResource(following ? R.drawable.ic_close : R.drawable.ic_follow);
    text.setText(following ? R.string.hvv_follow_stop : R.string.hvv_follow);
    row.setOnClickListener(v -> onFollowClicked(route));
    return row;
  }

  private void onFollowClicked(@NonNull GtiRoute route)
  {
    if (HvvTripService.isFollowing(route))
    {
      HvvTripService.stop(requireContext());
      return;
    }
    // The alerts are notifications, which Android 13 and later only show with the user's permission.
    if (requireActivity() instanceof MwmActivity)
      ((MwmActivity) requireActivity()).requestPostNotificationsPermission();
    // The section updates through onConnectionsChanged().
    HvvConnections.follow(requireContext());
  }

  /** For example "14:39 – 15:06 · 27 min · 1 change". */
  @NonNull
  private String summaryText(@NonNull GtiRoute route)
  {
    final List<String> parts = new ArrayList<>();
    final long start = route.getStartMillis();
    final long end = route.getEndMillis();
    if (start != GtiLeg.UNKNOWN_TIME && end != GtiLeg.UNKNOWN_TIME)
    {
      parts.add(getString(R.string.hvv_connections_times, HvvUi.formatHamburgTime(requireContext(), start),
                          HvvUi.formatHamburgTime(requireContext(), end)));
    }
    final int duration = route.getDurationMinutes();
    if (duration >= 0)
      parts.add(getString(R.string.hvv_departures_minutes, duration));
    final int changes = route.getChanges();
    if (!route.getRides().isEmpty())
    {
      parts.add(changes == 0 ? getString(R.string.hvv_connections_direct)
                             : getResources().getQuantityString(R.plurals.hvv_connections_changes, changes, changes));
    }
    return TextUtils.join(SEPARATOR, parts);
  }

  /** How soon to set off, such as "in 4 min", or nothing for a connection that has already left. */
  @NonNull
  private String leaveText(long startMillis)
  {
    if (startMillis == GtiLeg.UNKNOWN_TIME)
      return "";
    final long untilStart = startMillis - System.currentTimeMillis();
    if (untilStart < -DEPARTED_SLACK_MS)
      return "";
    final long minutes = untilStart / 60_000;
    return minutes <= 0 ? getString(R.string.hvv_departures_now)
                        : getString(R.string.hvv_connections_leave_in, (int) minutes);
  }

  @NonNull
  private View createLegRow(@NonNull LayoutInflater inflater, @NonNull GtiLeg leg)
  {
    final View row = inflater.inflate(R.layout.hvv_leg_row, mRows, false);
    final TextView badge = row.findViewById(R.id.hvv_leg_line);
    final ImageView walk = row.findViewById(R.id.hvv_leg_walk);
    final TextView title = row.findViewById(R.id.hvv_leg_title);
    final TextView detail = row.findViewById(R.id.hvv_leg_detail);

    final String line = leg.getLine();
    if (leg.isRide() && line != null)
    {
      HvvUi.styleBadge(badge, line, HvvUi.colorOf(leg, line));
      UiUtils.show(badge);
      final String direction = leg.getDirection();
      title.setText(direction == null ? line : direction);
      if (leg.isCancelled())
        title.setPaintFlags(title.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
      UiUtils.setTextAndShow(detail, rideDetail(leg));
    }
    else
    {
      UiUtils.show(walk);
      title.setText(walkTitle(leg));
      final String to = leg.getToName();
      UiUtils.setTextAndHideIfEmpty(detail, to == null ? "" : getString(R.string.hvv_leg_to, to));
    }
    return row;
  }

  @NonNull
  private String walkTitle(@NonNull GtiLeg leg)
  {
    final int minutes = leg.getDurationMinutes();
    switch (leg.getType())
    {
    case "CHANGE_SAME_PLATFORM": return getString(R.string.hvv_leg_change_same_platform);
    case "CHANGE":
      return minutes > 0 ? getString(R.string.hvv_leg_change_minutes, minutes) : getString(R.string.hvv_leg_change);
    default: return minutes > 0 ? getString(R.string.hvv_leg_walk, minutes) : getString(R.string.hvv_leg_walk_short);
    }
  }

  /** Two lines: when and where the ride begins, with the platform, and when and where it ends. */
  @NonNull
  private CharSequence rideDetail(@NonNull GtiLeg leg)
  {
    final SpannableStringBuilder text = new SpannableStringBuilder();
    appendStop(text, leg.getDepartureMillis(), leg.getDepartureDelayMinutes(), leg.getFromName(), leg.getPlatform());
    text.append('\n');
    appendStop(text, leg.getArrivalMillis(), leg.getArrivalDelayMinutes(), leg.getToName(), null);
    if (leg.isCancelled())
    {
      text.append('\n');
      appendRed(text, getString(R.string.hvv_departures_cancelled));
    }
    return text;
  }

  private void appendStop(@NonNull SpannableStringBuilder text, long millis, int delayMinutes, @Nullable String name,
                          @Nullable String platform)
  {
    if (millis != GtiLeg.UNKNOWN_TIME)
    {
      text.append(HvvUi.formatHamburgTime(requireContext(), millis));
      if (delayMinutes > 0)
      {
        text.append(' ');
        appendRed(text, getString(R.string.hvv_departures_delay, delayMinutes));
      }
      text.append(' ');
    }
    if (name != null)
      text.append(name);
    if (platform != null)
      text.append(SEPARATOR).append(platform);
  }

  private void appendRed(@NonNull SpannableStringBuilder text, @NonNull String part)
  {
    final int start = text.length();
    text.append(part);
    text.setSpan(new ForegroundColorSpan(ContextCompat.getColor(requireContext(), R.color.base_red)), start,
                 text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }
}
