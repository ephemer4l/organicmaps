#include "app/organicmaps/sdk/hvv/HvvWalkMapReader.hpp"

#include "routing/index_graph_loader.hpp"
#include "routing/routing_options.hpp"
#include "routing/vehicle_mask.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_algo.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"

#include "base/exception.hpp"
#include "base/logging.hpp"

#include <algorithm>
#include <cstdint>
#include <initializer_list>
#include <optional>
#include <string_view>
#include <vector>

namespace hvv
{
namespace
{
double constexpr kImpassable = WalkMap::kImpassable;
// The model of the app's router tells how much people like a way by a speed. It is this one on a sidewalk.
double constexpr kSidewalkSpeed = 5.5;
double constexpr kMinSpeed = 0.5;
// Behind a private gate people have no business, except at the beginning and at the end of the walk.
double constexpr kPrivateGatePrice = 300.0;
// The points of a way can be further apart than this.
double constexpr kHeightStepMeters = 40.0;

class Types
{
public:
  static Types const & Instance()
  {
    static Types const instance;
    return instance;
  }

  // What crossing a road costs.
  struct Crossing
  {
    // At a junction or a crossing. It is about the time that people wait there.
    double m_junctionPrice = 0.0;
    // Anywhere else. It is about how far people go to a crossing instead.
    double m_price = 0.0;
  };

  Crossing GetCrossing(feature::TypesHolder const & types) const
  {
    for (auto const type : types)
    {
      auto const it = m_crossings.find(ftype::Trunc(type, 2));
      if (it != m_crossings.end())
        return it->second;
    }
    return {};
  }

  bool IsForWalking(feature::TypesHolder const & types) const { return Has(types, m_forWalking); }
  bool IsStairs(feature::TypesHolder const & types) const { return Has(types, m_stairs); }
  bool IsRoad(feature::TypesHolder const & types) const { return Has(types, m_highway); }
  bool IsFerry(feature::TypesHolder const & types) const { return Has(types, m_ferry); }
  bool IsFence(feature::TypesHolder const & types) const { return Has(types, m_fences); }
  bool IsImpassable(feature::TypesHolder const & types) const
  {
    return Has(types, m_impassable) && !Has(types, m_passable);
  }
  // The type that makes something a gate, or 0.
  uint32_t GetGate(feature::TypesHolder const & types) const
  {
    for (auto const type : types)
      if (Has(type, m_gates))
        return type;
    return 0;
  }
  bool IsHouse(feature::TypesHolder const & types) const { return Has(types, m_house); }
  bool IsWater(feature::TypesHolder const & types) const { return Has(types, m_water); }
  bool IsLawn(feature::TypesHolder const & types) const { return Has(types, m_lawns); }
  bool IsEntrance(feature::TypesHolder const & types) const { return Has(types, m_entrance) && !Has(types, m_exit); }
  bool IsMainEntrance(feature::TypesHolder const & types) const { return Has(types, m_mainEntrance); }

private:
  // Types from the least precise ones on.
  using List = std::vector<uint32_t>;

  Types()
  {
    auto const & c = classif();
    auto const add = [&c](List & list, std::initializer_list<std::initializer_list<char const *>> paths)
    {
      for (auto const & path : paths)
      {
        auto const type = c.GetTypeByPathSafe(std::vector<std::string_view>(path.begin(), path.end()));
        if (type != ftype::GetEmptyValue())
          list.push_back(type);
      }
    };
    for (auto const & [names, crossing] :
         std::initializer_list<std::pair<std::initializer_list<char const *>, Crossing>>{
             {{"motorway", "motorway_link"}, {kImpassable, kImpassable}},
             {{"trunk", "trunk_link"}, {25.0, 600.0}},
             {{"primary", "primary_link"}, {25.0, 300.0}},
             {{"secondary", "secondary_link"}, {25.0, 150.0}},
             {{"tertiary", "tertiary_link", "busway"}, {20.0, 60.0}},
             {{"unclassified", "residential", "road"}, {8.0, 10.0}}})
    {
      for (auto const * name : names)
        m_crossings.emplace(c.GetTypeByPath({"highway", name}), crossing);
    }
    add(m_highway, {{"highway"}});
    add(m_ferry, {{"route", "ferry"}});
    add(m_forWalking, {{"highway", "footway"}, {"highway", "pedestrian"}, {"highway", "path"}, {"highway", "steps"}});
    add(m_stairs, {{"highway", "steps"}});
    add(m_fences, {{"barrier", "fence"},
                   {"barrier", "wall"},
                   {"barrier", "hedge"},
                   {"barrier", "guard_rail"},
                   {"barrier", "jersey_barrier"}});
    add(m_impassable, {{"barrier", "city_wall"},
                       {"barrier", "retaining_wall"},
                       {"barrier", "ditch"},
                       {"natural", "cliff"},
                       {"railway", "rail"},
                       {"railway", "light_rail"},
                       {"railway", "subway"},
                       {"railway", "narrow_gauge"},
                       {"waterway", "river"},
                       {"waterway", "canal"},
                       {"waterway", "stream"},
                       {"waterway", "ditch"},
                       {"waterway", "drain"}});
    add(m_gates, {{"barrier", "gate"},
                  {"barrier", "kissing_gate"},
                  {"barrier", "wicket_gate"},
                  {"barrier", "swing_gate"},
                  {"barrier", "turnstile"},
                  {"barrier", "stile"},
                  {"barrier", "entrance"}});
    for (auto const * line : {"rail", "light_rail", "subway", "narrow_gauge"})
    {
      for (auto const * place : {"bridge", "tunnel"})
      {
        add(m_passable, {{"railway", line, place}});
        for (auto const * kind : {"main", "branch", "highspeed", "service", "spur", "tourism", "utility"})
          add(m_passable, {{"railway", line, kind, place}});
      }
    }
    for (auto const * line : {"river", "canal", "stream", "ditch", "drain"})
      add(m_passable, {{"waterway", line, "tunnel"}});
    add(m_house, {{"building"}});
    add(m_water, {{"natural", "water"}, {"leisure", "swimming_pool"}});
    add(m_lawns, {{"landuse", "grass"},
                  {"landuse", "forest"},
                  {"landuse", "meadow"},
                  {"landuse", "flowerbed"},
                  {"landuse", "village_green"},
                  {"leisure", "garden"},
                  {"leisure", "park"},
                  {"natural", "wood"},
                  {"natural", "scrub"},
                  {"natural", "shrubbery"},
                  {"natural", "grassland"}});
    add(m_entrance, {{"entrance"}});
    add(m_mainEntrance, {{"entrance", "main"}});
    add(m_exit, {{"entrance", "exit"}});
  }

