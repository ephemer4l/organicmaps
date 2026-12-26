#pragma once

#include "app/organicmaps/sdk/hvv/HvvSlopes.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"
#include "geometry/triangle2d.hpp"

#include <cstdint>
#include <limits>
#include <optional>
#include <set>
#include <unordered_map>
#include <utility>
#include <vector>

namespace hvv
{
// The surroundings of a walk, on a plane in meters. It finds the way that people take: along the ways of the map, and
// at both ends straight over open ground, as long as no house, fence or busy road is in between. The app's router takes
// a path for a fence there. So it can lead to the next junction and back, only to get to the other side of some grass.
//
// Prices are in meters of a sidewalk. Something costs as much as the sidewalk that people would take instead of it.
class WalkMap
{
public:
  struct Way
  {
    // The price of a meter.
    double m_price = 1.0;
    // The price of crossing the way at a junction, for a road with traffic. It keeps a walk on one side of the street.
    double m_junctionPrice = 0.0;
    // The price of crossing it anywhere else.
    double m_crossingPrice = 0.0;
    // 0 on the ground, more on a bridge, and less in a tunnel.
    int m_level = 0;
    // Whether it is only for people who live or work there. Others don't walk through.
    bool m_isPrivate = false;
    // Whether it is made for walking, as a sidewalk is.
    bool m_isForWalking = false;
    bool m_isStairs = false;
    // Which way it is on the downloaded map, and whether it has a name there.
    FeatureID m_id;
    bool m_hasName = false;
    // The kinds of ways it belongs to that people can choose to avoid, as in routing::RoutingOptions.
    uint8_t m_kinds = 0;
  };

  // A gate or another opening in a fence.
  struct Gate
  {
    m2::PointD m_point;
    FeatureID m_id;
    uint32_t m_type = 0;
  };

  // A place where a walk can begin or end, such as one of the entrances of a station.
  struct Place
  {
    m2::PointD m_point;
    // The price of what lies behind it, as the way from the entrance to the platform.
    double m_price = 0.0;
  };

  struct Found
  {
    // From one of the places to one of the others.
    std::vector<m2::PointD> m_path;
    // What each step from one point to the next goes along: a segment of a way, or |kOpenGround|.
    std::vector<uint32_t> m_segments;
    double m_price = 0.0;
    // The price without what any way costs at the two ends. A way around that is longer than this isn't better.
    double m_priceBetween = 0.0;
    // What the climbs and stairs of the way add to it.
    double m_climbPrice = 0.0;
  };

  using Line = std::pair<m2::PointD, m2::PointD>;

  struct Conditions
  {
    // Lines across the ways where somebody has just found out that they can't get through.
    std::vector<Line> m_closed;
    // The kinds of ways that the user avoids.
    uint8_t m_avoided = 0;
    // The ways of another walk that this one is an alternative to.
    std::set<FeatureID> m_taken;
  };

  // What navigation tells about a step of a walk.
  struct Step
  {
    // Whether it goes along a way, and which segment of it that is in which direction.
    bool m_isOnWay = false;
    FeatureID m_way;
    uint32_t m_index = 0;
    bool m_isForward = true;
    uint8_t m_kinds = 0;
    // The way by whose name people know the place, or an invalid id. A sidewalk without a name goes by its street's.
    FeatureID m_street;
  };

  // A way that leaves a point of a walk, by its directions to its next point and to where it is a few meters on. Both
  // have a length of 1.
  struct Branch
  {
    m2::PointD m_next;
    m2::PointD m_ahead;
  };

  static uint32_t constexpr kOpenGround = std::numeric_limits<uint32_t>::max();
  // The price of what nobody can do. It isn't infinite, since the compiler takes all numbers to be finite.
  static double constexpr kImpassable = 1e9;

  explicit WalkMap(m2::RectD const & rect);

  void AddWay(std::vector<m2::PointD> const & points, Way const & way);
  // A place on the ways where nobody gets through, or only at a price.
  void AddObstacle(m2::PointD const & point, double price);
  // Something next to the ways that people only get past at a price, or not at all.
  void AddBarrier(std::vector<m2::PointD> const & points, double price);
  // A fence or the like. It can have a gate that isn't on the map, so it only has a price.
  void AddFence(std::vector<m2::PointD> const & points);
  void AddGate(Gate const & gate);
  // |center| is where the map has the house as a place of its own.
  void AddHouse(std::vector<m2::TriangleD> const & triangles, m2::PointD const & center);
  void AddWater(std::vector<m2::TriangleD> const & triangles);
  // Grass and the like, which people only walk over for a good reason.
  void AddLawn(std::vector<m2::TriangleD> const & triangles);
  void AddEntrance(m2::PointD const & point, bool isMain);
  // Tells how steep the ground is below the ways that are on the map. They are flat without this.
  void SetSlopes(Slopes const & slopes);

  // Finds the best way from any of the places to any of the others.
  std::optional<Found> Find(std::vector<Place> const & from, std::vector<Place> const & to,
                            Conditions const & conditions) const;

  // The step of a walk that ends at its point |i + 1|.
  Step GetStep(Found const & found, size_t i) const;
  // All ways that leave the point |i| of a walk, its own ones included.
  std::vector<Branch> GetBranches(Found const & found, size_t i) const;
  // The gate that is right at a point, or null.
  Gate const * GetGate(m2::PointD const & point) const;

private:
  // Tells what is near a place without a look at everything.
  class Grid
  {
  public:
    explicit Grid(m2::RectD const & rect);
    void Add(uint32_t id, m2::RectD const & rect);
    // Something that covers several cells can come more than once.
    template <class Fn>
    void ForEach(m2::RectD const & rect, Fn && fn) const;

