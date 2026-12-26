#include "app/organicmaps/sdk/hvv/HvvBikeFinder.hpp"

#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/router_delegate.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_algo.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"

namespace hvv
{
namespace
{
// Some kilometers take a fraction of a second.
uint32_t constexpr kRideTimeoutSec = 10;
}  // namespace

BikeFinder::BikeFinder(DataSource & dataSource, storage::CountryInfoGetter const & countries,
                       storage::Storage const & storage, std::shared_ptr<Guidance const> guidance)
  : m_dataSource(dataSource)
  , m_guidance(std::move(guidance))
  , m_ownGuidance(std::make_shared<Guidance>(m_guidance->GetPace()))
  , m_app(routing::VehicleType::Bicycle, dataSource, countries, storage)
  , m_router(std::move(m_app.m_router), m_app.m_numMwmIds, dataSource, m_ownGuidance)
{}

std::optional<BikeFinder::Way> BikeFinder::Find(ms::LatLon const & from, ms::LatLon const & to,
                                                Guidance::Closed const & closed)
{
  std::lock_guard lock(m_mutex);
  m_ownGuidance->SetPace(m_guidance->GetPace());
  m_ownGuidance->SetBlocked(m_guidance->GetBlocked());
  m_ownGuidance->SetClosed(closed, {} /* later */);
  routing::RouterDelegate delegate;
  delegate.SetTimeout(kRideTimeoutSec);
  routing::RoutesResult result;
  auto const code = m_router.CalculateRoute(routing::Checkpoints(mercator::FromLatLon(from), mercator::FromLatLon(to)),
                                            m2::PointD::Zero() /* startDirection */, false /* adjustToPrevRoute */,
                                            false /* needAlternatives */, delegate, result);
  m_router.ClearState();

  using enum routing::RouterResultCode;
  switch (code)
  {
  case NoError:
  case HasWarnings: break;
  case StartPointNotFound:
  case EndPointNotFound:
  case RouteNotFound: return Way();
  default: return std::nullopt;
  }

  Way way;
  way.m_seconds = result.GetActive().GetTotalTimeSec();
  result.GetActive().ForEachPoint([&way](geometry::PointWithAltitude const & junction)
  {
    auto const point = junction.ToLatLon();
    // The steps from the points to the nearest road can have no length.
    if (way.m_path.empty() || way.m_path.back() != point)
      way.m_path.push_back(point);
  });
  return way;
}

std::vector<ms::LatLon> BikeFinder::FindRacks(ms::LatLon const & center, double radiusMeters) const
{
  std::vector<ms::LatLon> racks;
  auto const type = classif().GetTypeByPath({"amenity", "bicycle_parking"});
  auto const rect = mercator::RectByCenterXYAndSizeInMeters(mercator::FromLatLon(center), radiusMeters);
  m_dataSource.ForEachInRect([&](FeatureType & ft)
  {
    if (!feature::TypesHolder(ft).HasWithSubclass(type))
      return;
    auto const rack = mercator::ToLatLon(feature::GetCenter(ft));
    if (ms::DistanceOnEarth(center, rack) <= radiusMeters)
      racks.push_back(rack);
  }, rect, scales::GetUpperScale());
  return racks;
}
}  // namespace hvv
