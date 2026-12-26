#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"
#include "app/organicmaps/sdk/hvv/HvvJni.hpp"
#include "app/organicmaps/sdk/hvv/HvvPlatformFinder.hpp"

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

#include "geometry/angles.hpp"
#include "geometry/any_rect2d.hpp"
#include "geometry/mercator.hpp"

#include <algorithm>
#include <array>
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
// The places where the user stops on the way.
char constexpr kStopOnTheWayColor[] = "#1E88E5";
// Stands in place of a color where the user rides their own bicycle.
char constexpr kBicycle[] = "bicycle";
// The app's own public transport routes stop growing at about this width, so that they don't cover the streets.
float constexpr kMaxRouteWidthDp = 9.0f;
// Stops of the same name closer together than this get one title.
double constexpr kSameStopMeters = 300.0;
double constexpr kPointEps = 1e-9;
// The badge that shows where a vehicle is.
float constexpr kVehicleTextSizeDp = 12.0f;
float constexpr kVehicleMarginDp = 4.0f;
float constexpr kVehicleCornerDp = 5.0f;
float constexpr kVehicleOutlineDp = 1.5f;
// Above the names of the stops and everything else that the app's own marks compete with for room.
uint16_t constexpr kVehiclePriority = 1000;
int constexpr kColorsPerVehicle = 3;
// The map doesn't zoom in further than to this many meters.
double constexpr kMinFrameMeters = 300.0;

struct Leg
{
  std::vector<m2::PointD> m_points;
  // The line color as "#RRGGBB", kBicycle, or empty for a walk.
  std::string m_color;
  std::string m_fromName;
  // Where a ride ends, or the place that a walk leads to if that is a stop on the way.
  std::string m_toName;
};

// One connection on the map. The followed one and one that is only looked at have a drawing each, so that both can
// be on the map at once.
struct Drawing
{
  // Kept to draw the connection again after the app's own routing has removed it.
  std::vector<Leg> m_legs;
  std::optional<dp::DrapeID> m_subrouteId;
  std::vector<kml::MarkId> m_markIds;
};

size_t constexpr kDrawingCount = 2;
// Only used on the UI thread like the bookmark manager.
std::array<Drawing, kDrawingCount> g_drawings;

// The name of a vehicle's line on a patch of its color. The type of the mark is one that the app has no use for on
// the phone, so that its own routing doesn't remove the badge when it clears the transit marks.
class VehicleMark : public UserMark
{
public:
  explicit VehicleMark(m2::PointD const & point) : UserMark(point, UserMark::Type::COLORED) {}

  void Set(m2::PointD const & point, std::string const & line, dp::Color const & patch, dp::Color const & outline,
           dp::Color const & text)
  {
    SetDirty();
    m_ptOrg = point;

    m_title.m_anchor = dp::Center;
    m_title.m_primaryText = line;
    m_title.m_primaryTextFont.m_size = kVehicleTextSizeDp;
    m_title.m_primaryTextFont.m_color = text;

    auto const vs = static_cast<float>(df::VisualParams::Instance().GetVisualScale());
    df::ColoredSymbolViewParams params;
    params.m_anchor = dp::Center;
    params.m_shape = df::ColoredSymbolViewParams::Shape::RoundedRectangle;
    params.m_radiusInPixels = kVehicleCornerDp * vs;
    // The size of the text is added to this.
    float const margins = 2.0f * (kVehicleOutlineDp + kVehicleMarginDp) * vs;
    params.m_sizeInPixels = m2::PointF(margins, margins);
    params.m_color = patch;
    params.m_outlineColor = outline;
    params.m_outlineWidth = kVehicleOutlineDp * vs;
    m_patch.m_zoomInfo[1] = params;
    m_patch.m_addTextSize = true;
  }

  df::DepthLayer GetDepthLayer() const override { return df::DepthLayer::RoutingMarkLayer; }
  dp::Anchor GetAnchor() const override { return dp::Center; }
  bool SymbolIsPOI() const override { return true; }
  bool HasTitlePriority() const override { return true; }
  uint16_t GetPriority() const override { return kVehiclePriority; }
  df::SpecialDisplacement GetDisplacement() const override { return df::SpecialDisplacement::SpecialModeUserMark; }
  drape_ptr<SymbolNameZoomInfo> GetSymbolNames() const override { return nullptr; }

