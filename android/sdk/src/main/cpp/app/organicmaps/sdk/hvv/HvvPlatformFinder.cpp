#include "app/organicmaps/sdk/hvv/HvvPlatformFinder.hpp"

#include "indexer/feature.hpp"
#include "indexer/feature_decl.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"

#include <set>
#include <utility>

namespace hvv
{
std::vector<Platform> FindPlatforms(DataSource const & dataSource, ms::LatLon const & center, double radiusMeters)
{
  auto const & isPlatform = ftypes::IsPlatformChecker::Instance();
  auto const scale = scales::GetUpperScale();

  std::vector<Platform> platforms;
  std::set<FeatureID> found;
  dataSource.ForEachInRect([&](FeatureType & ft)
  {
    if (!isPlatform(ft) || ft.GetGeomType() == feature::GeomType::Point || !found.insert(ft.GetID()).second)
      return;
    Platform platform;
    auto const add = [&platform](m2::PointD const & point) { platform.push_back(mercator::ToLatLon(point)); };
    if (ft.GetGeomType() == feature::GeomType::Line)
      ft.ForEachPoint(add, scale);
    else
      ft.ForEachTriangle([&add](m2::PointD const & a, m2::PointD const & b, m2::PointD const & c)
      {
        add(a);
        add(b);
        add(c);
      }, scale);
    platforms.push_back(std::move(platform));
  }, mercator::RectByCenterXYAndSizeInMeters(mercator::FromLatLon(center), radiusMeters), scale);
  return platforms;
}
}  // namespace hvv
