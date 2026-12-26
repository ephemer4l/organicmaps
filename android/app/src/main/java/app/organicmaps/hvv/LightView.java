package app.organicmaps.hvv;

import android.content.Context;
import android.util.Pair;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.util.Distance;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.util.UiUtils;

/** The line above the numbers of navigation that tells about the next traffic light. */
public final class LightView
{
  /** The earliest and the latest moment are only told apart if they differ by more than this many seconds. */
  private static final int SAME_S = 5;

  @NonNull
  private final View mRoot;
  @NonNull
  private final ImageView mIcon;
  @NonNull
  private final TextView mSpeed;
  @NonNull
  private final TextView mUnits;
  @NonNull
  private final TextView mChange;
  @NonNull
  private final TextView mDistance;

  public LightView(@NonNull View frame)
  {
    mRoot = frame.findViewById(R.id.light_frame);
    mIcon = mRoot.findViewById(R.id.light_icon);
    mSpeed = mRoot.findViewById(R.id.light_speed);
    mUnits = mRoot.findViewById(R.id.light_speed_dimen);
    mChange = mRoot.findViewById(R.id.light_change);
    mDistance = mRoot.findViewById(R.id.light_distance);
  }

  /** Shows what is known right now. */
  public void update()
  {
    final LightGuide.Ahead ahead = WayNavigation.getLightAhead();
    UiUtils.showIf(ahead != null, mRoot);
    if (ahead == null)
      return;
    final Context context = mRoot.getContext();
    mIcon.setColorFilter(ContextCompat.getColor(context, ahead.mIsGreen ? R.color.base_green : R.color.base_red));
    UiUtils.visibleIf(ahead.mSpeed > 0, mSpeed, mUnits);
    if (ahead.mSpeed > 0)
    {
      final Pair<String, String> speed = StringUtils.nativeFormatSpeedAndUnits(ahead.mSpeed);
      mSpeed.setText(speed.first);
      mUnits.setText(speed.second);
    }
    mChange.setText(context.getString(ahead.mIsGreen ? R.string.hvv_light_red_in : R.string.hvv_light_green_in,
                                      formatSeconds(ahead.mFrom, ahead.mTo)));
    final Distance distance = StringUtils.nativeFormatDistance(ahead.mMeters);
    mDistance.setText(context.getString(R.string.hvv_light_distance, distance.toString(context)));
  }

  @NonNull
  private static String formatSeconds(int from, int to)
  {
    return to - from <= SAME_S ? String.valueOf(Math.round((from + to) / 2f)) : from + "–" + to;
  }
}
