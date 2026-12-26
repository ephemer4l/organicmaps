package app.organicmaps.hvv;

import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Asks for the name and the icon of a place, and for where it is. */
final class MyPlaceDialog
{
  private static final int COLUMNS = 4;
  private static final float UNSELECTED_ALPHA = 0.35f;

  @NonNull
  private final MwmActivity mActivity;
  @NonNull
  private final EditText mName;
  @NonNull
  private final GridLayout mIcons;
  @NonNull
  private MyPlace.Icon mIcon;

  private MyPlaceDialog(@NonNull MwmActivity activity, @NonNull View view, @NonNull MyPlace.Icon icon)
  {
    mActivity = activity;
    mName = view.findViewById(R.id.my_place_name);
    mIcons = view.findViewById(R.id.my_place_icons);
    mIcon = icon;
  }

  /** Adds a place with an icon to begin with. */
  static void add(@NonNull MwmActivity activity, @NonNull MyPlace.Icon icon)
  {
    show(activity, icon, null, () -> {});
  }

  /** Changes a place. */
  static void edit(@NonNull MwmActivity activity, @NonNull MyPlace place, @NonNull Runnable onChanged)
  {
    show(activity, place.mIcon, place, onChanged);
  }

  private static void show(@NonNull MwmActivity activity, @NonNull MyPlace.Icon icon, @Nullable MyPlace place,
                           @NonNull Runnable onChanged)
  {
    final View view = LayoutInflater.from(activity).inflate(R.layout.my_place_dialog, null);
    final MyPlaceDialog dialog = new MyPlaceDialog(activity, view, icon);
    dialog.mName.setText(place == null ? activity.getString(icon.mName) : place.mName);
    dialog.addIcons();
    final MaterialAlertDialogBuilder builder =
        new MaterialAlertDialogBuilder(activity, R.style.MwmTheme_AlertDialog)
            .setTitle(place == null ? R.string.my_place_add_title : R.string.my_place_edit_title)
            .setView(view);
    if (place == null)
    {
      builder.setPositiveButton(R.string.my_place_find, (d, which) -> MyPlacesUi.pick(activity, dialog.getPlace(null)))
          .setNeutralButton(R.string.my_place_here, (d, which) -> dialog.saveHere());
    }
    else
    {
      builder
          .setPositiveButton(R.string.save,
                             (d, which) -> {
                               MyPlaces.put(activity, dialog.getPlace(place));
                               onChanged.run();
                             })
          .setNeutralButton(R.string.my_place_move, (d, which) -> MyPlacesUi.pick(activity, dialog.getPlace(place)))
          .setNegativeButton(R.string.delete, (d, which) -> {
            MyPlaces.remove(activity, place.mId);
            onChanged.run();
          });
    }
    builder.show();
  }

  private void addIcons()
  {
    mIcons.setColumnCount(COLUMNS);
    for (MyPlace.Icon icon : MyPlace.Icon.values())
    {
      final View cell = LayoutInflater.from(mActivity).inflate(R.layout.my_place_icon, mIcons, false);
      final ImageView image = cell.findViewById(R.id.my_place_image);
      image.setImageResource(icon.mImage);
      image.setColorFilter(ContextCompat.getColor(mActivity, R.color.place_drawing));
      image.setBackground(MyPlaces.circle(mActivity, icon.mColor));
      image.setContentDescription(mActivity.getString(icon.mName));
      image.setOnClickListener(v -> choose(icon));
      mIcons.addView(cell);
    }
    showChoice();
  }

  private void choose(@NonNull MyPlace.Icon icon)
  {
    // A name that the user hasn't changed goes with the icon.
    if (getName().isEmpty() || getName().equals(mActivity.getString(mIcon.mName)))
      mName.setText(icon.mName);
    mIcon = icon;
    showChoice();
  }

  private void showChoice()
  {
    for (int i = 0; i < mIcons.getChildCount(); i++)
      mIcons.getChildAt(i).setAlpha(MyPlace.Icon.values()[i] == mIcon ? 1 : UNSELECTED_ALPHA);
  }

  @NonNull
  private String getName()
  {
    final Editable text = mName.getText();
    return text == null ? "" : text.toString().trim();
  }

  /** The place as the dialog has it, where it was before. */
  @NonNull
  private MyPlace getPlace(@Nullable MyPlace old)
  {
    final String name = getName().isEmpty() ? mActivity.getString(mIcon.mName) : getName();
    if (old == null)
      return new MyPlace(MyPlaces.newId(), name, mIcon, 0, 0, "");
    return new MyPlace(old.mId, name, mIcon, old.mLat, old.mLon, old.mDetail);
  }

  private void saveHere()
  {
    final MapObject position = MwmApplication.from(mActivity).getLocationHelper().getMyPosition();
    if (position == null)
    {
      Toast.makeText(mActivity, R.string.my_place_no_position, Toast.LENGTH_LONG).show();
      return;
    }
    MyPlacesUi.save(mActivity, getPlace(null), position);
    MyPlacesUi.show(mActivity);
  }
}
