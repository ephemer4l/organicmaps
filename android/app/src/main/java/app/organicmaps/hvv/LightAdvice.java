package app.organicmaps.hvv;

import androidx.annotation.NonNull;

/**
 * How fast to ride to a traffic light. The best speed gets the user past it soon and with little effort. Whoever would
 * only wait there can just as well ride slowly, and doesn't have to set off again. Hurrying is only worth it if they
 * would miss the light otherwise.
 */
final class LightAdvice
{
  /** In meters per second. Slower than this, it's hard to keep one's balance. */
  static final double MIN_SPEED = 2.2;
  /** Nobody has to hurry to a light at more than this, or at more than this many times their usual speed. */
  private static final double MAX_SPEED = 7.5;
  private static final double MAX_HURRY = 1.25;
  private static final double STEP = 0.1;
  /** What is needed to tell the effort: the user's weight with their bicycle, and how much the air brakes at 1 m/s. */
  private static final double KG = 100;
  private static final double AIR_N = 0.36;
  /** Nobody likes to stop, even if that costs nothing. */
  private static final double STOP_S = 4;
  /** The light has to be green for this long before and after the user gets there. */
  private static final int BEFORE_S = 1;
  private static final int AFTER_S = 2;
  /** The speed that was advised before is worth this much, so that it doesn't change all the time. */
  private static final double STEADY_S = 1.5;

  /** In meters per second. */
  final double mSpeed;
  /** How likely the user gets past the light without a stop. */
  final double mChance;

  private LightAdvice(double speed, double chance)
  {
    mSpeed = speed;
    mChance = chance;
  }

  /**
   * Finds the best speed.
   *
   * @param meters how far it is to the light.
   * @param usual how fast the user rides on such a road.
   * @param before what was advised a moment ago, or 0.
   */
  @NonNull
  static LightAdvice find(@NonNull LightForecast.Outlook outlook, double meters, double usual, double before)
  {
    final double max = Math.max(MIN_SPEED, Math.min(MAX_SPEED, MAX_HURRY * usual));
    // How much effort a second is worth to the user. If it were more or less, they wouldn't usually ride like this.
    final double joules = 2 * AIR_N * usual * usual * usual;
    LightAdvice best = new LightAdvice(usual, 0);
    double least = Double.MAX_VALUE;
    for (double speed = MIN_SPEED; speed <= max + STEP / 2; speed += STEP)
    {
      final int there = (int) Math.round(meters / speed);
      if (there + AFTER_S >= outlook.size())
        continue;
      double cost = meters * AIR_N * (speed * speed - usual * usual) / joules;
      if (Math.abs(speed - before) < 1.5 * STEP)
        cost -= STEADY_S;
      final double onward = getSpeedUp(speed, usual) / joules;
      final double stop = getSpeedUp(0, usual) / joules + STOP_S;
      double chance = 0;
      for (int moment = 0; moment < outlook.getCount(); moment++)
      {
        final boolean isThrough = isGreenAround(outlook, moment, there);
        int past = there;
        while (past < outlook.size() && !outlook.isGreen(moment, past))
          past++;
        cost += outlook.getWeight(moment) * (past + (isThrough ? onward : stop));
        chance += isThrough ? outlook.getWeight(moment) : 0;
      }
      if (cost >= least)
        continue;
      least = cost;
      best = new LightAdvice(speed, chance);
    }
    return best;
  }

  /** How much effort it takes to get from one speed to another, in joules. */
  private static double getSpeedUp(double from, double to)
  {
    return KG / 2 * Math.max(0, to * to - from * from);
  }

  private static boolean isGreenAround(@NonNull LightForecast.Outlook outlook, int moment, int second)
  {
    for (int i = Math.max(0, second - BEFORE_S); i <= second + AFTER_S; i++)
    {
      if (!outlook.isGreen(moment, i))
        return false;
    }
    return true;
  }
}
