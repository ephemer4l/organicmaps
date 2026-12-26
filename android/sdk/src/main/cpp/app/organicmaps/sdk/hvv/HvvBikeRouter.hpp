#pragma once

#include "app/organicmaps/sdk/hvv/HvvGuidance.hpp"
#include "app/organicmaps/sdk/hvv/HvvStreetSides.hpp"

#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/router.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "indexer/data_source.hpp"

#include <memory>
#include <string>

namespace hvv
{
// Leads bicycles along the proper side of each street. The app's router finds the ways, and this tells it which of them
// are on the wrong side. Where a route goes along the middle of a street, it is moved to where people ride.
class BikeRouter : public routing::IRouter
{
public:
  // |dataSource| has to outlive the router. The pace of |guidance| is how many times as fast as the app reckons with
  // the user is.
  BikeRouter(std::unique_ptr<routing::IRouter> router, std::shared_ptr<routing::NumMwmIds> numMwmIds,
             DataSource const & dataSource, std::shared_ptr<Guidance> guidance);

  // IRouter overrides:
  std::string GetName() const override { return m_router->GetName(); }
  void ClearState() override;
  bool IsTrafficSensitive() const override { return false; }
  void SetGuides(routing::GuidesTracks && guides) override { m_router->SetGuides(std::move(guides)); }
  routing::RouterResultCode CalculateRoute(routing::Checkpoints const & checkpoints, m2::PointD const & startDirection,
                                           bool adjustToPrevRoute, bool needAlternatives,
                                           routing::RouterDelegate const & delegate,
                                           routing::RoutesResult & result) override;
  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   routing::EdgeProj & proj) override;
  void SwapAltRouteToActive() override { m_router->SwapAltRouteToActive(); }

private:
  // Reads what lies along the routes. It returns whether one of them now seems to be worse than when it was found.
  bool ReadAlong(routing::RoutesResult const & result);
  // How long the parts of the route seem that are on the ways of the map.
  double GetPrice(routing::RouteBase const & route);
  void Refine(routing::RouteBase & route) const;

  std::unique_ptr<routing::IRouter> const m_router;
  std::shared_ptr<Guidance> const m_guidance;
  StreetSides m_sides;
  ClosedLines m_closed;
};
}  // namespace hvv
