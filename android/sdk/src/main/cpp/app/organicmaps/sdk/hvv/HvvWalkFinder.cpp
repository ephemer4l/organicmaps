#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"

#include "storage/routing_helpers.hpp"

#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_options.hpp"

#include "platform/country_file.hpp"

#include "geometry/mercator.hpp"

#include <string>
#include <utility>

namespace hvv
{
namespace
{
// A walk of some kilometers takes a fraction of a second.
uint32_t constexpr kTimeoutSec = 5;
}  // namespace

WalkFinder::WalkFinder(DataSource & dataSource, storage::CountryInfoGetter const & countries,
                       storage::Storage const & storage)
  : m_dataSource(dataSource)
  , m_countries(countries)
  , m_storage(storage)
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

std::optional<WalkFinder::Path> WalkFinder::Find(ms::LatLon const & from, ms::LatLon const & to)
{
  auto const start = mercator::FromLatLon(from);
  auto const finish = mercator::FromLatLon(to);

  std::lock_guard lock(m_mutex);
  if (!GetMap(start).IsAlive() || !GetMap(finish).IsAlive())
    return std::nullopt;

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
