#include "app/organicmaps/sdk/hvv/HvvBikeFinder.hpp"
#include "app/organicmaps/sdk/hvv/HvvBikeRouter.hpp"
#include "app/organicmaps/sdk/hvv/HvvGuidance.hpp"
#include "app/organicmaps/sdk/hvv/HvvJni.hpp"

#include "app/organicmaps/sdk/Framework.hpp"

#include <atomic>
#include <memory>
#include <utility>
#include <vector>

namespace
{
// Made on the main thread once and kept until the process ends, just like the framework.
std::atomic<hvv::BikeFinder *> g_bikeFinder = nullptr;

std::shared_ptr<hvv::Guidance> const & GetGuidance()
{
  return hvv::GetGuidance(routing::RouterType::Bicycle);
}
}  // namespace

extern "C"
{
JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvBikes_nativePrepare(JNIEnv *, jclass)
{
  if (g_bikeFinder != nullptr)
    return;
  auto & framework = *frm();
  // The framework only gives out its maps for reading, but they are no constant, and the router locks them itself.
  auto & dataSource = const_cast<DataSource &>(framework.GetDataSource());
  g_bikeFinder =
      new hvv::BikeFinder(dataSource, framework.GetCountryInfoGetter(), framework.GetStorage(), GetGuidance());
  framework.GetRoutingManager().SetRouterMaker(
      routing::RouterType::Bicycle,
      [&dataSource](std::unique_ptr<routing::IRouter> router, std::shared_ptr<routing::NumMwmIds> numMwmIds)
  { return std::make_unique<hvv::BikeRouter>(std::move(router), std::move(numMwmIds), dataSource, GetGuidance()); });
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvBikes_nativeSetBlocked(JNIEnv * env, jclass, jdoubleArray lines)
{
  GetGuidance()->SetBlocked(hvv::GetClosed(env, lines));
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvBikes_nativeSetPace(JNIEnv *, jclass, jdouble pace)
{
  GetGuidance()->SetPace(pace);
}

JNIEXPORT jdoubleArray Java_app_organicmaps_sdk_hvv_HvvBikes_nativeFind(JNIEnv * env, jclass, jdouble fromLat,
                                                                        jdouble fromLon, jdouble toLat, jdouble toLon,
                                                                        jdoubleArray closed)
{
  auto * finder = g_bikeFinder.load();
  if (finder == nullptr)
    return nullptr;
  auto const way = finder->Find({fromLat, fromLon}, {toLat, toLon}, hvv::GetClosed(env, closed));
  if (!way)
    return nullptr;
  std::vector<jdouble> numbers{way->m_seconds};
  numbers.reserve(way->m_path.size() * 2 + 1);
  for (auto const & point : way->m_path)
  {
    numbers.push_back(point.m_lat);
    numbers.push_back(point.m_lon);
  }
  return hvv::ToArray(env, numbers);
}

JNIEXPORT jdoubleArray Java_app_organicmaps_sdk_hvv_HvvBikes_nativeFindRacks(JNIEnv * env, jclass, jdouble lat,
                                                                             jdouble lon, jdouble radius)
{
  std::vector<jdouble> numbers;
  if (auto const * finder = g_bikeFinder.load())
  {
    for (auto const & rack : finder->FindRacks({lat, lon}, radius))
    {
      numbers.push_back(rack.m_lat);
      numbers.push_back(rack.m_lon);
    }
  }
  return hvv::ToArray(env, numbers);
}
}  // extern "C"
