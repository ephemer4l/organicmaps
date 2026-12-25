#include "app/organicmaps/sdk/hvv/HvvWalkRouter.hpp"

#include "routing/edge_estimator.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_options.hpp"
#include "routing/turns.hpp"

#include "indexer/altitude_loader.hpp"
#include "indexer/feature.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point_with_altitude.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <map>
#include <utility>

namespace hvv
{
namespace
{
using namespace routing;
using Walk = WalkFinder::Walk;

// Longer ones are hikes. The app's router knows more about trails, and it is much faster over such distances.
double constexpr kMaxMeters = 10'000.0;

// How far before and after a point the walk is looked at to tell how it turns there. A narrow street is this wide.
double constexpr kLookMeters = 8.0;
// Somebody who comes from closer than this can't tell what is left and right.
double constexpr kMinLookMeters = 3.0;
double constexpr kTurnDegrees = 40.0;
// Another way that leads on about as straight has to be told apart, unless it leads almost the same way.
double constexpr kRivalDegrees = 45.0;
double constexpr kRivalMargin = 10.0;
double constexpr kSameDegrees = 12.0;
// Two turns to the same side this close to each other are one.
double constexpr kSameTurnMeters = 10.0;
// The cosine of an angle that two ways from a point can't have.
double constexpr kSameWayCos = 0.9995;

// How steep it is matters over at least this far, since the heights are in whole meters.
double constexpr kSlopeMeters = 50.0;
double constexpr kMinSlopeMeters = 10.0;

// An alternative may take this many times as long.
double constexpr kMaxLonger = 1.35;

std::vector<double> GetDistances(std::vector<m2::PointD> const & points)
{
  std::vector<double> along{0.0};
  along.reserve(points.size());
  for (size_t i = 1; i < points.size(); ++i)
    along.push_back(along.back() + mercator::DistanceOnEarth(points[i - 1], points[i]));
  return along;
}

// The point of a walk at a distance along it. |along| are the distances of its points.
m2::PointD GetPoint(std::vector<m2::PointD> const & points, std::vector<double> const & along, double at)
{
  auto const i = static_cast<size_t>(std::lower_bound(along.begin(), along.end(), at) - along.begin());
  if (i == 0)
    return points.front();
  if (i == along.size())
    return points.back();
  return points[i - 1] + (points[i] - points[i - 1]) * ((at - along[i - 1]) / (along[i] - along[i - 1]));
}

// By how many degrees |to| is to the right of |from|. Both are directions.
double GetAngle(m2::PointD const & from, m2::PointD const & to)
{
  return math::RadToDeg(std::atan2(-m2::CrossProduct(from, to), m2::DotProduct(from, to)));
}

// Where a walk turns, in degrees to the right for each of its points. It is 0 where there is nothing to say, because
// the walk goes straight on or people have no choice.
std::vector<double> GetTurns(Walk const & walk)
{
  auto const & points = walk.m_points;
  auto const along = GetDistances(points);
  std::vector<double> turns(points.size(), 0.0);
  std::optional<size_t> last;
  for (size_t i = 1; i + 1 < points.size(); ++i)
  {
    auto const & at = points[i];
    if (walk.m_branches[i].empty() || along[i] < kMinLookMeters || along.back() - along[i] < kMinLookMeters)
      continue;
    auto const before = (points[i - 1] - at).Normalize();
    auto const after = (points[i + 1] - at).Normalize();
    auto const from = at - GetPoint(points, along, std::max(0.0, along[i] - kLookMeters));
    auto const to = GetPoint(points, along, std::min(along.back(), along[i] + kLookMeters)) - at;
    if (from.IsAlmostZero() || to.IsAlmostZero())
      continue;
    auto const angle = GetAngle(from, to);
    auto turn = std::abs(angle) >= kTurnDegrees ? angle : 0.0;
    bool hasChoice = false;
    for (auto const & [next, ahead] : walk.m_branches[i])
    {
      if (m2::DotProduct(next, before) > kSameWayCos || m2::DotProduct(next, after) > kSameWayCos)
        continue;
      hasChoice = true;
      auto const other = GetAngle(from, ahead);
      if (turn == 0.0 && std::abs(other) < std::min(kRivalDegrees, std::abs(angle) + kRivalMargin) &&
          std::abs(other - angle) >= kSameDegrees)
        turn = angle > other ? std::max(angle, 1.0) : std::min(angle, -1.0);
    }
    if (!hasChoice || turn == 0.0)
      continue;
    if (last && along[i] - along[*last] < kSameTurnMeters && (turn > 0.0) == (turns[*last] > 0.0))
    {
      if (std::abs(turn) <= std::abs(turns[*last]))
        continue;
      turns[*last] = 0.0;
    }
    turns[i] = turn;
    last = i;
  }
  return turns;
}

// Reads what the downloaded maps know about the ways of a walk.
class WayReader
{
public:
  explicit WayReader(DataSource const & dataSource) : m_dataSource(dataSource) {}

