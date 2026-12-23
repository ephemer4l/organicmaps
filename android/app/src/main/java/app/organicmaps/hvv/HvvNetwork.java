package app.organicmaps.hvv;

import android.net.NetworkInfo;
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
}
