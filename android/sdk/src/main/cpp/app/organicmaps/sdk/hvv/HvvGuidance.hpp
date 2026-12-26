#pragma once

#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"

#include "routing/geometry.hpp"
#include "routing/router.hpp"
#include "routing/segment.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <memory>
#include <mutex>
#include <optional>
#include <utility>
#include <vector>

namespace hvv
{
// What is known about the user and their way when a route is planned. The main thread tells it, and the router's thread
// goes by it.
class Guidance
{
public:
  using Closed = WalkFinder::Closed;

  explicit Guidance(double pace) : m_pace(pace) {}

  // How fast the user is. What it is measured in is up to the router.
  void SetPace(double pace);
  double GetPace() const;

  // Tells where nobody gets through. |next| only counts for the next route, and |later| for the ones after it.
  void SetClosed(Closed next, Closed later);
  // The same for all routes from now on, on any way.
  void SetBlocked(Closed blocked);
  // What is closed for a route that is planned now, without what is blocked.
  Closed TakeClosed();
  Closed GetBlocked() const;
  // The user is no longer on that way.
  void Reset();

private:
  mutable std::mutex m_mutex;
  double m_pace;
  std::optional<Closed> m_next;
  Closed m_later;
  Closed m_blocked;
};

// What route planning and navigation go by on foot, where the pace is in meters per second, or by bicycle, where it is
// how many times as fast as the app reckons with the user is.
std::shared_ptr<Guidance> const & GetGuidance(routing::RouterType type);

// Lets the app's router go around places where nobody gets through.
class ClosedLines
{
public:
  ClosedLines() = default;
  explicit ClosedLines(Guidance::Closed const & closed);

  // How many of the lines somebody crosses on a segment of a road.
  size_t Count(routing::Segment const & segment, routing::RoadGeometry const & road) const;

private:
  // On the plane of longitude and latitude, together with a rect around all of them.
  std::vector<std::pair<m2::PointD, m2::PointD>> m_lines;
  m2::RectD m_rect;
};
}  // namespace hvv
