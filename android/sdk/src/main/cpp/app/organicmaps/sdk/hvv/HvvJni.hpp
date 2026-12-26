#pragma once

#include "app/organicmaps/sdk/core/jni_helper.hpp"
#include "app/organicmaps/sdk/hvv/HvvGuidance.hpp"

#include "geometry/latlon.hpp"

#include <string>
#include <vector>

namespace hvv
{
// A string of a Java array, or an empty one if it is null.
std::string GetString(JNIEnv * env, jobjectArray array, jsize index);
// The numbers of a Java array, or none if it is null.
std::vector<jdouble> GetNumbers(JNIEnv * env, jdoubleArray array);
// Lines that have the latitude and longitude of both ends.
Guidance::Closed GetClosed(JNIEnv * env, jdoubleArray array);
jdoubleArray ToArray(JNIEnv * env, std::vector<jdouble> const & numbers);
// The latitudes and longitudes of the points.
jdoubleArray ToArray(JNIEnv * env, std::vector<ms::LatLon> const & path);
}  // namespace hvv
