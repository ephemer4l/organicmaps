#pragma once

#include "routing/index_router.hpp"
#include "routing/vehicle_mask.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/storage.hpp"

#include "traffic/traffic_cache.hpp"

#include "indexer/data_source.hpp"

#include <memory>

namespace hvv
{
// Another one of the app's routers. With it, a search leaves the route of route planning alone and never waits for it.
struct AppRouter
{
  // Has to be made on the main thread, where the list of countries can change. Everything has to outlive the router.
  AppRouter(routing::VehicleType type, DataSource & dataSource, storage::CountryInfoGetter const & countries,
            storage::Storage const & storage);

  std::shared_ptr<routing::NumMwmIds> m_numMwmIds;
  // Traffic jams slow down nobody on foot or on a bicycle.
  std::unique_ptr<traffic::TrafficCache const> m_noTraffic;
  std::unique_ptr<routing::IndexRouter> m_router;
};
}  // namespace hvv
