#include "app/organicmaps/sdk/hvv/HvvRoadFinder.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <algorithm>
#include <cmath>
#include <map>
#include <optional>
#include <set>
#include <string>
#include <utility>

namespace hvv
{
namespace
{
// The line is looked at in pieces of about this size. A bigger rect would hold much that is far from the line.
double constexpr kPieceMeters = 400.0;

std::map<uint32_t, int> MakeRanks()
{
  static std::pair<char const *, int> constexpr kRanks[] = {
      {"busway", 0},        {"motorway", 0},     {"motorway_link", 0}, {"trunk", 0},          {"trunk_link", 0},
      {"primary", 0},       {"primary_link", 0}, {"secondary", 0},     {"secondary_link", 0}, {"tertiary", 0},
      {"tertiary_link", 0}, {"unclassified", 1}, {"residential", 1},   {"road", 1},           {"living_street", 2},
      {"service", 2},       {"pedestrian", 2},   {"track", 4}};
  std::map<uint32_t, int> ranks;
  for (auto const & [name, rank] : kRanks)
    ranks.emplace(classif().GetTypeByPath({"highway", name}), rank);
  return ranks;
}

std::optional<int> GetRank(feature::TypesHolder const & types)
{
  static std::map<uint32_t, int> const kRanks = MakeRanks();
  for (auto const type : types)
  {
    // The third level only tells bridges, tunnels and the like apart.
    auto const it = kRanks.find(ftype::Trunc(type, 2));
    if (it != kRanks.end())
      return it->second;
  }
  return std::nullopt;
}

// The rects around the pieces of a line, which hold everything within the radius of it.
std::vector<m2::RectD> GetRects(std::vector<ms::LatLon> const & line, double radiusMeters)
{
  std::vector<m2::RectD> rects;
  double length = kPieceMeters;
  for (size_t i = 0; i < line.size(); ++i)
  {
    auto const point = mercator::FromLatLon(line[i]);
    auto const before = i == 0 ? point : mercator::FromLatLon(line[i - 1]);
    auto const meters = mercator::DistanceOnEarth(before, point);
    // A long straight part is cut into pieces too.
    auto const parts = std::max(1, static_cast<int>(std::ceil(meters / kPieceMeters)));
    for (int part = 0; part < parts; ++part)
    {
      auto const from = before + (point - before) * (static_cast<double>(part) / parts);
      auto const to = before + (point - before) * (static_cast<double>(part + 1) / parts);
      if (length >= kPieceMeters)
      {
        rects.push_back(mercator::RectByCenterXYAndSizeInMeters(from, radiusMeters));
        length = 0.0;
      }
      rects.back().Add(mercator::RectByCenterXYAndSizeInMeters(to, radiusMeters));
      length += meters / parts;
    }
  }
  return rects;
}
}  // namespace

std::vector<Road> FindRoads(DataSource const & dataSource, std::vector<ms::LatLon> const & line, double radiusMeters)
{
  std::vector<Road> roads;
  std::set<FeatureID> found;
  auto const & isOneWay = ftypes::IsOneWayChecker::Instance();
  auto const & isRoundabout = ftypes::IsRoundAboutChecker::Instance();
  for (auto const & rect : GetRects(line, radiusMeters))
  {
    dataSource.ForEachInRect([&](FeatureType & ft)
    {
      if (ft.GetGeomType() != feature::GeomType::Line || found.contains(ft.GetID()))
        return;
      feature::TypesHolder const types(ft);
      auto const rank = GetRank(types);
      if (!rank || !rect.IsIntersect(ft.GetLimitRect(FeatureType::BEST_GEOMETRY)))
        return;
      found.insert(ft.GetID());
      Road road;
      road.m_isOneWay = isOneWay(types) || isRoundabout(types);
      road.m_rank = *rank;
      road.m_points.reserve(ft.GetPointsCount());
      for (size_t i = 0; i < ft.GetPointsCount(); ++i)
        road.m_points.push_back(mercator::ToLatLon(ft.GetPoint(i)));
      if (road.m_points.size() >= 2)
        roads.push_back(std::move(road));
    }, rect, scales::GetUpperScale());
  }
  return roads;
}
}  // namespace hvv
