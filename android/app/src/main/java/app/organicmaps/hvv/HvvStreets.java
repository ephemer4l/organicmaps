package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * The streets around the line of a bus, which can lay the line on them. HVV draws one line for both directions of a
 * street, so on a wide one half of the buses would run against the traffic.
 *
 * The line is followed in small steps. At each one, the streets nearby that lead the same way are candidates, and so is
 * the line itself, since the map doesn't have every road that only buses take. Of all ways through the candidates, the
 * one that stays closest to the line without detours wins.
 */
final class HvvStreets
{
  /** Streets further from the line than this are no candidates. */
  static final double RADIUS_M = 60;

  private static final double M_PER_DEGREE = 111_320;
  private static final double STEP_M = 20;
  /** The direction of the line at a step is that between the points this far before and after it. */
  private static final double DIRECTION_M = 10;
  private static final int MAX_CANDIDATES = 10;
  /** Up to this distance from the line it matters little how far away a street is. */
  private static final double NEAR_M = 15;
  /** Every step of the way that isn't on a street costs this, and so does every change between a street and none. */
  private static final double NO_STREET = 4;
  private static final double LEAVE_STREET = 3;
  /** Every rank of a street costs this at every step. */
  private static final double RANK = 0.25;
  /** A way through the streets costs one more for each time that it is this much longer or shorter than the line. */
  private static final double DETOUR_M = 10;
  /** A way that is longer than the line by more than this isn't looked for. */
  private static final double MAX_DETOUR_M = 120;
  /** Turning around counts as this much of a detour. */
  private static final double TURN_M = 60;
  /** The first and the last step after and before the stops are at least this far from them along the street. */
  private static final double CLEAR_OF_STOP_M = 10;
  /** A bend can make the way on a street seem to go back by this much. */
  private static final double BACK_M = 5;
  /** Points closer together than this are one. */
  private static final double SAME_M = 0.3;
  private static final int NONE = -1;

  /** A place on a street that the bus can be at in a step, or on the line itself without an edge. */
  private static final class Candidate
  {
    final int mEdge;
    /** How far along the edge the place is. */
    final double mAlong;
    final double mX;
    final double mY;
    /** How unlikely the place is by itself. */
    final double mCost;
    /** The cost of the best way here, and the candidate of the step before that it leads through. */
    double mTotal = Double.MAX_VALUE;
    int mBefore = NONE;

    Candidate(int edge, double along, double x, double y, double cost)
    {
      mEdge = edge;
      mAlong = along;
      mX = x;
      mY = y;
      mCost = cost;
    }

    boolean isOnStreet()
    {
      return mEdge != NONE;
    }
  }

  private static final class Step
  {
    final double mX;
    final double mY;
    /** Where the line leads, as a vector of length 1, or two zeros where any direction will do. */
    final double mDirX;
    final double mDirY;
    /** How far along the line the step is, and how far it is from the step before. */
    final double mAlong;
    double mGap;
    @NonNull
    List<Candidate> mCandidates = new ArrayList<>();

    Step(double x, double y, double dirX, double dirY, double along)
    {
      mX = x;
      mY = y;
      mDirX = dirX;
      mDirY = dirY;
      mAlong = along;
    }

    /** How far another place lies ahead in the direction of the line. */
    double getAhead(@NonNull Step place)
    {
      return (place.mX - mX) * mDirX + (place.mY - mY) * mDirY;
    }
  }

  private final double mRefLat;
  private final double mRefLon;
  private final double mCos;

  // The points where the streets bend and meet, in meters.
  private double[] mX = new double[256];
  private double[] mY = new double[256];
  private int mNodeCount;
  // The parts of streets between them. A street that can be driven both ways has two edges for each part.
  private int[] mFrom = new int[512];
  private int[] mTo = new int[512];
  private double[] mLength = new double[512];
  private int[] mReverse = new int[512];
  /** The street and the direction on it that an edge belongs to. */
  private int[] mLane = new int[512];
  private int[] mRank = new int[512];
  /** The next edge that leaves the same point. */
  private int[] mNext = new int[512];
  private int mEdgeCount;
  private int[] mFirst = new int[256];
  /** The edges in each square of the grid. */
  private final Map<Long, List<Integer>> mGrid = new HashMap<>();

  // The points that the last search got to: how far away they are, and by which edge.
  private double[] mDistance = new double[0];
  private int[] mBy = new int[0];
  private int[] mSearch = new int[0];
  private int mSearches;

