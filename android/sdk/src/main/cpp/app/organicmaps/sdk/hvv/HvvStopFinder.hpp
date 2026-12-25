#pragma once

#include "indexer/data_source.hpp"

#include "geometry/latlon.hpp"

#include <string>
#include <vector>

namespace hvv
{
// A bus stop on the map. It is where people wait, which is mostly the pole on the sidewalk.
struct BusStop
{
  ms::LatLon m_place;
  // The name as it is written there, or nothing.
  std::string m_name;
};

// The bus stops of the downloaded maps within a radius of a place. Any thread may ask.
std::vector<BusStop> FindBusStops(DataSource const & dataSource, ms::LatLon const & center, double radiusMeters);
}  // namespace hvv
