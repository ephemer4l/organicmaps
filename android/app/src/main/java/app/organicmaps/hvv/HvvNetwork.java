package app.organicmaps.hvv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.util.ConnectionState;

/** Tells whether there is a network. The app's own check only knows Wi-Fi and mobile data and misses a VPN. */
final class HvvNetwork
{
  private HvvNetwork() {}

  static boolean isConnected()
  {
    final NetworkInfo info = ConnectionState.INSTANCE.getActiveNetwork();
    return info != null && info.isConnected();
  }

  /** Whether the network costs by the amount of data, as mobile data does. A VPN is told apart by what is under it. */
  static boolean isMetered(@NonNull Context context)
  {
    final ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
    return manager == null || manager.isActiveNetworkMetered();
  }
}
