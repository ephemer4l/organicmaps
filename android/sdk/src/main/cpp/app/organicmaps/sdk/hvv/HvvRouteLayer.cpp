#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "map/bookmark_helpers.hpp"
#include "map/routing_mark.hpp"

#include "drape_frontend/color_constants.hpp"
#include "drape_frontend/route_renderer.hpp"
#include "drape_frontend/route_shape.hpp"
#include "drape_frontend/visual_params.hpp"

#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_algo.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"

#include <algorithm>
#include <cstdio>
#include <memory>
#include <optional>
#include <string>
#include <vector>

namespace
{
// The proportions of the app's own public transport routes, see map/transit/transit_display.cpp.
float constexpr kStopMarkerScale = 2.2f;
float constexpr kTransferMarkerScale = 4.0f;
int constexpr kMinStopTitleZoom = 13;
// The app's own public transport routes stop growing at about this width, so that they don't cover the streets.
float constexpr kMaxRouteWidthDp = 9.0f;
// Stops of the same name closer together than this get one title.
double constexpr kSameStopMeters = 300.0;
double constexpr kPointEps = 1e-9;

// Only used on the UI thread, like the bookmark manager.
std::optional<dp::DrapeID> g_subrouteId;
std::vector<kml::MarkId> g_markIds;

struct Leg
{
  std::vector<m2::PointD> m_points;
  // The line colour as "#RRGGBB", empty for a walk.
  std::string m_color;
  std::string m_fromName;
  std::string m_toName;
};

struct StopTitle
{
  m2::PointD m_point;
  std::string m_name;
  std::string m_color;
};

std::string GetString(JNIEnv * env, jobjectArray array, jsize index)
{
  auto const str = static_cast<jstring>(env->GetObjectArrayElement(array, index));
  if (str == nullptr)
    return {};
  std::string result = jni::ToNativeString(env, str);
  env->DeleteLocalRef(str);
  return result;
}

std::vector<Leg> ReadLegs(JNIEnv * env, jdoubleArray latLons, jintArray legSizes, jobjectArray legColors,
                          jobjectArray legFromNames, jobjectArray legToNames)
{
  jsize const legCount = env->GetArrayLength(legSizes);
  if (env->GetArrayLength(legColors) != legCount || env->GetArrayLength(legFromNames) != legCount ||
      env->GetArrayLength(legToNames) != legCount)
    return {};

  std::vector<jint> sizes(legCount);
  env->GetIntArrayRegion(legSizes, 0, legCount, sizes.data());
  std::vector<jdouble> coords(env->GetArrayLength(latLons));
  env->GetDoubleArrayRegion(latLons, 0, static_cast<jsize>(coords.size()), coords.data());

  std::vector<Leg> legs(legCount);
  size_t offset = 0;
  for (jsize i = 0; i < legCount; ++i)
  {
    if (sizes[i] < 0 || offset + 2 * static_cast<size_t>(sizes[i]) > coords.size())
      return {};
    auto & leg = legs[i];
    for (jint j = 0; j < sizes[i]; ++j, offset += 2)
      leg.m_points.push_back(mercator::FromLatLon(coords[offset], coords[offset + 1]));
    leg.m_color = GetString(env, legColors, i);
    leg.m_fromName = GetString(env, legFromNames, i);
    leg.m_toName = GetString(env, legToNames, i);
  }
  return legs;
}

df::SubrouteMarker MakeStopMarker(m2::PolylineD const & polyline, size_t index, std::string const & color)
{
  df::SubrouteMarker marker;
  marker.m_position = polyline.GetPoint(index);
  marker.m_distance = polyline.GetLength(index);
  marker.m_colors.push_back(color);
  marker.m_innerColor = color;
  marker.m_scale = kStopMarkerScale;
  return marker;
}

// Turns the marker where one ride ends into the marker of a change to the next one, half in either colour.
void MakeTransferMarker(df::SubrouteMarker & marker, std::string const & color, m2::PointD const & inDir,
                        m2::PointD const & outDir)
{
  marker.m_colors.push_back(color);
  marker.m_innerColor = df::kTransitStopInnerMarkerColor;
  marker.m_scale = kTransferMarkerScale;
  // Split the circle as the app does for its own routes.
  marker.m_up = (outDir - inDir).Normalize();
  if (marker.m_up.IsAlmostZero())
    marker.m_up = m2::PointD(-inDir.y, inDir.x);
  if (m2::CrossProduct(marker.m_up, -inDir) < 0)
    marker.m_up = -marker.m_up;
}

void AddTitle(std::vector<StopTitle> & titles, m2::PointD const & point, std::string const & name,
              std::string const & color)
{
  if (name.empty())
    return;
  for (auto const & title : titles)
    if (title.m_name == name && mercator::DistanceOnEarth(title.m_point, point) < kSameStopMeters)
      return;
  titles.push_back({point, name, color});
}

std::vector<m2::PointF> GetStopMarkerSizes(float maxRouteWidth)
{
  auto const vs = static_cast<float>(df::VisualParams::Instance().GetVisualScale());
  std::vector<m2::PointF> sizes;
  sizes.reserve(df::kRouteHalfWidthInPixelTransit.size());
  for (auto const halfWidth : df::kRouteHalfWidthInPixelTransit)
  {
    float const d = 2.0f * std::min(halfWidth * vs, maxRouteWidth * 0.5f) * kStopMarkerScale;
    sizes.emplace_back(d, d);
  }
  return sizes;
}

// Stop names in the line colour, placed under the stop markers like the app's own stop titles.
void AddStopTitles(::Framework & framework, std::vector<StopTitle> const & titles, float maxRouteWidth)
{
  if (titles.empty())
    return;

  // An invisible circle of the stop marker's size keeps the title clear of the marker.
  auto const sizes = GetStopMarkerSizes(maxRouteWidth);
  df::UserPointMark::ColoredSymbolZoomInfo symbol;
  int zoomLevel = 1;
  for (auto const & size : sizes)
  {
    df::ColoredSymbolViewParams params;
    params.m_radiusInPixels = std::max(size.x, size.y) * 0.5f;
    params.m_color = dp::Color::Transparent();
    if (symbol.m_zoomInfo.empty() || symbol.m_zoomInfo.rbegin()->second.m_radiusInPixels != params.m_radiusInPixels)
      symbol.m_zoomInfo.emplace(zoomLevel, params);
    ++zoomLevel;
  }

  auto & bm = framework.GetBookmarkManager();
  auto es = bm.GetEditSession();
  for (auto const & title : titles)
  {
    auto const index = static_cast<uint32_t>(bm.GetUserMarkIds(UserMark::Type::TRANSIT).size());
    auto * mark = es.CreateUserMark<TransitMark>(title.m_point);
    mark->SetIndex(index);

    dp::TitleDecl titleDecl;
    TransitMark::GetDefaultTransitTitle(titleDecl);
    titleDecl.m_primaryText = title.m_name;
    titleDecl.m_primaryTextFont.m_color = df::GetColorConstant(df::GetTransitTextColorName(title.m_color));
    titleDecl.m_anchor = dp::Anchor::Top;
    titleDecl.m_primaryOptional = true;
    mark->AddTitle(titleDecl);

    mark->SetSymbolSizes(sizes);
    mark->SetColoredSymbols(symbol);
    mark->SetPriority(UserMark::Priority::TransitStop);
    mark->SetMinTitleZoom(kMinStopTitleZoom);
    g_markIds.push_back(mark->GetId());
  }
}

void Clear(::Framework & framework)
{
  if (g_subrouteId)
  {
    if (auto engine = framework.GetDrapeEngine())
      engine->RemoveSubroute(*g_subrouteId, false /* deactivateFollowing */);
    g_subrouteId.reset();
  }
  if (!g_markIds.empty())
  {
    // Closing the app's own route removes all transit marks, so some of ours may be gone already.
    framework.GetBookmarkManager().GetEditSession().DeleteUserMarks<TransitMark>(
        UserMark::Type::TRANSIT, [](TransitMark const * mark)
    { return std::find(g_markIds.cbegin(), g_markIds.cend(), mark->GetId()) != g_markIds.cend(); });
    g_markIds.clear();
  }
}

bool Show(::Framework & framework, std::vector<Leg> const & legs)
{
  auto engine = framework.GetDrapeEngine();
  if (!engine)
    return false;

  float const maxRouteWidth = kMaxRouteWidthDp * static_cast<float>(df::VisualParams::Instance().GetVisualScale());
  auto subroute = std::make_shared<df::Subroute>();
  subroute->m_routeType = df::RouteType::Transit;
  subroute->m_styleType = df::SubrouteStyleType::Multiple;
  subroute->m_maxPixelWidth = maxRouteWidth;
  auto & polyline = subroute->m_polyline;

  std::vector<StopTitle> titles;
  bool lastWasRide = false;
  m2::PointD lastDir = m2::PointD::Zero();
  for (auto const & leg : legs)
  {
    if (leg.m_points.empty())
      continue;
    if (polyline.GetSize() == 0)
      polyline.Add(leg.m_points.front());
    // A leg that doesn't start where the previous one ended is joined to it in its own style.
    size_t const start = polyline.GetSize() - 1;
    for (auto const & point : leg.m_points)
      if (!point.EqualDxDy(polyline.Back(), kPointEps))
        polyline.Add(point);
    size_t const end = polyline.GetSize() - 1;
    if (end == start)
      continue;

    bool const isRide = !leg.m_color.empty();
    auto style = isRide ? df::SubrouteStyle(df::GetTransitColorName(leg.m_color))
                        : df::SubrouteStyle(df::kRoutePedestrian, df::RoutePattern(4.0, 2.0));
    style.m_startIndex = start;
    style.m_endIndex = end;
    subroute->AddStyle(style);

    if (!isRide)
    {
      lastWasRide = false;
      continue;
    }

    auto const color = df::GetTransitColorName(leg.m_color);
    auto const startDir = (polyline.GetPoint(start + 1) - polyline.GetPoint(start)).Normalize();
    auto & markers = subroute->m_markers;
    if (lastWasRide && !markers.empty() && markers.back().m_position == polyline.GetPoint(start))
      MakeTransferMarker(markers.back(), color, lastDir, startDir);
    else
      markers.push_back(MakeStopMarker(polyline, start, color));
    markers.push_back(MakeStopMarker(polyline, end, color));

    AddTitle(titles, polyline.GetPoint(start), leg.m_fromName, leg.m_color);
    AddTitle(titles, polyline.GetPoint(end), leg.m_toName, leg.m_color);
    lastWasRide = true;
    lastDir = (polyline.GetPoint(end) - polyline.GetPoint(end - 1)).Normalize();
  }

  if (polyline.GetSize() < 2)
    return false;
  // None of it is drawn as a connector to the road network.
  subroute->m_headFakeDistance = -1.0;
  subroute->m_tailFakeDistance = polyline.GetLength() + 1.0;

  auto rect = polyline.GetLimitRect();
  Clear(framework);
  g_subrouteId = engine->AddSubroute(std::move(subroute));
  AddStopTitles(framework, titles, maxRouteWidth);

  ExpandRectForPreview(rect);
  framework.StopLocationFollow();
  framework.ShowRect(rect, true /* animation */, true /* useVisibleViewport */);
  return true;
}

std::string FormatCoordinate(double value)
{
  char buffer[32];
  std::snprintf(buffer, sizeof(buffer), "%.7f", value);
  return buffer;
}

// The name, ref, latitude and longitude of every station entrance around a point, one entrance after another.
std::vector<std::string> GetStationEntrances(::Framework & framework, ms::LatLon const & center, double radiusMeters)
{
  auto const rect = mercator::RectByCenterXYAndSizeInMeters(mercator::FromLatLon(center), radiusMeters);
  auto const & isEntrance = ftypes::IsSubwayEntranceChecker::Instance();
  std::vector<std::string> fields;
  framework.GetDataSource().ForEachInRect([&](FeatureType & ft)
  {
    if (!isEntrance(ft))
      return;
    auto const latLon = mercator::ToLatLon(feature::GetCenter(ft));
    fields.emplace_back(ft.GetReadableName());
    fields.push_back(ft.GetRef());
    fields.push_back(FormatCoordinate(latLon.m_lat));
    fields.push_back(FormatCoordinate(latLon.m_lon));
  }, rect, scales::GetUpperScale());
  return fields;
}
}  // namespace

extern "C"
{
JNIEXPORT jboolean Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeShow(JNIEnv * env, jclass, jdoubleArray latLons,
                                                                        jintArray legSizes, jobjectArray legColors,
                                                                        jobjectArray legFromNames,
                                                                        jobjectArray legToNames)
{
  auto const legs = ReadLegs(env, latLons, legSizes, legColors, legFromNames, legToNames);
  return Show(*frm(), legs) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeClear(JNIEnv *, jclass)
{
  Clear(*frm());
}

JNIEXPORT jobjectArray Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeGetStationEntrances(JNIEnv * env, jclass,
                                                                                            jdouble lat, jdouble lon,
                                                                                            jdouble radiusMeters)
{
  return jni::ToJavaStringArray(env, GetStationEntrances(*frm(), ms::LatLon(lat, lon), radiusMeters));
}
}  // extern "C"
