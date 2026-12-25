#pragma once

#include "indexer/data_source.hpp"

#include "geometry/latlon.hpp"

#include <vector>

namespace hvv
{
// A road that a bus can drive on.
struct Road
{
  std::vector<ms::LatLon> m_points;
  // Whether vehicles may only drive along the points in their order.
  bool m_isOneWay = false;
  // How unlikely a bus is to take the road when another one runs next to it. It is 0 for the likeliest.
  int m_rank = 0;
};

// The roads on the downloaded maps that come about as close to a line as the radius. Any thread may ask.
std::vector<Road> FindRoads(DataSource const & dataSource, std::vector<ms::LatLon> const & line, double radiusMeters);
}  // namespace hvv
