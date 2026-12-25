#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"

#include "storage/routing_helpers.hpp"

#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_options.hpp"

#include "platform/country_file.hpp"

#include "geometry/mercator.hpp"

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

  if (auto path = FindNearby(from, to, distance, closed))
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

std::optional<WalkFinder::Path> WalkFinder::FindNearby(std::vector<Place> const & from, std::vector<Place> const & to,
                                                       double distance, Closed const & closed)
{
  if (distance > kNearbyMeters)
    return std::nullopt;
  auto const firstMargin = std::max(kMarginMeters, kMarginFactor * distance);
  std::optional<Path> best;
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
    std::vector<WalkMap::Line> lines;
    lines.reserve(closed.size());
    for (auto const & [a, b] : closed)
      lines.emplace_back(plane.ToMeters(mercator::FromLatLon(a)), plane.ToMeters(mercator::FromLatLon(b)));
    auto const found = surroundings.m_map.Find(toMap(from), toMap(to), lines);
    if (!found)
      continue;
    Path path;
    path.reserve(found->m_path.size());
    for (auto const & point : found->m_path)
      path.push_back(mercator::ToLatLon(plane.ToMercator(point)));
    best = std::move(path);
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
  auto const getRect = [&](double meters)
  {
    m2::RectD rect;
    for (auto const * places : {&from, &to})
      for (auto const & place : *places)
        rect.Add(mercator::RectByCenterXYAndSizeInMeters(mercator::FromLatLon(place.m_point), meters));
    return rect;
  };
  // A map can have been downloaded, updated or deleted since they were read.
  auto const maps = std::make_pair(GetMap(mercator::FromLatLon(from.front().m_point)),
                                   GetMap(mercator::FromLatLon(to.front().m_point)));
  if (!m_surroundings || m_surroundings->m_maps != maps || !m_surroundings->m_rect.IsRectInside(getRect(margin)))
  {
    auto const rect = getRect(margin + kSpareMeters);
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
