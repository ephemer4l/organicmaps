package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.IOException;

/**
 * An answer that isn't the one asked for. {@link Api} throws it by the status of the answer. A city only has to do that
 * for an API that puts its errors into answers that look fine.
 */
public final class CityException extends IOException
{
  private static final long serialVersionUID = 1L;

  public enum Kind
  {
    /** The API doesn't accept the user's keys. The app asks for them again. */
    KEYS,
    /** The API was asked too often. */
    TOO_MANY,
    /** Anything else. */
    SERVER
  }

  @NonNull
  private final Kind mKind;

  public CityException(@NonNull Kind kind, @Nullable String message)
  {
    super(message);
    mKind = kind;
  }

  @NonNull
  public Kind getKind()
  {
    return mKind;
  }
}
