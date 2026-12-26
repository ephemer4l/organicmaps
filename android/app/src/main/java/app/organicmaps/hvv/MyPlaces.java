package app.organicmaps.hvv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import androidx.annotation.ColorRes;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.content.ContextCompat;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.hvv.HvvPlaces;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;

/** The places that the user often goes to. They stay on the phone. The first ones are shortcuts of the app's icon. */
@MainThread
final class MyPlaces
{
  private static final String TAG = MyPlaces.class.getSimpleName();
  private static final String PREFS_NAME = "my_places";
  private static final String PREF_PLACES = "places";
  /** The map's icon for the bicycle. The other ones are called like the keys of {@link MyPlace.Icon}. */
  private static final String BIKE_ICON = "bicycle";
  /** Launchers show at most this many shortcuts. */
  private static final int MAX_SHORTCUTS = 4;

  @Nullable
  private static List<MyPlace> sPlaces;

  private MyPlaces() {}

  /** All places in the order in which the user has added them. */
  @NonNull
  static List<MyPlace> get(@NonNull Context context)
  {
    if (sPlaces == null)
      sPlaces = parse(prefs(context).getString(PREF_PLACES, null));
    return Collections.unmodifiableList(sPlaces);
  }

  @Nullable
  static MyPlace byId(@NonNull Context context, @Nullable String id)
  {
    for (MyPlace place : get(context))
    {
      if (place.mId.equals(id))
        return place;
    }
    return null;
  }

  @NonNull
  static String newId()
  {
    return UUID.randomUUID().toString();
  }

  /** Adds a place, or replaces the one with the same id. */
  static void put(@NonNull Context context, @NonNull MyPlace place)
  {
    final List<MyPlace> places = new ArrayList<>(get(context));
    int index = 0;
    while (index < places.size() && !places.get(index).mId.equals(place.mId))
      index++;
    if (index < places.size())
      places.set(index, place);
    else
      places.add(place);
    store(context, places);
    RegularTrips.onPlaceChanged(context, place.mId);
  }

  static void remove(@NonNull Context context, @NonNull String id)
  {
    final List<MyPlace> places = new ArrayList<>();
    for (MyPlace place : get(context))
    {
      if (!place.mId.equals(id))
        places.add(place);
    }
    store(context, places);
    RegularTrips.onPlaceChanged(context, id);
  }

  private static void store(@NonNull Context context, @NonNull List<MyPlace> places)
  {
    sPlaces = places;
    final JSONArray array = new JSONArray();
    try
    {
      for (MyPlace place : places)
        array.put(place.toJson());
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not store the places", e);
      return;
    }
    prefs(context).edit().putString(PREF_PLACES, array.toString()).apply();
    updateShortcuts(context);
    showOnMap(context);
  }

  /** Shows the places on the map, and the bicycle that is locked somewhere. */
  static void showOnMap(@NonNull Context context)
  {
    if (!MwmApplication.from(context).getOrganicMaps().arePlatformAndCoreInitialized())
      return;
    final List<MyPlace> places = get(context);
    final LockedBike bike = LockedBike.get(context);
    final int count = places.size() + (bike == null ? 0 : 1);
    final double[] latLons = new double[2 * count];
    final String[] icons = new String[count];
    final String[] names = new String[count];
    for (int i = 0; i < places.size(); i++)
    {
      final MyPlace place = places.get(i);
      latLons[2 * i] = place.mLat;
      latLons[2 * i + 1] = place.mLon;
      icons[i] = place.mIcon.mKey;
      names[i] = place.mName;
    }
    if (bike != null)
    {
      latLons[2 * count - 2] = bike.mLat;
      latLons[2 * count - 1] = bike.mLon;
      icons[count - 1] = BIKE_ICON;
      names[count - 1] = context.getString(R.string.hvv_bike_title);
    }
    HvvPlaces.nativeShow(latLons, icons, names);
  }

  @NonNull
  static List<MyPlace> parse(@Nullable String json)
  {
    final List<MyPlace> places = new ArrayList<>();
    if (json == null)
      return places;
    try
    {
      final JSONArray array = new JSONArray(json);
      for (int i = 0; i < array.length(); i++)
      {
        final MyPlace place = MyPlace.fromJson(array.optJSONObject(i));
        if (place != null)
          places.add(place);
      }
    }
    catch (JSONException e)
    {
      Logger.e(TAG, "Could not read the places", e);
    }
    return places;
  }

  /** Holding the app's icon shows the way to the first places. */
  private static void updateShortcuts(@NonNull Context context)
  {
    final List<ShortcutInfoCompat> shortcuts = new ArrayList<>();
    final int count = Math.min(MAX_SHORTCUTS, ShortcutManagerCompat.getMaxShortcutCountPerActivity(context));
    for (MyPlace place : get(context))
    {
      if (shortcuts.size() >= count)
        break;
      final Intent intent = new Intent(context, MwmActivity.class)
                                .setAction(MyPlacesUi.ACTION_ROUTE_TO)
                                .putExtra(MyPlacesUi.EXTRA_PLACE_ID, place.mId);
      shortcuts.add(new ShortcutInfoCompat.Builder(context, place.mId)
                        .setShortLabel(place.mName)
                        .setIcon(IconCompat.createWithAdaptiveBitmap(drawShortcut(context, place.mIcon)))
                        .setIntent(intent)
                        .build());
    }
    try
    {
      ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts);
    }
    catch (IllegalArgumentException | IllegalStateException e)
    {
      // Some launchers allow fewer of them than they say, or none while the phone is locked.
      Logger.w(TAG, "Could not set the shortcuts", e);
    }
  }

  /** The icon on its color. The launcher cuts it to the shape of its icons, so the color fills all of it. */
  @NonNull
  private static Bitmap drawShortcut(@NonNull Context context, @NonNull MyPlace.Icon icon)
  {
    final float density = context.getResources().getDisplayMetrics().density;
    final int size = Math.round(108 * density);
    final int margin = Math.round(38 * density);
    final Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(ContextCompat.getColor(context, icon.mColor));
    final Drawable image = Objects.requireNonNull(AppCompatResources.getDrawable(context, icon.mImage)).mutate();
    image.setTint(ContextCompat.getColor(context, R.color.place_drawing));
    image.setBounds(margin, margin, size - margin, size - margin);
    image.draw(new Canvas(bitmap));
    return bitmap;
  }

  /** The round background of an icon. */
  @NonNull
  static Drawable circle(@NonNull Context context, @ColorRes int color)
  {
    final GradientDrawable circle = new GradientDrawable();
    circle.setShape(GradientDrawable.OVAL);
    circle.setColor(ContextCompat.getColor(context, color));
    return circle;
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
