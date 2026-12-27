package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** What the app learns about the walking pace from positions that jitter like a phone's. */
@RunWith(RobolectricTestRunner.class)
public class HvvPaceTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  private static final double M = 1 / 111_320.0;

  /** A walker whose positions wander around the true one by some meters. */
  private static final class Walker
  {
    final HvvPace.Meter mMeter;
    final Random mRandom;
    final double mNoise;
    double mX, mY, mEx, mEy;
    long mTime = 1_000_000;
    double mHeading;
    boolean mIsHurrying;

    Walker(HvvPace.Meter meter, long seed, double noise)
    {
      mMeter = meter;
      mRandom = new Random(seed);
      mNoise = noise;
    }

    /** Moves for some seconds. The error of a position changes slowly, as a phone's does. */
    void go(double speed, int seconds)
    {
      go(speed, seconds, 8);
    }

    void go(double speed, int seconds, float accuracy)
    {
      final double keep = 0.97;
      for (int i = 0; i < seconds; i++)
      {
        mTime += 1000;
        // Corners now and then.
        if (speed > 0 && mRandom.nextInt(90) == 0)
          mHeading += (mRandom.nextBoolean() ? 1 : -1) * Math.PI / 2;
        mX += speed * Math.cos(mHeading);
        mY += speed * Math.sin(mHeading);
        mEx = mEx * keep + mRandom.nextGaussian() * mNoise * Math.sqrt(1 - keep * keep);
        mEy = mEy * keep + mRandom.nextGaussian() * mNoise * Math.sqrt(1 - keep * keep);
        mMeter.onLocation(53.55 + (mY + mEy) * M, 10 + (mX + mEx) * M / Math.cos(Math.toRadians(53.55)), accuracy,
                          mTime, mIsHurrying);
      }
    }
  }

  private static double after(double speed, int seconds, double noise, int seeds)
  {
    double sum = 0;
    for (int s = 0; s < seeds; s++)
    {
      final HvvPace.Meter meter = new HvvPace.Meter();
      new Walker(meter, s, noise).go(speed, seconds);
      sum += meter.getPace();
    }
    return sum / seeds;
  }

  @Test
  public void learnsHowFastTheUserWalks()
  {
    check(new HvvPace.Meter().getPace() == 1.2 && HvvPace.get() == 1.2, "the usual pace at first");
    check(Double.isNaN(new HvvPace.Meter().getPresent(0)), "no present pace at first");
    for (double v : new double[] {0.8, 1.0, 1.2, 1.4, 1.6, 1.8})
    {
      final double a = after(v, 600, 4, 40), b = after(v, 3600, 4, 40), c = after(v, 3600, 7, 40);
      check(Math.abs(b - v) < 0.12, "learns " + v);
      check(Math.abs(a - v) <= Math.abs(1.2 - v) + 0.06, "gets closer to " + v + " in ten minutes");
    }
    double worst = 0;
    for (int s = 0; s < 60; s++)
    {
      final HvvPace.Meter meter = new HvvPace.Meter();
      new Walker(meter, s, 4).go(1.4, 1800);
      worst = Math.max(worst, Math.abs(meter.getPace() - 1.4));
    }
    check(worst < 0.2, "never far off after half an hour: " + worst);

    // Red lights are part of the pace: 100 s of walking, 30 s of waiting.
    HvvPace.Meter meter = new HvvPace.Meter();
    Walker w = new Walker(meter, 1, 4);
    for (int i = 0; i < 25; i++)
    {
      w.go(1.5, 100);
      w.go(0, 30);
    }
    check(meter.getPace() > 1.05 && meter.getPace() < 1.35, "red lights count");

    // Standing around teaches nothing.
    meter = new HvvPace.Meter();
    w = new Walker(meter, 2, 4);
    w.go(0, 3600);
    check(Math.abs(meter.getPace() - 1.2) < 0.03, "standing for an hour: " + meter.getPace());
    // Walks with long stops in between.
    meter = new HvvPace.Meter();
    w = new Walker(meter, 3, 4);
    for (int i = 0; i < 12; i++)
    {
      w.go(0, 300);
      w.go(1.5, 300);
    }
    check(meter.getPace() > 1.32 && meter.getPace() < 1.62, "long stops don't count");

    // Riding, running, and a ride that begins slowly.
    meter = new HvvPace.Meter();
    w = new Walker(meter, 4, 4);
    w.go(6, 1200);
    w.go(3, 600);
    check(Math.abs(meter.getPace() - 1.2) < 0.02, "riding and running: " + meter.getPace());
    meter = new HvvPace.Meter();
    w = new Walker(meter, 5, 4);
    for (int i = 0; i < 40; i++)
    {
      w.go(2, 14);
      w.go(8, 60);
      w.go(0, 30);
    }
    check(Math.abs(meter.getPace() - 1.2) < 0.1, "a bus that sets off again and again: " + meter.getPace());

    // Bad positions and gaps.
    meter = new HvvPace.Meter();
    w = new Walker(meter, 6, 4);
    w.go(0.7, 1200, 60);
    check(meter.getPace() == 1.2, "inaccurate positions don't count");
    for (int i = 0; i < 60; i++)
    {
      w.go(1.4, 15);
      w.mTime += 60_000;
      w.mX += 400;
    }
    check(meter.getPace() == 1.2, "nor do positions with gaps");

    // The pace right now.
    meter = new HvvPace.Meter();
    w = new Walker(meter, 7, 3);
    w.go(1.2, 600);
    w.go(1.8, 240);
    check(meter.getPresent(w.mTime) > 1.55 && meter.getPace() < 1.45, "faster right now than usually");
    check(Double.isNaN(meter.getPresent(w.mTime + 61_000)), "which is old after a minute");
    meter.pause();
    check(Double.isNaN(meter.getPresent(w.mTime)), "and over when the walk is");

    // Walks in a hurry count on their own.
    meter = new HvvPace.Meter();
    check(Math.abs(meter.getHurried() - 1.56) < 1e-6, "a good deal faster than usual at first");
    w = new Walker(meter, 8, 3);
    w.go(1.2, 900);
    final double usual = meter.getPace();
    w.mIsHurrying = true;
    w.go(1.8, 1800);
    check(Math.abs(meter.getPace() - usual) < 0.05, "a hurry doesn't change the usual pace: " + meter.getPace());
    check(meter.getHurried() > 1.65 && meter.getHurried() < 1.9, "1.8 in a hurry: " + meter.getHurried());
    w.mIsHurrying = false;
    w.go(1.7, 3600);
    check(meter.getHurried() >= meter.getPace() * 1.1 - 1e-6, "nobody hurries by walking as fast as always");

    // Saved and brought back.
    meter = new HvvPace.Meter();
    new Walker(meter, 7, 3).go(1.5, 600);
    final HvvPace.Meter copy = new HvvPace.Meter();
    copy.restore((float) meter.getMeters(), (float) meter.getSeconds());
    check(Math.abs(copy.getPace() - meter.getPace()) < 1e-6, "restored");
    copy.restore(0, 0);
    copy.restore(Double.NaN, 5);
    copy.restore(500, 10);
    check(Math.abs(copy.getPace() - meter.getPace()) < 1e-6, "nonsense isn't");

    check(HvvPace.toGti(1.2) == 0 && HvvPace.toGti(1.5) == -1 && HvvPace.toGti(0.9) == 1 && HvvPace.toGti(0.7) == 2,
          "GTI's words");
    for (int word = -1; word <= 2; word++)
      check(HvvPace.toGti(HvvPace.fromGti(word)) == word, "word " + word + " there and back");
    check(TransitousSource.paceQuery(1.2).isEmpty() && TransitousSource.paceQuery(1.4).equals("&pedestrianSpeed=1.4"),
          "MOTIS");
    try
    {
      final org.json.JSONArray words = GtiClient.withTaste(new org.json.JSONObject(), -1).getJSONArray("penalties");
      final StringBuilder text = new StringBuilder();
      for (int i = 0; i < words.length(); i++)
        text.append(words.getJSONObject(i).getString("name")).append(words.getJSONObject(i).getString("value"));
      check(text.toString().equals("ChangeEvent8Walker0AnyHandicap-1"), "GTI's penalties: " + text);
      check(GtiClient.withTaste(new org.json.JSONObject(), 0).getJSONArray("penalties").length() == 2,
            "none for the usual pace");
    }
    catch (GtiException | org.json.JSONException e)
    {
      check(false, "GTI's penalties");
    }
    check(GtiClient.paceWord() == 0, "none for the usual pace");
  }
}
