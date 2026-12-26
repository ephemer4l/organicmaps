package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;

/**
 * Tells from what a traffic light has shown when it will be green. Most lights go through the same cycle again and
 * again, but buses, long queues and people who push a button change each of them a little. So this takes the earlier
 * cycles that were like the present one up to the same moment, and looks at what came after it.
 */
final class LightForecast
{
  /** What the city's data call the states of a light. Nobody may start at any of the others. */
  private static final int GREEN = 3;
  private static final int GREEN_FLASHING = 6;
  private static final int DARK = 0;
  private static final int AMBER_FLASHING = 5;
  private static final int UNKNOWN = 9;

  /** Two cycles whose lengths differ by more than this belong to different programs. */
  private static final long SAME_LENGTH_MS = 2_000;
  /** If no cycle has begun for so many times its length, nobody knows what the light is doing. */
  private static final int MAX_MISSING = 4;
  private static final int MIN_CYCLES = 5;
  /** A cycle counts a third if its last change was this much earlier or later than the present one's. */
  private static final double SIMILAR_MS = 5_000;
  /** The same if there are too few such cycles. */
  private static final double LESS_SIMILAR_MS = 20_000;
  /** A light that hasn't changed for longer than this just stays as it is. */
  private static final long LONGEST_MS = 150_000;
  /** What was this long ago counts a third. */
  private static final double MEMORY_MS = 30 * 60_000;
  /** So much has to be known in full cycles. */
  private static final double MIN_WEIGHT = 1.5;

  /** The changes of the light, from the first one on. */
  @NonNull
  private final long[] mTimes;
  @NonNull
  private final int[] mStates;
  /** When its cycles began, or nothing if that isn't known. */
  @NonNull
  private final long[] mCycles;

  LightForecast(@NonNull long[] times, @NonNull int[] states, @NonNull long[] cycles)
  {
    mTimes = times;
    mStates = states;
    mCycles = cycles;
  }

  static boolean isGreen(int state)
  {
    return state == GREEN || state == GREEN_FLASHING;
  }

  /** Whether the light is on and tells who may go. */
  boolean isOn(long now)
  {
    final int last = indexAt(now);
    return last >= 0 && mStates[last] != DARK && mStates[last] != AMBER_FLASHING && mStates[last] != UNKNOWN;
  }

  boolean isGreen(long time)
  {
    final int last = indexAt(time);
    return last >= 0 && isGreen(mStates[last]);
  }

  /** What came after the moments of earlier cycles that were like the present one. */
  static final class Outlook
  {
    private final boolean mIsGreen;
    /** For each of these moments, whether the light was green that many seconds later. */
    @NonNull
    private final boolean[][] mGreen;
    /** How much each of them counts. All together count 1. */
    @NonNull
    private final double[] mWeights;

    private Outlook(boolean isGreen, @NonNull boolean[][] green, @NonNull double[] weights)
    {
      mIsGreen = isGreen;
      mGreen = green;
      mWeights = weights;
    }

    /** Whether the light is green right now. */
    boolean isGreen()
    {
      return mIsGreen;
    }

    /** How many seconds this looks ahead. */
    int size()
    {
      return mGreen[0].length;
    }

    int getCount()
    {
      return mWeights.length;
    }

    double getWeight(int moment)
    {
      return mWeights[moment];
    }

    boolean isGreen(int moment, int second)
    {
      return mGreen[moment][second];
    }

    /** How likely the light is green in so many seconds. */
    double getChance(int second)
    {
      double chance = 0;
      for (int i = 0; i < mWeights.length; i++)
        chance += mGreen[i][second] ? mWeights[i] : 0;
      return chance;
    }

    /**
     * How many seconds it takes until the light changes to green, or from it.
     *
     * @param part how much of what came before had changed by then, such as a half for the most likely moment.
     */
    int getChange(double part)
    {
      final double[] weights = new double[size() + 1];
      for (int i = 0; i < mWeights.length; i++)
      {
        int second = 0;
        while (second < size() && mGreen[i][second] == mIsGreen)
          second++;
        weights[second] += mWeights[i];
      }
      double sum = 0;
      for (int second = 0; second < size(); second++)
      {
        sum += weights[second];
        if (sum >= part)
          return second;
      }
      return size();
    }
  }

