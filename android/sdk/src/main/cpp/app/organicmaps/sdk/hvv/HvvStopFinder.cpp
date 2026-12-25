#include "app/organicmaps/sdk/hvv/HvvStopFinder.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_algo.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"

#include <set>

namespace hvv
{
std::vector<BusStop> FindBusStops(DataSource const & dataSource, ms::LatLon const & center, double radiusMeters)
{
  // Some stops are only drawn as a platform.
  static uint32_t const kBusStop = classif().GetTypeByPath({"highway", "bus_stop"});
  static uint32_t const kBusPlatform = classif().GetTypeByPath({"highway", "platform"});

  std::vector<BusStop> stops;
  std::set<FeatureID> found;
  auto const point = mercator::FromLatLon(center);
  dataSource.ForEachInRect([&](FeatureType & ft)
  {
    feature::TypesHolder const types(ft);
    if (!types.Has(kBusStop) && !types.Has(kBusPlatform))
      return;
    auto const place = feature::GetCenter(ft);
    if (mercator::DistanceOnEarth(point, place) > radiusMeters || !found.insert(ft.GetID()).second)
      return;
    stops.push_back({mercator::ToLatLon(place), std::string(ft.GetDefaultName())});
  }, mercator::RectByCenterXYAndSizeInMeters(point, radiusMeters), scales::GetUpperScale());
  return stops;
}
}  // namespace hvv