  RouteSegment::RoadNameInfo const & GetName(FeatureID const & id) { return Get(id).m_name; }

  // The height of a point on a segment of a way, or nothing if the map doesn't tell.
  std::optional<double> GetHeight(FeatureID const & id, uint32_t segment, m2::PointD const & point)
  {
    auto const & [name, points, heights] = Get(id);
    if (segment + 1 >= heights.size())
      return std::nullopt;
    auto const length = points[segment].Length(points[segment + 1]);
    auto const part = length == 0.0 ? 0.0 : std::min(1.0, points[segment].Length(point) / length);
    return heights[segment] + part * (heights[segment + 1] - heights[segment]);
  }

private:
  struct Way
  {
    RouteSegment::RoadNameInfo m_name;
    std::vector<m2::PointD> m_points;
    geometry::Altitudes m_heights;
  };

  struct Map
  {
    Map(DataSource const & dataSource, MwmSet::MwmId const & id)
      : m_features(dataSource, id)
      , m_heights(*m_features.GetHandle().GetValue())
    {}

    FeaturesLoaderGuard m_features;
    feature::AltitudeLoaderBase m_heights;
  };

  Way const & Get(FeatureID const & id)
  {
    auto const [it, isNew] = m_ways.emplace(id, Way());
    auto & way = it->second;
    // A map that was deleted in the meantime has nothing to tell.
    if (!isNew || !id.IsValid())
      return way;
    auto & map = m_maps[id.m_mwmId];
    if (map == nullptr)
    {
      if (!m_dataSource.GetMwmHandleById(id.m_mwmId).IsAlive())
        return way;
      map = std::make_unique<Map>(m_dataSource, id.m_mwmId);
    }
    auto const feature = map->m_features.GetFeatureByIndex(id.m_index);
    if (feature == nullptr)
      return way;
    way.m_name.m_mwmId = id;
    way.m_name.m_name = feature->GetDefaultName();
    // On foot, people only care about a road's number if it has no name.
    if (way.m_name.m_name.empty())
      way.m_name.m_ref = feature->GetRef();
    feature->ParseGeometry(FeatureType::BEST_GEOMETRY);
    for (size_t i = 0; i < feature->GetPointsCount(); ++i)
      way.m_points.push_back(feature->GetPoint(i));
    if (auto heights = map->m_heights.GetAltitudes(id.m_index, way.m_points.size()); heights.m_available)
      way.m_heights = std::move(heights.m_altitudes);
    return way;
  }

