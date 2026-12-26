package app.organicmaps.hvv;

import android.content.Context;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.R;
import app.organicmaps.cities.Cities;
import app.organicmaps.cities.City;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.util.UiUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** The dialog where the Geofox username and password are entered, changed or deleted. */
final class HvvCredentialsDialog
{
  private HvvCredentialsDialog() {}

  /** Shows the dialog for what the data at a place needs: the keys of a city's API, or the Geofox login. */
  static void show(@NonNull Context context, double lat, double lon, @NonNull Runnable onChanged)
  {
    for (City city : Cities.getAll())
    {
      if (HvvDepartures.isInArea(lat, lon) || !city.covers(lat, lon) || city.getKeys().isEmpty())
        continue;
      HvvKeysDialog.show(context, city, onChanged);
      return;
    }
    show(context, onChanged);
  }

  /**
   * Shows the dialog for the Geofox login.
   *
   * @param onChanged runs after the credentials have been saved or deleted.
   */
  static void show(@NonNull Context context, @NonNull Runnable onChanged)
  {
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
        forgetAnswers();
        onChanged.run();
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
      forgetAnswers();
      onChanged.run();
    });
  }

  /**
   * Stations and connections found with the old credentials, such as the mock's, must not mix with new ones. Route
   * planning that shows such connections searches again.
   */
  static void forgetAnswers()
  {
    HvvDepartures.forgetStations();
    final RoutingController routing = RoutingController.get();
    if (routing.isBuiltByTransitProvider())
      routing.rebuildLastRoute();
    else
      HvvConnections.reset();
  }

  @NonNull
  static String textOf(@NonNull EditText field)
  {
    final Editable text = field.getText();
    return text == null ? "" : text.toString();
  }
}
