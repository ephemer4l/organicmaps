#pragma once

#include "indexer/data_source.hpp"

#include "geometry/latlon.hpp"

#include <vector>

namespace hvv
{
// The points that a platform on the map consists of. Those of an area are the corners of its triangles, so they cover
// all of it, but they are in no order.
using Platform = std::vector<ms::LatLon>;

// The platforms of trains within a radius of a place on the downloaded maps. Any thread may ask.
std::vector<Platform> FindPlatforms(DataSource const & dataSource, ms::LatLon const & center, double radiusMeters);
}  // namespace hvv
