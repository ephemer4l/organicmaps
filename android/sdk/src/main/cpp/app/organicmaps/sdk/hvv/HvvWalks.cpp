#include "app/organicmaps/sdk/hvv/HvvGuidance.hpp"
#include "app/organicmaps/sdk/hvv/HvvJni.hpp"
#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"
#include "app/organicmaps/sdk/hvv/HvvWalkRouter.hpp"

#include "app/organicmaps/sdk/Framework.hpp"

#include "routing/route.hpp"
#include "routing/router.hpp"

#include "geometry/mercator.hpp"

#include <atomic>
#include <memory>
#include <utility>
#include <vector>

namespace
{
using routing::RouterType;

// Made on the main thread once and kept until the process ends, just like the framework.
std::atomic<hvv::WalkFinder *> g_finder = nullptr;
}  // namespace

extern "C"
{
JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvWalks_nativePrepare(JNIEnv *, jclass)
{
  if (g_finder != nullptr)
    return;
  auto & framework = *frm();
  // The framework only gives out its maps for reading, but they are no constant, and the router locks them itself.
  auto & dataSource = const_cast<DataSource &>(framework.GetDataSource());
  auto * finder = new hvv::WalkFinder(dataSource, framework.GetCountryInfoGetter(), framework.GetStorage());
  g_finder = finder;
  framework.GetRoutingManager().SetRouterMaker(
      RouterType::Pedestrian,
      [finder, &dataSource](std::unique_ptr<routing::IRouter> router, std::shared_ptr<routing::NumMwmIds> numMwmIds)
  {
    return std::make_unique<hvv::WalkRouter>(std::move(router), std::move(numMwmIds), *finder, dataSource,
                                             hvv::GetGuidance(RouterType::Pedestrian));
  });
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvWalks_nativeSetBlocked(JNIEnv * env, jclass, jdoubleArray lines)
{
  auto const blocked = hvv::GetClosed(env, lines);
  if (auto * finder = g_finder.load())
    finder->SetBlocked(blocked);
  hvv::GetGuidance(RouterType::Pedestrian)->SetBlocked(blocked);
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvWalks_nativeSetPace(JNIEnv *, jclass, jdouble pace)
{
  hvv::GetGuidance(RouterType::Pedestrian)->SetPace(pace);
}

JNIEXPORT jdoubleArray Java_app_organicmaps_sdk_hvv_HvvWalks_nativeGetFollowedWay(JNIEnv * env, jclass)
{
  auto const & manager = frm()->GetRoutingManager();
  auto const type = manager.GetRouter();
  if ((type != RouterType::Pedestrian && type != RouterType::Bicycle) || !manager.IsRoutingFollowing() ||
      manager.IsFollowingTrack())
    return nullptr;
  auto const * route = manager.RoutingSession().GetRoute();
  if (route == nullptr || !route->IsValid())
    return nullptr;
  auto const & part = route->GetSubrouteAttrs(route->GetCurrentSubrouteIdx());
  std::vector<ms::LatLon> way{part.GetStart().ToLatLon()};
  for (auto i = part.GetBeginSegmentIdx(); i < part.GetEndSegmentIdx(); ++i)
    way.push_back(route->GetRouteSegments()[i].GetJunction().ToLatLon());
  return hvv::ToArray(env, way);
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvWalks_nativeLeaveFollowedWay(JNIEnv * env, jclass, jdouble lat,
                                                                            jdouble lon, jdoubleArray closed,
                                                                            jdoubleArray closedLater)
{
  auto & manager = frm()->GetRoutingManager();
  hvv::GetGuidance(manager.GetRouter())->SetClosed(hvv::GetClosed(env, closed), hvv::GetClosed(env, closedLater));
  manager.LeaveRoute(mercator::FromLatLon(lat, lon));
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_hvv_HvvWalks_nativeIsDrivingOnLeft(JNIEnv *, jclass, jdouble lat,
                                                                               jdouble lon)
{
  auto const * finder = g_finder.load();
  return finder != nullptr && finder->IsDrivingOnLeft(ms::LatLon(lat, lon));
}

JNIEXPORT jdoubleArray Java_app_organicmaps_sdk_hvv_HvvWalks_nativeFind(JNIEnv * env, jclass, jdoubleArray from,
                                                                        jdoubleArray to, jdoubleArray closedLines)
{
  auto * finder = g_finder.load();
  if (finder == nullptr)
    return nullptr;
  auto const getPlaces = [env](jdoubleArray array)
  {
    auto const numbers = hvv::GetNumbers(env, array);
    std::vector<hvv::WalkFinder::Place> places;
    for (size_t i = 0; i + 2 < numbers.size(); i += 3)
      places.push_back({ms::LatLon(numbers[i], numbers[i + 1]), numbers[i + 2]});
    return places;
  };
  auto const path = finder->Find(getPlaces(from), getPlaces(to), hvv::GetClosed(env, closedLines));
  return path ? hvv::ToArray(env, *path) : nullptr;
}
}  // extern "C"