  DataSource const & m_dataSource;
  std::map<MwmSet::MwmId, std::unique_ptr<Map>> m_maps;
  std::map<FeatureID, Way> m_ways;
};

// The heights of the points of a walk. Over open ground, it is about as high as on the next way. They are empty if the
// maps know none.
std::vector<double> GetHeights(Walk const & walk, WayReader & reader)
{
  std::vector<std::optional<double>> known(walk.m_points.size());
  for (size_t i = 0; i < walk.m_steps.size(); ++i)
  {
    auto const & step = walk.m_steps[i];
    if (!step.m_isOnWay)
      continue;
    for (auto const point : {i, i + 1})
      if (!known[point])
        known[point] = reader.GetHeight(step.m_way, step.m_index, walk.m_points[point]);
  }
  auto const first = std::find_if(known.begin(), known.end(), [](auto const & height) { return height.has_value(); });
  if (first == known.end())
    return {};
  std::vector<double> heights;
  heights.reserve(known.size());
  auto last = **first;
  for (auto const & height : known)
  {
    last = height.value_or(last);
    heights.push_back(last);
  }
  return heights;
}

// How many times as long as on flat ground a step takes.
double GetClimbFactor(std::vector<double> const & along, std::vector<double> const & heights, size_t step)
{
  auto const getHeight = [&](double at)
  {
    auto const i = static_cast<size_t>(std::lower_bound(along.begin(), along.end(), at) - along.begin());
    if (i == 0)
      return heights.front();
    if (i == along.size())
      return heights.back();
    return heights[i - 1] + (heights[i] - heights[i - 1]) * (at - along[i - 1]) / (along[i] - along[i - 1]);
  };
  auto const middle = (along[step] + along[step + 1]) / 2.0;
  auto const from = std::max(0.0, middle - kSlopeMeters / 2.0);
  auto const to = std::min(along.back(), middle + kSlopeMeters / 2.0);
  if (to - from < kMinSlopeMeters)
    return 1.0;
  auto const height = getHeight(to);
  return GetPedestrianClimbPenalty(EdgeEstimator::Purpose::ETA, (height - getHeight(from)) / (to - from),
                                   static_cast<geometry::Altitude>(std::lround(height)));
}

turns::PedestrianDirection GetDirection(double turn)
{
  if (turn == 0.0)
    return turns::PedestrianDirection::None;
  return turn > 0.0 ? turns::PedestrianDirection::TurnRight : turns::PedestrianDirection::TurnLeft;
}
}  // namespace

void WalkGuidance::SetPace(double pace)
{
  std::lock_guard lock(m_mutex);
  m_pace = pace;
}

double WalkGuidance::GetPace() const
{
  std::lock_guard lock(m_mutex);
  return m_pace;
}

void WalkGuidance::SetClosed(WalkFinder::Closed next, WalkFinder::Closed later)
{
  std::lock_guard lock(m_mutex);
  m_next = std::move(next);
  m_later = std::move(later);
}

WalkFinder::Closed WalkGuidance::TakeClosed()
{
  std::lock_guard lock(m_mutex);
  return std::exchange(m_next, std::nullopt).value_or(m_later);
}

void WalkGuidance::Reset()
{
  std::lock_guard lock(m_mutex);
  m_next.reset();
  m_later.clear();
}

WalkRouter::WalkRouter(std::unique_ptr<IRouter> router, std::shared_ptr<NumMwmIds> numMwmIds, WalkFinder & finder,
                       DataSource const & dataSource, std::shared_ptr<WalkGuidance> guidance)
  : m_router(std::move(router))
  , m_numMwmIds(std::move(numMwmIds))
  , m_finder(finder)
  , m_dataSource(dataSource)
  , m_guidance(std::move(guidance))
{}

void WalkRouter::ClearState()
{
  m_router->ClearState();
  m_guidance->Reset();
  m_firstWays.clear();
  m_isAlternative = false;
  m_isByRouter = false;
}

void WalkRouter::SetGuides(GuidesTracks && guides)
{
  m_hasGuides = !guides.empty();
  m_router->SetGuides(std::move(guides));
}

bool WalkRouter::FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                             EdgeProj & proj)
{
  return m_router->FindClosestProjectionToRoad(point, direction, radius, proj);
}

void WalkRouter::SwapAltRouteToActive()
{
  if (m_isByRouter)
    m_router->SwapAltRouteToActive();
  m_isAlternative = !m_isAlternative;
}

