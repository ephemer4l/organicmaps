#pragma once

#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"

#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/router.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "indexer/data_source.hpp"

#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <string>
#include <vector>

namespace hvv
{
// What is known about the user and their way when a walk is planned. The main thread tells it, and the router's thread
// goes by it.
class WalkGuidance
{
public:
  // How fast the user walks in meters per second.
  void SetPace(double pace);
  double GetPace() const;

  // Tells where nobody gets through. |next| only counts for the next route, and |later| for the ones after it.
  void SetClosed(WalkFinder::Closed next, WalkFinder::Closed later);
  // What is closed for a route that is planned now.
  WalkFinder::Closed TakeClosed();
  // The user is no longer on that way.
  void Reset();

private:
  // About what the app's own router reckons with.
  static double constexpr kUsualPace = 1.3;

  mutable std::mutex m_mutex;
  double m_pace = kUsualPace;
  std::optional<WalkFinder::Closed> m_next;
  WalkFinder::Closed m_later;
};

// Plans the walks of route planning and navigation as WalkFinder finds them. The app's own router does what that can't,
// such as hikes over many kilometers and walks along tracks.
class WalkRouter : public routing::IRouter
{
public:
  // |finder| and |dataSource| have to outlive the router.
  WalkRouter(std::unique_ptr<routing::IRouter> router, std::shared_ptr<routing::NumMwmIds> numMwmIds,
             WalkFinder & finder, DataSource const & dataSource, std::shared_ptr<WalkGuidance> guidance);

  // IRouter overrides:
  std::string GetName() const override { return m_router->GetName(); }
  void ClearState() override;
  bool IsTrafficSensitive() const override { return false; }
  void SetGuides(routing::GuidesTracks && guides) override;
  routing::RouterResultCode CalculateRoute(routing::Checkpoints const & checkpoints, m2::PointD const & startDirection,
                                           bool adjustToPrevRoute, bool needAlternatives,
                                           routing::RouterDelegate const & delegate,
                                           routing::RoutesResult & result) override;
  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   routing::EdgeProj & proj) override;
  void SwapAltRouteToActive() override;

private:
  using Walks = std::vector<WalkFinder::Walk>;

  // The walks between the checkpoints that the user hasn't passed yet, or nothing if one of them can't be found. Long
  // ones go by |route|.
  std::optional<Walks> FindWalks(routing::Checkpoints const & checkpoints, routing::RouteBase const * route,
                                 WalkFinder::Conditions const & conditions,
                                 routing::RouterDelegate const & delegate) const;
  routing::Route MakeRoute(routing::Checkpoints const & checkpoints, Walks const & walks) const;

  std::unique_ptr<routing::IRouter> const m_router;
  std::shared_ptr<routing::NumMwmIds> const m_numMwmIds;
  WalkFinder & m_finder;
  DataSource const & m_dataSource;
  std::shared_ptr<WalkGuidance> const m_guidance;

  bool m_hasGuides = false;
  // Whether the last route is one of the app's router or goes by it.
  bool m_isByRouter = false;
  // The ways of the route that was found first, and whether the user has chosen the alternative to it.
  std::set<FeatureID> m_firstWays;
  bool m_isAlternative = false;
};
}  // namespace hvv