  /**
   * @param roads the streets one after another. Each has whether it is a one-way street as 1 or 0, its rank, the number
   *     of its points and then their latitudes and longitudes. The higher the rank, the less likely a bus takes it.
   */
  HvvStreets(@NonNull double[] roads, double refLat, double refLon)
  {
    mRefLat = refLat;
    mRefLon = refLon;
    mCos = Math.cos(Math.toRadians(refLat));
    final Map<Long, Integer> nodes = new HashMap<>();
    int lane = 0;
    for (int at = 0; at + 3 <= roads.length;)
    {
      final boolean isOneWay = roads[at] != 0;
      final int rank = (int) roads[at + 1];
      final int count = (int) roads[at + 2];
      at += 3;
      int before = NONE;
      for (int i = 0; i < count && at + 2 <= roads.length; i++, at += 2)
      {
        final int node = nodeAt(roads[at], roads[at + 1], nodes);
        if (before != NONE && node != before)
          addPart(before, node, isOneWay, rank, lane);
        before = node;
      }
      lane += 2;
    }
    mDistance = new double[mNodeCount];
    mBy = new int[mNodeCount];
    mSearch = new int[mNodeCount];
  }

  /**
   * Lays a line on the streets. It keeps its ends, which are the stops themselves and lie next to a street.
   *
   * @param line latitude and longitude pairs.
   * @return the line on the streets, or the same one if it has no course to follow or no streets around.
   */
  @NonNull
  double[] follow(@NonNull double[] line)
  {
    if (line.length < 6 || mEdgeCount == 0)
      return line;
    final List<Step> steps = stepsOf(line);
    for (int k = 0; k < steps.size(); k++)
      findCandidates(steps.get(k), k == 0 || k == steps.size() - 1);
    for (Candidate candidate : steps.get(0).mCandidates)
      candidate.mTotal = candidate.mCost;
    for (int k = 1; k < steps.size(); k++)
      connect(steps.get(k - 1), steps.get(k));
    return isOnStreets(steps) ? wayThrough(steps, line) : line;
  }

  private int nodeAt(double lat, double lon, @NonNull Map<Long, Integer> nodes)
  {
    // Streets that meet share the point where they do. Six decimals are a tenth of a meter.
    final long key = (Math.round(lat * 1e6) << 32) ^ (Math.round(lon * 1e6) & 0xFFFFFFFFL);
    final Integer known = nodes.get(key);
    if (known != null)
      return known;
    if (mNodeCount == mX.length)
    {
      mX = Arrays.copyOf(mX, 2 * mNodeCount);
      mY = Arrays.copyOf(mY, 2 * mNodeCount);
      mFirst = Arrays.copyOf(mFirst, 2 * mNodeCount);
    }
    mX[mNodeCount] = (lon - mRefLon) * M_PER_DEGREE * mCos;
    mY[mNodeCount] = (lat - mRefLat) * M_PER_DEGREE;
    mFirst[mNodeCount] = NONE;
    nodes.put(key, mNodeCount);
    return mNodeCount++;
  }

  private void addPart(int from, int to, boolean isOneWay, int rank, int lane)
  {
    final int there = addEdge(from, to, rank, lane);
    if (!isOneWay)
    {
      final int back = addEdge(to, from, rank, lane + 1);
      mReverse[there] = back;
      mReverse[back] = there;
    }
    final double minX = Math.min(mX[from], mX[to]);
    final double maxX = Math.max(mX[from], mX[to]);
    final double minY = Math.min(mY[from], mY[to]);
    final double maxY = Math.max(mY[from], mY[to]);
    for (long i = cell(minX); i <= cell(maxX); i++)
    {
      for (long j = cell(minY); j <= cell(maxY); j++)
        mGrid.computeIfAbsent(cellKey(i, j), key -> new ArrayList<>()).add(there);
    }
  }

  private int addEdge(int from, int to, int rank, int lane)
  {
    if (mEdgeCount == mFrom.length)
    {
      mFrom = Arrays.copyOf(mFrom, 2 * mEdgeCount);
      mTo = Arrays.copyOf(mTo, 2 * mEdgeCount);
      mLength = Arrays.copyOf(mLength, 2 * mEdgeCount);
      mReverse = Arrays.copyOf(mReverse, 2 * mEdgeCount);
      mLane = Arrays.copyOf(mLane, 2 * mEdgeCount);
      mRank = Arrays.copyOf(mRank, 2 * mEdgeCount);
      mNext = Arrays.copyOf(mNext, 2 * mEdgeCount);
    }
    mFrom[mEdgeCount] = from;
    mTo[mEdgeCount] = to;
    mLength[mEdgeCount] = Math.hypot(mX[to] - mX[from], mY[to] - mY[from]);
    mReverse[mEdgeCount] = NONE;
    mLane[mEdgeCount] = lane;
    mRank[mEdgeCount] = rank;
    mNext[mEdgeCount] = mFirst[from];
    mFirst[from] = mEdgeCount;
    return mEdgeCount++;
  }

