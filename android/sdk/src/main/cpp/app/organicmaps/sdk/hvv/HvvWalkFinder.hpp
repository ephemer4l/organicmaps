#pragma once

#include "app/organicmaps/sdk/hvv/HvvWalkMap.hpp"
#include "app/organicmaps/sdk/hvv/HvvWalkMapReader.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/storage.hpp"

#include "routing/index_router.hpp"

#include "traffic/traffic_cache.hpp"

#include "indexer/data_source.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstdint>
#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <utility>
#include <vector>

namespace hvv
{
// Finds the way on foot between two points on the downloaded maps. A short walk is searched for on a map of its
// surroundings, which knows how people cross open ground at both ends. The app's own routing does the long ones. It has
// a router of its own for that, so it leaves the route of route planning alone and never waits for it.
class WalkFinder
{
public:
  // A place where a walk can begin or end.
  struct Place
  {
    ms::LatLon m_point;
    // How far it is from there to where the user really comes from or gets to, as from the entrance of a station to the
    // platform.
    double m_meters = 0.0;
  };

  using Path = std::vector<ms::LatLon>;
  // A line across the ways that nobody gets through, from one place to another.
  using Closed = std::vector<std::pair<ms::LatLon, ms::LatLon>>;

  // A walk with what navigation tells about it. It is on the mercator plane.
  struct Walk
  {
    std::vector<m2::PointD> m_points;
    // One for each step from a point to the next one.
    std::vector<WalkMap::Step> m_steps;
    // The ways that leave each point.
    std::vector<std::vector<WalkMap::Branch>> m_branches;
    std::vector<WalkMap::Gate> m_gates;
  };

  // What a walk has to be like.
  struct Conditions
  {
    Closed m_closed;
    // The kinds of ways that the user avoids, as in routing::RoutingOptions.
    uint8_t m_avoided = 0;
    // The ways of another walk that this one is an alternative to.
    std::set<FeatureID> m_taken;
  };

  // Has to be made on the main thread, where the list of countries can change. Everything has to outlive the finder.
  WalkFinder(DataSource & dataSource, storage::CountryInfoGetter const & countries, storage::Storage const & storage);

  // All walks go around these lines from now on, besides what is closed for a single one. Any thread may set them.
  void SetBlocked(Closed blocked);

  // The best way from one of the places to one of the others. It is empty if there is none, and nothing if the maps
  // can't tell. A short walk goes around what is closed. Any thread may ask, and one waits for the other.
  std::optional<Path> Find(std::vector<Place> const & from, std::vector<Place> const & to, Closed const & closed);

  // The best way between two places for navigation, or nothing if there is none or the maps can't tell. A long walk
  // is searched for in parts, so it needs a way that it can go by. |along| is empty for the other ones.
  std::optional<Walk> FindWalk(ms::LatLon const & from, ms::LatLon const & to, Path const & along,
                               Conditions const & conditions);
  // Whether a walk is that long.
  static bool IsLong(ms::LatLon const & from, ms::LatLon const & to);

  // Whether vehicles drive on the left at a place. Without its map, they are taken to drive on the right.
  bool IsDrivingOnLeft(ms::LatLon const & place) const;

private:
  // The surroundings that were read last. The walks of one search are mostly near each other.
  struct Surroundings
  {
    // The maps at both ends of the walk that they were read for.
    std::pair<MwmSet::MwmId, MwmSet::MwmId> m_maps;
    m2::RectD m_rect;
    WalkPlane m_plane;
    WalkMap m_map;
  };

  // The way between places that are |distance| or more apart, or nothing if it has to be searched for in a wider area.
  // |convert| makes the result of the surroundings and what was found there.
  template <class Result, class Convert>
  std::optional<Result> FindNearby(std::vector<Place> const & from, std::vector<Place> const & to, double distance,
                                   Conditions const & conditions, Convert && convert);
  std::optional<Walk> FindNearby(m2::PointD const & from, m2::PointD const & to, Conditions const & conditions);
  Surroundings const & GetSurroundings(std::vector<Place> const & from, std::vector<Place> const & to, double margin);
  // What is closed for a search in an area: what its conditions say, and what is blocked there for all of them.
  Closed GetClosed(Closed const & closed, m2::RectD const & area) const;
  // The map that covers a point, or a dead id if it isn't downloaded.
  MwmSet::MwmId GetMap(m2::PointD const & point) const;

  DataSource & m_dataSource;
  storage::CountryInfoGetter const & m_countries;
  storage::Storage const & m_storage;
  // Traffic jams don't slow anyone down on foot.
  traffic::TrafficCache const m_noTraffic;
  std::mutex m_mutex;
  std::unique_ptr<routing::IndexRouter> m_router;
  // A search can take a while, so these have a lock of their own.
  std::mutex mutable m_blockedMutex;
  Closed m_blocked;
  WalkMapReader m_reader;
  std::optional<Surroundings> m_surroundings;
};
}  // namespace hvv
