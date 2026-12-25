#include "app/organicmaps/sdk/hvv/HvvWalkFinder.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include <atomic>
#include <vector>

namespace
{
// Made on the main thread once and kept until the process ends, just like the framework.
std::atomic<hvv::WalkFinder *> g_finder = nullptr;

std::vector<jdouble> GetNumbers(JNIEnv * env, jdoubleArray array)
{
  std::vector<jdouble> numbers(array == nullptr ? 0 : env->GetArrayLength(array));
  if (!numbers.empty())
    env->GetDoubleArrayRegion(array, 0, static_cast<jsize>(numbers.size()), numbers.data());
  return numbers;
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
  g_finder = new hvv::WalkFinder(dataSource, framework.GetCountryInfoGetter(), framework.GetStorage());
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
  auto const lines = GetNumbers(env, closedLines);
  hvv::WalkFinder::Closed closed;
  for (size_t i = 0; i + 3 < lines.size(); i += 4)
    closed.emplace_back(ms::LatLon(lines[i], lines[i + 1]), ms::LatLon(lines[i + 2], lines[i + 3]));
  auto const path = finder->Find(getPlaces(from), getPlaces(to), closed);
  if (!path)
    return nullptr;
  std::vector<jdouble> latLons;
  latLons.reserve(path->size() * 2);
  for (auto const & point : *path)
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
}  // extern "C"
