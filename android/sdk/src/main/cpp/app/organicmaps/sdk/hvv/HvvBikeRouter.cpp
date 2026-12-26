#include "app/organicmaps/sdk/hvv/HvvBikeRouter.hpp"

#include "routing/geometry.hpp"
#include "routing/router_delegate.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point_with_altitude.hpp"

#include <algorithm>
#include <cmath>
#include <optional>
#include <utility>
#include <vector>

namespace hvv
{
namespace
{
using namespace routing;

// A longer route takes too long to be searched for several times.
double constexpr kMaxRideMeters = 30'000.0;
// Each search shows where to look next. The last one counts, whatever is found along it.
int constexpr kMaxSearches = 4;
// A route isn't searched for again for less than this.
double constexpr kMinDifferenceMeters = 5.0;
// A traffic light is red about half of the time, and many crossings have two of them.
double constexpr kLightSeconds = 8.0;
double constexpr kLightMeters = 40.0;
// The app's router leads through what is closed only if any way around takes this much longer. It is about a kilometer.
double constexpr kClosedRideSeconds = 5 * 60;

// Two steps that differ by less than 20 degrees in their direction are taken as straight on.
double constexpr kMinTurnSin = 0.34;
// How much further than on a straight street a corner may move.
double constexpr kMaxCorner = 3.0;

std::vector<m2::PointD> GetPoints(RouteBase const & route)
{
  std::vector<m2::PointD> points;
  points.reserve(route.GetRouteSegments().size() + 1);
  route.ForEachPoint([&points](geometry::PointWithAltitude const & point) { points.push_back(point.GetPoint()); });
  return points;
}

// Moves the points of a line on a plane in meters so that each step is as far to the right as |offsets| tells. The
// points that are |fixed| stay where they are.
void MoveAside(std::vector<m2::PointD> & points, std::vector<double> const & offsets, std::vector<bool> const & fixed)
{
  auto const line = points;
  auto const getStep = [&line](size_t i) { return line[i + 1] - line[i]; };
  auto const getOffset = [&](size_t i)
  {
    auto const step = getStep(i).Normalize();
    return m2::PointD(step.y, -step.x) * offsets[i];
  };
  for (size_t i = 0; i < line.size(); ++i)
  {
    if (fixed[i])
      continue;
    // Some steps have no length.
    std::optional<size_t> before;
    for (size_t j = i; j > 0 && !before; --j)
      if (!getStep(j - 1).IsAlmostZero())
        before = j - 1;
    std::optional<size_t> after;
    for (size_t j = i; j + 1 < line.size() && !after; ++j)
      if (!getStep(j).IsAlmostZero())
        after = j;
    if (!before || !after)
      continue;
    auto const from = getOffset(*before);
    auto const to = getOffset(*after);
    auto const u = getStep(*before).Normalize();
    auto const v = getStep(*after).Normalize();
    auto const cross = m2::CrossProduct(u, v);
    // Where both steps meet when they are moved.
    auto shift =
        std::abs(cross) < kMinTurnSin ? (from + to) / 2.0 : from + u * (m2::CrossProduct(to - from, v) / cross);
    auto const furthest = kMaxCorner * std::max(std::abs(offsets[*before]), std::abs(offsets[*after]));
    if (auto const length = shift.Length(); length > furthest)
      shift = shift * (furthest / length);
    points[i] = line[i] + shift;
  }
  // On the inside of a tight corner, short steps would lead back.
  for (int round = 0; round < 3; ++round)
  {
    for (size_t i = 0; i + 1 < line.size(); ++i)
    {
      if (m2::DotProduct(points[i + 1] - points[i], getStep(i)) >= 0.0 || (fixed[i] && fixed[i + 1]))
        continue;
      auto const middle = fixed[i] ? points[i] : fixed[i + 1] ? points[i + 1] : (points[i] + points[i + 1]) / 2.0;
      points[i] = middle;
      points[i + 1] = middle;
    }
  }
}
}  // namespace

BikeRouter::BikeRouter(std::unique_ptr<IRouter> router, std::shared_ptr<NumMwmIds> numMwmIds,
                       DataSource const & dataSource, std::shared_ptr<Guidance> guidance)
  : m_router(std::move(router))
  , m_guidance(std::move(guidance))
  , m_sides(dataSource, std::move(numMwmIds))
{
  m_router->SetExtraWeightGetter([this](Segment const & segment, RoadGeometry const & road, double weight)
  {
    return (m_sides.GetFactor(segment) - 1.0) * weight + (m_sides.HasLight(segment) ? kLightSeconds : 0.0) +
           kClosedRideSeconds * m_closed.Count(segment, road);
  });
}

void BikeRouter::ClearState()
{
  m_router->ClearState();
  m_guidance->Reset();
}

bool BikeRouter::FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                             EdgeProj & proj)
{
  return m_router->FindClosestProjectionToRoad(point, direction, radius, proj);
}