  private static long cell(double meters)
  {
    return (long) Math.floor(meters / RADIUS_M);
  }

  private static long cellKey(long i, long j)
  {
    return (i << 32) ^ (j & 0xFFFFFFFFL);
  }

  /**
   * The steps along a line: its first point, every {@link #STEP_M} from the second point to the last but one, and its
   * last point. The first and the last part only lead from and to the stops, so nothing drives along them. Steps next
   * to a stop are left out, since the place on the street beside it may well come before the one beside them.
   */
  @NonNull
  private List<Step> stepsOf(@NonNull double[] line)
  {
    final HvvGeo.Path path = new HvvGeo.Path(line);
    final int last = line.length / 2 - 1;
    final double begin = path.alongAt(1);
    final double end = path.alongAt(last - 1);
    final Step first = new Step(x(line[1]), y(line[0]), 0, 0, 0);
    final Step finish = new Step(x(line[2 * last + 1]), y(line[2 * last]), 0, 0, path.length());
    final List<Step> steps = new ArrayList<>();
    final int parts = (int) Math.ceil((end - begin) / STEP_M);
    for (int i = 0; i <= parts; i++)
    {
      final double along = parts == 0 ? begin : begin + (end - begin) * i / parts;
      final double[] at = path.pointAt(along);
      final double[] a = path.pointAt(Math.max(begin, along - DIRECTION_M));
      final double[] b = path.pointAt(Math.min(end, along + DIRECTION_M));
      final double dx = x(b[1]) - x(a[1]);
      final double dy = y(b[0]) - y(a[0]);
      final double length = Math.hypot(dx, dy);
      // Where the line turns back, it leads both ways.
      final boolean isClear = length > DIRECTION_M / 2;
      steps.add(new Step(x(at[1]), y(at[0]), isClear ? dx / length : 0, isClear ? dy / length : 0, along));
    }
    while (!steps.isEmpty() && steps.get(0).getAhead(first) > -CLEAR_OF_STOP_M)
      steps.remove(0);
    while (!steps.isEmpty() && steps.get(steps.size() - 1).getAhead(finish) < CLEAR_OF_STOP_M)
      steps.remove(steps.size() - 1);
    steps.add(0, first);
    steps.add(finish);
    for (int k = 1; k < steps.size(); k++)
      steps.get(k).mGap = steps.get(k).mAlong - steps.get(k - 1).mAlong;
    return steps;
  }

  /** Finds the closest place to a step on each street that leads the same way. */
  private void findCandidates(@NonNull Step step, boolean isStop)
  {
    final Map<Integer, Candidate> byLane = new HashMap<>();
    for (long i = cell(step.mX) - 1; i <= cell(step.mX) + 1; i++)
    {
      for (long j = cell(step.mY) - 1; j <= cell(step.mY) + 1; j++)
      {
        final List<Integer> edges = mGrid.get(cellKey(i, j));
        for (int k = 0; edges != null && k < edges.size(); k++)
        {
          final int edge = edges.get(k);
          addCandidate(step, edge, byLane);
          if (mReverse[edge] != NONE)
            addCandidate(step, mReverse[edge], byLane);
        }
      }
    }
    step.mCandidates.addAll(byLane.values());
    Collections.sort(step.mCandidates, (a, b) -> Double.compare(a.mCost, b.mCost));
    if (step.mCandidates.size() > MAX_CANDIDATES)
      step.mCandidates = new ArrayList<>(step.mCandidates.subList(0, MAX_CANDIDATES));
    step.mCandidates.add(new Candidate(NONE, 0, step.mX, step.mY, isStop ? NO_STREET : 0));
  }