  private:
    template <class Fn>
    void ForEachCell(m2::RectD const & rect, Fn && fn) const;

    m2::RectD m_rect;
    size_t m_columns;
    size_t m_rows;
    std::vector<std::vector<uint32_t>> m_cells;
  };

  struct Segment
  {
    m2::PointD m_a;
    m2::PointD m_b;
    uint32_t m_nodeA;
    uint32_t m_nodeB;
    uint32_t m_way;
    // Which one of the way's segments it is.
    uint32_t m_index;
    // How many times as much it costs because it leads up or has stairs, in its own direction and against it.
    double m_climbForward;
    double m_climbBackward;
  };

  struct Edge
  {
    uint32_t m_node;
    uint32_t m_way;
    uint32_t m_segment;
    double m_length;
  };

  struct Barrier
  {
    m2::PointD m_a;
    m2::PointD m_b;
    double m_price;
    bool m_isFence;
  };

  enum class Ground : uint8_t
  {
    House,
    Water,
    Lawn
  };

  struct Area
  {
    Ground m_ground;
    m2::PointD m_center;
    m2::RectD m_rect;
  };

  struct Triangle
  {
    m2::TriangleD m_triangle;
    uint32_t m_area;
  };

  struct Entrance
  {
    m2::PointD m_point;
    bool m_isMain;
  };

  // Where a walk gets to the open ground at one of its ends: the point itself, an entrance of the house that it is in,
  // or a gate in front of the house.
  struct End
  {
    // From the point on. The last one is where the open ground begins.
    std::vector<m2::PointD> m_points;
    // The houses that the last point is in. They don't block the way out of them.
    std::vector<uint32_t> m_own;
    double m_price = 0.0;
    // What a fence without a gate costs.
    double m_fencePrice;
  };

  // A step from an end to a way.
  struct Link
  {
    size_t m_end;
    uint32_t m_segment;
    m2::PointD m_point;
    double m_price;
  };

  struct PointHash
  {
    size_t operator()(m2::PointI const & p) const { return std::hash<int64_t>()((int64_t{p.x} << 32) ^ uint32_t(p.y)); }
  };

  uint32_t GetNode(m2::PointD const & point);
  void AddBarrier(std::vector<m2::PointD> const & points, double price, bool isFence);
  void AddArea(std::vector<m2::TriangleD> const & triangles, Ground ground, m2::PointD const & center);

  // The houses that a point is in.
  std::vector<uint32_t> GetHouses(m2::PointD const & point) const;
  // |isAtHome| tells that the other end of the walk is in the same house, so that no entrance is needed.
  std::vector<End> GetEnds(m2::PointD const & point, std::vector<uint32_t> const & houses, bool isAtHome) const;
  // The entrances of a house: the main ones if there are any, and all of them otherwise.
  std::vector<m2::PointD> GetEntrances(uint32_t house) const;
  // How far a point in a house is from its walls.
  double GetDepth(m2::PointD const & point, uint32_t house) const;
  // The steps from the ends to the ways within a radius.
  std::vector<Link> GetLinks(std::vector<End> const & ends, double radius) const;
  void AddLinks(End const & end, size_t index, double radius, std::vector<Link> & links) const;
  std::optional<Found> Find(std::vector<End> const & starts, std::vector<End> const & goals, double radius,
                            Conditions const & conditions) const;
  // The level of the way right next to a point.
  int GetLevel(m2::PointD const & point) const;
  // Whether people walk next to a road there, and not on it, because there is a way of its own on that side.
  bool HasSidewalk(Segment const & road, m2::PointD const & at, m2::PointD const & side) const;
  // The price of a straight step over open ground. It is |kImpassable| or more if something is in the way.
  double GetStepPrice(m2::PointD const & from, m2::PointD const & to, std::vector<uint32_t> const & own,
                      double fencePrice) const;
  // Whether there is a gate next to a point.
  bool HasGate(m2::PointD const & point) const;
  // Whether a step along a segment goes in its direction.
  bool IsForward(uint32_t segment, m2::PointD const & from, m2::PointD const & to) const;
  // The way by whose name people know a step along a segment.
  FeatureID GetStreet(m2::PointD const & from, m2::PointD const & to, uint32_t segment) const;

  std::vector<Way> m_ways;
  std::vector<m2::PointD> m_nodes;
  // The price of crossing the road that each node is on.
  std::vector<double> m_junctionPrices;
  std::vector<std::vector<Edge>> m_edges;
  std::unordered_map<m2::PointI, uint32_t, PointHash> m_nodeIds;
  std::unordered_map<uint32_t, double> m_obstacles;
  std::vector<Segment> m_segments;
  std::vector<Barrier> m_barriers;
  std::vector<Gate> m_gates;
  std::vector<Area> m_areas;
  std::vector<Triangle> m_triangles;
  std::vector<Entrance> m_entrances;
  Grid m_segmentGrid;
  Grid m_barrierGrid;
  Grid m_gateGrid;
  Grid m_triangleGrid;
  Grid m_entranceGrid;
};
}  // namespace hvv
