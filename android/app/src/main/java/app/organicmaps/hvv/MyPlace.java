package app.organicmaps.hvv;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import org.json.JSONException;
import org.json.JSONObject;

/** A place that the user often goes to, such as home or the gym. */
final class MyPlace
{
  enum Icon
  {
    HOME("home", R.string.my_place_home, R.drawable.ic_place_home, 0xFF1565C0),
    WORK("work", R.string.my_place_work, R.drawable.ic_place_work, 0xFF5D4037),
    UNIVERSITY("university", R.string.my_place_university, R.drawable.ic_place_university, 0xFF4527A0),
    MARKET("market", R.string.my_place_market, app.organicmaps.sdk.R.drawable.ic_bookmark_shop, 0xFF2E7D32),
    GYM("gym", R.string.my_place_gym, R.drawable.ic_place_gym, 0xFFC62828),
    FRIENDS("friends", R.string.my_place_friends, R.drawable.ic_place_friends, 0xFF00838F),
    FAMILY("family", R.string.my_place_family, R.drawable.ic_place_family, 0xFFAD1457),
    CAFE("cafe", R.string.my_place_cafe, app.organicmaps.sdk.R.drawable.ic_bookmark_cafe, 0xFF6D4C41),
    RESTAURANT("restaurant", R.string.my_place_restaurant, app.organicmaps.sdk.R.drawable.ic_bookmark_food, 0xFFBF360C),
    DOCTOR("doctor", R.string.my_place_doctor, app.organicmaps.sdk.R.drawable.ic_bookmark_medicine, 0xFFD32F2F),
    LIBRARY("library", R.string.my_place_library, R.drawable.ic_place_library, 0xFF37474F),
    PARK("park", R.string.my_place_park, app.organicmaps.sdk.R.drawable.ic_bookmark_park, 0xFF33691E),
    POOL("pool", R.string.my_place_pool, app.organicmaps.sdk.R.drawable.ic_bookmark_swim, 0xFF0277BD),
    MUSIC("music", R.string.my_place_music, R.drawable.ic_place_music, 0xFF6A1B9A),
    STATION("station", R.string.my_place_station, app.organicmaps.sdk.R.drawable.ic_bookmark_transport, 0xFF283593),
    STAR("star", R.string.my_place_star, R.drawable.ic_place_star, 0xFFE65100);

    /** What the place is stored with. */
    @NonNull
    final String mKey;
    /** The name that a place with this icon gets unless the user gives it another one. */
    @StringRes
    final int mName;
    @DrawableRes
    final int mImage;
    @ColorInt
    final int mColor;

    Icon(@NonNull String key, @StringRes int name, @DrawableRes int image, @ColorInt int color)
    {
      mKey = key;
      mName = name;
      mImage = image;
      mColor = color;
    }

    @NonNull
    static Icon of(@NonNull String key)
    {
      for (Icon icon : values())
      {
        if (icon.mKey.equals(key))
          return icon;
      }
      return STAR;
    }
  }

  @NonNull
  final String mId;
  @NonNull
  final String mName;
  @NonNull
  final Icon mIcon;
  final double mLat;
  final double mLon;
  /** What the map says about the place, such as its address, or nothing. */
  @NonNull
  final String mDetail;

  MyPlace(@NonNull String id, @NonNull String name, @NonNull Icon icon, double lat, double lon, @NonNull String detail)
  {
    mId = id;
    mName = name;
    mIcon = icon;
    mLat = lat;
    mLon = lon;
    mDetail = detail;
  }

  @NonNull
  MapObject toMapObject()
  {
    return MapObject.createMapObject(MapObject.POI, mName, mDetail, mLat, mLon);
  }

  @NonNull
  JSONObject toJson() throws JSONException
  {
    return new JSONObject()
        .put("id", mId)
        .put("name", mName)
        .put("icon", mIcon.mKey)
        .put("lat", mLat)
        .put("lon", mLon)
        .put("detail", mDetail);
  }

  /** The place that was stored, or null if it can't be read. */
  @Nullable
  static MyPlace fromJson(@Nullable JSONObject json)
  {
    if (json == null || json.optString("id").isEmpty() || !json.has("lat") || !json.has("lon"))
      return null;
    return new MyPlace(json.optString("id"), json.optString("name"), Icon.of(json.optString("icon")),
                       json.optDouble("lat"), json.optDouble("lon"), json.optString("detail"));
  }
}
