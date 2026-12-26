#include "app/organicmaps/sdk/hvv/HvvWalkMap.hpp"

#include "geometry/parametrized_segment.hpp"
#include "geometry/segment2d.hpp"

#include "base/assert.hpp"

#include <algorithm>
#include <cmath>
#include <functional>
#include <map>
#include <queue>
#include <set>
#include <utility>

namespace hvv
{
namespace
{
double constexpr kCellMeters = 40.0;
// Points of two ways this close are the same one, which makes a junction.
double constexpr kSamePointMeters = 0.01;

// How far people step over open ground. Without any way that close, it can be further.
double constexpr kStepMeters[] = {40.0, 80.0, 160.0, 320.0};
double constexpr kAsideMeters[] = {8.0, 16.0, 24.0, 32.0};
double constexpr kStepPrice = 1.5;
double constexpr kLawnPrice = 1.5;
double constexpr kLawnSampleMeters = 2.0;
// A step begins and ends at the outline of things. That isn't passing them yet.
double constexpr kTouchMeters = 0.3;
double constexpr kGateMeters = 3.0;
// Many gates aren't on the map. Around a house there has to be one, but elsewhere people have no reason to look for it.
double constexpr kHouseFencePrice = 150.0;
double constexpr kFencePrice = 300.0;

// Going to the middle of a house when its entrances are known, or to something deep inside of it.
double constexpr kNoEntrancePrice = 200.0;
double constexpr kThroughWallPrice = 30.0;
double constexpr kEntranceMeters = 1.5;
double constexpr kCenterMeters = 1.0;
// Something this close to the wall of its house, such as a shop, has a door of its own.
double constexpr kOwnDoorMeters = 12.0;

// Walking through private ground costs this much on the way in and on the way out.
double constexpr kPrivatePrice = 300.0;
// So does getting through where somebody has just turned round.
double constexpr kClosedPrice = 1000.0;
// People only go out of their way for a steep climb. One of 10% is as good as twice as far on flat ground, and they
// don't care how steep it is downhill. See Broach, Dill, "Pedestrian Route Choice Model Estimated from Revealed
// Preference GPS Data", 2015. Walking up such a climb takes about twice the energy, too.
double constexpr kMinSlope = 0.04;
double constexpr kDoubleSlope = 0.10;
double constexpr kMaxClimb = 3.0;
double constexpr kSlopeStepMeters = 40.0;
// Going up stairs costs this many times as much as going down.
double constexpr kStairsClimb = 2.0;
// The ways of a walk are this much longer for a search that looks for an alternative to it.
double constexpr kTakenFactor = 1.6;
// For a step over open ground, the line of what is closed reaches this part of its length further at both ends.
double constexpr kClosedStepFactor = 1.0;
double constexpr kLevelMeters = 6.0;
// Something in a house can be in the underpass that is right there.
double constexpr kAboveMeters = 15.0;
// A sidewalk is this close to its road and goes about the same way.
double constexpr kSidewalkMeters = 25.0;
double constexpr kSidewalkCos = 0.9;
double constexpr kSidewalkLength = 5.0;
// How far on the direction of a way is looked at.
double constexpr kAheadMeters = 8.0;

m2::RectD GetRect(m2::PointD const & a, m2::PointD const & b)
{
  return m2::RectD(a, b);
}

m2::RectD GetRect(m2::TriangleD const & t)
{
  m2::RectD rect(t.p1(), t.p2());
  rect.Add(t.p3());
  return rect;
}

m2::RectD GetRect(m2::PointD const & center, double radius)
{
  return m2::RectD(center.x - radius, center.y - radius, center.x + radius, center.y + radius);
}

m2::PointD GetClosest(m2::PointD const & point, m2::PointD const & a, m2::PointD const & b)
{
  return m2::ParametrizedSegment<m2::PointD>(a, b).ClosestPointTo(point);
}

bool IsInside(m2::PointD const & point, m2::TriangleD const & t)
{
  return m2::IsPointInsideTriangle(point, t.p1(), t.p2(), t.p3());
}

// Whether a point is in a triangle or at its side.
bool IsNextTo(m2::PointD const & point, m2::TriangleD const & t)
{
  auto const isNear = [&point](m2::PointD const & a, m2::PointD const & b)
  { return GetClosest(point, a, b).Length(point) <= kEntranceMeters; };
  return IsInside(point, t) || isNear(t.p1(), t.p2()) || isNear(t.p2(), t.p3()) || isNear(t.p3(), t.p1());
}

// Where two lines cross that do so.
m2::PointD GetCrossing(m2::PointD const & a, m2::PointD const & b, m2::PointD const & c, m2::PointD const & d)
{
  auto const area = m2::CrossProduct(b - a, d - c);
  return area == 0.0 ? a : a + (b - a) * (m2::CrossProduct(c - a, d - c) / area);
}

// How many times as much a way costs because of its slope, which is positive uphill.
double GetClimbPrice(double slope, bool isStairs)
{
  if (!isStairs)
    return std::clamp(1.0 + (slope - kMinSlope) / (kDoubleSlope - kMinSlope), 1.0, kMaxClimb);
  // Those of a bridge or an underpass lead up as often as down.
  if (std::abs(slope) < kMinSlope)
    return (1.0 + kStairsClimb) / 2.0;
  return slope > 0.0 ? kStairsClimb : 1.0;
}

bool Crosses(m2::PointD const & from, m2::PointD const & to, m2::TriangleD const & t)
{
  return m2::SegmentsIntersect(from, to, t.p1(), t.p2()) || m2::SegmentsIntersect(from, to, t.p2(), t.p3()) ||
         m2::SegmentsIntersect(from, to, t.p3(), t.p1()) || IsInside(from, t);
}
}  // namespace

WalkMap::Grid::Grid(m2::RectD const & rect)
  : m_rect(rect)
  , m_columns(static_cast<size_t>(rect.SizeX() / kCellMeters) + 1)
  , m_rows(static_cast<size_t>(rect.SizeY() / kCellMeters) + 1)
  , m_cells(m_columns * m_rows)
{}

template <class Fn>
void WalkMap::Grid::ForEachCell(m2::RectD const & rect, Fn && fn) const
{
  // What lies outside is in the cells at the border.
  auto const getCell = [](double offset, size_t count)
  { return static_cast<size_t>(std::clamp(offset / kCellMeters, 0.0, static_cast<double>(count - 1))); };
  auto const minX = getCell(rect.minX() - m_rect.minX(), m_columns);
  auto const maxX = getCell(rect.maxX() - m_rect.minX(), m_columns);
  auto const minY = getCell(rect.minY() - m_rect.minY(), m_rows);
  auto const maxY = getCell(rect.maxY() - m_rect.minY(), m_rows);
  for (size_t y = minY; y <= maxY; ++y)
    for (size_t x = minX; x <= maxX; ++x)
      fn(y * m_columns + x);
}

void WalkMap::Grid::Add(uint32_t id, m2::RectD const & rect)
{
  ForEachCell(rect, [&](size_t cell) { m_cells[cell].push_back(id); });
}

template <class Fn>
void WalkMap::Grid::ForEach(m2::RectD const & rect, Fn && fn) const
{
  ForEachCell(rect, [&](size_t cell)
  {
    for (auto const id : m_cells[cell])
      fn(id);
  });
}

WalkMap::WalkMap(m2::RectD const & rect)
  : m_segmentGrid(rect)
  , m_barrierGrid(rect)
  , m_gateGrid(rect)
  , m_triangleGrid(rect)
  , m_entranceGrid(rect)
{}

uint32_t WalkMap::GetNode(m2::PointD const & point)
{
  m2::PointI const key(static_cast<int32_t>(std::lround(point.x / kSamePointMeters)),
                       static_cast<int32_t>(std::lround(point.y / kSamePointMeters)));
  auto const [it, isNew] = m_nodeIds.emplace(key, static_cast<uint32_t>(m_nodes.size()));
  if (isNew)
  {
    m_nodes.push_back(point);
    m_junctionPrices.push_back(0.0);
    m_edges.emplace_back();
  }
  return it->second;
}

void WalkMap::AddWay(std::vector<m2::PointD> const & points, Way const & way)
{
  auto const id = static_cast<uint32_t>(m_ways.size());
  auto const climb = GetClimbPrice(0.0 /* slope */, way.m_isStairs);
  m_ways.push_back(way);
  for (size_t i = 1; i < points.size(); ++i)
  {
    auto const a = GetNode(points[i - 1]);
    auto const b = GetNode(points[i]);
    if (a == b)
      continue;
    for (auto const node : {a, b})
      m_junctionPrices[node] = std::max(m_junctionPrices[node], way.m_junctionPrice);
    auto const length = points[i - 1].Length(points[i]);
    auto const segment = static_cast<uint32_t>(m_segments.size());
    m_edges[a].push_back({b, id, segment, length});
    m_edges[b].push_back({a, id, segment, length});
    m_segmentGrid.Add(segment, GetRect(points[i - 1], points[i]));
    m_segments.push_back({points[i - 1], points[i], a, b, id, static_cast<uint32_t>(i - 1), climb, climb});
  }
}

void WalkMap::SetSlopes(Slopes const & slopes)
{
  for (auto & segment : m_segments)
  {
    auto const & way = m_ways[segment.m_way];
    // Below a bridge and above a tunnel, the ground has nothing to do with it.
    if (way.m_level != 0)
      continue;
    auto const step = segment.m_b - segment.m_a;
    auto const length = step.Length();
    auto const count = static_cast<int>(length / kSlopeStepMeters) + 1;
    segment.m_climbForward = 0.0;
    segment.m_climbBackward = 0.0;
    for (int i = 0; i < count; ++i)
    {
      auto const slope = m2::DotProduct(slopes.Get(segment.m_a + step * ((i + 0.5) / count)), step) / length;
      segment.m_climbForward += GetClimbPrice(slope, way.m_isStairs) / count;
      segment.m_climbBackward += GetClimbPrice(-slope, way.m_isStairs) / count;
    }
  }
}

void WalkMap::AddObstacle(m2::PointD const & point, double price)
{
  auto & obstacle = m_obstacles[GetNode(point)];
  obstacle = std::max(obstacle, price);
}

void WalkMap::AddGate(Gate const & gate)
{
  m_gateGrid.Add(static_cast<uint32_t>(m_gates.size()), GetRect(gate.m_point, 0.0));
  m_gates.push_back(gate);
}

void WalkMap::AddBarrier(std::vector<m2::PointD> const & points, double price)
{
  AddBarrier(points, price, false /* isFence */);
}

void WalkMap::AddFence(std::vector<m2::PointD> const & points)
{
  AddBarrier(points, 0.0 /* price */, true /* isFence */);
}

void WalkMap::AddBarrier(std::vector<m2::PointD> const & points, double price, bool isFence)
{
  for (size_t i = 1; i < points.size(); ++i)
  {
    m_barrierGrid.Add(static_cast<uint32_t>(m_barriers.size()), GetRect(points[i - 1], points[i]));
    m_barriers.push_back({points[i - 1], points[i], price, isFence});
  }
}

void WalkMap::AddArea(std::vector<m2::TriangleD> const & triangles, Ground ground, m2::PointD const & center)
{
  Area area{ground, center, {}};
  for (auto const & triangle : triangles)
  {
    auto const rect = GetRect(triangle);
    area.m_rect.Add(rect);
    m_triangleGrid.Add(static_cast<uint32_t>(m_triangles.size()), rect);
    m_triangles.push_back({triangle, static_cast<uint32_t>(m_areas.size())});
  }
  m_areas.push_back(area);
}

void WalkMap::AddHouse(std::vector<m2::TriangleD> const & triangles, m2::PointD const & center)
{
  AddArea(triangles, Ground::House, center);
}

void WalkMap::AddWater(std::vector<m2::TriangleD> const & triangles)
{
  AddArea(triangles, Ground::Water, {});
}

void WalkMap::AddLawn(std::vector<m2::TriangleD> const & triangles)
{
  AddArea(triangles, Ground::Lawn, {});
}

void WalkMap::AddEntrance(m2::PointD const & point, bool isMain)
{
  m_entranceGrid.Add(static_cast<uint32_t>(m_entrances.size()), GetRect(point, 0.0));
  m_entrances.push_back({point, isMain});
}

std::vector<uint32_t> WalkMap::GetHouses(m2::PointD const & point) const
{
  std::vector<uint32_t> houses;
  m_triangleGrid.ForEach(GetRect(point, 0.0), [&](uint32_t id)
  {
    auto const & [triangle, area] = m_triangles[id];
    if (m_areas[area].m_ground == Ground::House && IsInside(point, triangle) &&
        std::find(houses.begin(), houses.end(), area) == houses.end())
      houses.push_back(area);
  });
  return houses;
}

std::vector<m2::PointD> WalkMap::GetEntrances(uint32_t house) const
{
  auto rect = m_areas[house].m_rect;
  rect.Inflate(kEntranceMeters, kEntranceMeters);
  std::vector<m2::PointD> all;
  std::vector<m2::PointD> main;
  std::set<uint32_t> seen;
  m_entranceGrid.ForEach(rect, [&](uint32_t id)
  {
    auto const & [point, isMain] = m_entrances[id];
    if (!rect.IsPointInside(point) || !seen.insert(id).second)
      return;
    bool isNext = false;
    m_triangleGrid.ForEach(GetRect(point, kEntranceMeters), [&](uint32_t triangle)
    {
      auto const & [t, owner] = m_triangles[triangle];
      isNext = isNext || (owner == house && IsNextTo(point, t));
    });
    if (!isNext)
      return;
    all.push_back(point);
    if (isMain)
      main.push_back(point);
  });
  return main.empty() ? all : main;
}

double WalkMap::GetDepth(m2::PointD const & point, uint32_t house) const
{
  // A side that two of its triangles share is inside of the house.
  std::set<uint32_t> seen;
  std::map<std::pair<std::pair<double, double>, std::pair<double, double>>, int> sides;
  m_triangleGrid.ForEach(m_areas[house].m_rect, [&](uint32_t id)
  {
    auto const & [t, owner] = m_triangles[id];
    if (owner != house || !seen.insert(id).second)
      return;
    for (auto const & [a, b] : {Line(t.p1(), t.p2()), Line(t.p2(), t.p3()), Line(t.p3(), t.p1())})
      ++sides[std::minmax(std::make_pair(a.x, a.y), std::make_pair(b.x, b.y))];
  });
  double depth = kImpassable;
  for (auto const & [side, count] : sides)
  {
    auto const & [a, b] = side;
    if (count == 1)
      depth = std::min(depth, point.Length(GetClosest(point, {a.first, a.second}, {b.first, b.second})));
  }
  return depth;
}

std::vector<WalkMap::End> WalkMap::GetEnds(m2::PointD const & point, std::vector<uint32_t> const & houses,
                                           bool isAtHome) const
{
  End const plain{{point}, houses, 0.0, houses.empty() ? kFencePrice : kHouseFencePrice};
  if (houses.empty() || isAtHome)
    return {plain};

  std::vector<End> ends{plain};
  for (auto const house : houses)
  {
    // The place of a house is its middle. Something else in it is a shop or the like.
    bool const isHouse = m_areas[house].m_center.Length(point) <= kCenterMeters;
    if (!isHouse && GetDepth(point, house) <= kOwnDoorMeters)
      continue;
    auto const entrances = GetEntrances(house);
    if (entrances.empty())
      continue;
    ends[0].m_price = isHouse ? kNoEntrancePrice : kThroughWallPrice;
    for (auto const & entrance : entrances)
      ends.push_back({{point, entrance}, {}, point.Length(entrance), kHouseFencePrice});
    break;
  }

  // Many houses have a fence around them with a gate in front.
  auto const count = ends.size();
  for (size_t i = 0; i < count; ++i)
  {
    auto const from = ends[i].m_points.back();
    m_gateGrid.ForEach(GetRect(from, kStepMeters[0]), [&](uint32_t id)
    {
      auto const & gate = m_gates[id].m_point;
      if (from.Length(gate) > kStepMeters[0])
        return;
      auto const price = GetStepPrice(from, gate, ends[i].m_own, kFencePrice);
      if (price >= kImpassable)
        return;
      End end{ends[i].m_points, {}, ends[i].m_price + price, kFencePrice};
      end.m_points.push_back(gate);
      ends.push_back(std::move(end));
    });
  }
  return ends;
}

int WalkMap::GetLevel(m2::PointD const & point) const
{
  int level = 0;
  double nearest = kLevelMeters;
  m_segmentGrid.ForEach(GetRect(point, kLevelMeters), [&](uint32_t id)
  {
    auto const & segment = m_segments[id];
    auto const distance = GetClosest(point, segment.m_a, segment.m_b).Length(point);
    if (distance < nearest)
    {
      nearest = distance;
      level = m_ways[segment.m_way].m_level;
    }
  });
  return level;
}

bool WalkMap::HasSidewalk(Segment const & road, m2::PointD const & at, m2::PointD const & side) const
{
  auto const along = (road.m_b - road.m_a).Normalize();
  auto const isRight = [&](m2::PointD const & p) { return m2::CrossProduct(along, p - at) < 0; };
  bool has = false;
  m_segmentGrid.ForEach(GetRect(at, kSidewalkMeters), [&](uint32_t id)
  {
    auto const & segment = m_segments[id];
    auto const & way = m_ways[segment.m_way];
    if (has || !way.m_isForWalking || way.m_level != m_ways[road.m_way].m_level ||
        segment.m_a.Length(segment.m_b) < kSidewalkLength)
      return;
    auto const direction = (segment.m_b - segment.m_a).Normalize();
    auto const closest = GetClosest(at, segment.m_a, segment.m_b);
    has = std::abs(m2::DotProduct(direction, along)) >= kSidewalkCos && closest.Length(at) <= kSidewalkMeters &&
          closest.Length(at) > kTouchMeters && isRight(closest) == isRight(side);
  });
  return has;
}

bool WalkMap::HasGate(m2::PointD const & point) const
{
  bool has = false;
  m_gateGrid.ForEach(GetRect(point, kGateMeters),
                     [&](uint32_t id) { has = has || m_gates[id].m_point.Length(point) <= kGateMeters; });
  return has;
}

WalkMap::Gate const * WalkMap::GetGate(m2::PointD const & point) const
{
  Gate const * gate = nullptr;
  m_gateGrid.ForEach(GetRect(point, kSamePointMeters), [&](uint32_t id)
  {
    if (m_gates[id].m_point.Length(point) <= kSamePointMeters)
      gate = &m_gates[id];
  });
  return gate;
}

FeatureID WalkMap::GetStreet(m2::PointD const & from, m2::PointD const & to, uint32_t segment) const
{
  auto const & way = m_ways[m_segments[segment].m_way];
  if (way.m_hasName)
    return way.m_id;
  auto const length = from.Length(to);
  if (!way.m_isForWalking || length < kSidewalkLength)
    return {};
  auto const along = (to - from) / length;
  auto const middle = (from + to) / 2.0;
  auto nearest = kSidewalkMeters;
  FeatureID street;
  m_segmentGrid.ForEach(GetRect(middle, kSidewalkMeters), [&](uint32_t id)
  {
    auto const & other = m_segments[id];
    auto const & road = m_ways[other.m_way];
    if (!road.m_hasName || road.m_isForWalking || road.m_level != way.m_level)
      return;
    auto const distance = GetClosest(middle, other.m_a, other.m_b).Length(middle);
    auto const direction = (other.m_b - other.m_a).Normalize();
    if (distance >= nearest || std::abs(m2::DotProduct(direction, along)) < kSidewalkCos)
      return;
    nearest = distance;
    street = road.m_id;
  });
  return street;
}

bool WalkMap::IsForward(uint32_t segment, m2::PointD const & from, m2::PointD const & to) const
{
  return m2::DotProduct(to - from, m_segments[segment].m_b - m_segments[segment].m_a) >= 0.0;
}

WalkMap::Step WalkMap::GetStep(Found const & found, size_t i) const
{
  auto const id = found.m_segments[i];
  if (id == kOpenGround)
    return {};
  auto const & from = found.m_path[i];
  auto const & to = found.m_path[i + 1];
  auto const & segment = m_segments[id];
  auto const & way = m_ways[segment.m_way];
  return {true, way.m_id, segment.m_index, IsForward(id, from, to), way.m_kinds, GetStreet(from, to, id)};
}

std::vector<WalkMap::Branch> WalkMap::GetBranches(Found const & found, size_t i) const
{
  auto const & path = found.m_path;
  auto const & segments = found.m_segments;
  auto id = i == 0 ? kOpenGround : segments[i - 1];
  if (id == kOpenGround && i < segments.size())
    id = segments[i];
  // On open ground, people see for themselves where they can go.
  if (id == kOpenGround)
    return {};
  std::vector<Branch> branches;
  auto const & segment = m_segments[id];
  bool const isAtA = segment.m_a.Length(path[i]) <= kSamePointMeters;
  if (!isAtA && segment.m_b.Length(path[i]) > kSamePointMeters)
  {
    // The walk gets on or off a way between two of its points.
    auto const along = (segment.m_b - segment.m_a).Normalize();
    branches.push_back({along, along});
    branches.push_back({-along, -along});
    return branches;
  }
  auto const node = isAtA ? segment.m_nodeA : segment.m_nodeB;
  auto const & at = m_nodes[node];
  for (auto const & edge : m_edges[node])
  {
    // Where the way leads after some meters says more than its first ones do.
    auto before = node;
    auto const * last = &edge;
    auto walked = edge.m_length;
    while (walked < kAheadMeters)
    {
      Edge const * next = nullptr;
      for (auto const & other : m_edges[last->m_node])
        if (other.m_way == edge.m_way && other.m_node != before)
          next = &other;
      if (next == nullptr)
        break;
      before = last->m_node;
      last = next;
      walked += next->m_length;
    }
    auto const & ahead = m_nodes[last->m_node];
    auto const next = (m_nodes[edge.m_node] - at).Normalize();
    branches.push_back({next, ahead.Length(at) <= kSamePointMeters ? next : (ahead - at).Normalize()});
  }
  return branches;
}

double WalkMap::GetStepPrice(m2::PointD const & from, m2::PointD const & to, std::vector<uint32_t> const & own,
                             double fencePrice) const
{
  auto const length = from.Length(to);
  if (length <= 2 * kTouchMeters)
    return length * kStepPrice;
  auto const direction = (to - from) / length;
  auto const a = from + direction * kTouchMeters;
  auto const b = to - direction * kTouchMeters;
  auto const rect = GetRect(a, b);
  double price = length * kStepPrice;

  std::vector<uint32_t> crossed;
  m_barrierGrid.ForEach(rect, [&](uint32_t id)
  {
    auto const & barrier = m_barriers[id];
    if (price >= kImpassable || !m2::SegmentsIntersect(a, b, barrier.m_a, barrier.m_b))
      return;
    if (std::find(crossed.begin(), crossed.end(), id) != crossed.end())
      return;
    crossed.push_back(id);
    if (!barrier.m_isFence)
      price += barrier.m_price;
    else if (!HasGate(GetCrossing(a, b, barrier.m_a, barrier.m_b)))
      price += fencePrice;
  });
  if (price >= kImpassable)
    return price;

  crossed.clear();
  m_segmentGrid.ForEach(rect, [&](uint32_t id)
  {
    auto const & segment = m_segments[id];
    auto const & way = m_ways[segment.m_way];
    // A road that is crossed right at a junction counts once.
    if (way.m_crossingPrice > 0.0 && way.m_level == 0 && m2::SegmentsIntersect(a, b, segment.m_a, segment.m_b) &&
        std::find(crossed.begin(), crossed.end(), segment.m_way) == crossed.end())
    {
      crossed.push_back(segment.m_way);
      price += way.m_crossingPrice;
    }
  });

  std::vector<uint32_t> lawns;
  m_triangleGrid.ForEach(rect, [&](uint32_t id)
  {
    auto const & [triangle, area] = m_triangles[id];
    auto const ground = m_areas[area].m_ground;
    if (price >= kImpassable || (ground == Ground::House && std::find(own.begin(), own.end(), area) != own.end()) ||
        !Crosses(a, b, triangle))
      return;
    if (ground == Ground::Lawn)
      lawns.push_back(id);
    else
      price = kImpassable;
  });
  if (price >= kImpassable || lawns.empty())
    return price;

  auto const samples = static_cast<int>(std::ceil(length / kLawnSampleMeters));
  int onLawn = 0;
  for (int i = 0; i < samples; ++i)
  {
    auto const point = from + direction * (length * (i + 0.5) / samples);
    if (std::any_of(lawns.begin(), lawns.end(),
                    [&](uint32_t id) { return IsInside(point, m_triangles[id].m_triangle); }))
      ++onLawn;
  }
  return price + kLawnPrice * length * onLawn / samples;
}

void WalkMap::AddLinks(End const & end, size_t index, double radius, std::vector<Link> & links) const
{
  struct Near
  {
    double m_distance;
    uint32_t m_segment;
    m2::PointD m_point;
  };
  std::vector<Near> near;
  auto const & from = end.m_points.back();
  // Nobody steps down from a bridge or up to it. Above a tunnel, a place can be on the ground or below.
  auto const own = end.m_own.empty() ? GetLevel(from) : 0;
  m_segmentGrid.ForEach(GetRect(from, radius), [&](uint32_t id)
  {
    auto const & segment = m_segments[id];
    auto const level = m_ways[segment.m_way].m_level;
    if (level != own && (own > 0 || level > 0))
      return;
    auto const point = GetClosest(from, segment.m_a, segment.m_b);
    auto const distance = point.Length(from);
    if (distance <= radius)
      near.push_back({distance, id, point});
  });
  std::sort(near.begin(), near.end(), [](Near const & a, Near const & b)
  { return a.m_distance != b.m_distance ? a.m_distance < b.m_distance : a.m_segment < b.m_segment; });

  // The best step to each way. The way itself does the rest.
  std::map<uint32_t, Link> best;
  for (auto const & [distance, id, point] : near)
  {
    auto const & segment = m_segments[id];
    auto const it = best.find(segment.m_way);
    if (it != best.end() && it->second.m_price <= end.m_price + distance * kStepPrice)
      continue;
    if (m_ways[segment.m_way].m_crossingPrice > 0.0 && HasSidewalk(segment, point, from))
      continue;
    auto const add = [&](m2::PointD const & to)
    {
      auto const price = end.m_price + GetStepPrice(from, to, end.m_own, end.m_fencePrice);
      auto const known = best.find(segment.m_way);
      if (price < kImpassable && (known == best.end() || price < known->second.m_price))
        best.insert_or_assign(segment.m_way, Link{index, id, to, price});
    };
    if (m_ways[segment.m_way].m_level < std::min(own, 0) && distance > kAboveMeters)
      continue;
    add(point);
    if (best.contains(segment.m_way))
      continue;
    // Something is in the way, but maybe not to the points before and after.
    auto const length = segment.m_a.Length(segment.m_b);
    auto const at = segment.m_a.Length(point);
    for (auto const aside : kAsideMeters)
    {
      for (auto const along : {at - aside, at + aside})
      {
        auto const to = segment.m_a + (segment.m_b - segment.m_a) * (along / length);
        if (along > 0.0 && along < length && to.Length(from) <= radius)
          add(to);
      }
    }
  }
  for (auto const & [way, link] : best)
    links.push_back(link);
}

std::vector<WalkMap::Link> WalkMap::GetLinks(std::vector<End> const & ends, double radius) const
{
  std::vector<Link> links;
  for (size_t i = 0; i < ends.size(); ++i)
    AddLinks(ends[i], i, radius, links);
  return links;
}

std::optional<WalkMap::Found> WalkMap::Find(std::vector<Place> const & from, std::vector<Place> const & to,
                                            Conditions const & conditions) const
{
  auto const getEnds = [this](std::vector<Place> const & places, std::vector<Place> const & others)
  {
    std::set<uint32_t> otherHouses;
    for (auto const & other : others)
    {
      auto const houses = GetHouses(other.m_point);
      otherHouses.insert(houses.begin(), houses.end());
    }
    std::vector<End> ends;
    for (auto const & place : places)
    {
      auto const houses = GetHouses(place.m_point);
      bool const isAtHome =
          std::any_of(houses.begin(), houses.end(), [&](uint32_t house) { return otherHouses.contains(house); });
      for (auto & end : GetEnds(place.m_point, houses, isAtHome))
      {
        end.m_price += place.m_price;
        ends.push_back(std::move(end));
      }
    }
    return ends;
  };
  auto const starts = getEnds(from, to);
  auto const goals = getEnds(to, from);
  for (auto const radius : kStepMeters)
  {
    // The ways nearby can be missing, or they lead nowhere.
    if (auto found = Find(starts, goals, radius, conditions))
      return found;
  }
  return std::nullopt;
}

std::optional<WalkMap::Found> WalkMap::Find(std::vector<End> const & starts, std::vector<End> const & goals,
                                            double radius, Conditions const & conditions) const
{
  auto const & closed = conditions.m_closed;
  auto const isAvoided = [&](uint32_t way) { return (m_ways[way].m_kinds & conditions.m_avoided) != 0; };
  std::vector<bool> taken;
  if (!conditions.m_taken.empty())
  {
    taken.reserve(m_ways.size());
    for (auto const & way : m_ways)
      taken.push_back(conditions.m_taken.contains(way.m_id));
  }
  // What a meter of a segment costs on flat ground, and with its climbs.
  auto const getFlatPrice = [&](uint32_t id)
  {
    auto const way = m_segments[id].m_way;
    return m_ways[way].m_price * (!taken.empty() && taken[way] ? kTakenFactor : 1.0);
  };
  auto const getPrice = [&](uint32_t id, bool isForward)
  { return getFlatPrice(id) * (isForward ? m_segments[id].m_climbForward : m_segments[id].m_climbBackward); };
  auto const getClosedPrice = [](m2::PointD const & a, m2::PointD const & b, std::vector<Line> const & lines)
  {
    return kClosedPrice * std::count_if(lines.begin(), lines.end(), [&](Line const & line)
    { return m2::SegmentsIntersect(a, b, line.first, line.second); });
  };
  // A step over open ground doesn't lead around the end of a line either.
  std::vector<Line> closedSteps;
  closedSteps.reserve(closed.size());
  for (auto const & [a, b] : closed)
    closedSteps.emplace_back(a - (b - a) * kClosedStepFactor, b + (b - a) * kClosedStepFactor);
  auto const getLinks = [&](std::vector<End> const & ends)
  {
    auto links = GetLinks(ends, radius);
    std::erase_if(links, [&](Link const & link) { return isAvoided(m_segments[link.m_segment].m_way); });
    for (auto & link : links)
      link.m_price += getClosedPrice(ends[link.m_end].m_points.back(), link.m_point, closedSteps);
    return links;
  };
  auto const startLinks = getLinks(starts);
  auto const goalLinks = getLinks(goals);

  // The part of a walk between its two ends, and what each step of it goes along.
  struct Between
  {
    std::vector<m2::PointD> m_points;
    std::vector<uint32_t> m_segments;
  };
  Found best;
  best.m_price = kImpassable;
  auto const improve = [&best](double price, End const & start, End const & goal, auto && getBetween)
  {
    if (price >= best.m_price)
      return;
    best.m_price = price;
    Between const between = getBetween();
    auto & [path, segments, bestPrice, priceBetween, climbPrice] = best;
    path = start.m_points;
    segments.assign(path.size(), kOpenGround);
    path.insert(path.end(), between.m_points.begin(), between.m_points.end());
    segments.insert(segments.end(), between.m_segments.begin(), between.m_segments.end());
    path.insert(path.end(), goal.m_points.rbegin(), goal.m_points.rend());
    segments.resize(path.size() - 1, kOpenGround);
  };

  // Straight there.
  for (auto const & start : starts)
  {
    for (auto const & goal : goals)
    {
      auto const & a = start.m_points.back();
      auto const & b = goal.m_points.back();
      if (a.Length(b) > kStepMeters[0])
        continue;
      auto own = start.m_own;
      own.insert(own.end(), goal.m_own.begin(), goal.m_own.end());
      auto const fence = std::min(start.m_fencePrice, goal.m_fencePrice);
      improve(start.m_price + goal.m_price + GetStepPrice(a, b, own, fence) + getClosedPrice(a, b, closedSteps), start,
              goal, [] { return Between(); });
    }
  }
  // Along a single piece of a way.
  for (auto const & start : startLinks)
  {
    for (auto const & goal : goalLinks)
    {
      if (start.m_segment != goal.m_segment)
        continue;
      improve(start.m_price + goal.m_price +
                  start.m_point.Length(goal.m_point) *
                      getPrice(start.m_segment, IsForward(start.m_segment, start.m_point, goal.m_point)) +
                  getClosedPrice(start.m_point, goal.m_point, closed),
              starts[start.m_end], goals[goal.m_end],
              [&] { return Between{{start.m_point, goal.m_point}, {start.m_segment}}; });
    }
  }

  // Along the ways. A node has a state for each kind of way that somebody can come from, since it matters whether they
  // are on private ground, and whether they are on the road that the node is on or have to cross it.
  struct State
  {
    double m_price = kImpassable;
    // The state before, or the link that it begins with.
    uint32_t m_from = 0;
    // The segment that leads here.
    uint32_t m_segment = 0;
    bool m_isStart = false;
    bool m_isDone = false;
  };
  uint32_t constexpr kPrivate = 1;
  uint32_t constexpr kRoad = 2;
  uint32_t constexpr kKinds = 4;
  auto const getKind = [](Way const & way)
  { return (way.m_isPrivate ? kPrivate : 0) | (way.m_junctionPrice > 0.0 ? kRoad : 0); };
  // What it costs to go on along another way at a node.
  auto const getChangePrice = [this](uint32_t node, uint32_t before, uint32_t after)
  {
    auto const half = m_junctionPrices[node] / 2.0;
    return ((before ^ after) & kPrivate ? kPrivatePrice : 0.0) + (before & kRoad ? 0.0 : half) +
           (after & kRoad ? 0.0 : half);
  };

  std::vector<State> states(m_nodes.size() * kKinds);
  using Item = std::pair<double, uint32_t>;
  std::priority_queue<Item, std::vector<Item>, std::greater<>> queue;
  auto const reach = [&](uint32_t state, double price, uint32_t before, uint32_t segment, bool isStart)
  {
    if (price >= states[state].m_price)
      return;
    states[state] = {price, before, segment, isStart, false};
    queue.emplace(price, state);
  };

  for (uint32_t i = 0; i < startLinks.size(); ++i)
  {
    auto const & link = startLinks[i];
    auto const & segment = m_segments[link.m_segment];
    auto const & way = m_ways[segment.m_way];
    for (auto const node : {segment.m_nodeA, segment.m_nodeB})
    {
      auto const price =
          link.m_price + link.m_point.Length(m_nodes[node]) * getPrice(link.m_segment, node == segment.m_nodeB);
      reach(node * kKinds + getKind(way), price + getClosedPrice(link.m_point, m_nodes[node], closed), i,
            link.m_segment, true);
    }
  }
  std::unordered_multimap<uint32_t, uint32_t> goalsAt;
  for (uint32_t i = 0; i < goalLinks.size(); ++i)
  {
    auto const & segment = m_segments[goalLinks[i].m_segment];
    goalsAt.emplace(segment.m_nodeA, i);
    goalsAt.emplace(segment.m_nodeB, i);
  }

  while (!queue.empty() && queue.top().first < best.m_price)
  {
    auto const [price, state] = queue.top();
    queue.pop();
    if (states[state].m_isDone)
      continue;
    states[state].m_isDone = true;
    auto const node = state / kKinds;
    auto const kind = state % kKinds;

    auto const [begin, end] = goalsAt.equal_range(node);
    for (auto it = begin; it != end; ++it)
    {
      auto const & link = goalLinks[it->second];
      auto const & segment = m_segments[link.m_segment];
      auto const rest = link.m_point.Length(m_nodes[node]) * getPrice(link.m_segment, node == segment.m_nodeA) +
                        link.m_price + getChangePrice(node, kind, getKind(m_ways[segment.m_way])) +
                        getClosedPrice(m_nodes[node], link.m_point, closed);
      if (price + rest >= best.m_price)
        continue;
      auto first = state;
      Between between{{link.m_point, m_nodes[node]}, {link.m_segment}};
      while (!states[first].m_isStart)
      {
        between.m_segments.push_back(states[first].m_segment);
        first = states[first].m_from;
        between.m_points.push_back(m_nodes[first / kKinds]);
      }
      auto const & start = startLinks[states[first].m_from];
      between.m_segments.push_back(start.m_segment);
      between.m_points.push_back(start.m_point);
      std::reverse(between.m_points.begin(), between.m_points.end());
      std::reverse(between.m_segments.begin(), between.m_segments.end());
      improve(price + rest, starts[start.m_end], goals[link.m_end], [&between] { return between; });
    }

    auto const obstacle = m_obstacles.find(node);
    auto const priceAfter = price + (obstacle == m_obstacles.end() ? 0.0 : obstacle->second);
    for (auto const & edge : m_edges[node])
    {
      if (isAvoided(edge.m_way))
        continue;
      auto const next = getKind(m_ways[edge.m_way]);
      auto const perMeter = getPrice(edge.m_segment, edge.m_node == m_segments[edge.m_segment].m_nodeB);
      reach(edge.m_node * kKinds + next,
            priceAfter + edge.m_length * perMeter + getChangePrice(node, kind, next) +
                getClosedPrice(m_nodes[node], m_nodes[edge.m_node], closed),
            state, edge.m_segment, false);
    }
  }

  if (best.m_price >= kImpassable)
    return std::nullopt;
  auto const getCheapest = [](std::vector<Link> const & links)
  {
    return links.empty() ? 0.0 : std::min_element(links.begin(), links.end(), [](Link const & a, Link const & b) {
      return a.m_price < b.m_price;
    })->m_price;
  };
  best.m_priceBetween = best.m_price - getCheapest(startLinks) - getCheapest(goalLinks);
  for (size_t i = 0; i < best.m_segments.size(); ++i)
  {
    auto const id = best.m_segments[i];
    if (id == kOpenGround)
      continue;
    auto const & from = best.m_path[i];
    auto const & to = best.m_path[i + 1];
    best.m_climbPrice += from.Length(to) * (getPrice(id, IsForward(id, from, to)) - getFlatPrice(id));
  }
  // The parts of the path can begin where the ones before end.
  auto & path = best.m_path;
  auto & segments = best.m_segments;
  size_t last = 0;
  for (size_t i = 1; i < path.size(); ++i)
  {
    if (path[last].Length(path[i]) < kSamePointMeters)
      continue;
    segments[last] = segments[i - 1];
    path[++last] = path[i];
  }
  path.resize(last + 1);
  segments.resize(last);
  if (last == 0)
  {
    path.push_back(path.front());
    segments.push_back(kOpenGround);
  }
  return best;
}
}  // namespace hvv
