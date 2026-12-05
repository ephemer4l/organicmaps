package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * A failed Geofox GTI call. The kind tells the HVV sections what to show: wrong credentials send the user to the
 * credentials dialog, while the other kinds offer a retry.
 */
public final class GtiException extends Exception
{
  private static final long serialVersionUID = 1L;

  public enum Kind
  {
    /** GTI rejected the username or the request signature. */
    AUTH,
    /** GTI blocked us for calling too often (more than one call per second on average). */
    RATE_LIMIT,
    /** No connection, a timeout or a broken TLS handshake. */
    NETWORK,
    /** GTI answered, but with an error or with something we could not read. */
    SERVER,
    /** GTI found no connection between two places, or did not recognise one of them. */
    NO_ROUTE
  }

  @NonNull
  private final Kind mKind;

  public GtiException(@NonNull Kind kind, @Nullable String message)
  {
    super(message);
    mKind = kind;
  }

  public GtiException(@NonNull Kind kind, @Nullable String message, @Nullable Throwable cause)
  {
    super(message, cause);
    mKind = kind;
  }

  @NonNull
  public Kind getKind()
  {
    return mKind;
  }
}