RouterResultCode WalkRouter::CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & startDirection,
                                            bool adjustToPrevRoute, bool needAlternatives,
                                            RouterDelegate const & delegate, RoutesResult & result)
{
  auto const submitted = delegate.GetRoutingOptions();
  auto options = submitted ? *submitted : RoutingOptions::LoadFromSettings(VehicleType::Pedestrian);
  // As for the app's router, one setting stands for both kinds of trails.
  if (options.Has(RoutingOptions::DifficultTrail))
    options.Add(RoutingOptions::ExpertTrail);
  WalkFinder::Conditions conditions{m_guidance->TakeClosed(), options.GetOptions(), {}};

  auto const calculate = [&](RoutesResult & to)
  {
    m_isByRouter = true;
    return m_router->CalculateRoute(checkpoints, startDirection, adjustToPrevRoute, needAlternatives, delegate, to);
  };
  double meters = 0.0;
  bool isLong = false;
  for (size_t i = checkpoints.GetPassedIdx(); i < checkpoints.GetNumSubroutes(); ++i)
  {
    auto const from = mercator::ToLatLon(checkpoints.GetPoint(i));
    auto const to = mercator::ToLatLon(checkpoints.GetPoint(i + 1));
    meters += ms::DistanceOnEarth(from, to);
    isLong = isLong || WalkFinder::IsLong(from, to);
  }
  if (m_hasGuides || meters > kMaxMeters)
    return calculate(result);

  // The app's router tells which way to go by on a long walk.
  RoutesResult routes(result.m_routerName, result.m_routesId);
  if (isLong)
  {
    auto const code = calculate(routes);
    if (code != RouterResultCode::NoError || !routes.IsValid())
    {
      result = std::move(routes);
      return code;
    }
  }
  if (m_isAlternative)
    conditions.m_taken = m_firstWays;
  auto const walks = FindWalks(checkpoints, isLong ? &routes.GetActive() : nullptr, conditions, delegate);
  if (delegate.IsCancelled())
    return RouterResultCode::Cancelled;
  if (!walks)
  {
    if (!isLong)
      return calculate(result);
    result = std::move(routes);
    return RouterResultCode::NoError;
  }
  m_isByRouter = isLong;
  result.MakeFrom(GetName(), MakeRoute(checkpoints, *walks));
  if (m_isAlternative || !needAlternatives)
    return RouterResultCode::NoError;

  m_firstWays.clear();
  for (auto const & walk : *walks)
    for (auto const & step : walk.m_steps)
      if (step.m_isOnWay)
        m_firstWays.insert(step.m_way);
  conditions.m_taken = m_firstWays;
  auto const others = FindWalks(checkpoints, isLong ? &routes.m_routes.back() : nullptr, conditions, delegate);
  if (delegate.IsCancelled())
    return RouterResultCode::Cancelled;
  if (!others)
    return RouterResultCode::NoError;
  auto route = MakeRoute(checkpoints, *others);
  auto & first = result.GetActive();
  // Where the two of them differ most, or nothing if they are about the same.
  auto const middle = route.FindMaxDiffMidpoint(first.GetRouteSegments());
  if (!middle || route.GetTotalTimeSec() > kMaxLonger * first.GetTotalTimeSec())
    return RouterResultCode::NoError;
  route.SetDiffMidpoint(*middle);
  if (auto const other = first.FindMaxDiffMidpoint(route.GetRouteSegments()))
    first.SetDiffMidpoint(*other);
  result.m_routes.emplace_back(std::move(static_cast<RouteBase &>(route)));
  return RouterResultCode::NoError;
}

std::optional<WalkRouter::Walks> WalkRouter::FindWalks(Checkpoints const & checkpoints, RouteBase const * route,
                                                       WalkFinder::Conditions const & conditions,
                                                       RouterDelegate const & delegate) const
{
  Walks walks;
  for (size_t i = checkpoints.GetPassedIdx(); i < checkpoints.GetNumSubroutes(); ++i)
  {
    if (delegate.IsCancelled())
      return std::nullopt;
    WalkFinder::Path along;
    if (route != nullptr)
    {
      std::vector<RouteSegment> segments;
      route->GetSubrouteInfo(i, segments);
      along.push_back(mercator::ToLatLon(checkpoints.GetPoint(i)));
      for (auto const & segment : segments)
        along.push_back(segment.GetJunction().ToLatLon());
    }
    auto walk = m_finder.FindWalk(mercator::ToLatLon(checkpoints.GetPoint(i)),
                                  mercator::ToLatLon(checkpoints.GetPoint(i + 1)), along, conditions);
    if (!walk)
      return std::nullopt;
    // It ends right at the checkpoints, whatever its way through other numbers has done to it.
    walk->m_points.front() = checkpoints.GetPoint(i);
    walk->m_points.back() = checkpoints.GetPoint(i + 1);
    walks.push_back(std::move(*walk));
  }
  if (walks.empty())
    return std::nullopt;
  return walks;
}

