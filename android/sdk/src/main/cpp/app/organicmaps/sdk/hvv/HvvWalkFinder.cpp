#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"

#include "storage/routing_helpers.hpp"

#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_options.hpp"

#include "platform/country_file.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <string>
#include <utility>

namespace hvv
{
namespace
{
// A walk of some kilometers takes a fraction of a second.
uint32_t constexpr kTimeoutSec = 5;
// Up to this distance a walk is searched for on a map of its surroundings.
double constexpr kNearbyMeters = 2000.0;
// How far around a walk its way is searched for at first: this far, or this part of its distance if that is more.
double constexpr kMarginMeters = 250.0;
double constexpr kMarginFactor = 0.45;
// The surroundings are read with some more around them, which other walks often need.
double constexpr kSpareMeters = 250.0;
// Each part of a long walk leads this far ahead along the way that it goes by, and only its beginning is kept. So it
// doesn't matter where on the street a part ends.
double constexpr kPartMeters = 1200.0;
double constexpr kKeptMeters = 800.0;
double constexpr kMinProgressMeters = 100.0;

// A line with the distances along it.
class Track
{
public:
  explicit Track(std::vector<ms::LatLon> const & points)
  {
    for (auto const & point : points)
    {
      m_points.push_back(mercator::FromLatLon(point));
      m_along.push_back(
          m_along.empty() ? 0.0 : m_along.back() + mercator::DistanceOnEarth(*(m_points.end() - 2), m_points.back()));
    }
  }

  m2::PointD GetPoint(double along) const
  {
    for (size_t i = 1; i < m_points.size(); ++i)
      if (m_along[i] >= along && m_along[i] > m_along[i - 1])
        return m_points[i - 1] + (m_points[i] - m_points[i - 1]) *
                                     std::max(0.0, (along - m_along[i - 1]) / (m_along[i] - m_along[i - 1]));
    return m_points.back();
  }

