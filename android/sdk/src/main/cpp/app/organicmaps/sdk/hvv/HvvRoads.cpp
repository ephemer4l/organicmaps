#include "app/organicmaps/sdk/hvv/HvvRoadFinder.hpp"
#include "app/organicmaps/sdk/hvv/HvvStopFinder.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "base/string_utils.hpp"

#include <atomic>
#include <string>
#include <vector>

namespace
{
// The maps, once the framework is there. They are kept until the process ends.
std::atomic<DataSource const *> g_dataSource = nullptr;
}  // namespace

extern "C"
{
JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvRoads_nativePrepare(JNIEnv *, jclass)
{
  g_dataSource = &frm()->GetDataSource();
}

JNIEXPORT jdoubleArray Java_app_organicmaps_sdk_hvv_HvvRoads_nativeFind(JNIEnv * env, jclass, jdoubleArray latLons,
                                                                        jdouble radiusMeters)
{
  auto const * dataSource = g_dataSource.load();
  if (dataSource == nullptr)
    return nullptr;
  std::vector<jdouble> values(env->GetArrayLength(latLons));
  env->GetDoubleArrayRegion(latLons, 0, static_cast<jsize>(values.size()), values.data());
  std::vector<ms::LatLon> line;
  line.reserve(values.size() / 2);
  for (size_t i = 0; i + 1 < values.size(); i += 2)
    line.emplace_back(values[i], values[i + 1]);

  std::vector<jdouble> roads;
  for (auto const & road : hvv::FindRoads(*dataSource, line, radiusMeters))
  {
    roads.push_back(road.m_isOneWay ? 1.0 : 0.0);
    roads.push_back(road.m_rank);
    roads.push_back(static_cast<jdouble>(road.m_points.size()));
    for (auto const & point : road.m_points)
    {
      roads.push_back(point.m_lat);
      roads.push_back(point.m_lon);
    }
  }
  auto const size = static_cast<jsize>(roads.size());
  auto const result = env->NewDoubleArray(size);
  if (result != nullptr)
    env->SetDoubleArrayRegion(result, 0, size, roads.data());
  return result;
}

JNIEXPORT jobjectArray Java_app_organicmaps_sdk_hvv_HvvRoads_nativeFindStops(JNIEnv * env, jclass, jdouble lat,
                                                                             jdouble lon, jdouble radiusMeters)
{
  auto const * dataSource = g_dataSource.load();
  if (dataSource == nullptr)
    return nullptr;
  std::vector<std::string> fields;
  for (auto const & stop : hvv::FindBusStops(*dataSource, ms::LatLon(lat, lon), radiusMeters))
  {
    fields.push_back(stop.m_name);
    fields.push_back(strings::to_string_dac(stop.m_place.m_lat, 7));
    fields.push_back(strings::to_string_dac(stop.m_place.m_lon, 7));
  }
  return jni::ToJavaStringArray(env, fields);
}
}  // extern "C"