Route WalkRouter::MakeRoute(Checkpoints const & checkpoints, Walks const & walks) const
{
  std::vector<Route::SubrouteAttrs> subroutes;
  for (size_t i = 0; i < checkpoints.GetPassedIdx(); ++i)
  {
    subroutes.emplace_back(geometry::PointWithAltitude(checkpoints.GetPoint(i), geometry::kInvalidAltitude),
                           geometry::PointWithAltitude(checkpoints.GetPoint(i + 1), geometry::kInvalidAltitude),
                           0 /* beginSegmentIdx */, 0 /* endSegmentIdx */);
  }

  WayReader reader(m_dataSource);
  auto const pace = m_guidance->GetPace();
  std::vector<RouteSegment> segments;
  std::vector<RouteWarning> gates;
  double meters = 0.0;
  double mercatorLength = 0.0;
  double seconds = 0.0;
  for (auto const & walk : walks)
  {
    auto const & points = walk.m_points;
    auto const begin = segments.size();
    auto const along = GetDistances(points);
    auto const turns = GetTurns(walk);
    auto const heights = GetHeights(walk, reader);
    auto const getPoint = [&](size_t i)
    {
      return geometry::PointWithAltitude(points[i], heights.empty()
                                                        ? geometry::kInvalidAltitude
                                                        : static_cast<geometry::Altitude>(std::lround(heights[i])));
    };
    for (size_t i = 0; i < walk.m_steps.size(); ++i)
    {
      auto const & step = walk.m_steps[i];
      Segment segment(kFakeNumMwmId, 0 /* featureId */, 0 /* segmentIdx */, false /* forward */);
      if (step.m_isOnWay && step.m_way.IsValid())
      {
        auto const & file = step.m_way.m_mwmId.GetInfo()->GetLocalFile().GetCountryFile();
        if (m_numMwmIds->ContainsFile(file))
          segment = Segment(m_numMwmIds->GetId(file), step.m_way.m_index, step.m_index, step.m_isForward);
      }
      turns::TurnItem const turn(static_cast<uint32_t>(segments.size() + 1), GetDirection(turns[i + 1]));
      segments.emplace_back(segment, turn, getPoint(i + 1), reader.GetName(step.m_street));
      auto const length = along[i + 1] - along[i];
      meters += length;
      mercatorLength += points[i].Length(points[i + 1]);
      seconds += length / pace * (heights.empty() ? 1.0 : GetClimbFactor(along, heights, i));
      segments.back().SetDistancesAndTime(meters, mercatorLength, seconds);
      segments.back().SetRoadTypes(RoutingOptions(step.m_kinds));
    }
    subroutes.emplace_back(getPoint(0), getPoint(points.size() - 1), begin, segments.size());
    for (auto const & gate : walk.m_gates)
      gates.emplace_back(gate.m_point, gate.m_id, gate.m_type);
  }
  // Navigation relies on this.
  auto & last = segments.back();
  RouteSegment end(
      last.GetSegment(),
      turns::TurnItem(static_cast<uint32_t>(segments.size()), turns::PedestrianDirection::ReachedYourDestination),
      last.GetJunction(), last.GetRoadNameInfo());
  end.SetDistancesAndTime(meters, mercatorLength, seconds);
  end.SetRoadTypes(last.GetRoadTypes());
  last = std::move(end);

  Route route;
  route.SetRouteSegments(std::move(segments));
  route.SetSubroutes(std::move(subroutes), checkpoints.GetPassedIdx());
  route.SetWarnings(std::move(gates));
  return route;
}
}  // namespace hvv
