#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"
#include "app/organicmaps/sdk/hvv/HvvWalkRouter.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "routing/route.hpp"

#include "geometry/mercator.hpp"

#include <atomic>
#include <memory>
#include <utility>
#include <vector>

namespace
{
// Made on the main thread once and kept until the process ends, just like the framework.
std::atomic<hvv::WalkFinder *> g_finder = nullptr;

std::shared_ptr<hvv::WalkGuidance> const & GetGuidance()
{
  static auto const guidance = std::make_shared<hvv::WalkGuidance>();
  return guidance;
}

std::vector<jdouble> GetNumbers(JNIEnv * env, jdoubleArray array)
{
  std::vector<jdouble> numbers(array == nullptr ? 0 : env->GetArrayLength(array));
  if (!numbers.empty())
    env->GetDoubleArrayRegion(array, 0, static_cast<jsize>(numbers.size()), numbers.data());
  return numbers;
}

// Each line has the latitude and longitude of both ends.
hvv::WalkFinder::Closed GetClosed(JNIEnv * env, jdoubleArray array)
{
  auto const lines = GetNumbers(env, array);
  hvv::WalkFinder::Closed closed;
  for (size_t i = 0; i + 3 < lines.size(); i += 4)
    closed.emplace_back(ms::LatLon(lines[i], lines[i + 1]), ms::LatLon(lines[i + 2], lines[i + 3]));
  return closed;
}

jdoubleArray ToArray(JNIEnv * env, std::vector<ms::LatLon> const & path)
{
  std::vector<jdouble> latLons;
  latLons.reserve(path.size() * 2);
  for (auto const & point : path)
  {
    latLons.push_back(point.m_lat);
    latLons.push_back(point.m_lon);
  }
  auto const size = static_cast<jsize>(latLons.size());
  auto const result = env->NewDoubleArray(size);
  if (result != nullptr)
    env->SetDoubleArrayRegion(result, 0, size, latLons.data());
  return result;
}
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
  framework.GetRoutingManager().SetWalkingRouterMaker(
      [finder, &dataSource](std::unique_ptr<routing::IRouter> router, std::shared_ptr<routing::NumMwmIds> numMwmIds)
  {
    return std::make_unique<hvv::WalkRouter>(std::move(router), std::move(numMwmIds), *finder, dataSource,
                                             GetGuidance());
  });
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvWalks_nativeSetBlocked(JNIEnv * env, jclass, jdoubleArray lines)
{
  if (auto * finder = g_finder.load())
    finder->SetBlocked(GetClosed(env, lines));
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvWalks_nativeSetPace(JNIEnv *, jclass, jdouble pace)
{
  GetGuidance()->SetPace(pace);
}

JNIEXPORT jdoubleArray Java_app_organicmaps_sdk_hvv_HvvWalks_nativeGetFollowedWay(JNIEnv * env, jclass)
{
  auto const & manager = frm()->GetRoutingManager();
  if (manager.GetRouter() != routing::RouterType::Pedestrian || !manager.IsRoutingFollowing() ||
      manager.IsFollowingTrack())
    return nullptr;
  auto const * route = manager.RoutingSession().GetRoute();
  if (route == nullptr || !route->IsValid())
    return nullptr;
  auto const & part = route->GetSubrouteAttrs(route->GetCurrentSubrouteIdx());
  std::vector<ms::LatLon> way{part.GetStart().ToLatLon()};
  for (auto i = part.GetBeginSegmentIdx(); i < part.GetEndSegmentIdx(); ++i)
    way.push_back(route->GetRouteSegments()[i].GetJunction().ToLatLon());
  return ToArray(env, way);
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvWalks_nativeLeaveFollowedWay(JNIEnv * env, jclass, jdouble lat,
                                                                            jdouble lon, jdoubleArray closed,
                                                                            jdoubleArray closedLater)
{
  GetGuidance()->SetClosed(GetClosed(env, closed), GetClosed(env, closedLater));
  frm()->GetRoutingManager().LeaveRoute(mercator::FromLatLon(lat, lon));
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
    auto const numbers = GetNumbers(env, array);
    std::vector<hvv::WalkFinder::Place> places;
    for (size_t i = 0; i + 2 < numbers.size(); i += 3)
      places.push_back({ms::LatLon(numbers[i], numbers[i + 1]), numbers[i + 2]});
    return places;
  };
  auto const path = finder->Find(getPlaces(from), getPlaces(to), GetClosed(env, closedLines));
  return path ? ToArray(env, *path) : nullptr;
}
}  // extern "C"
