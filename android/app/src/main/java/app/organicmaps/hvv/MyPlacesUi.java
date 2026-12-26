package app.organicmaps.hvv;

import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.annotation.DrawableRes;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.routing.RouteMarkType;
import app.organicmaps.sdk.routing.RoutingController;

/**
 * Plans the way to one of the user's places, and lets them choose where a place is. For that, they find it on the map
 * or in the search, and its page has a button that saves it.
 */
@MainThread
public final class MyPlacesUi implements LocationListener
{
  /** Opens the app with the way to a place, as its shortcuts do. */
  static final String ACTION_ROUTE_TO = "app.organicmaps.hvv.ROUTE_TO_PLACE";
  static final String EXTRA_PLACE_ID = "place";

  /** Without a position after this long, the user has to say where the way begins. */
  private static final long WAIT_FOR_POSITION_MS = 15_000;
  /** Whoever hasn't found a place after this long has given up. */
  private static final long PICK_MS = 10 * 60_000;

  /** The place that the user looks for. Its coordinates don't count yet. */
  @Nullable
  private static MyPlace sPicked;
  private static long sPickedSince;
  /** The one of the activity on the screen. */
  @Nullable
  private static MyPlacesUi sCurrent;

  @NonNull
  private final MwmActivity mActivity;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mStopWaiting = this::startRoute;
  /** The place that the way leads to as soon as the position is known, or null. */
  @Nullable
  private MapObject mGoal;
  /** The place that a shortcut has asked for before the map was ready. */
  @Nullable
  private String mPendingId;
  private boolean mIsMapReady;

  MyPlacesUi(@NonNull MwmActivity activity)
  {
    mActivity = activity;
    sCurrent = this;
  }

  /** Shows the user's places. */
  public static void show(@NonNull MwmActivity activity)
  {
    sPicked = null;
    final FragmentManager manager = activity.getSupportFragmentManager();
    if (!manager.isStateSaved() && manager.findFragmentByTag(MyPlacesSheet.TAG) == null)
      new MyPlacesSheet().show(manager, MyPlacesSheet.TAG);
  }

  void onIntent(@NonNull Intent intent)
  {
    if (!ACTION_ROUTE_TO.equals(intent.getAction()))
      return;
    // It counts only once, also if the activity is made again with the same intent.
    intent.setAction(null);
    mPendingId = intent.getStringExtra(EXTRA_PLACE_ID);
    if (mIsMapReady)
      onMapReady();
  }

  void onMapReady()
  {
    mIsMapReady = true;
    MyPlaces.showOnMap(mActivity);
    final MyPlace place = MyPlaces.byId(mActivity, mPendingId);
    mPendingId = null;
    if (place != null)
      start(place.toMapObject());
  }

  void onDestroy()
  {
    stopWaiting();
    if (sCurrent == this)
      sCurrent = null;
  }

  /** Plans the way from the user's position to a place, by the means of transport that they chose last. */
  static void routeTo(@NonNull MyPlace place)
  {
    routeTo(place.toMapObject());
  }

  /** The same for a place that the user has found on the map or in the search. */
  public static void routeTo(@NonNull MapObject place)
  {
    if (sCurrent != null)
      sCurrent.start(place);
  }

  /** Lets the user search for a place. The way there is planned as soon as they have chosen one. */
  static void searchGoal(@NonNull MwmActivity activity)
  {
    // It takes some time to find the position, and to type.
    askForPosition();
    RoutingController.get().waitForPoiPick(RouteMarkType.Finish);
    activity.showSearch("");
  }

  private static void askForPosition()
  {
    if (Map.isEngineCreated() && LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
      LocationState.nativeSwitchToNextMode();
  }

  private void start(@NonNull MapObject place)
  {
    stopWaiting();
    mGoal = place;
    final LocationHelper helper = locationHelper();
    if (helper.getMyPosition() != null || !Map.isEngineCreated())
    {
      startRoute();
      return;
    }
    askForPosition();
    Toast.makeText(mActivity, R.string.my_places_waiting, Toast.LENGTH_SHORT).show();
    mHandler.postDelayed(mStopWaiting, WAIT_FOR_POSITION_MS);
    helper.addListener(this);
  }

  @Override
  public void onLocationUpdated(@NonNull Location location)
  {
    // The first one can be an old one from before the position was asked for.
    if (locationHelper().getMyPosition() != null)
      startRoute();
  }

  private void startRoute()
  {
    final MapObject place = mGoal;
    stopWaiting();
    if (place != null && !mActivity.isFinishing())
      mActivity.startLocationToPoint(place);
  }

  private void stopWaiting()
  {
    mGoal = null;
    mHandler.removeCallbacks(mStopWaiting);
    locationHelper().removeListener(this);
  }

  @NonNull
  private LocationHelper locationHelper()
  {
    return MwmApplication.from(mActivity).getLocationHelper();
  }

  /** Lets the user find a place on the map or in the search. */
  static void pick(@NonNull MwmActivity activity, @NonNull MyPlace place)
  {
    sPicked = place;
    sPickedSince = SystemClock.elapsedRealtime();
    final String hint = activity.getString(R.string.my_place_find_hint, place.mName, getPickText(activity));
    Toast.makeText(activity, hint, Toast.LENGTH_LONG).show();
    activity.showSearch("");
  }

  /** Whether the pages of places have the button that saves them. */
  public static boolean isPicking()
  {
    return sPicked != null && SystemClock.elapsedRealtime() - sPickedSince < PICK_MS;
  }

  /** What the button says. */
  @NonNull
  public static String getPickText(@NonNull Context context)
  {
    return context.getString(R.string.my_place_set, sPicked == null ? "" : sPicked.mName);
  }

  @DrawableRes
  public static int getPickIcon()
  {
    return sPicked == null ? R.drawable.ic_place_star : sPicked.mIcon.mImage;
  }

  /** The user has found the place. */
  public static void onPicked(@NonNull MwmActivity activity, @NonNull MapObject found)
  {
    final MyPlace place = sPicked;
    if (place == null)
      return;
    save(activity, place, found);
    activity.closeFloatingPanels();
    show(activity);
  }

  static void save(@NonNull Context context, @NonNull MyPlace place, @NonNull MapObject found)
  {
    final String title = found.isMyPosition() ? "" : found.getTitle();
    final String detail = title.isEmpty() || title.equals(place.mName) ? found.getAddress() : title;
    MyPlaces.put(context, new MyPlace(place.mId, place.mName, place.mIcon, found.getLat(), found.getLon(), detail));
    Toast.makeText(context, context.getString(R.string.my_place_saved, place.mName), Toast.LENGTH_SHORT).show();
  }
}