  private void addCandidate(@NonNull Step step, int edge, @NonNull Map<Integer, Candidate> byLane)
  {
    final double length = mLength[edge];
    final double dirX = (mX[mTo[edge]] - mX[mFrom[edge]]) / length;
    final double dirY = (mY[mTo[edge]] - mY[mFrom[edge]]) / length;
    final double along = (step.mX - mX[mFrom[edge]]) * dirX + (step.mY - mY[mFrom[edge]]) * dirY;
    final double at = Math.max(0, Math.min(length, along));
    final double x = mX[mFrom[edge]] + at * dirX;
    final double y = mY[mFrom[edge]] + at * dirY;
    final double distance = Math.hypot(step.mX - x, step.mY - y);
    if (distance > RADIUS_M)
      return;
    double cost = distance <= NEAR_M ? distance * distance / (2 * NEAR_M * NEAR_M) : distance / NEAR_M - 0.5;
    cost += RANK * mRank[edge];
    if (step.mDirX != 0 || step.mDirY != 0)
    {
      final double cosine = step.mDirX * dirX + step.mDirY * dirY;
      // Next to a corner, the line can lead across the street already.
      if (cosine < -0.3)
        return;
      cost += cosine < 0.3 ? NO_STREET : 1.5 * (1 - cosine);
    }
    final Candidate known = byLane.get(mLane[edge]);
    if (known == null || cost < known.mCost)
      byLane.put(mLane[edge], new Candidate(edge, at, x, y, cost));
  }

  /** Finds the best way to each candidate of a step from those of the step before. */
  private void connect(@NonNull Step before, @NonNull Step step)
  {
    final double noStreet = NO_STREET * step.mGap / STEP_M;
    for (int i = 0; i < before.mCandidates.size(); i++)
    {
      final Candidate from = before.mCandidates.get(i);
      if (from.mTotal == Double.MAX_VALUE)
        continue;
      if (from.isOnStreet())
        searchFrom(from, step.mGap + MAX_DETOUR_M);
      for (Candidate to : step.mCandidates)
      {
        double cost;
        if (from.isOnStreet() && to.isOnStreet())
        {
          final double way = wayTo(from, to);
          cost = Double.isNaN(way) ? Double.NaN : Math.abs(way - step.mGap) / DETOUR_M;
        }
        else
          cost = noStreet + (from.isOnStreet() || to.isOnStreet() ? LEAVE_STREET : 0);
        cost += from.mTotal + to.mCost;
        if (cost < to.mTotal)
        {
          to.mTotal = cost;
          to.mBefore = i;
        }
      }
    }
  }

  /** Finds how far it is through the streets from a place to all points within a distance. */
  private void searchFrom(@NonNull Candidate from, double limit)
  {
    mSearches++;
    final PriorityQueue<Long> queue = new PriorityQueue<>();
    reach(mTo[from.mEdge], mLength[from.mEdge] - from.mAlong, from.mEdge, queue);
    // Turning around right there.
    if (mReverse[from.mEdge] != NONE)
      reach(mFrom[from.mEdge], from.mAlong + TURN_M, mReverse[from.mEdge], queue);
    while (!queue.isEmpty())
    {
      final long entry = queue.poll();
      final int node = (int) entry;
      final double distance = mDistance[node];
      // The point has been got to on a shorter way meanwhile.
      if ((entry >> 32) > (long) (distance * 100))
        continue;
      for (int edge = mFirst[node]; edge != NONE; edge = mNext[edge])
      {
        if (edge != mReverse[mBy[node]] && distance + mLength[edge] <= limit)
          reach(mTo[edge], distance + mLength[edge], edge, queue);
      }
    }
  }

  private void reach(int node, double distance, int by, @NonNull PriorityQueue<Long> queue)
  {
    if (mSearch[node] == mSearches && mDistance[node] <= distance)
      return;
    mSearch[node] = mSearches;
    mDistance[node] = distance;
    mBy[node] = by;
    queue.add(((long) (distance * 100) << 32) | node);
  }

  /** How far it is to a place from the one that was searched from, or NaN if that is too far. */
  private double wayTo(@NonNull Candidate from, @NonNull Candidate to)
  {
    if (isStraightOn(from, to))
      return Math.max(0, to.mAlong - from.mAlong);
    final int node = mFrom[to.mEdge];
    if (to.mEdge == mReverse[from.mEdge])
    {
      final double back = from.mAlong - (mLength[to.mEdge] - to.mAlong);
      if (back >= -BACK_M)
        return Math.max(0, back) + TURN_M;
    }
    if (mSearch[node] != mSearches)
      return Double.NaN;
    return mDistance[node] + to.mAlong + (mReverse[mBy[node]] == to.mEdge ? TURN_M : 0);
  }

