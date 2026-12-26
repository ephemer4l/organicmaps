#include "app/organicmaps/sdk/hvv/HvvStreetSides.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/scales.hpp"

#include <algorithm>
#include <cmath>
#include <initializer_list>
#include <limits>
#include <map>
#include <string>

namespace hvv
{
namespace
{
// The maps are read in tiles of this size, as far as they come this close to a line.
double constexpr kTileMeters = 150.0;
double constexpr kAroundMeters = 50.0;
// Far away from its center, the plane is no longer to scale. A whole country would also take too much memory.
double constexpr kMaxPlaneMeters = 60'000.0;
size_t constexpr kMaxTiles = 6000;

double constexpr kGridMeters = 25.0;
// How often a segment is looked at.
double constexpr kSampleMeters = 15.0;
uint32_t constexpr kMaxSamples = 6;

// Ways that differ by up to 25 degrees in their direction run side by side.
double constexpr kParallelCos = 0.906;
// A path that is closer than this to the middle of a street isn't next to it.
double constexpr kMinAsideMeters = 1.5;
double constexpr kMaxReach = 22.0;
double constexpr kHalfStreetReach = 40.0;
// A path between a busy street and a quiet one belongs to the busy one.
double constexpr kBusyBonusMeters = 5.0;

// Riding on the wrong side is dangerous, and mostly forbidden. If there is no path on the other one, the map may only
// lack that this one is for both directions.
double constexpr kWrongSideFactor = 2.2;
double constexpr kOnlySideFactor = 1.25;
double constexpr kForBothFactor = 1.1;
double constexpr kStreetWithPathFactor = 1.5;

struct StreetType
{
  double m_reach;
  bool m_isBusy;
  // How far from the middle people ride on it, and the same if it is a one-way street.
  double m_offset;
  double m_oneWayOffset;
};

class StreetTypes
{
public:
  static StreetTypes const & Instance()
  {
    static StreetTypes const instance;
    return instance;
  }

  StreetType const * GetStreet(feature::TypesHolder const & types) const
  {
    for (auto const type : types)
    {
      auto const it = m_streets.find(ftype::Trunc(type, 2));
      if (it != m_streets.end())
        return &it->second;
    }
    return nullptr;
  }

  bool IsCyclePath(feature::TypesHolder const & types) const
  {
    bool isPath = false;
    for (auto const type : types)
    {
      auto const kind = ftype::Trunc(type, 2);
      if (kind == m_cycleway)
        return true;
      isPath = isPath || kind == m_footway || kind == m_path;
    }
    return isPath && types.Has(m_yesBicycle);
  }

  bool IsLight(feature::TypesHolder const & types) const { return types.Has(m_light); }
  bool IsOneWay(feature::TypesHolder const & types) const { return types.Has(m_oneWay); }
  bool IsForBoth(feature::TypesHolder const & types) const { return types.Has(m_bidirBicycle); }

private:
  StreetTypes()
  {
    auto const & c = classif();
    for (auto const & [names, type] : std::initializer_list<std::pair<std::initializer_list<char const *>, StreetType>>{
             {{"trunk", "trunk_link"}, {kMaxReach, true, 5.5, 3.0}},
             {{"primary", "primary_link"}, {20.0, true, 5.5, 3.0}},
             {{"secondary", "secondary_link"}, {17.0, true, 4.5, 3.0}},
             {{"tertiary", "tertiary_link"}, {14.0, true, 3.5, 2.5}},
             {{"unclassified", "road"}, {11.0, false, 2.5, 1.5}},
             {{"residential"}, {10.0, false, 2.5, 1.5}},
             {{"living_street"}, {0.0, false, 1.5, 1.0}},
             {{"service"}, {0.0, false, 1.0, 1.0}}})
    {
      for (auto const * name : names)
        m_streets.emplace(c.GetTypeByPath({"highway", name}), type);
    }
    m_cycleway = c.GetTypeByPath({"highway", "cycleway"});
    m_footway = c.GetTypeByPath({"highway", "footway"});
    m_path = c.GetTypeByPath({"highway", "path"});
    m_yesBicycle = c.GetTypeByPath({"hwtag", "yesbicycle"});
    m_bidirBicycle = c.GetTypeByPath({"hwtag", "bidir_bicycle"});
    m_oneWay = c.GetTypeByPath({"hwtag", "oneway"});
    m_light = c.GetTypeByPath({"highway", "traffic_signals"});
  }

