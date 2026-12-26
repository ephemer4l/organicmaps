#pragma once

#include "app/organicmaps/sdk/core/jni_helper.hpp"
#include "app/organicmaps/sdk/hvv/HvvGuidance.hpp"

#include "geometry/latlon.hpp"

#include <vector>

namespace hvv
{
// The numbers of a Java array, or none if it is null.
std::vector<jdouble> GetNumbers(JNIEnv * env, jdoubleArray array);
// Lines that have the latitude and longitude of both ends.
Guidance::Closed GetClosed(JNIEnv * env, jdoubleArray array);
jdoubleArray ToArray(JNIEnv * env, std::vector<jdouble> const & numbers);
// The latitudes and longitudes of the points.
jdoubleArray ToArray(JNIEnv * env, std::vector<ms::LatLon> const & path);
}  // namespace hvv