  private static boolean isStraightOn(@NonNull Candidate from, @NonNull Candidate to)
  {
    return to.mEdge == from.mEdge && to.mAlong >= from.mAlong - BACK_M;
  }

  /** Whether the best way is on streets for the most part. If not, the line isn't that of a bus on this map. */
  private static boolean isOnStreets(@NonNull List<Step> steps)
  {
    int on = 0;
    int index = bestOf(steps.get(steps.size() - 1));
    for (int k = steps.size() - 1; k >= 0; k--)
    {
      final Candidate candidate = steps.get(k).mCandidates.get(index);
      if (candidate.isOnStreet())
        on++;
      index = candidate.mBefore;
    }
    return 2 * on > steps.size();
  }

  private static int bestOf(@NonNull Step step)
  {
    int best = 0;
    for (int i = 1; i < step.mCandidates.size(); i++)
    {
      if (step.mCandidates.get(i).mTotal < step.mCandidates.get(best).mTotal)
        best = i;
    }
    return best;
  }

  /** Puts the best way through the candidates together. */
  @NonNull
  private double[] wayThrough(@NonNull List<Step> steps, @NonNull double[] line)
  {
    final Candidate[] best = new Candidate[steps.size()];
    int index = bestOf(steps.get(steps.size() - 1));
    for (int k = steps.size() - 1; k >= 0; k--)
    {
      best[k] = steps.get(k).mCandidates.get(index);
      index = best[k].mBefore;
    }

    final List<double[]> way = new ArrayList<>();
    way.add(new double[] {steps.get(0).mX, steps.get(0).mY});
    for (int k = 0; k < best.length; k++)
    {
      final Candidate at = best[k];
      final boolean isStreet = at.isOnStreet() && k > 0 && best[k - 1].isOnStreet();
      if (isStreet)
        addPointsBetween(best[k - 1], at, steps.get(k).mGap + MAX_DETOUR_M, way);
      // On a street, only the places where the way begins and ends aren't points of the street.
      if (!isStreet || k + 1 == best.length || !best[k + 1].isOnStreet())
        addPoint(at.mX, at.mY, way);
    }
    addPoint(steps.get(steps.size() - 1).mX, steps.get(steps.size() - 1).mY, way);
    if (way.size() < 2)
      return line;

    final double[] result = new double[2 * way.size()];
    for (int i = 0; i < way.size(); i++)
    {
      result[2 * i] = mRefLat + way.get(i)[1] / M_PER_DEGREE;
      result[2 * i + 1] = mRefLon + way.get(i)[0] / (M_PER_DEGREE * mCos);
    }
    // The ends stay exactly where they are.
    System.arraycopy(line, 0, result, 0, 2);
    System.arraycopy(line, line.length / 2 * 2 - 2, result, result.length - 2, 2);
    return result;
  }

  /** Adds the points of the streets that the shortest way from one place to another passes. */
  private void addPointsBetween(@NonNull Candidate from, @NonNull Candidate to, double limit,
                                @NonNull List<double[]> way)
  {
    if (isStraightOn(from, to))
      return;
    searchFrom(from, limit);
    if (to.mEdge == mReverse[from.mEdge] && from.mAlong - (mLength[to.mEdge] - to.mAlong) >= -BACK_M)
    {
      // The way turns around here.
      addPoint(from.mX, from.mY, way);
      return;
    }
    final List<Integer> nodes = new ArrayList<>();
    int node = mFrom[to.mEdge];
    nodes.add(node);
    while (mBy[node] != from.mEdge && mBy[node] != mReverse[from.mEdge])
    {
      node = mFrom[mBy[node]];
      nodes.add(node);
    }
    if (mBy[node] != from.mEdge)
      addPoint(from.mX, from.mY, way);
    for (int i = nodes.size() - 1; i >= 0; i--)
      addPoint(mX[nodes.get(i)], mY[nodes.get(i)], way);
  }

  private static void addPoint(double x, double y, @NonNull List<double[]> way)
  {
    final double[] last = way.get(way.size() - 1);
    if (Math.hypot(x - last[0], y - last[1]) > SAME_M)
      way.add(new double[] {x, y});
  }

  private double x(double lon)
  {
    return (lon - mRefLon) * M_PER_DEGREE * mCos;
  }

  private double y(double lat)
  {
    return (lat - mRefLat) * M_PER_DEGREE;
  }
}
