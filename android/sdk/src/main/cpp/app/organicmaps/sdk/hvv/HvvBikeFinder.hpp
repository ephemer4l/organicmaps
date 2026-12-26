#pragma once

#include "app/organicmaps/sdk/hvv/HvvAppRouter.hpp"
#include "app/organicmaps/sdk/hvv/HvvBikeRouter.hpp"
#include "app/organicmaps/sdk/hvv/HvvGuidance.hpp"

#include "geometry/latlon.hpp"

#include <memory>
#include <mutex>
#include <optional>
#include <vector>

namespace hvv
{
// Finds the way by bicycle between two places on the downloaded maps, as route planning does.
class BikeFinder
{
public:
  struct Way
  {
    // It is empty if there is no way.
    std::vector<ms::LatLon> m_path;
    double m_seconds = 0.0;
  };

  // Has to be made on the main thread. Everything has to outlive the finder. |guidance| tells what is blocked and how
  // fast the user rides.
  BikeFinder(DataSource & dataSource, storage::CountryInfoGetter const & countries, storage::Storage const & storage,
             std::shared_ptr<Guidance const> guidance);

  // Finds the best way that goes around what is closed, or nothing if the maps can't tell. Any thread may ask, and one
  // waits for the other.
  std::optional<Way> Find(ms::LatLon const & from, ms::LatLon const & to, Guidance::Closed const & closed);

  // The racks for bicycles around a place. Any thread may ask.
  std::vector<ms::LatLon> FindRacks(ms::LatLon const & center, double radiusMeters) const;

private:
  DataSource const & m_dataSource;
  std::shared_ptr<Guidance const> const m_guidance;
  std::shared_ptr<Guidance> const m_ownGuidance;
  std::mutex m_mutex;
  AppRouter m_app;
  BikeRouter m_router;
};
}  // namespace hvv
