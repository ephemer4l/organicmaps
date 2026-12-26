package app.organicmaps.settings;

import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.hvv.HvvBlockedPrefs;
import app.organicmaps.hvv.LightPrefs;
import app.organicmaps.hvv.TransitPrefs;

/** The settings of everything that helps to get around: public transport, traffic lights and blocked ways. */
public class TripSettingsFragment extends BaseXmlSettingsFragment
{
  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_trips;
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    TransitPrefs.setUp(this);
    LightPrefs.addTo(this);
    HvvBlockedPrefs.addTo(this);
  }
}
