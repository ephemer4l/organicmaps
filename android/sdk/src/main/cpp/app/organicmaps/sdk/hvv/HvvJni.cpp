#include "app/organicmaps/sdk/hvv/HvvJni.hpp"

namespace hvv
{
std::string GetString(JNIEnv * env, jobjectArray array, jsize index)
{
  auto const str = static_cast<jstring>(env->GetObjectArrayElement(array, index));
  if (str == nullptr)
    return {};
  std::string result = jni::ToNativeString(env, str);
  env->DeleteLocalRef(str);
  return result;
}

std::vector<jdouble> GetNumbers(JNIEnv * env, jdoubleArray array)
{
  std::vector<jdouble> numbers(array == nullptr ? 0 : env->GetArrayLength(array));
  if (!numbers.empty())
    env->GetDoubleArrayRegion(array, 0, static_cast<jsize>(numbers.size()), numbers.data());
  return numbers;
}

Guidance::Closed GetClosed(JNIEnv * env, jdoubleArray array)
{
  auto const lines = GetNumbers(env, array);
  Guidance::Closed closed;
  for (size_t i = 0; i + 3 < lines.size(); i += 4)
    closed.emplace_back(ms::LatLon(lines[i], lines[i + 1]), ms::LatLon(lines[i + 2], lines[i + 3]));
  return closed;
}

jdoubleArray ToArray(JNIEnv * env, std::vector<jdouble> const & numbers)
{
  auto const size = static_cast<jsize>(numbers.size());
  auto const result = env->NewDoubleArray(size);
  if (result != nullptr)
    env->SetDoubleArrayRegion(result, 0, size, numbers.data());
  return result;
}

jdoubleArray ToArray(JNIEnv * env, std::vector<ms::LatLon> const & path)
{
  std::vector<jdouble> numbers;
  numbers.reserve(path.size() * 2);
  for (auto const & point : path)
  {
    numbers.push_back(point.m_lat);
    numbers.push_back(point.m_lon);
  }
  return ToArray(env, numbers);
}
}  // namespace hvv
