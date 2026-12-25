package app.organicmaps.hvv;

import android.graphics.Color;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import java.util.List;

/** The user's places. A tap plans the way to one of them, and holding one changes it. */
public final class MyPlacesSheet extends BottomSheetDialogFragment
{
  static final String TAG = "MY_PLACES_SHEET_TAG";
  private static final int MIN_COLUMNS = 4;
  private static final int COLUMN_DP = 90;
  private static final float EMPTY_ALPHA = 0.45f;

  @Nullable
  private GridLayout mPlaces;
  @Nullable
  private View mHint;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    return inflater.inflate(R.layout.my_places_sheet, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    mPlaces = view.findViewById(R.id.my_places_grid);
    mHint = view.findViewById(R.id.my_places_hint);
    render();
  }

  @Override
  public void onStart()
  {
    super.onStart();
    // In landscape, a sheet would only show its top.
    final BottomSheetBehavior<View> behavior = BottomSheetBehavior.from((View) requireView().getParent());
    behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
    behavior.setSkipCollapsed(true);
  }

  @Override
  public void onDestroyView()
  {
    super.onDestroyView();
    mPlaces = null;
    mHint = null;
  }

  private void render()
  {
    if (mPlaces == null || mHint == null || !isAdded())
      return;
    final MwmActivity activity = (MwmActivity) requireActivity();
    mPlaces.removeAllViews();
    mPlaces.setColumnCount(Math.max(MIN_COLUMNS, getResources().getConfiguration().screenWidthDp / COLUMN_DP));
    final List<MyPlace> places = MyPlaces.get(activity);
    for (MyPlace place : places)
    {
      final View item = addItem(place.mIcon.mImage, place.mIcon.mColor, place.mName);
      item.setOnClickListener(v -> {
        dismiss();
        MyPlacesUi.routeTo(place);
      });
      item.setOnLongClickListener(v -> {
        MyPlaceDialog.edit(activity, place, this::render);
        return true;
      });
    }
    if (places.isEmpty())
    {
      addSuggestion(activity, MyPlace.Icon.HOME);
      addSuggestion(activity, MyPlace.Icon.WORK);
    }
    final View add =
        addItem(R.drawable.ic_plus, ThemeUtils.getColor(activity, R.attr.iconTint), getString(R.string.my_place_add));
    add.setOnClickListener(v -> add(activity, places.isEmpty() ? MyPlace.Icon.HOME : MyPlace.Icon.STAR));
    UiUtils.showIf(!places.isEmpty(), mHint);
  }

  /** A place that most people have, but this user not yet. */
  private void addSuggestion(@NonNull MwmActivity activity, @NonNull MyPlace.Icon icon)
  {
    final View item = addItem(icon.mImage, icon.mColor, getString(icon.mName));
    item.setAlpha(EMPTY_ALPHA);
    item.setOnClickListener(v -> add(activity, icon));
  }

  private void add(@NonNull MwmActivity activity, @NonNull MyPlace.Icon icon)
  {
    dismiss();
    MyPlaceDialog.add(activity, icon);
  }

  @NonNull
  private View addItem(@DrawableRes int image, @ColorInt int color, @NonNull String name)
  {
    final View item = getLayoutInflater().inflate(R.layout.my_place_item, mPlaces, false);
    final ImageView icon = item.findViewById(R.id.my_place_image);
    icon.setImageResource(image);
    icon.setColorFilter(Color.WHITE);
    icon.setBackground(MyPlaces.circle(color));
    ((TextView) item.findViewById(R.id.my_place_title)).setText(name);
    if (mPlaces != null)
      mPlaces.addView(item);
    return item;
  }
}