  static bool Has(feature::TypesHolder const & types, List const & list)
  {
    return std::any_of(types.begin(), types.end(), [&list](uint32_t type) { return Has(type, list); });
  }

  static bool Has(uint32_t type, List const & list)
  {
    // A type stands for all of its kinds.
    for (uint8_t level = ftype::GetLevel(type); level > 0; --level)
    {
      ftype::TruncValue(type, level);
      if (std::find(list.begin(), list.end(), type) != list.end())
        return true;
    }
    return false;
  }

  std::map<uint32_t, Crossing> m_crossings;
  List m_highway;
  List m_ferry;
  List m_forWalking;
  List m_stairs;
  List m_fences;
  List m_gates;
  List m_impassable;
  // What is high above or deep below.
  List m_passable;
  List m_house;
  List m_water;
  List m_lawns;
  List m_entrance;
  List m_mainEntrance;
  List m_exit;
};

uint8_t GetKinds(feature::TypesHolder const & types)
{
  auto const & classifier = routing::RoutingOptionsClassifier::Instance(routing::VehicleType::Pedestrian);
  routing::RoutingOptions options;
  for (auto const type : types)
    if (auto const kind = classifier.Get(type))
      options.Add(*kind);
  return options.GetOptions();
}

// Tells the heights along a way. In between two of its points, the ground is taken to rise evenly.
void AddHeights(std::vector<m2::PointD> const & points, geometry::Altitudes const & altitudes,
                std::vector<Slopes::Height> & heights)
{
  for (size_t i = 0; i < points.size(); ++i)
  {
    double const height = altitudes[i];
    heights.push_back({points[i], height});
    if (i + 1 == points.size())
      break;
    auto const step = points[i + 1] - points[i];
    auto const count = static_cast<int>(step.Length() / kHeightStepMeters) + 1;
    for (int k = 1; k < count; ++k)
    {
      auto const part = static_cast<double>(k) / count;
      heights.push_back({points[i] + step * part, height + (altitudes[i + 1] - height) * part});
    }
  }
}

// All readers of a map's file share one cache, which only the thread with the handle may use. The heights are read long
// after that, so they come from a file of their own.
std::unique_ptr<feature::AltitudeLoaderBase> OpenHeights(MwmSet::MwmId const & id)
{
  try
  {
    return std::make_unique<feature::AltitudeLoaderBase>(MwmValue(id.GetInfo()->GetLocalFile()));
  }
  catch (RootException const & e)
  {
    // The map has just been deleted or replaced.
    LOG(LWARNING, (e.Msg()));
    return nullptr;
  }
}
}  // namespace

WalkPlane::WalkPlane(m2::PointD const & center) : m_center(center)
{
  double constexpr kUnits = 0.001;
  m_metersPerUnit = mercator::DistanceOnEarth(center, center + m2::PointD(kUnits, 0.0)) / kUnits;
}

WalkMapReader::WalkMapReader(DataSource const & dataSource, ParentGetter const & getParent)
  : m_dataSource(dataSource)
  , m_models(getParent)
{}

WalkMapReader::Region const & WalkMapReader::GetRegion(MwmSet::MwmId const & id)
{
  auto const it = m_regions.find(id);
  if (it != m_regions.end())
    return it->second;
  // Maps that were deleted or replaced in the meantime are no longer read.
  std::erase_if(m_regions, [](auto const & region) { return !region.first.IsAlive(); });
  Region region;
  region.m_model = m_models.GetVehicleModelForCountry(id.GetInfo()->GetCountryName());
  auto const handle = m_dataSource.GetMwmHandleById(id);
  if (handle.IsAlive())
  {
    routing::ReadRoadAccessFromMwm(*handle.GetValue(), routing::VehicleType::Pedestrian, region.m_access);
    region.m_heights = OpenHeights(id);
  }
  return m_regions.emplace(id, std::move(region)).first->second;
}

WalkMap WalkMapReader::Read(m2::RectD const & rect, WalkPlane const & plane)
{
  using Access = routing::RoadAccess::Type;
  auto const & isType = Types::Instance();
  m2::RectD const area(plane.ToMeters(rect.LeftBottom()), plane.ToMeters(rect.RightTop()));
  WalkMap map(area);
  std::vector<Slopes::Height> heights;
  auto const readLine = [&](FeatureType & ft)
  {
    ft.ParseGeometry(FeatureType::BEST_GEOMETRY);
    std::vector<m2::PointD> points;
    points.reserve(ft.GetPointsCount());
    for (size_t i = 0; i < ft.GetPointsCount(); ++i)
      points.push_back(plane.ToMeters(ft.GetPoint(i)));
    return points;
  };
  auto const readArea = [&](FeatureType & ft)
  {
    std::vector<m2::TriangleD> triangles;
    ft.ForEachTriangle([&](m2::PointD const & a, m2::PointD const & b, m2::PointD const & c)
    { triangles.emplace_back(plane.ToMeters(a), plane.ToMeters(b), plane.ToMeters(c)); }, FeatureType::BEST_GEOMETRY);
    return triangles;
  };

  m_dataSource.ForEachInRect([&](FeatureType & ft)
  {
    feature::TypesHolder const types(ft);
    switch (ft.GetGeomType())
    {
    case feature::GeomType::Point:
      if (isType.IsEntrance(types))
        map.AddEntrance(plane.ToMeters(ft.GetCenter()), isType.IsMainEntrance(types));
      else if (auto const gate = isType.GetGate(types))
        map.AddGate({plane.ToMeters(ft.GetCenter()), ft.GetID(), gate});
      break;

    case feature::GeomType::Area:
      if (isType.IsHouse(types))
        map.AddHouse(readArea(ft), plane.ToMeters(feature::GetCenter(ft)));
      else if (isType.IsWater(types))
        map.AddWater(readArea(ft));
      else if (isType.IsLawn(types))
        map.AddLawn(readArea(ft));
      break;

    case feature::GeomType::Line:
    {
      auto const crossing = isType.GetCrossing(types);
      if (!isType.IsRoad(types))
      {
        if (isType.IsImpassable(types))
          map.AddBarrier(readLine(ft), kImpassable);
        else if (isType.IsFence(types))
          map.AddFence(readLine(ft));
        // Piers and platforms are ways too, but ferries are public transport themselves.
        if (isType.IsFerry(types))
          break;
      }
      auto const & region = GetRegion(ft.GetID().m_mwmId);
      auto const id = ft.GetID().m_index;
      auto const access = region.m_access.GetAccessWithoutConditional(id).first;
      int const level = ft.GetLayer();
      if (!region.m_model->IsRoad(types) || access == Access::No)
      {
        if (crossing.m_price > 0.0 && level == 0)
          map.AddBarrier(readLine(ft), crossing.m_price);
        break;
      }
      WalkMap::Way way;
      auto const speed = region.m_model->GetSpeed(types, {routing::kInvalidSpeed, true /* inCity */}).m_weight;
      way.m_price = kSidewalkSpeed / std::max(speed, kMinSpeed);
      way.m_junctionPrice = crossing.m_junctionPrice;
      way.m_crossingPrice = crossing.m_price;
      way.m_level = level;
      way.m_isPrivate = access == Access::Private || access == Access::Destination;
      way.m_isForWalking = isType.IsForWalking(types);
      way.m_isStairs = isType.IsStairs(types);
      way.m_id = ft.GetID();
      way.m_hasName = ft.HasName();
      way.m_kinds = GetKinds(types);
      auto const points = readLine(ft);
      map.AddWay(points, way);
      if (level == 0 && region.m_heights)
        if (auto const known = region.m_heights->GetAltitudes(id, points.size()); known.m_available)
          AddHeights(points, known.m_altitudes, heights);
      for (uint32_t i = 0; i < points.size(); ++i)
      {
        auto const gate = region.m_access.GetAccessWithoutConditional(routing::RoadPoint(id, i)).first;
        if (gate == Access::No)
          map.AddObstacle(points[i], kImpassable);
        else if (gate == Access::Private)
          map.AddObstacle(points[i], kPrivateGatePrice);
      }
      break;
    }

    default: break;
    }
  }, rect, scales::GetUpperScale());
  map.SetSlopes(Slopes(area, heights));
  return map;
}
}  // namespace hvv
