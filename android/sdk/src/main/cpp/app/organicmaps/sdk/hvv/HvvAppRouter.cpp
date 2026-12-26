#include "app/organicmaps/sdk/hvv/HvvAppRouter.hpp"

#include "storage/routing_helpers.hpp"

#include <string>
#include <utility>

namespace hvv
{
AppRouter::AppRouter(routing::VehicleType type, DataSource & dataSource, storage::CountryInfoGetter const & countries,
                     storage::Storage const & storage)
  : m_numMwmIds(routing::CreateNumMwmIds(storage))
  , m_noTraffic(std::make_unique<traffic::TrafficCache const>())
{
  // The same as in RoutingManager::SetRouterImpl().
  auto const getParent = [&storage](std::string const & id) { return storage.GetParentIdFor(id); };
  auto const getCountry = [&countries](m2::PointD const & point) { return countries.GetRegionCountryId(point); };
  auto const getRect = [&countries](std::string const & id) { return countries.GetLimitRectForLeaf(id); };
  auto numMwmTree = routing::MakeNumMwmTree(*m_numMwmIds, countries);
  // Only bicycles need to know the hills. Walks over longer distances get their heights somewhere else.
  m_router = std::make_unique<routing::IndexRouter>(type, type == routing::VehicleType::Bicycle /* loadAltitudes */,
                                                    getParent, getCountry, getRect, m_numMwmIds, std::move(numMwmTree),
                                                    *m_noTraffic, dataSource);
}
}  // namespace hvv
