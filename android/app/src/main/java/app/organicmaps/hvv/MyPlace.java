package app.organicmaps.hvv;

import androidx.annotation.ColorRes;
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
    HOME("home", R.string.my_place_home, R.drawable.ic_place_home, R.color.place_home),
    WORK("work", R.string.my_place_work, R.drawable.ic_place_work, R.color.place_work),
    UNIVERSITY("university", R.string.my_place_university, R.drawable.ic_place_university, R.color.place_university),
    MARKET("market", R.string.my_place_market, app.organicmaps.sdk.R.drawable.ic_bookmark_shop, R.color.place_market),
    GYM("gym", R.string.my_place_gym, R.drawable.ic_place_gym, R.color.place_gym),
    FRIENDS("friends", R.string.my_place_friends, R.drawable.ic_place_friends, R.color.place_friends),
    FAMILY("family", R.string.my_place_family, R.drawable.ic_place_family, R.color.place_family),
    CAFE("cafe", R.string.my_place_cafe, app.organicmaps.sdk.R.drawable.ic_bookmark_cafe, R.color.place_cafe),
    RESTAURANT("restaurant", R.string.my_place_restaurant, app.organicmaps.sdk.R.drawable.ic_bookmark_food,
               R.color.place_restaurant),
    DOCTOR("doctor", R.string.my_place_doctor, app.organicmaps.sdk.R.drawable.ic_bookmark_medicine,
           R.color.place_doctor),
    LIBRARY("library", R.string.my_place_library, R.drawable.ic_place_library, R.color.place_library),
    PARK("park", R.string.my_place_park, app.organicmaps.sdk.R.drawable.ic_bookmark_park, R.color.place_park),
    POOL("pool", R.string.my_place_pool, app.organicmaps.sdk.R.drawable.ic_bookmark_swim, R.color.place_pool),
    MUSIC("music", R.string.my_place_music, R.drawable.ic_place_music, R.color.place_music),
    STATION("station", R.string.my_place_station, app.organicmaps.sdk.R.drawable.ic_bookmark_transport,
            R.color.place_station),
    STAR("star", R.string.my_place_star, R.drawable.ic_place_star, R.color.place_star);

    /** What the place is stored with. */
    @NonNull
    final String mKey;
    /** The name that a place with this icon gets unless the user gives it another one. */
    @StringRes
    final int mName;
    @DrawableRes
    final int mImage;
    @ColorRes
    final int mColor;

    Icon(@NonNull String key, @StringRes int name, @DrawableRes int image, @ColorRes int color)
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
