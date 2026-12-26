#pragma once

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstddef>
#include <vector>

namespace hvv
{
// How steep the ground is in an area, on a plane in meters. The maps know the heights of their ways in whole meters, so
// two of them can't tell a slope from an error. This puts a plane through all heights around a place instead.
class Slopes
{
public:
  struct Height
  {
    m2::PointD m_point;
    double m_meters = 0.0;
  };

  // Flat ground.
  Slopes() = default;
  Slopes(m2::RectD const & rect, std::vector<Height> const & heights);

  // How much the ground at a point rises to the east and to the north, for each meter.
  m2::PointD Get(m2::PointD const & point) const;

private:
  // Which cell a point of the area is in.
  size_t GetCell(m2::PointD const & point) const;

  m2::RectD m_rect;
  size_t m_columns = 0;
  size_t m_rows = 0;
  std::vector<m2::PointD> m_slopes;
};
}  // namespace hvv
