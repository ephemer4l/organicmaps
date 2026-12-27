package app.organicmaps.hvv;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import app.organicmaps.R;
import app.organicmaps.sdk.hvv.HvvWalks;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;
import java.util.Locale;

/** Lets the user say how fast they walk. Nobody has to: the app learns it, and it learns on from what they say. */
@MainThread
final class HvvPaceDialog
{
  /** The sliders count in tenths of a km/h. */
  private static final double PER_MPS = 36;

  private HvvPaceDialog() {}

  static void show(@NonNull Context context, @NonNull Runnable onChanged)
  {
    HvvPace.load(context);
    final View view = LayoutInflater.from(context).inflate(R.layout.hvv_pace_dialog, null);
    final Slider usual = view.findViewById(R.id.hvv_pace_usual);
    final Slider hurry = view.findViewById(R.id.hvv_pace_hurry);
    setUp(usual, view.findViewById(R.id.hvv_pace_usual_text), R.string.hvv_pace_usual, HvvPace.get());
    setUp(hurry, view.findViewById(R.id.hvv_pace_hurry_text), R.string.hvv_pace_hurry, HvvPace.getHurried());
    // Nobody gets slower in a hurry.
    usual.addOnChangeListener((slider, value, fromUser) -> hurry.setValue(Math.max(hurry.getValue(), value)));
    hurry.addOnChangeListener((slider, value, fromUser) -> usual.setValue(Math.min(usual.getValue(), value)));
    new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
        .setTitle(R.string.hvv_settings_pace)
        .setView(view)
        .setPositiveButton(R.string.save,
                           (dialog, which) -> {
                             HvvPace.set(context, usual.getValue() / PER_MPS, hurry.getValue() / PER_MPS);
                             HvvWalks.nativeSetPace(HvvPace.get());
                             onChanged.run();
                           })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private static void setUp(@NonNull Slider slider, @NonNull TextView text, @StringRes int label, double pace)
  {
    final Context context = slider.getContext();
    slider.setLabelFormatter(value -> format(context, value / PER_MPS));
    slider.addOnChangeListener(
        (view, value, fromUser) -> text.setText(context.getString(label, format(context, value / PER_MPS))));
    slider.setValue(Math.max(slider.getValueFrom(), Math.min(slider.getValueTo(), Math.round(pace * PER_MPS))));
    text.setText(context.getString(label, format(context, slider.getValue() / PER_MPS)));
  }

  /** For example "5.0 km/h". */
  @NonNull
  static String format(@NonNull Context context, double pace)
  {
    return context.getString(R.string.hvv_pace_kmh, String.format(Locale.getDefault(), "%.1f", pace * 3.6));
  }
}
