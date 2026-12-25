#pragma once

#include "storage/country_info_getter.hpp"
#include "storage/storage.hpp"

#include "routing/index_router.hpp"

#include "traffic/traffic_cache.hpp"

#include "indexer/data_source.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"

#include <memory>
#include <mutex>
#include <optional>
#include <vector>

namespace hvv
{
// Finds the way on foot between two points with the app's own routing on the downloaded maps. It has a router of its
// own, so it leaves the route of route planning alone and never waits for it.
class WalkFinder
{
public:
  using Path = std::vector<ms::LatLon>;

  // Has to be made on the main thread, where the list of countries can change. Everything has to outlive the finder.
  WalkFinder(DataSource & dataSource, storage::CountryInfoGetter const & countries, storage::Storage const & storage);

  // The way from one point to the other. It is empty if there is none, and nothing if the maps can't tell. Any thread
  // may ask, and one waits for the other.
  std::optional<Path> Find(ms::LatLon const & from, ms::LatLon const & to);

  // Whether vehicles drive on the left at a place. Without its map, they are taken to drive on the right.
  bool IsDrivingOnLeft(ms::LatLon const & place) const;

private:
  // The map that covers a point, or a dead id if it isn't downloaded.
  MwmSet::MwmId GetMap(m2::PointD const & point) const;

  DataSource & m_dataSource;
  storage::CountryInfoGetter const & m_countries;
  storage::Storage const & m_storage;
  // Traffic jams don't slow anyone down on foot.
  traffic::TrafficCache const m_noTraffic;
  std::mutex m_mutex;
  std::unique_ptr<routing::IndexRouter> m_router;
};
}  // namespace hvv
