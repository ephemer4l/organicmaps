#include "app/organicmaps/sdk/hvv/HvvSlopes.hpp"

#include <algorithm>

namespace hvv
{
namespace
{
// A cell of this size has one slope. The heights around it count too, up to one cell away.
double constexpr kSlopeCellMeters = 40.0;
// Along a single street, nobody knows how the ground is to both sides. This keeps it flat there.
double constexpr kFlatMeters = 8.0;

// What the plane with the least squares comes from.
struct HeightSums
{
  void Add(m2::PointD const & point, double height)
  {
    m_count += 1.0;
    m_sum += point;
    m_xx += point.x * point.x;
    m_xy += point.x * point.y;
    m_yy += point.y * point.y;
    m_height += height;
    m_byHeight += point * height;
  }

  void Add(HeightSums const & other)
  {
    m_count += other.m_count;
    m_sum += other.m_sum;
    m_xx += other.m_xx;
    m_xy += other.m_xy;
    m_yy += other.m_yy;
    m_height += other.m_height;
    m_byHeight += other.m_byHeight;
  }

  m2::PointD GetSlope() const
  {
    if (m_count == 0.0)
      return {};
    auto const middle = m_sum / m_count;
    auto const xx = m_xx / m_count - middle.x * middle.x + kFlatMeters * kFlatMeters;
    auto const xy = m_xy / m_count - middle.x * middle.y;
    auto const yy = m_yy / m_count - middle.y * middle.y + kFlatMeters * kFlatMeters;
    auto const byHeight = m_byHeight / m_count - middle * (m_height / m_count);
    auto const area = xx * yy - xy * xy;
    return {(byHeight.x * yy - byHeight.y * xy) / area, (byHeight.y * xx - byHeight.x * xy) / area};
  }

  double m_count = 0.0;
  m2::PointD m_sum = m2::PointD::Zero();
  double m_xx = 0.0;
  double m_xy = 0.0;
  double m_yy = 0.0;
  double m_height = 0.0;
  m2::PointD m_byHeight = m2::PointD::Zero();
};
}  // namespace

Slopes::Slopes(m2::RectD const & rect, std::vector<Height> const & heights)
  : m_rect(rect)
  , m_columns(static_cast<size_t>(rect.SizeX() / kSlopeCellMeters) + 1)
  , m_rows(static_cast<size_t>(rect.SizeY() / kSlopeCellMeters) + 1)
{
  if (heights.empty())
    return;
  std::vector<HeightSums> sums(m_columns * m_rows);
  for (auto const & [point, meters] : heights)
  {
    // Small numbers keep the sums precise.
    if (m_rect.IsPointInside(point))
      sums[GetCell(point)].Add(point - m_rect.Center(), meters);
  }
  m_slopes.reserve(sums.size());
  for (size_t row = 0; row < m_rows; ++row)
  {
    for (size_t column = 0; column < m_columns; ++column)
    {
      HeightSums around;
      for (auto y = row - std::min<size_t>(row, 1); y < std::min(row + 2, m_rows); ++y)
        for (auto x = column - std::min<size_t>(column, 1); x < std::min(column + 2, m_columns); ++x)
          around.Add(sums[y * m_columns + x]);
      m_slopes.push_back(around.GetSlope());
    }
  }
}

size_t Slopes::GetCell(m2::PointD const & point) const
{
  auto const column = static_cast<size_t>((point.x - m_rect.minX()) / kSlopeCellMeters);
  auto const row = static_cast<size_t>((point.y - m_rect.minY()) / kSlopeCellMeters);
  return row * m_columns + column;
}

m2::PointD Slopes::Get(m2::PointD const & point) const
{
  return m_slopes.empty() || !m_rect.IsPointInside(point) ? m2::PointD() : m_slopes[GetCell(point)];
}
}  // namespace hvv
