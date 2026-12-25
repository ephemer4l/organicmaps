package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Asks a city's server. The requests can come with headers, which are given as their names and values in turn:
 *
 * <pre>api.getObject(url, "X-Api-Key", api.getKey("API key"))</pre>
 */
public abstract class Api
{
  private static final String JSON_TYPE = "application/json";

  /**
   * Sends a request.
   *
   * @param type the type of the body, or null for a request without one.
   * @return the answer as text.
   */
  @NonNull
  protected abstract String send(@NonNull String url, @NonNull String[] headers, @Nullable String type,
                                 @Nullable String body) throws IOException;

  /** What the user has entered for one of {@link City#getKeys}. */
  @NonNull
  public abstract String getKey(@NonNull String name);

  /** The language of the app in two letters, such as "en" or "de". */
  @NonNull
  public abstract String getLanguage();

  /** The answer as text, for an API that doesn't speak JSON. */
  @NonNull
  public final String getText(@NonNull String url, @NonNull String... headers) throws IOException
  {
    return send(url, headers, null, null);
  }

  @NonNull
  public final JSONObject getObject(@NonNull String url, @NonNull String... headers) throws IOException, JSONException
  {
    return new JSONObject(send(url, headers, null, null));
  }

  @NonNull
  public final JSONArray getArray(@NonNull String url, @NonNull String... headers) throws IOException, JSONException
  {
    return new JSONArray(send(url, headers, null, null));
  }

  /** @param type the type of the body, such as "text/xml". */
  @NonNull
  public final String postText(@NonNull String url, @NonNull String type, @NonNull String body,
                               @NonNull String... headers) throws IOException
  {
    return send(url, headers, type, body);
  }

  @NonNull
  public final JSONObject postObject(@NonNull String url, @NonNull JSONObject body, @NonNull String... headers)
      throws IOException, JSONException
  {
    return new JSONObject(send(url, headers, JSON_TYPE, body.toString()));
  }

  /**
   * Puts a URL together and encodes what goes into its query.
   *
   * <pre>Api.url("https://example.org/stops", "lat", 52.52, "lon", 13.41)</pre>
   *
   * @param query the names and values of the query in turn. Those with a null as their value are left out.
   */
  @NonNull
  public static String url(@NonNull String base, @NonNull Object... query)
  {
    if (query.length % 2 != 0)
      throw new IllegalArgumentException("A query needs names and values in turn");
    final StringBuilder url = new StringBuilder(base);
    char separator = base.indexOf('?') < 0 ? '?' : '&';
    for (int i = 0; i < query.length; i += 2)
    {
      final Object value = query[i + 1];
      if (value == null)
        continue;
      // A tiny number would be written like 1.0E-5 otherwise.
      final String text =
          value instanceof Double ? BigDecimal.valueOf((Double) value).toPlainString() : String.valueOf(value);
      url.append(separator).append(encode(String.valueOf(query[i]))).append('=').append(encode(text));
      separator = '&';
    }
    return url.toString();
  }

  /** Makes a text fit for a URL. {@link #url} does it for the query, but an id inside of a path needs it too. */
  @NonNull
  public static String encode(@NonNull String text)
  {
    try
    {
      return URLEncoder.encode(text, "UTF-8").replace("+", "%20");
    }
    catch (UnsupportedEncodingException e)
    {
      throw new IllegalStateException(e);
    }
  }
}
