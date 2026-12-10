package app.organicmaps.hvv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import java.util.List;

/**
 * The HVV connections in the public transport tab of route planning. They take the place of the app's own public
 * transport route. Tapping a connection draws it on the map, and tapping it again lists its legs. Start follows it.
 */
public final class HvvRoutingPanel implements HvvConnections.Listener
{
  /** How often the "in 4 min" figures are brought up to date while the panel is on screen. */
  private static final long TICK_MS = 30_000;

  @NonNull
  private final View mFrame;
  @NonNull
  private final TextView mStatus;
  @NonNull
  private final ColorStateList mStatusColors;
  @NonNull
  private final LinearLayout mRows;
  @NonNull
  private final TextView mCredit;
  /** Runs whenever the panel has changed its contents, so that its host can resize and update Start. */
  @NonNull
  private final Runnable mOnChanged;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = new Runnable() {
    @Override
    public void run()
    {
      render();
      mHandler.postDelayed(this, TICK_MS);
    }
  };
  private boolean mShown;

  public HvvRoutingPanel(@NonNull View frame, @NonNull Runnable onChanged)
  {
    mFrame = frame;
    mOnChanged = onChanged;
    mStatus = frame.findViewById(R.id.hvv_routing_status);
    mStatusColors = mStatus.getTextColors();
    mRows = frame.findViewById(R.id.hvv_routing_rows);
    mCredit = frame.findViewById(R.id.hvv_routing_credit);
    mStatus.setOnClickListener(v -> onStatusClicked());
    mCredit.setOnClickListener(v -> {
      final String url = HvvConnections.getCreditUrl();
      if (url != null)
        Utils.openUrl(v.getContext(), url);
    });
    // Changed credentials plan the route again on their own.
    mCredit.setOnLongClickListener(v -> {
      HvvCredentialsDialog.show(v.getContext(), () -> {});
      return true;
    });
  }

  /** Shows the connections and keeps them up to date until {@link #hide}. */
  public void show()
  {
    if (!mShown)
    {
      mShown = true;
      HvvConnections.addListener(this);
      mHandler.postDelayed(mTick, TICK_MS);
    }
    UiUtils.show(mFrame);
    render();
  }

  public void hide()
  {
    if (mShown)
    {
      mShown = false;
      HvvConnections.removeListener(this);
      mHandler.removeCallbacks(mTick);
    }
    UiUtils.hide(mFrame);
  }

  /** Whether there is a connection to start following. */
  public boolean canStart()
  {
    final GtiRoute route = HvvConnections.getSelectedRoute();
    return route != null && !HvvConnections.isLoading();
  }

  @Override
  public void onConnectionsChanged()
  {
    render();
  }

  private void onStatusClicked()
  {
    final GtiException error = HvvConnections.getError();
    if (HvvConnections.isLoading())
      return;
    if (error != null && error.getKind() == GtiException.Kind.AUTH)
      HvvCredentialsDialog.show(mFrame.getContext(), () -> {});
    else if (error != null || isEmpty(HvvConnections.getRoutes()))
      searchAgain();
  }

  /** Plans the route again. That searches the connections again. */
  private static void searchAgain()
  {
    final RoutingController controller = RoutingController.get();
    if (controller.isBuiltByTransitProvider())
      controller.rebuildLastRoute();
  }

  private void render()
  {
    if (!mShown)
      return;
    final Context context = mFrame.getContext();
    mRows.removeAllViews();
    UiUtils.hide(mCredit);

    final List<GtiRoute> routes = HvvConnections.getRoutes();
    final GtiException error = HvvConnections.getError();
    if (HvvConnections.isLoading())
      setStatus(context.getString(R.string.hvv_connections_loading), false);
    else if (error != null)
      setStatus(errorText(context, error), true);
    else if (routes != null && routes.isEmpty())
      setStatus(context.getString(R.string.hvv_connections_none), false);
    else
      UiUtils.hide(mStatus);

    if (routes != null)
    {
      final int selected = HvvConnections.getSelected();
      for (int i = 0; i < routes.size(); i++)
      {
        final int index = i;
        final boolean isSelected = i == selected;
        final View row = HvvRows.connectionRow(mRows, routes.get(i), isSelected,
                                               isSelected && HvvConnections.isExpanded());
        row.setOnClickListener(v -> HvvConnections.select(index));
        mRows.addView(row);
        if (isSelected && HvvConnections.isExpanded())
        {
          for (GtiLeg leg : routes.get(i).getLegs())
            mRows.addView(HvvRows.legRow(mRows, leg, -1, null));
        }
      }
    }

    // The sources ask to be credited wherever their data is shown.
    final String creditName = HvvConnections.getCreditName();
    if (creditName != null && !HvvConnections.isLoading())
      UiUtils.setTextAndShow(mCredit, context.getString(R.string.hvv_data_credit, creditName));
    mOnChanged.run();
  }

  private void setStatus(@NonNull String text, boolean isError)
  {
    if (isError)
      mStatus.setTextColor(ContextCompat.getColor(mFrame.getContext(), R.color.base_red));
    else
      mStatus.setTextColor(mStatusColors);
    UiUtils.setTextAndShow(mStatus, text);
  }

  @NonNull
  private static String errorText(@NonNull Context context, @NonNull GtiException error)
  {
    switch (error.getKind())
    {
    case NO_ROUTE: return context.getString(R.string.hvv_connections_none);
    case RATE_LIMIT: return context.getString(R.string.hvv_connections_error_rate);
    default: return HvvUi.errorText(context, error);
    }
  }

  private static boolean isEmpty(@Nullable List<GtiRoute> routes)
  {
    return routes != null && routes.isEmpty();
  }
}
