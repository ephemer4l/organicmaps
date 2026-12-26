#pragma once

#include "app/organicmaps/sdk/hvv/HvvWalkMapReader.hpp"

#include "routing/segment.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "indexer/data_source.hpp"

#include "geometry/point2d.hpp"

#include <cstddef>
#include <cstdint>
#include <memory>
#include <optional>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

namespace hvv
{
// Knows on which side of a street people ride. The maps have many cycle paths as ways of their own, but they don't tell
// which street a path belongs to, nor that it is meant for the direction of the traffic next to it. So this compares
// the ways that run side by side.
class StreetSides
{
public:
  // |dataSource| has to outlive this.
  StreetSides(DataSource const & dataSource, std::shared_ptr<routing::NumMwmIds> numMwmIds);

  // Reads what lies along a line on the mercator plane, as far as it isn't known yet. What is told about the ways there
  // can change with it.
  void Read(std::vector<m2::PointD> const & line);

  // How many times as long as it is a segment counts for somebody on a bicycle. It is 1 on the proper side of the
  // street, and wherever nothing is known.
  double GetFactor(routing::Segment const & segment);

  // Whether there is a traffic light at the end of a segment.
  bool HasLight(routing::Segment const & segment) const;

  // How many meters to the right of a segment people ride, or to the left if it is less than 0.
  double GetOffset(routing::Segment const & segment) const;

private:
  struct Way
  {
    std::vector<m2::PointD> m_points;
    // Bicycles are allowed on it, but cars aren't.
    bool m_isPath = false;
    // It has so much traffic that people ride on a path next to it.
    bool m_isBusy = false;
    bool m_isOneWay = false;
    // Bicycles may go in both directions, unlike the rest of the traffic.
    bool m_isForBoth = false;
    bool m_isDrivingOnLeft = false;
    int m_level = 0;
    // How far from the middle of the street its paths are at most, or 0 if it has none.
    double m_reach = 0.0;
    double m_offset = 0.0;
    // What is known about each segment, as |Facts|. It is 0 as long as nobody has asked.
    std::vector<uint8_t> m_facts;
  };

  enum Facts : uint8_t
  {
    Known = 1,
    // Whoever rides forward or backward along a path is on the wrong side of its street.
    WrongForward = 2,
    WrongBackward = 4,
    // That is certain, since there is another path for that direction.
    Certain = 8,
    // A street has a path for whoever rides forward or backward.
    PathForward = 16,
    PathBackward = 32
  };

  using SegmentId = std::pair<uint32_t, uint32_t>;

  struct Street
  {
    uint32_t m_way;
    // The nearest point in the middle of it.
    m2::PointD m_point;
  };

  static uint64_t GetKey(int64_t x, int64_t y) { return static_cast<uint64_t>(x) << 32 | static_cast<uint32_t>(y); }

  void Clear(m2::PointD const & center);
  void ReadTile(int64_t x, int64_t y);
  void Add(FeatureType & ft, uint64_t id);
  void AddLight(FeatureType & ft);
  Way const * Find(routing::Segment const & segment) const;
  uint8_t GetFacts(uint32_t way, uint32_t segment);
  uint8_t FindPathFacts(Way const & way, uint32_t segment) const;
  uint8_t FindStreetFacts(Way const & way, uint32_t segment) const;
  // The street that a path at a point belongs to if it leads in a direction.
  std::optional<Street> FindStreet(m2::PointD const & at, m2::PointD const & direction, int level) const;
  // Whether there is a path along a direction that somebody crosses who goes from one point to another.
  bool HasPath(m2::PointD const & from, m2::PointD const & to, m2::PointD const & direction, int level) const;
  // Calls |fn| for each segment near a point. Some can come more than once.
  template <class Fn>
  void ForEachNear(m2::PointD const & at, double radius, Fn && fn) const;

  DataSource const & m_dataSource;
  std::shared_ptr<routing::NumMwmIds> const m_numMwmIds;
  std::optional<WalkPlane> m_plane;
  std::unordered_set<uint64_t> m_tiles;
  std::vector<Way> m_ways;
  // By the number of their map and their index in it.
  std::unordered_map<uint64_t, uint32_t> m_ids;
  std::unordered_map<uint64_t, std::vector<SegmentId>> m_cells;
  // The squares of a meter that have a traffic light.
  std::unordered_set<uint64_t> m_lights;
};
}  // namespace hvv