  // How far along the point that is closest to another one lies between two distances.
  double Project(m2::PointD const & point, double from, double to) const
  {
    auto best = from;
    auto nearest = std::numeric_limits<double>::max();
    for (size_t i = 1; i < m_points.size() && m_along[i - 1] <= to; ++i)
    {
      if (m_along[i] < from)
        continue;
      auto const closest = m2::ParametrizedSegment<m2::PointD>(m_points[i - 1], m_points[i]).ClosestPointTo(point);
      if (auto const distance = closest.SquaredLength(point); distance < nearest)
      {
        nearest = distance;
        best = m_along[i - 1] + mercator::DistanceOnEarth(m_points[i - 1], closest);
      }
    }
    return std::clamp(best, from, to);
  }

private:
  std::vector<m2::PointD> m_points;
  std::vector<double> m_along;
};

// The area that has everything within a distance of some places.
m2::RectD GetArea(std::vector<WalkFinder::Place> const & from, std::vector<WalkFinder::Place> const & to, double meters)
{
  m2::RectD rect;
  for (auto const * places : {&from, &to})
    for (auto const & place : *places)
      rect.Add(mercator::RectByCenterXYAndSizeInMeters(mercator::FromLatLon(place.m_point), meters));
  return rect;
}

// Goes on with another walk from where one ends.
void Append(WalkFinder::Walk & walk, WalkFinder::Walk && next)
{
  // The point in between belongs to both of them.
  auto const begin = walk.m_points.empty() ? 0 : 1;
  walk.m_points.insert(walk.m_points.end(), next.m_points.begin() + begin, next.m_points.end());
  walk.m_branches.insert(walk.m_branches.end(), next.m_branches.begin() + begin, next.m_branches.end());
  walk.m_steps.insert(walk.m_steps.end(), next.m_steps.begin(), next.m_steps.end());
  walk.m_gates.insert(walk.m_gates.end(), next.m_gates.begin(), next.m_gates.end());
}
}  // namespace

WalkFinder::WalkFinder(DataSource & dataSource, storage::CountryInfoGetter const & countries,
                       storage::Storage const & storage)
  : m_dataSource(dataSource)
  , m_countries(countries)
  , m_storage(storage)
  , m_reader(dataSource, [&storage](std::string const & id) { return storage.GetParentIdFor(id); })
{
  // The same as in RoutingManager::SetRouterImpl().
  auto const getParent = [&storage](std::string const & id) { return storage.GetParentIdFor(id); };
  auto const getCountry = [&countries](m2::PointD const & point) { return countries.GetRegionCountryId(point); };
  auto const getRect = [&countries](std::string const & id) { return countries.GetLimitRectForLeaf(id); };
  auto numMwmIds = routing::CreateNumMwmIds(storage);
  auto numMwmTree = routing::MakeNumMwmTree(*numMwmIds, countries);
  m_router = std::make_unique<routing::IndexRouter>(routing::VehicleType::Pedestrian, false /* loadAltitudes */,
                                                    getParent, getCountry, getRect, std::move(numMwmIds),
                                                    std::move(numMwmTree), m_noTraffic, dataSource);
}

void WalkFinder::SetBlocked(Closed blocked)
{
  std::lock_guard lock(m_blockedMutex);
  m_blocked = std::move(blocked);
}

WalkFinder::Closed WalkFinder::GetClosed(Closed const & closed, m2::RectD const & area) const
{
  auto result = closed;
  std::lock_guard lock(m_blockedMutex);
  std::copy_if(m_blocked.begin(), m_blocked.end(), std::back_inserter(result), [&area](auto const & line)
  {
    return area.IsPointInside(mercator::FromLatLon(line.first)) ||
           area.IsPointInside(mercator::FromLatLon(line.second));
  });
  return result;
}

std::optional<WalkFinder::Path> WalkFinder::Find(std::vector<Place> const & from, std::vector<Place> const & to,
                                                 Closed const & closed)
{
  if (from.empty() || to.empty())
    return std::nullopt;
  // The two places that seem best without the ways in between.
  auto distance = std::numeric_limits<double>::max();
  auto shortest = std::numeric_limits<double>::max();
  auto start = mercator::FromLatLon(from.front().m_point);
  auto finish = mercator::FromLatLon(to.front().m_point);
  for (auto const & a : from)
  {
    for (auto const & b : to)
    {
      auto const between = ms::DistanceOnEarth(a.m_point, b.m_point);
      distance = std::min(distance, between);
      if (a.m_meters + between + b.m_meters >= shortest)
        continue;
      shortest = a.m_meters + between + b.m_meters;
      start = mercator::FromLatLon(a.m_point);
      finish = mercator::FromLatLon(b.m_point);
    }
  }

  std::lock_guard lock(m_mutex);
  if (!GetMap(start).IsAlive() || !GetMap(finish).IsAlive())
    return std::nullopt;

  auto const toPath = [](WalkMap const & /* map */, WalkPlane const & plane, WalkMap::Found const & found)
  {
    Path path;
    path.reserve(found.m_path.size());
    for (auto const & point : found.m_path)
      path.push_back(mercator::ToLatLon(plane.ToMercator(point)));
    return path;
  };
  Conditions conditions;
  conditions.m_closed = closed;
  if (auto path = FindNearby<Path>(from, to, distance, conditions, toPath))
    return path;

  // The ferries are public transport themselves.
  routing::RoutingOptions options;
  options.Add(routing::RoutingOptions::Road::Ferry);
  routing::RouterDelegate delegate(options);
  delegate.SetTimeout(kTimeoutSec);
  routing::RoutesResult result;
  auto const code =
      m_router->CalculateRoute(routing::Checkpoints(start, finish), m2::PointD::Zero() /* startDirection */,
                               false /* adjustToPrevRoute */, false /* needAlternatives */, delegate, result);
  m_router->ClearState();

  using enum routing::RouterResultCode;
  switch (code)
  {
  case NoError:
  case HasWarnings: break;
  case StartPointNotFound:
  case EndPointNotFound:
  case RouteNotFound: return Path();
  default: return std::nullopt;
  }

  Path path;
  result.GetActive().ForEachPoint([&path](geometry::PointWithAltitude const & junction)
  {
    auto const point = mercator::ToLatLon(junction.GetPoint());
    // The steps from the points to the nearest road can have no length.
    if (path.empty() || path.back() != point)
      path.push_back(point);
  });
  return path;
}

bool WalkFinder::IsLong(ms::LatLon const & from, ms::LatLon const & to)
{
  return ms::DistanceOnEarth(from, to) > kNearbyMeters;
}

std::optional<WalkFinder::Walk> WalkFinder::FindWalk(ms::LatLon const & from, ms::LatLon const & to, Path const & along,
                                                     Conditions const & conditions)
{
  auto at = mercator::FromLatLon(from);
  auto const finish = mercator::FromLatLon(to);
  Track const track(along);
  double reached = 0.0;
  Walk walk;
  while (IsLong(mercator::ToLatLon(at), to))
  {
    if (along.empty())
      return std::nullopt;
    auto part = FindNearby(at, track.GetPoint(reached + kPartMeters), conditions);
    if (!part)
      return std::nullopt;
    size_t kept = 1;
    for (double length = 0.0; kept + 1 < part->m_points.size(); ++kept)
    {
      length += mercator::DistanceOnEarth(part->m_points[kept - 1], part->m_points[kept]);
      if (length >= kKeptMeters)
        break;
    }
    part->m_points.resize(kept + 1);
    part->m_branches.resize(kept + 1);
    part->m_steps.resize(kept);
    std::erase_if(part->m_gates, [&](WalkMap::Gate const & gate)
    { return std::find(part->m_points.begin(), part->m_points.end(), gate.m_point) == part->m_points.end(); });
    at = part->m_points.back();
    Append(walk, std::move(*part));
    auto const now = track.Project(at, reached, reached + kPartMeters);
    if (now < reached + kMinProgressMeters)
      return std::nullopt;
    reached = now;
  }
  auto last = FindNearby(at, finish, conditions);
  if (!last)
    return std::nullopt;
  Append(walk, std::move(*last));
  return walk;
}

std::optional<WalkFinder::Walk> WalkFinder::FindNearby(m2::PointD const & from, m2::PointD const & to,
                                                       Conditions const & conditions)
{
  auto const toWalk = [](WalkMap const & map, WalkPlane const & plane, WalkMap::Found const & found)
  {
    Walk walk;
    for (size_t i = 0; i < found.m_path.size(); ++i)
    {
      walk.m_points.push_back(plane.ToMercator(found.m_path[i]));
      walk.m_branches.push_back(map.GetBranches(found, i));
      if (i + 1 < found.m_path.size())
        walk.m_steps.push_back(map.GetStep(found, i));
      if (auto const * gate = map.GetGate(found.m_path[i]))
        walk.m_gates.push_back({walk.m_points.back(), gate->m_id, gate->m_type});
    }
    return walk;
  };
  std::lock_guard lock(m_mutex);
  if (!GetMap(from).IsAlive() || !GetMap(to).IsAlive())
    return std::nullopt;
  std::vector<Place> const starts{{mercator::ToLatLon(from)}};
  std::vector<Place> const goals{{mercator::ToLatLon(to)}};
  return FindNearby<Walk>(starts, goals, mercator::DistanceOnEarth(from, to), conditions, toWalk);
}

template <class Result, class Convert>
std::optional<Result> WalkFinder::FindNearby(std::vector<Place> const & from, std::vector<Place> const & to,
                                             double distance, Conditions const & conditions, Convert && convert)
{
  if (distance > kNearbyMeters)
    return std::nullopt;
  auto const firstMargin = std::max(kMarginMeters, kMarginFactor * distance);
  auto const closed = GetClosed(conditions.m_closed, GetArea(from, to, firstMargin));
  std::optional<Result> best;
  for (auto const factor : {1.0, 2.0, 4.0})
  {
    // Only what is closed makes it worth looking that far.
    if (factor > 2.0 && closed.empty())
      break;
    auto const margin = factor * firstMargin;
    auto const & surroundings = GetSurroundings(from, to, margin);
    auto const & plane = surroundings.m_plane;
    auto const toMap = [&plane](std::vector<Place> const & places)
    {
      std::vector<WalkMap::Place> result;
      result.reserve(places.size());
      for (auto const & place : places)
        result.push_back({plane.ToMeters(mercator::FromLatLon(place.m_point)), place.m_meters});
      return result;
    };
    WalkMap::Conditions inMeters{{}, conditions.m_avoided, conditions.m_taken};
    inMeters.m_closed.reserve(closed.size());
    for (auto const & [a, b] : closed)
      inMeters.m_closed.emplace_back(plane.ToMeters(mercator::FromLatLon(a)), plane.ToMeters(mercator::FromLatLon(b)));
    auto const found = surroundings.m_map.Find(toMap(from), toMap(to), inMeters);
    if (!found)
      continue;
    best = convert(surroundings.m_map, plane, *found);
    // A way that leaves the area is at least this long.
    if (found->m_priceBetween <= std::hypot(distance, 2.0 * margin))
      return best;
  }
  // The router doesn't know what is closed, so it has no better way.
  return closed.empty() ? std::nullopt : best;
}

WalkFinder::Surroundings const & WalkFinder::GetSurroundings(std::vector<Place> const & from,
                                                             std::vector<Place> const & to, double margin)
{
  // A map can have been downloaded, updated or deleted since they were read.
  auto const maps = std::make_pair(GetMap(mercator::FromLatLon(from.front().m_point)),
                                   GetMap(mercator::FromLatLon(to.front().m_point)));
  if (!m_surroundings || m_surroundings->m_maps != maps ||
      !m_surroundings->m_rect.IsRectInside(GetArea(from, to, margin)))
  {
    auto const rect = GetArea(from, to, margin + kSpareMeters);
    WalkPlane const plane(rect.Center());
    m_surroundings.emplace(Surroundings{maps, rect, plane, m_reader.Read(rect, plane)});
  }
  return *m_surroundings;
}

bool WalkFinder::IsDrivingOnLeft(ms::LatLon const & place) const
{
  auto const map = GetMap(mercator::FromLatLon(place));
  return map.IsAlive() && map.GetInfo()->GetRegionData().Get(feature::RegionData::RD_DRIVING) == "l";
}

MwmSet::MwmId WalkFinder::GetMap(m2::PointD const & point) const
{
  platform::CountryFile const country(m_countries.GetRegionCountryId(point));
  if (country.IsEmpty())
    return {};
  auto const map = m_dataSource.GetMwmIdByCountryFile(country);
  if (map.IsAlive())
    return map;
  // An old map may cover the whole of what is split into regions now.
  platform::CountryFile const parent(m_storage.GetParentIdFor(country.GetName()));
  return parent.IsEmpty() ? MwmSet::MwmId() : m_dataSource.GetMwmIdByCountryFile(parent);
}
}  // namespace hvv