  std::map<uint32_t, StreetType> m_streets;
  uint32_t m_cycleway;
  uint32_t m_footway;
  uint32_t m_path;
  uint32_t m_yesBicycle;
  uint32_t m_bidirBicycle;
  uint32_t m_oneWay;
  uint32_t m_light;
};

int64_t GetIndex(double meters, double size)
{
  return static_cast<int64_t>(std::floor(meters / size));
}

m2::PointD GetRight(m2::PointD const & direction)
{
  return {direction.y, -direction.x};
}
}  // namespace

StreetSides::StreetSides(DataSource const & dataSource, std::shared_ptr<routing::NumMwmIds> numMwmIds)
  : m_dataSource(dataSource)
  , m_numMwmIds(std::move(numMwmIds))
{}

void StreetSides::Clear(m2::PointD const & center)
{
  m_plane.emplace(center);
  m_tiles.clear();
  m_ways.clear();
  m_ids.clear();
  m_cells.clear();
  m_lights.clear();
}

void StreetSides::Read(std::vector<m2::PointD> const & line)
{
  if (line.empty())
    return;
  if (!m_plane || m_tiles.size() > kMaxTiles || m_plane->ToMeters(line.front()).Length() > kMaxPlaneMeters)
    Clear(line.front());

  auto const known = m_tiles.size();
  auto const readAround = [this](m2::PointD const & at)
  {
    for (auto x = GetIndex(at.x - kAroundMeters, kTileMeters); x <= GetIndex(at.x + kAroundMeters, kTileMeters); ++x)
      for (auto y = GetIndex(at.y - kAroundMeters, kTileMeters); y <= GetIndex(at.y + kAroundMeters, kTileMeters); ++y)
        if (m_tiles.insert(GetKey(x, y)).second)
          ReadTile(x, y);
  };
  auto last = m_plane->ToMeters(line.front());
  readAround(last);
  for (size_t i = 1; i < line.size(); ++i)
  {
    auto const next = m_plane->ToMeters(line[i]);
    auto const steps = std::ceil(last.Length(next) / kAroundMeters);
    for (double step = 1.0; step <= steps; ++step)
      readAround(last + (next - last) * (step / steps));
    last = next;
  }
  if (m_tiles.size() == known)
    return;
  for (auto & way : m_ways)
    std::fill(way.m_facts.begin(), way.m_facts.end(), 0);
}

void StreetSides::ReadTile(int64_t x, int64_t y)
{
  m2::PointD const corner(static_cast<double>(x) * kTileMeters, static_cast<double>(y) * kTileMeters);
  m2::RectD const rect(m_plane->ToMercator(corner), m_plane->ToMercator(corner + m2::PointD(kTileMeters, kTileMeters)));
  MwmSet::MwmId map;
  std::optional<routing::NumMwmId> number;
  m_dataSource.ForEachInRect([&](FeatureType & ft)
  {
    auto const & id = ft.GetID();
    if (map != id.m_mwmId)
    {
      map = id.m_mwmId;
      auto const & file = map.GetInfo()->GetLocalFile().GetCountryFile();
      number = m_numMwmIds->ContainsFile(file) ? std::optional(m_numMwmIds->GetId(file)) : std::nullopt;
    }
    if (number && ft.GetGeomType() == feature::GeomType::Line)
      Add(ft, GetKey(*number, id.m_index));
    else if (ft.GetGeomType() == feature::GeomType::Point)
      AddLight(ft);
  }, rect, scales::GetUpperScale());
}

void StreetSides::Add(FeatureType & ft, uint64_t id)
{
  if (m_ids.contains(id))
    return;
  auto const & isType = StreetTypes::Instance();
  feature::TypesHolder const types(ft);
  auto const * street = isType.GetStreet(types);
  if (street == nullptr && !isType.IsCyclePath(types))
    return;

  Way way;
  way.m_isPath = street == nullptr;
  way.m_isOneWay = isType.IsOneWay(types);
  way.m_isForBoth = isType.IsForBoth(types);
  way.m_isDrivingOnLeft = ft.GetID().m_mwmId.GetInfo()->GetRegionData().Get(feature::RegionData::RD_DRIVING) == "l";
  way.m_level = ft.GetLayer();
  if (street != nullptr)
  {
    way.m_reach = street->m_reach;
    way.m_isBusy = street->m_isBusy;
    way.m_offset = way.m_isOneWay && !way.m_isForBoth ? street->m_oneWayOffset : street->m_offset;
  }
  ft.ParseGeometry(FeatureType::BEST_GEOMETRY);
  way.m_points.reserve(ft.GetPointsCount());
  for (size_t i = 0; i < ft.GetPointsCount(); ++i)
    way.m_points.push_back(m_plane->ToMeters(ft.GetPoint(i)));
  if (way.m_points.size() < 2)
    return;
  way.m_facts.resize(way.m_points.size() - 1);

  auto const index = static_cast<uint32_t>(m_ways.size());
  m_ids.emplace(id, index);
  // Living streets and the like have no sides, so nobody looks for them.
  if (way.m_isPath || way.m_reach > 0.0)
  {
    for (uint32_t i = 0; i + 1 < way.m_points.size(); ++i)
    {
      auto const & from = way.m_points[i];
      auto const to = way.m_points[i + 1];
      auto const steps = std::ceil(from.Length(to) / (kGridMeters / 4.0)) + 1.0;
      std::optional<uint64_t> last;
      for (double step = 0.0; step <= steps; ++step)
      {
        auto const at = from + (to - from) * (step / steps);
        auto const cell = GetKey(GetIndex(at.x, kGridMeters), GetIndex(at.y, kGridMeters));
        if (cell != last)
          m_cells[cell].emplace_back(index, i);
        last = cell;
      }
    }
  }
  m_ways.push_back(std::move(way));
}

void StreetSides::AddLight(FeatureType & ft)
{
  if (!StreetTypes::Instance().IsLight(feature::TypesHolder(ft)))
    return;
  // It is on a point of its street, but that may be rounded in another way.
  auto const at = m_plane->ToMeters(ft.GetCenter());
  for (int64_t x = -1; x <= 1; ++x)
    for (int64_t y = -1; y <= 1; ++y)
      m_lights.insert(GetKey(GetIndex(at.x, 1.0) + x, GetIndex(at.y, 1.0) + y));
}

template <class Fn>
void StreetSides::ForEachNear(m2::PointD const & at, double radius, Fn && fn) const
{
  for (auto x = GetIndex(at.x - radius, kGridMeters); x <= GetIndex(at.x + radius, kGridMeters); ++x)
  {
    for (auto y = GetIndex(at.y - radius, kGridMeters); y <= GetIndex(at.y + radius, kGridMeters); ++y)
    {
      auto const it = m_cells.find(GetKey(x, y));
      if (it == m_cells.end())
        continue;
      for (auto const & [way, segment] : it->second)
        fn(way, m_ways[way], m_ways[way].m_points[segment], m_ways[way].m_points[segment + 1]);
    }
  }
}

StreetSides::Way const * StreetSides::Find(routing::Segment const & segment) const
{
  auto const it = m_ids.find(GetKey(segment.GetMwmId(), segment.GetFeatureId()));
  if (it == m_ids.end() || segment.GetSegmentIdx() + 1 >= m_ways[it->second].m_points.size())
    return nullptr;
  return &m_ways[it->second];
}

double StreetSides::GetFactor(routing::Segment const & segment)
{
  auto const * way = Find(segment);
  if (way == nullptr || (!way->m_isPath && !way->m_isBusy))
    return 1.0;
  auto const facts = GetFacts(static_cast<uint32_t>(way - m_ways.data()), segment.GetSegmentIdx());
  if (!way->m_isPath)
    return (facts & (segment.IsForward() ? PathForward : PathBackward)) != 0 ? kStreetWithPathFactor : 1.0;
  if ((facts & (segment.IsForward() ? WrongForward : WrongBackward)) == 0)
    return 1.0;
  if (way->m_isForBoth)
    return kForBothFactor;
  return (facts & Certain) != 0 ? kWrongSideFactor : kOnlySideFactor;
}

bool StreetSides::HasLight(routing::Segment const & segment) const
{
  auto const * way = Find(segment);
  if (way == nullptr || m_lights.empty())
    return false;
  auto const & at = way->m_points[segment.GetPointId(true /* front */)];
  return m_lights.contains(GetKey(GetIndex(at.x, 1.0), GetIndex(at.y, 1.0)));
}

double StreetSides::GetOffset(routing::Segment const & segment) const
{
  auto const * way = Find(segment);
  if (way == nullptr)
    return 0.0;
  return way->m_isDrivingOnLeft ? -way->m_offset : way->m_offset;
}

uint8_t StreetSides::GetFacts(uint32_t index, uint32_t segment)
{
  auto & way = m_ways[index];
  auto & facts = way.m_facts[segment];
  if (facts == 0)
    facts = way.m_isPath ? FindPathFacts(way, segment) : FindStreetFacts(way, segment);
  return facts;
}

uint8_t StreetSides::FindPathFacts(Way const & way, uint32_t segment) const
{
  auto const & from = way.m_points[segment];
  auto const & to = way.m_points[segment + 1];
  auto const length = from.Length(to);
  if (length == 0.0)
    return Known;
  auto const direction = (to - from) / length;
  auto const samples = std::clamp(static_cast<uint32_t>(std::ceil(length / kSampleMeters)), 1u, kMaxSamples);
  int wrongForward = 0;
  int wrongBackward = 0;
  int certain = 0;
  for (uint32_t i = 0; i < samples; ++i)
  {
    auto const at = from + (to - from) * ((i + 0.5) / samples);
    auto const street = FindStreet(at, direction, way.m_level);
    if (!street)
      continue;
    auto const across = street->m_point - at;
    bool const isStreetOnLeft = m2::CrossProduct(direction, across) > 0.0;
    bool const isWrongForward = isStreetOnLeft == way.m_isDrivingOnLeft;
    ++(isWrongForward ? wrongForward : wrongBackward);
    auto const & other = m_ways[street->m_way];
    // A one-way street can be one half of a wide one.
    auto const reach = other.m_isOneWay ? kHalfStreetReach : other.m_reach;
    certain += HasPath(street->m_point, street->m_point + across.Normalize() * reach, direction, way.m_level) ? 1 : 0;
  }
  if (wrongForward + wrongBackward == 0)
    return Known;
  auto const facts = Known | (wrongForward > wrongBackward ? WrongForward : WrongBackward);
  return static_cast<uint8_t>(2 * certain >= wrongForward + wrongBackward ? facts | Certain : facts);
}

uint8_t StreetSides::FindStreetFacts(Way const & way, uint32_t segment) const
{
  auto const & from = way.m_points[segment];
  auto const & to = way.m_points[segment + 1];
  auto const length = from.Length(to);
  if (length == 0.0)
    return Known;
  auto const direction = (to - from) / length;
  auto const aside = (way.m_isDrivingOnLeft ? -GetRight(direction) : GetRight(direction)) * way.m_reach;
  auto const samples = std::clamp(static_cast<uint32_t>(std::ceil(length / kSampleMeters)), 1u, kMaxSamples);
  uint32_t forward = 0;
  uint32_t backward = 0;
  for (uint32_t i = 0; i < samples; ++i)
  {
    auto const at = from + (to - from) * ((i + 0.5) / samples);
    forward += HasPath(at, at + aside, direction, way.m_level) ? 1 : 0;
    backward += HasPath(at, at - aside, direction, way.m_level) ? 1 : 0;
  }
  return static_cast<uint8_t>(Known | (2 * forward > samples ? PathForward : 0) |
                              (2 * backward > samples ? PathBackward : 0));
}

std::optional<StreetSides::Street> StreetSides::FindStreet(m2::PointD const & at, m2::PointD const & direction,
                                                           int level) const
{
  std::optional<Street> best;
  auto nearest = std::numeric_limits<double>::max();
  ForEachNear(at, kMaxReach, [&](uint32_t index, Way const & way, m2::PointD const & a, m2::PointD const & b)
  {
    if (way.m_isPath || way.m_level != level)
      return;
    auto const length = a.Length(b);
    if (length == 0.0)
      return;
    auto const along = (b - a) / length;
    if (std::abs(m2::DotProduct(along, direction)) < kParallelCos)
      return;
    auto const position = m2::DotProduct(at - a, along);
    if (position < -kMinAsideMeters || position > length + kMinAsideMeters)
      return;
    auto const point = a + along * position;
    auto const distance = point.Length(at);
    auto const rank = way.m_isBusy ? distance - kBusyBonusMeters : distance;
    if (distance < kMinAsideMeters || distance > way.m_reach || rank >= nearest)
      return;
    nearest = rank;
    best = Street{index, point};
  });
  return best;
}

bool StreetSides::HasPath(m2::PointD const & from, m2::PointD const & to, m2::PointD const & direction, int level) const
{
  bool isFound = false;
  auto const step = to - from;
  auto const nearby = kMinAsideMeters / step.Length();
  ForEachNear((from + to) / 2.0, step.Length() / 2.0,
              [&](uint32_t, Way const & way, m2::PointD const & a, m2::PointD const & b)
  {
    if (isFound || !way.m_isPath || way.m_level != level)
      return;
    auto const along = b - a;
    auto const cross = m2::CrossProduct(step, along);
    if (std::abs(m2::DotProduct(along, direction)) < kParallelCos * along.Length() || cross == 0.0)
      return;
    // Where the two lines cross, as parts of both of them.
    auto const onStep = m2::CrossProduct(a - from, along) / cross;
    auto const onWay = m2::CrossProduct(a - from, step) / cross;
    isFound = onStep >= nearby && onStep <= 1.0 && onWay >= 0.0 && onWay <= 1.0;
  });
  return isFound;
}
}  // namespace hvv
