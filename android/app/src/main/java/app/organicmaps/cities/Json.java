package app.organicmaps.cities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shortcuts for reading answers in JSON. */
public final class Json
{
  private Json() {}

  /** The text of a key, or null if there is none. Android's own optString makes the text "null" of a null. */
  @Nullable
  public static String text(@NonNull JSONObject json, @NonNull String key)
  {
    if (json.isNull(key))
      return null;
    final String text = json.optString(key, "").trim();
    return text.isEmpty() ? null : text;
  }

  /** The objects of an array. */
  @NonNull
  public static List<JSONObject> list(@Nullable JSONArray array)
  {
    final List<JSONObject> list = new ArrayList<>();
    for (int i = 0; array != null && i < array.length(); i++)
    {
      final JSONObject object = array.optJSONObject(i);
      if (object != null)
        list.add(object);
    }
    return list;
  }

  /** The objects of the array at a key, or none if there is no such array. */
  @NonNull
  public static List<JSONObject> list(@NonNull JSONObject json, @NonNull String key)
  {
    return list(json.optJSONArray(key));
  }
}
