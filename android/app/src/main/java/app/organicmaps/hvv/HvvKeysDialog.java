package app.organicmaps.hvv;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.R;
import app.organicmaps.cities.City;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.util.LinkedHashMap;
import java.util.Map;

/** The dialog where the keys for a city's API are entered, changed or deleted. */
final class HvvKeysDialog
{
  private HvvKeysDialog() {}

  /**
   * Shows the dialog.
   *
   * @param onChanged runs after the keys have been saved or deleted.
   */
  static void show(@NonNull Context context, @NonNull City city, @NonNull Runnable onChanged)
  {
    final LayoutInflater inflater = LayoutInflater.from(context);
    final View view = inflater.inflate(R.layout.hvv_keys_dialog, null);
    ((TextView) view.findViewById(R.id.hvv_keys_message))
        .setText(context.getString(R.string.hvv_keys_message, city.getCreditName()));
    final ViewGroup list = view.findViewById(R.id.hvv_keys_fields);
    final Map<String, EditText> fields = new LinkedHashMap<>();
    for (String name : city.getKeys())
    {
      final TextInputLayout row = (TextInputLayout) inflater.inflate(R.layout.hvv_keys_field, list, false);
      final EditText field = row.findViewById(R.id.hvv_keys_field);
      // The fields share an id, and their texts must not end up in each other after the screen is turned.
      field.setSaveEnabled(false);
      row.setHint(name);
      final String saved = CityKeys.load(context, city, name);
      if (saved != null)
        field.setText(saved);
      list.addView(row);
      fields.put(name, field);
    }

    final MaterialAlertDialogBuilder builder =
        new MaterialAlertDialogBuilder(context, R.style.MwmTheme_AlertDialog)
            .setTitle(context.getString(R.string.hvv_keys_title, city.getCreditName()))
            .setView(view)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null);
    if (CityKeys.load(context, city) == null)
      builder.setNeutralButton(R.string.hvv_keys_get, (dialog, which) -> Utils.openUrl(context, city.getKeysUrl()));
    else
    {
      builder.setNeutralButton(R.string.delete, (dialog, which) -> {
        CityKeys.clear(context, city);
        HvvCredentialsDialog.forgetAnswers();
        onChanged.run();
      });
    }
    final AlertDialog dialog = builder.show();
    final TextView error = view.findViewById(R.id.hvv_keys_error);
    // Attached after show() so that a missing key keeps the dialog open instead of closing it.
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      final Map<String, String> keys = new LinkedHashMap<>();
      for (Map.Entry<String, EditText> field : fields.entrySet())
      {
        final String key = HvvCredentialsDialog.textOf(field.getValue()).trim();
        if (key.isEmpty())
        {
          UiUtils.setTextAndShow(error, context.getString(R.string.hvv_keys_missing));
          return;
        }
        keys.put(field.getKey(), key);
      }
      if (!CityKeys.save(context, city, keys))
      {
        UiUtils.setTextAndShow(error, context.getString(R.string.hvv_credentials_not_saved));
        return;
      }
      dialog.dismiss();
      HvvCredentialsDialog.forgetAnswers();
      onChanged.run();
    });
  }
}