  drape_ptr<TitlesInfo> GetTitleDecl() const override
  {
    if (m_title.m_primaryText.empty())
      return nullptr;
    auto titles = make_unique_dp<TitlesInfo>();
    titles->push_back(m_title);
    return titles;
  }

  drape_ptr<ColoredSymbolZoomInfo> GetColoredSymbols() const override
  {
    // The size of the patch comes from the text.
    if (m_title.m_primaryText.empty())
      return nullptr;
    return make_unique_dp<ColoredSymbolZoomInfo>(m_patch);
  }

private:
  dp::TitleDecl m_title;
  ColoredSymbolZoomInfo m_patch;
};

// The badges on the map. Only used on the UI thread like the drawings.
std::vector<kml::MarkId> g_vehicleIds;
// The map's size and the part of it that nothing covers, in pixels. The part is empty until somebody tells it.
m2::PointD g_mapSize;
m2::RectD g_freeArea;

struct StopTitle
{
  m2::PointD m_point;
  std::string m_name;
  std::string m_color;
};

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
    leg.m_color = hvv::GetString(env, legColors, i);
    leg.m_fromName = hvv::GetString(env, legFromNames, i);
    leg.m_toName = hvv::GetString(env, legToNames, i);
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

// Turns the marker where one ride ends into the marker of a change to the next one, half in either color.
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

// Stop names in the line color go under the stop markers like the app's own stop titles. The marks tell when the
// app's own routing has removed the drawing, so a connection on foot gets an empty mark instead.
void AddStopTitles(::Framework & framework, Drawing & drawing, std::vector<StopTitle> const & titles,
                   m2::PointD const & start, float maxRouteWidth)
{
  if (titles.empty())
  {
    auto * mark = framework.GetBookmarkManager().GetEditSession().CreateUserMark<TransitMark>(start);
    drawing.m_markIds.push_back(mark->GetId());
    return;
  }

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
    drawing.m_markIds.push_back(mark->GetId());
  }
}

// Takes a drawing off the map but keeps its legs.
void Remove(::Framework & framework, Drawing & drawing)
{
  if (drawing.m_subrouteId)
  {
    if (auto engine = framework.GetDrapeEngine())
      engine->RemoveSubroute(*drawing.m_subrouteId, false /* deactivateFollowing */);
    drawing.m_subrouteId.reset();
  }
  if (!drawing.m_markIds.empty())
  {
    // Closing the app's own route removes all transit marks, so some of ours may be gone already.
    auto const & ids = drawing.m_markIds;
    framework.GetBookmarkManager().GetEditSession().DeleteUserMarks<TransitMark>(
        UserMark::Type::TRANSIT, [&ids](TransitMark const * mark)
    { return std::find(ids.cbegin(), ids.cend(), mark->GetId()) != ids.cend(); });
    drawing.m_markIds.clear();
  }
}

// The app's own routing removes every route on the map and every transit mark when it closes or replaces its route.
// A drawing that lost any of its marks has been removed that way.
bool IsRemoved(::Framework & framework, Drawing const & drawing)
{
  if (!drawing.m_subrouteId)
    return true;
  auto const & bm = framework.GetBookmarkManager();
  return std::any_of(drawing.m_markIds.cbegin(), drawing.m_markIds.cend(),
                     [&bm](kml::MarkId id) { return bm.GetUserMark(id) == nullptr; });
}

// Moves the map so that the part that nothing covers shows some points with a bit of room around them, and stops
// following the position.
bool Frame(::Framework & framework, std::vector<m2::PointD> const & points)
{
  if (points.empty())
    return false;

  // The bounds of the points along the edges of the screen. The user may have turned the map.
  ang::AngleD const angle(ang::AngleTo(framework.PtoG({0.0, 0.0}), framework.PtoG({1.0, 0.0})));
  m2::AnyRectD const axes(points.front(), angle, m2::RectD(0.0, 0.0, 0.0, 0.0));
  m2::RectD bounds;
  for (auto const & point : points)
    bounds.Add(axes.ConvertTo(point));
  auto const center = bounds.Center();
  auto const least = mercator::RectByCenterXYAndSizeInMeters(points.front(), kMinFrameMeters);
  m2::PointD const corner(least.SizeX() / 2, least.SizeY() / 2);
  bounds.Add(center - corner);
  bounds.Add(center + corner);
  ExpandRectForPreview(bounds);

  bool const isAreaKnown = !g_freeArea.IsEmptyInterior();
  if (isAreaKnown)
  {
    // The whole map around it, so that the points are in the middle of that part. On the screen, y grows downward.
    auto const scale = std::max(bounds.SizeX() / g_freeArea.SizeX(), bounds.SizeY() / g_freeArea.SizeY());
    auto const middle = g_freeArea.Center();
    bounds = m2::RectD(center.x - scale * middle.x, center.y - scale * (g_mapSize.y - middle.y),
                       center.x + scale * (g_mapSize.x - middle.x), center.y + scale * middle.y);
  }
  framework.StopLocationFollow();
  framework.ShowRect(m2::AnyRectD(points.front(), angle, bounds), true /* animation */,
                     !isAreaKnown /* useVisibleViewport */);
  return true;
}

