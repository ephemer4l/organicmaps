#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/hvv/HvvJni.hpp"

#include "map/user_mark.hpp"

#include "geometry/mercator.hpp"

#include <algorithm>

extern "C"
{
JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvPlaces_nativeShow(JNIEnv * env, jclass, jdoubleArray latLons,
                                                                 jobjectArray icons, jobjectArray names)
{
  auto const coords = hvv::GetNumbers(env, latLons);
  auto const count =
      std::min({static_cast<jsize>(coords.size() / 2), env->GetArrayLength(icons), env->GetArrayLength(names)});

  auto es = frm()->GetBookmarkManager().GetEditSession();
  es.ClearGroup(UserMark::Type::MY_PLACE);
  for (jsize i = 0; i < count; ++i)
  {
    auto * mark = es.CreateUserMark<MyPlaceMark>(mercator::FromLatLon(coords[2 * i], coords[2 * i + 1]));
    // .github/hvv/make_place_symbols.py draws them.
    mark->SetSymbol("place-" + hvv::GetString(env, icons, i));
    mark->SetName(hvv::GetString(env, names, i));
  }
}
}  // extern "C"