RouterResultCode BikeRouter::CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & startDirection,
                                            bool adjustToPrevRoute, bool needAlternatives,
                                            RouterDelegate const & delegate, RoutesResult & result)
{
  auto closed = m_guidance->TakeClosed();
  auto const blocked = m_guidance->GetBlocked();
  closed.insert(closed.end(), blocked.begin(), blocked.end());
  m_closed = ClosedLines(closed);

  double meters = 0.0;
  for (size_t i = checkpoints.GetPassedIdx(); i < checkpoints.GetNumSubroutes(); ++i)
    meters += mercator::DistanceOnEarth(checkpoints.GetPoint(i), checkpoints.GetPoint(i + 1));
  bool const isLong = meters > kMaxRideMeters;
  for (int search = 1;; ++search)
  {
    RoutesResult found(result.m_routerName, result.m_routesId);
    // A new route may well lead along another way than the last one, so only long ones go back to it.
    auto const code = m_router->CalculateRoute(checkpoints, startDirection, adjustToPrevRoute && isLong,
                                               needAlternatives, delegate, found);
    if (code != RouterResultCode::NoError || !found.IsValid())
    {
      result = std::move(found);
      return code;
    }
    result = std::move(found);
    if (isLong || !ReadAlong(result) || search == kMaxSearches)
      break;
    if (delegate.IsCancelled())
      return RouterResultCode::Cancelled;
  }
  for (auto & route : result.m_routes)
    Refine(route);
  return RouterResultCode::NoError;
}

bool BikeRouter::ReadAlong(RoutesResult const & result)
{
  std::vector<double> prices;
  for (auto const & route : result.m_routes)
    prices.push_back(GetPrice(route));
  for (auto const & route : result.m_routes)
    m_sides.Read(GetPoints(route));
  bool isWorse = false;
  for (size_t i = 0; i < prices.size(); ++i)
    isWorse = isWorse || GetPrice(result.m_routes[i]) > prices[i] + kMinDifferenceMeters;
  return isWorse;
}

double BikeRouter::GetPrice(RouteBase const & route)
{
  double price = 0.0;
  for (size_t i = 0; i < route.GetRouteSegments().size(); ++i)
  {
    auto const & segment = route.GetRouteSegments()[i].GetSegment();
    if (segment.IsRealSegment())
      price += route.GetSegLenMeters(i) * m_sides.GetFactor(segment) + (m_sides.HasLight(segment) ? kLightMeters : 0.0);
  }
  return price;
}

void BikeRouter::Refine(RouteBase & route) const
{
  auto & segments = route.GetRouteSegments();
  auto points = GetPoints(route);
  WalkPlane const plane(points.front());
  std::vector<double> offsets;
  offsets.reserve(segments.size());
  for (auto const & segment : segments)
    offsets.push_back(segment.GetSegment().IsRealSegment() ? m_sides.GetOffset(segment.GetSegment()) : 0.0);
  // The stops on the way stay where the user has put them.
  std::vector<bool> fixed(points.size(), false);
  for (auto const & part : route.GetSubroutes())
  {
    fixed[part.GetBeginSegmentIdx()] = true;
    fixed[part.GetEndSegmentIdx()] = true;
  }
  for (auto & point : points)
    point = plane.ToMeters(point);
  MoveAside(points, offsets, fixed);

  auto const pace = m_guidance->GetPace();
  double meters = 0.0;
  double mercatorLength = 0.0;
  for (size_t i = 0; i < segments.size(); ++i)
  {
    auto const from = plane.ToMercator(points[i]);
    auto const to = plane.ToMercator(points[i + 1]);
    meters += mercator::DistanceOnEarth(from, to);
    mercatorLength += from.Length(to);
    segments[i].SetJunction({to, segments[i].GetJunction().GetAltitude()});
    segments[i].SetDistancesAndTime(meters, mercatorLength, segments[i].GetTimeFromBeginningSec() / pace);
  }
}
}  // namespace hvv