// The same for the whole of a drawing's legs.
bool Frame(::Framework & framework, Drawing const & drawing)
{
  std::vector<m2::PointD> points;
  for (auto const & leg : drawing.m_legs)
    points.insert(points.end(), leg.m_points.begin(), leg.m_points.end());
  return Frame(framework, points);
}

dp::Color ToColor(jint argb)
{
  auto const color = static_cast<uint32_t>(argb);
  return {static_cast<uint8_t>(color >> 16), static_cast<uint8_t>(color >> 8), static_cast<uint8_t>(color),
          static_cast<uint8_t>(color >> 24)};
}

// The points of an array of latitude and longitude pairs.
std::vector<m2::PointD> ReadPoints(JNIEnv * env, jdoubleArray latLons)
{
  std::vector<jdouble> coords(env->GetArrayLength(latLons));
  env->GetDoubleArrayRegion(latLons, 0, static_cast<jsize>(coords.size()), coords.data());
  std::vector<m2::PointD> points;
  for (size_t i = 0; i + 1 < coords.size(); i += 2)
    points.push_back(mercator::FromLatLon(coords[i], coords[i + 1]));
  return points;
}

// A way on which no vehicle takes the user looks as it does in the app's own routes.
df::SubrouteStyle GetOwnWayStyle(Leg const & leg)
{
  if (leg.m_color == kBicycle)
    return df::SubrouteStyle(df::kRouteBicycle, df::RoutePattern(8.0, 2.0));
  return df::SubrouteStyle(df::kRoutePedestrian, df::RoutePattern(4.0, 2.0));
}

bool Draw(::Framework & framework, Drawing & drawing, bool frame)
{
  auto const & legs = drawing.m_legs;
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

    bool const isRide = !leg.m_color.empty() && leg.m_color != kBicycle;
    auto style = isRide ? df::SubrouteStyle(df::GetTransitColorName(leg.m_color)) : GetOwnWayStyle(leg);
    style.m_startIndex = start;
    style.m_endIndex = end;
    subroute->AddStyle(style);

    auto & markers = subroute->m_markers;
    if (!isRide)
    {
      lastWasRide = false;
      if (!leg.m_toName.empty())
      {
        markers.push_back(MakeStopMarker(polyline, end, df::GetTransitColorName(kStopOnTheWayColor)));
        AddTitle(titles, polyline.GetPoint(end), leg.m_toName, kStopOnTheWayColor);
      }
      continue;
    }

    auto const color = df::GetTransitColorName(leg.m_color);
    auto const startDir = (polyline.GetPoint(start + 1) - polyline.GetPoint(start)).Normalize();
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

  auto const start = polyline.Front();
  Remove(framework, drawing);
  drawing.m_subrouteId = engine->AddSubroute(std::move(subroute));
  AddStopTitles(framework, drawing, titles, start, maxRouteWidth);

  if (frame)
    Frame(framework, drawing);
  return true;
}

