package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Asks a city's server over the internet. Its answers can be at most a few megabytes long. */
public final class HttpApi extends Api
{
  private static final String CONTACT = "https://github.com/ephemer4l/organicmaps";
  private static final int CONNECT_TIMEOUT_MS = 10_000;
  private static final int READ_TIMEOUT_MS = 20_000;
  private static final int MAX_LENGTH = 8 * 1024 * 1024;
  private static final int MAX_REASON_LENGTH = 100;
  private static final int HTTP_TOO_MANY_REQUESTS = 429;

  @NonNull
  private final String mUserAgent;
  @NonNull
  private final String mLanguage;
  @NonNull
  private final Map<String, String> mKeys;

  /** @param keys what the user has entered for {@link City#getKeys}, by its name. */
  public HttpApi(@NonNull String appVersion, @NonNull String language, @NonNull Map<String, String> keys)
  {
    mUserAgent = "OrganicMaps-HVV/" + appVersion + " (" + CONTACT + ")";
    mLanguage = language;
    mKeys = new HashMap<>(keys);
  }

  @NonNull
  @Override
  public String getKey(@NonNull String name)
  {
    final String key = mKeys.get(name);
    if (key == null)
      throw new IllegalArgumentException("getKeys() doesn't have \"" + name + "\"");
    return key;
  }

  @NonNull
  @Override
  public String getLanguage()
  {
    return mLanguage;
  }

  @NonNull
  @Override
  protected String send(@NonNull String url, @NonNull String[] headers, @Nullable String type, @Nullable String body)
      throws IOException
  {
    if (headers.length % 2 != 0)
      throw new IllegalArgumentException("A header needs a name and a value");
    final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    try
    {
      connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
      connection.setReadTimeout(READ_TIMEOUT_MS);
      connection.setRequestProperty("User-Agent", mUserAgent);
      for (int i = 0; i < headers.length; i += 2)
        connection.setRequestProperty(headers[i], headers[i + 1]);
      if (body != null)
      {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(bytes.length);
        if (type != null)
          connection.setRequestProperty("Content-Type", type);
        try (OutputStream out = connection.getOutputStream())
        {
          out.write(bytes);
        }
      }
      final int status = connection.getResponseCode();
      if (status < 200 || status > 299)
        throw new CityException(kindOf(status), "HTTP " + status + reasonOf(connection));
      try (InputStream in = connection.getInputStream())
      {
        return read(in);
      }
    }
    finally
    {
      connection.disconnect();
    }
  }

  @NonNull
  private CityException.Kind kindOf(int status)
  {
    if (status == HTTP_TOO_MANY_REQUESTS)
      return CityException.Kind.TOO_MANY;
    final boolean isRejected =
        status == HttpURLConnection.HTTP_UNAUTHORIZED || status == HttpURLConnection.HTTP_FORBIDDEN;
    return isRejected && !mKeys.isEmpty() ? CityException.Kind.KEYS : CityException.Kind.SERVER;
  }

  /** The beginning of what the server says about an error. */
  @NonNull
  private static String reasonOf(@NonNull HttpURLConnection connection)
  {
    try (InputStream in = connection.getErrorStream())
    {
      final String text = in == null ? "" : read(in).replaceAll("\\s+", " ").trim();
      return text.isEmpty() ? "" : ": " + text.substring(0, Math.min(MAX_REASON_LENGTH, text.length()));
    }
    catch (IOException e)
    {
      return "";
    }
  }

  @NonNull
  private static String read(@NonNull InputStream in) throws IOException
  {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final byte[] buffer = new byte[16 * 1024];
    int count;
    while ((count = in.read(buffer)) != -1)
    {
      out.write(buffer, 0, count);
      if (out.size() > MAX_LENGTH)
        throw new CityException(CityException.Kind.SERVER, "The answer is too long");
    }
    return out.toString("UTF-8");
  }
}
