package app.organicmaps.sdk.location;

import android.content.Context;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import app.organicmaps.sdk.util.log.Logger;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Tells which way the phone faces, measured from true north. {@link HeadingFilter} puts it together from the gyroscope
 * and the magnetic field. A phone without a gyroscope falls back on the direction that its own compass gives.
 */
public class SensorHelper implements SensorEventListener
{
  private static final String TAG = SensorHelper.class.getSimpleName();
  /** The earth's field hardly changes over this distance. */
  private static final float SAME_FIELD_M = 20_000;
  /** The magnetometer often comes round on its own. Only after this long the user is asked to calibrate it. */
  private static final long UNCALIBRATED_NANOS = 15_000_000_000L;

  @NonNull
  private final SensorManager mSensorManager;
  /** The orientation of the phone: a game rotation vector, or one that knows north by itself if there is no field. */
  @Nullable
  private Sensor mRotationVectorSensor;
  @Nullable
  private Sensor mFieldSensor;

  private final HeadingFilter mFilter = new HeadingFilter();
  /** Where the filter knows the earth's field for. */
  @Nullable
  private Location mFieldLocation;
  /** When the magnetometer began to doubt itself, or 0, and whether the user was asked to calibrate it since. */
  private long mUncalibratedSince;
  private boolean mAskedToCalibrate;
  // Initialized with purposely invalid value.
  private int mLastAccuracy = -42;
  private double mSavedNorth = Double.NaN;

  @NonNull
  private final Set<SensorListener> mListeners = new LinkedHashSet<>();

  @Override
  public void onSensorChanged(SensorEvent event)
  {
    switch (event.sensor.getType())
    {
    case Sensor.TYPE_GAME_ROTATION_VECTOR: setNorth(mFilter.onGyroscope(event.values, event.timestamp)); break;
    case Sensor.TYPE_MAGNETIC_FIELD:
      askToCalibrate(event);
      mFilter.onField(event.values, event.accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM, event.timestamp);
      break;
    default: onCompassChanged(event); break;
    }
  }

  private void askToCalibrate(@NonNull SensorEvent event)
  {
    if (event.accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM)
    {
      mUncalibratedSince = 0;
      mAskedToCalibrate = false;
    }
    else if (mUncalibratedSince == 0)
      mUncalibratedSince = event.timestamp;
    else if (!mAskedToCalibrate && event.timestamp - mUncalibratedSince > UNCALIBRATED_NANOS)
    {
      mAskedToCalibrate = true;
      for (SensorListener listener : mListeners)
        listener.onCompassCalibrationRequired();
    }
  }

  /** Takes the direction from a sensor that knows north by itself. */
  private void onCompassChanged(@NonNull SensorEvent event)
  {
    // Here we can have events from one out of these two sensors:
    // TYPE_GEOMAGNETIC_ROTATION_VECTOR
    // TYPE_ROTATION_VECTOR

    if (mLastAccuracy != event.accuracy)
    {
      mLastAccuracy = event.accuracy;
      switch (mLastAccuracy)
      {
      case SensorManager.SENSOR_STATUS_ACCURACY_HIGH: break;
      case SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM:
        for (SensorListener listener : mListeners)
          listener.onCompassCalibrationRecommended();
        break;
      case SensorManager.SENSOR_STATUS_ACCURACY_LOW:
      case SensorManager.SENSOR_STATUS_UNRELIABLE:
      default:
        for (SensorListener listener : mListeners)
          listener.onCompassCalibrationRequired();
      }
    }

    if (event.accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE)
      return;

    setNorth(mFilter.onCompass(event.values));
  }

  private void setNorth(double north)
  {
    // The filter has no direction before the first sample of the field.
    if (Double.isNaN(north))
      return;
    mSavedNorth = north;
    for (SensorListener listener : mListeners)
      listener.onCompassUpdated(mSavedNorth);
  }

  @Override
  public void onAccuracyChanged(Sensor sensor, int accuracy)
  {
    Log.w("onAccuracyChanged", "Sensor " + sensor.getStringType() + " has changed accuracy to " + accuracy);
    // This method is called _only_ when accuracy changes. To know the initial startup accuracy,
    // and to show calibration warning toast if necessary, we check it in onSensorChanged().
    // Looks like modern Androids can send this event after starting the sensor.
  }

  public SensorHelper(@NonNull Context context)
  {
    mSensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
  }

  public double getSavedNorth()
  {
    return mSavedNorth;
  }

  public void setRotation(int rotation)
  {
    Logger.i(TAG, "rotation = " + rotation);
    mFilter.setScreenRotation(rotation);
  }

  /** Tells where the phone is. How far magnetic north lies from true north depends on it. */
  @UiThread
  void setLocation(@NonNull Location location)
  {
    if (mFieldLocation != null && mFieldLocation.distanceTo(location) < SAME_FIELD_M)
      return;
    mFieldLocation = location;
    final GeomagneticField field = new GeomagneticField((float) location.getLatitude(), (float) location.getLongitude(),
                                                        (float) location.getAltitude(), System.currentTimeMillis());
    mFilter.setEarthField(Math.toRadians(field.getDeclination()), Math.toRadians(field.getInclination()),
                          field.getFieldStrength() / 1000);
    Logger.i(TAG, "Magnetic north lies " + field.getDeclination() + " degrees east of true north");
  }

  /**
   * Registers listener to obtain compass updates.
   * @param listener listener to be registered.
   */
  @UiThread
  public void addListener(@NonNull SensorListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());

    mListeners.add(listener);
    if (!Double.isNaN(mSavedNorth))
      listener.onCompassUpdated(mSavedNorth);
  }

  /**
   * Removes given compass listener.
   * @param listener listener to unregister.
   */
  @UiThread
  public void removeListener(@NonNull SensorListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());
    mListeners.remove(listener);
  }

  public void start()
  {
    if (mRotationVectorSensor != null)
    {
      Logger.d(TAG, "Already started");
      return;
    }

    mFilter.reset();
    mUncalibratedSince = 0;
    mRotationVectorSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
    mFieldSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
    if (mRotationVectorSensor != null && mFieldSensor != null)
    {
      Logger.d(TAG);
      mSensorManager.registerListener(this, mRotationVectorSensor, SensorManager.SENSOR_DELAY_UI);
      mSensorManager.registerListener(this, mFieldSensor, SensorManager.SENSOR_DELAY_UI);
      return;
    }

    mRotationVectorSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
    if (mRotationVectorSensor == null)
    {
      Logger.w(TAG, "There is no ROTATION_VECTOR sensor, requesting GEOMAGNETIC_ROTATION_VECTOR");
      mRotationVectorSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR);
      if (mRotationVectorSensor == null)
      {
        // Can be null in rare cases on devices without magnetic sensors.
        Logger.w(TAG, "There is no GEOMAGNETIC_ROTATION_VECTOR sensor, device orientation can not be calculated");
        return;
      }
    }

    Logger.d(TAG);
    mSensorManager.registerListener(this, mRotationVectorSensor, SensorManager.SENSOR_DELAY_UI);
  }

  public void stop()
  {
    if (mRotationVectorSensor == null)
      return;
    Logger.d(TAG);

    mSensorManager.unregisterListener(this);
    mRotationVectorSensor = null;
    mFieldSensor = null;
  }
}
