#include "app/organicmaps/sdk/hvv/HvvGuidance.hpp"

#include "geometry/segment2d.hpp"

#include <algorithm>

namespace hvv
{
namespace
{
m2::PointD ToPlane(ms::LatLon const & point)
{
  return {point.m_lon, point.m_lat};
}
}  // namespace

void Guidance::SetPace(double pace)
{
  std::lock_guard lock(m_mutex);
  m_pace = pace;
}

double Guidance::GetPace() const
{
  std::lock_guard lock(m_mutex);
  return m_pace;
}

void Guidance::SetClosed(Closed next, Closed later)
{
  std::lock_guard lock(m_mutex);
  m_next = std::move(next);
  m_later = std::move(later);
}

void Guidance::SetBlocked(Closed blocked)
{
  std::lock_guard lock(m_mutex);
  m_blocked = std::move(blocked);
}

Guidance::Closed Guidance::TakeClosed()
{
  std::lock_guard lock(m_mutex);
  return std::exchange(m_next, std::nullopt).value_or(m_later);
}

Guidance::Closed Guidance::GetBlocked() const
{
  std::lock_guard lock(m_mutex);
  return m_blocked;
}

void Guidance::Reset()
{
  std::lock_guard lock(m_mutex);
  m_next.reset();
  m_later.clear();
}

std::shared_ptr<Guidance> const & GetGuidance(routing::RouterType type)
{
  // About what the app's own router reckons with on foot.
  static auto const onFoot = std::make_shared<Guidance>(1.3);
  static auto const byBike = std::make_shared<Guidance>(1.0);
  return type == routing::RouterType::Bicycle ? byBike : onFoot;
}

ClosedLines::ClosedLines(Guidance::Closed const & closed)
{
  for (auto const & [from, to] : closed)
  {
    m_lines.emplace_back(ToPlane(from), ToPlane(to));
    m_rect.Add(ToPlane(from));
    m_rect.Add(ToPlane(to));
  }
}

size_t ClosedLines::Count(routing::Segment const & segment, routing::RoadGeometry const & road) const
{
  if (m_lines.empty())
    return 0;
  auto const from = ToPlane(road.GetPoint(segment.GetPointId(false /* front */)));
  auto const to = ToPlane(road.GetPoint(segment.GetPointId(true /* front */)));
  if (!m_rect.IsIntersect({from, to}))
    return 0;
  return static_cast<size_t>(std::count_if(m_lines.begin(), m_lines.end(), [&](auto const & line)
  { return m2::SegmentsIntersect(from, to, line.first, line.second); }));
}
}  // namespace hvv