Drawing * GetDrawing(jint slot)
{
  if (slot < 0 || static_cast<size_t>(slot) >= kDrawingCount)
    return nullptr;
  return &g_drawings[slot];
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
JNIEXPORT jboolean Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeShow(JNIEnv * env, jclass, jint slot,
                                                                        jdoubleArray latLons, jintArray legSizes,
                                                                        jobjectArray legColors,
                                                                        jobjectArray legFromNames,
                                                                        jobjectArray legToNames, jboolean frame)
{
  auto * drawing = GetDrawing(slot);
  if (drawing == nullptr)
    return JNI_FALSE;
  auto & framework = *frm();
  drawing->m_legs = ReadLegs(env, latLons, legSizes, legColors, legFromNames, legToNames);
  if (Draw(framework, *drawing, frame))
    return JNI_TRUE;
  Remove(framework, *drawing);
  drawing->m_legs.clear();
  return JNI_FALSE;
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeClear(JNIEnv *, jclass, jint slot)
{
  auto * drawing = GetDrawing(slot);
  if (drawing == nullptr)
    return;
  Remove(*frm(), *drawing);
  drawing->m_legs.clear();
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeRestore(JNIEnv *, jclass)
{
  auto & framework = *frm();
  bool restored = false;
  for (auto & drawing : g_drawings)
    if (!drawing.m_legs.empty() && IsRemoved(framework, drawing))
      restored |= Draw(framework, drawing, false /* frame */);
  return restored ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeShowOnMap(JNIEnv *, jclass, jint slot)
{
  auto const * drawing = GetDrawing(slot);
  if (drawing == nullptr || drawing->m_legs.empty())
    return JNI_FALSE;
  return Frame(*frm(), *drawing) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeShowVehicles(JNIEnv * env, jclass, jdoubleArray latLons,
                                                                             jobjectArray lines, jintArray colors)
{
  auto & framework = *frm();
  auto const points = ReadPoints(env, latLons);
  auto const count = points.size();
  std::vector<jint> argb(env->GetArrayLength(colors));
  env->GetIntArrayRegion(colors, 0, static_cast<jsize>(argb.size()), argb.data());
  // The badges are as big as the screen's scale says, which is only known with the map there.
  if (!framework.GetDrapeEngine() || static_cast<size_t>(env->GetArrayLength(lines)) != count ||
      argb.size() != kColorsPerVehicle * count || (count == 0 && g_vehicleIds.empty()))
    return;

  auto es = framework.GetBookmarkManager().GetEditSession();
  while (g_vehicleIds.size() > count)
  {
    es.DeleteUserMark(g_vehicleIds.back());
    g_vehicleIds.pop_back();
  }
  for (size_t i = 0; i < count; ++i)
  {
    if (i == g_vehicleIds.size())
      g_vehicleIds.push_back(es.CreateUserMark<VehicleMark>(points[i])->GetId());
    auto const * vehicleColors = &argb[kColorsPerVehicle * i];
    es.GetMarkForEdit<VehicleMark>(g_vehicleIds[i])
        ->Set(points[i], hvv::GetString(env, lines, static_cast<jsize>(i)), ToColor(vehicleColors[0]),
              ToColor(vehicleColors[1]), ToColor(vehicleColors[2]));
  }
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeFrame(JNIEnv * env, jclass, jdoubleArray latLons)
{
  Frame(*frm(), ReadPoints(env, latLons));
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeSetFreeArea(JNIEnv *, jclass, jint width, jint height,
                                                                            jint left, jint top, jint right,
                                                                            jint bottom)
{
  g_mapSize = m2::PointD(width, height);
  g_freeArea = m2::RectD(left, top, right, bottom);
}

JNIEXPORT void Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeDropAppRoute(JNIEnv *, jclass)
{
  // Keeps the route's start and finish, so that the plan stays as it is.
  frm()->GetRoutingManager().CloseRouting(false /* removeRoutePoints */);
}

JNIEXPORT jobjectArray Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeGetStationEntrances(JNIEnv * env, jclass,
                                                                                            jdouble lat, jdouble lon,
                                                                                            jdouble radiusMeters)
{
  // A search in the background can come before the maps are there.
  if (!g_framework)
    return jni::ToJavaStringArray(env, std::vector<std::string>());
  return jni::ToJavaStringArray(env, GetStationEntrances(*frm(), ms::LatLon(lat, lon), radiusMeters));
}

JNIEXPORT jdoubleArray Java_app_organicmaps_sdk_hvv_HvvRouteLayer_nativeGetPlatforms(JNIEnv * env, jclass, jdouble lat,
                                                                                     jdouble lon, jdouble radiusMeters)
{
  std::vector<jdouble> numbers;
  if (!g_framework)
    return hvv::ToArray(env, numbers);
  for (auto const & platform : hvv::FindPlatforms(frm()->GetDataSource(), ms::LatLon(lat, lon), radiusMeters))
  {
    numbers.push_back(static_cast<jdouble>(platform.size()));
    for (auto const & point : platform)
    {
      numbers.push_back(point.m_lat);
      numbers.push_back(point.m_lon);
    }
  }
  return hvv::ToArray(env, numbers);
}
}  // extern "C"