  /**
   * Looks ahead from a moment on.
   *
   * @param seconds how far.
   * @return null if nobody can tell.
   */
  @Nullable
  Outlook lookAhead(long now, int seconds)
  {
    if (!isOn(now))
      return null;
    final long[] samples = getSamples(now - seconds * 1000L, now);
    double[] weights = getWeights(samples, now, SIMILAR_MS);
    if (sum(weights) < MIN_WEIGHT)
      weights = getWeights(samples, now, LESS_SIMILAR_MS);
    final double sum = sum(weights);
    if (sum < MIN_WEIGHT)
      return null;
    final boolean[][] green = new boolean[samples.length][seconds];
    for (int i = 0; i < samples.length; i++)
    {
      weights[i] /= sum;
      for (int second = 0; second < seconds; second++)
        green[i][second] = isGreen(samples[i] + second * 1000L);
    }
    return new Outlook(isGreen(now), green, weights);
  }

  /** The moments of earlier cycles that correspond to the present one, up to a time. */
  @NonNull
  private long[] getSamples(long until, long now)
  {
    final int count = mCycles.length;
    final long length = getLength();
    if (length > 0 && now - mCycles[count - 1] < MAX_MISSING * length)
    {
      final long at = Math.floorMod(now - mCycles[count - 1], length);
      int first = count - 1;
      while (first > 0 && Math.abs(mCycles[first] - mCycles[first - 1] - length) <= SAME_LENGTH_MS)
        first--;
      final long[] samples = new long[count - first];
      int size = 0;
      for (int i = first; i < count && mCycles[i] + at <= until; i++)
        samples[size++] = mCycles[i] + at;
      if (size >= MIN_CYCLES)
        return Arrays.copyOf(samples, size);
    }
    // If the cycles aren't known or have just changed, the last change of the light is all there is to go by.
    final long since = now - mTimes[getLastChange(now)];
    final long[] samples = new long[mTimes.length];
    int size = 0;
    for (int i = 1; i < mTimes.length; i++)
    {
      if (isGreen(mStates[i]) != isGreen(mStates[i - 1]) && mTimes[i] + since <= until)
        samples[size++] = mTimes[i] + since;
    }
    return Arrays.copyOf(samples, size);
  }

  /** How long a cycle takes in the program that runs now, or 0 if that can't be told. */
  private long getLength()
  {
    final int count = Math.min(mCycles.length - 1, 2 * MIN_CYCLES);
    if (count < MIN_CYCLES)
      return 0;
    final long[] lengths = new long[count];
    for (int i = 0; i < count; i++)
      lengths[i] = mCycles[mCycles.length - 1 - i] - mCycles[mCycles.length - 2 - i];
    Arrays.sort(lengths);
    return lengths[count / 2];
  }

  @NonNull
  private double[] getWeights(@NonNull long[] samples, long now, double similar)
  {
    final boolean isGreen = isGreen(now);
    final long since = getSince(now);
    final double[] weights = new double[samples.length];
    for (int i = 0; i < samples.length; i++)
    {
      final long time = samples[i];
      if (indexAt(time) < 0 || isGreen(time) != isGreen)
        continue;
      weights[i] = Math.exp(-Math.abs(getSince(time) - since) / similar - (now - time) / MEMORY_MS);
    }
    return weights;
  }

  /** For how long the light has been green, or not green, at a moment. */
  private long getSince(long time)
  {
    return Math.min(LONGEST_MS, time - mTimes[getLastChange(time)]);
  }

  /** The change after which the light has been green, or not green, until a moment. */
  private int getLastChange(long time)
  {
    int index = Math.max(0, indexAt(time));
    while (index > 0 && isGreen(mStates[index]) == isGreen(mStates[index - 1]))
      index--;
    return index;
  }

  /** The last change before a moment, or -1. */
  private int indexAt(long time)
  {
    final int index = Arrays.binarySearch(mTimes, time);
    return index >= 0 ? index : -index - 2;
  }

  private static double sum(@NonNull double[] numbers)
  {
    double sum = 0;
    for (double number : numbers)
      sum += number;
    return sum;
  }
}
