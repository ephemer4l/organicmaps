#pragma once

#include "app/organicmaps/sdk/hvv/HvvWalkMap.hpp"

#include "routing/road_access.hpp"

#include "routing_common/pedestrian_model.hpp"

#include "indexer/altitude_loader.hpp"
#include "indexer/data_source.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <map>
#include <memory>

namespace hvv
{
// A plane in meters around a place. Mercator stretches it the same in every direction, so walks keep their shape.
class WalkPlane
{
public:
  explicit WalkPlane(m2::PointD const & center);

  m2::PointD ToMeters(m2::PointD const & mercator) const { return (mercator - m_center) * m_metersPerUnit; }
  m2::PointD ToMercator(m2::PointD const & meters) const { return m_center + meters / m_metersPerUnit; }

private:
  m2::PointD m_center;
  double m_metersPerUnit;
};

// Reads what matters to somebody on foot from the downloaded maps.
class WalkMapReader
{
public:
  using ParentGetter = routing::PedestrianModelFactory::CountryParentNameGetterFn;

  WalkMapReader(DataSource const & dataSource, ParentGetter const & getParent);

  // Everything in a rect of the mercator plane.
  WalkMap Read(m2::RectD const & rect, WalkPlane const & plane);

private:
  struct Region
  {
    std::shared_ptr<routing::VehicleModelInterface> m_model;
    // Which ways and gates are closed or private.
    routing::RoadAccess m_access;
    std::unique_ptr<feature::AltitudeLoaderBase> m_heights;
  };

  Region const & GetRegion(MwmSet::MwmId const & id);

  DataSource const & m_dataSource;
  routing::PedestrianModelFactory const m_models;
  // One for each map that was read. A new version of a map has a new id.
  std::map<MwmSet::MwmId, Region> m_regions;
};
}  // namespace hvv
