// Carlike pose connector and bounded sampling fallback using the existing OMPL dependency.
#include <nav_core/base_global_planner.h>
#include <nav_core/maneuver_planner.h>
#include <nav_core/waypoint_planner.h>
#include <costmap_2d/costmap_2d_ros.h>
#include <hybrid_astar_planner/pose_preflight.h>
#include <pluginlib/class_list_macros.h>
#include <nav_msgs/Path.h>
#include <ompl/base/spaces/DubinsStateSpace.h>
#include <ompl/base/spaces/ReedsSheppStateSpace.h>
#include <ompl/geometric/SimpleSetup.h>
#include <ompl/geometric/planners/rrt/RRTConnect.h>
#include <algorithm>
#include <cmath>
#include <iterator>
#include <limits>
#include <memory>
namespace ob=ompl::base;
namespace og=ompl::geometric;
namespace hybrid_astar_planner {
class PosePlanner : public nav_core::BaseGlobalPlanner, public nav_core::ManeuverPlanner,
                    public nav_core::WaypointPlanner {
  costmap_2d::Costmap2DROS* map_=nullptr;
  ros::Publisher publisher_;
  double radius_=1.22, planning_time_=1.5;
  double min_maneuver_leg_=0.45;
  bool carlike_maneuvers_{false};
  std::string frame_;
  static double yaw(const geometry_msgs::Quaternion& q) {
    return std::atan2(2*(q.w*q.z+q.x*q.y),1-2*(q.y*q.y+q.z*q.z));
  }
  friend class PosePreflight;
  static bool valid(costmap_2d::Costmap2D* grid,
                    std::vector<geometry_msgs::Point> footprint,
                    double x, double y, double a) {
    if(!std::isfinite(x)||!std::isfinite(y)||!std::isfinite(a)) return false;
    if(footprint.size()<3) return false;
    double minx=x,maxx=x,miny=y,maxy=y;
    for(auto& p:footprint) {
      const double px=x+std::cos(a)*p.x-std::sin(a)*p.y;
      p.y=y+std::sin(a)*p.x+std::cos(a)*p.y; p.x=px;
      minx=std::min(minx,p.x);maxx=std::max(maxx,p.x);
      miny=std::min(miny,p.y);maxy=std::max(maxy,p.y);
    }
    unsigned int ix0,iy0,ix1,iy1;
    if(!grid->worldToMap(minx,miny,ix0,iy0)||!grid->worldToMap(maxx,maxy,ix1,iy1))return false;
    for(unsigned int ix=ix0;ix<=ix1;++ix) for(unsigned int iy=iy0;iy<=iy1;++iy) {
      double px,py;grid->mapToWorld(ix,iy,px,py);bool inside=false;
      for(size_t i=0,j=footprint.size()-1;i<footprint.size();j=i++) {
        const auto& p=footprint[i];const auto& q=footprint[j];
        if(((p.y>py)!=(q.y>py))&&(px<(q.x-p.x)*(py-p.y)/(q.y-p.y)+p.x))inside=!inside;
      }
      if(inside && grid->getCost(ix,iy)>=costmap_2d::INSCRIBED_INFLATED_OBSTACLE)return false;
    }
    return true;
  }
public:
  PosePlanner()=default;
  void initialize(std::string name,costmap_2d::Costmap2DROS* map) override {
    map_=map;frame_=map->getGlobalFrameID();ros::NodeHandle nh("~/"+name);
    ros::NodeHandle("~").param("carlike_maneuvers", carlike_maneuvers_, false);
    nh.param("min_turning_radius",radius_,1.22);nh.param("planning_time",planning_time_,1.5);
    nh.param("min_maneuver_leg", min_maneuver_leg_, 0.45);
    if(!std::isfinite(radius_) || !std::isfinite(planning_time_) ||
       !std::isfinite(min_maneuver_leg_) || radius_<=0 || planning_time_<=0 ||
       min_maneuver_leg_<=0) throw std::runtime_error("invalid pose planner settings");
    publisher_=nh.advertise<nav_msgs::Path>("plan",1);
  }
  bool makePlan(const geometry_msgs::PoseStamped& start,const geometry_msgs::PoseStamped& goal,
                std::vector<geometry_msgs::PoseStamped>& plan) override {
    return planRoute(start, goal, plan, false);
  }
  bool makeManeuverPlan(const geometry_msgs::PoseStamped& start, const geometry_msgs::PoseStamped& goal,
                        std::vector<geometry_msgs::PoseStamped>& plan) override {
    return planRoute(start, goal, plan, true);
  }
  bool makeDockingPlan(const geometry_msgs::PoseStamped& start, const geometry_msgs::PoseStamped& goal,
                       std::vector<geometry_msgs::PoseStamped>& plan) override {
    return planRoute(start, goal, plan, false, true);
  }
  bool makeWaypointPlan(const geometry_msgs::PoseStamped& start,
                        const std::vector<geometry_msgs::PoseStamped>& vias,
                        const geometry_msgs::PoseStamped& goal,
                        std::vector<geometry_msgs::PoseStamped>& plan,
                        bool prefer_maneuver) override {
    if (!map_ || start.header.frame_id != frame_ || goal.header.frame_id != frame_) return false;
    auto* grid = map_->getCostmap();
    boost::unique_lock<costmap_2d::Costmap2D::mutex_t> lock(*grid->getMutex());
    if (!planVia(grid, map_->getRobotFootprint(), start, vias, goal, 4.0, plan, prefer_maneuver)) return false;
    nav_msgs::Path message;
    message.header.frame_id = frame_;
    message.header.stamp = ros::Time::now();
    message.poses = plan;
    publisher_.publish(message);
    return true;
  }
private:
  bool planVia(costmap_2d::Costmap2D* grid, const std::vector<geometry_msgs::Point>& footprint,
               const geometry_msgs::PoseStamped& start,
               const std::vector<geometry_msgs::PoseStamped>& vias,
               const geometry_msgs::PoseStamped& goal, double seconds,
               std::vector<geometry_msgs::PoseStamped>& plan, bool prefer_maneuver = false) const {
    plan.clear();
    const auto deadline = ros::SteadyTime::now() + ros::WallDuration(seconds);
    std::vector<geometry_msgs::PoseStamped> points{start};
    for (const auto& via : vias) {
      if (via.header.frame_id != frame_) return false;
      if (std::hypot(via.pose.position.x - points.back().pose.position.x,
                     via.pose.position.y - points.back().pose.position.y) > 1e-4) points.push_back(via);
    }
    if (points.size() > 1 && std::hypot(goal.pose.position.x - points.back().pose.position.x,
                                        goal.pose.position.y - points.back().pose.position.y) <= 1e-4) {
      points.pop_back();
    }
    points.push_back(goal);
    double minimum_length = 0.0;
    for (std::size_t i = 1; i < points.size(); ++i) {
      minimum_length += std::hypot(points[i].pose.position.x - points[i - 1].pose.position.x,
                                   points[i].pose.position.y - points[i - 1].pose.position.y);
    }
    double best_cost = std::numeric_limits<double>::infinity();
    // Every join uses the same SE(2) pose for both adjacent pieces. Try geometric tangents
    // independent of the authored heading, which is only enforced at the terminal stop.
    for (int strategy = 0; strategy < 4 && ros::SteadyTime::now() < deadline; ++strategy) {
      std::vector<geometry_msgs::PoseStamped> route;
      for (std::size_t i = 1; i + 1 < points.size(); ++i) {
        const auto& previous = points[i - 1].pose.position;
        const auto& current = points[i].pose.position;
        const auto& next = points[i + 1].pose.position;
        const double incoming = std::atan2(current.y - previous.y, current.x - previous.x);
        const double outgoing = std::atan2(next.y - current.y, next.x - current.x);
        const double tangent = incoming + 0.5 * std::remainder(outgoing - incoming, 2.0 * M_PI);
        const double heading = strategy == 1 ? incoming : strategy == 2 ? outgoing :
            tangent + (strategy == 3 ? M_PI : 0.0);
        points[i].pose.orientation.z = std::sin(heading / 2.0);
        points[i].pose.orientation.w = std::cos(heading / 2.0);
      }
      PosePlanner connector;
      connector.frame_ = frame_;
      connector.radius_ = radius_;
      connector.min_maneuver_leg_ = min_maneuver_leg_;
      connector.carlike_maneuvers_ = carlike_maneuvers_;
      bool connected = true;
      for (std::size_t i = 1; i < points.size(); ++i) {
        const double remaining = (deadline - ros::SteadyTime::now()).toSec();
        connector.planning_time_ = std::min({planning_time_, remaining, seconds / (points.size() - 1)});
        std::vector<geometry_msgs::PoseStamped> piece;
        if (remaining <= 0.0 ||
            !connector.planOnGrid(grid, footprint, points[i - 1], points[i], piece,
                                  prefer_maneuver && i == 1, false)) {
          connected = false;
          break;
        }
        route.insert(route.end(), route.empty() ? piece.begin() : std::next(piece.begin()), piece.end());
      }
      if (!connected) continue;
      double cost = 0.0;
      int previous_gear = 0;
      for (std::size_t i = 1; i < route.size(); ++i) {
        const auto& previous = route[i - 1].pose;
        const double dx = route[i].pose.position.x - previous.position.x;
        const double dy = route[i].pose.position.y - previous.position.y;
        const double length = std::hypot(dx, dy);
        if (length < 1e-6) continue;
        const double heading = yaw(previous.orientation);
        const int gear = dx * std::cos(heading) + dy * std::sin(heading) >= 0 ? 1 : -1;
        cost += length * (gear > 0 ? 1.0 : 1.15);
        if (previous_gear != 0 && gear != previous_gear) cost += 0.4;
        previous_gear = gear;
      }
      if (cost < best_cost) {
        best_cost = cost;
        plan.swap(route);
      }
      if (points.size() <= 2 || best_cost <= minimum_length + 0.02) break;
    }
    return !plan.empty();
  }
  bool findManeuver(const ob::SpaceInformationPtr& si, const ob::State* from,
                    const ob::State* to, og::PathGeometric& best) const {
    auto* reeds = si->getStateSpace()->as<ob::ReedsSheppStateSpace>();
    const auto* start = from->as<ob::SE2StateSpace::StateType>();
    const double yaw = start->getYaw();
    const auto deadline = ros::SteadyTime::now() + ros::WallDuration(planning_time_);
    double best_cost = std::numeric_limits<double>::infinity();
    const auto consider = [&](const ob::State* intermediate) {
      std::vector<double> legs;
      const auto append = [&](const ob::State* a, const ob::State* b) {
        for (double part : reeds->reedsShepp(a, b).length_) {
          if (std::abs(part) < 1e-8) continue;
          if (!legs.empty() && legs.back() * part > 0.0) legs.back() += part * radius_;
          else legs.push_back(part * radius_);
        }
      };
      if (intermediate) append(from, intermediate);
      append(intermediate ? intermediate : from, to);
      double cost = 0.0;
      bool has_reverse = false;
      for (double length : legs) {
        if (std::abs(length) < min_maneuver_leg_) return;
        has_reverse = has_reverse || length < 0.0;
        cost += std::abs(length) * (length < 0.0 ? 1.15 : 1.0);
      }
      if (!has_reverse || legs.size() > 4) return;
      cost += 0.4 * (legs.size() - 1);
      if (cost >= best_cost) return;
      if (intermediate && (!si->isValid(intermediate) || !si->checkMotion(from, intermediate))) return;
      if (!si->checkMotion(intermediate ? intermediate : from, to)) return;
      best.clear();
      best.append(from);
      if (intermediate) best.append(intermediate);
      best.append(to);
      best_cost = cost;
    };
    consider(nullptr);
    ob::ScopedState<ob::SE2StateSpace> approach(si->getStateSpace());
    // Sample reverse arcs in a local region, then assess each complete route to the original goal.
    // Sampling by the configured useful leg length and curvature avoids fixed straight pullbacks.
    for (unsigned i = 2; i <= 6 && ros::SteadyTime::now() < deadline; ++i) {
      const double distance = -min_maneuver_leg_ * i / 2.0;
      for (double fraction : {0.0, -0.5, 0.5, -1.0, 1.0}) {
        if (ros::SteadyTime::now() >= deadline) break;
        const double curvature = fraction / radius_;
        const double theta = yaw + curvature * distance;
        const double dx = curvature == 0.0 ? distance * std::cos(yaw) :
                                          (std::sin(theta) - std::sin(yaw)) / curvature;
        const double dy = curvature == 0.0 ? distance * std::sin(yaw) :
                                          (std::cos(yaw) - std::cos(theta)) / curvature;
        approach->setXY(start->getX() + dx, start->getY() + dy);
        approach->setYaw(std::remainder(theta, 2.0 * M_PI));
        consider(approach.get());
      }
    }
    return best.getStateCount() >= 2;
  }

  bool planRoute(const geometry_msgs::PoseStamped& start, const geometry_msgs::PoseStamped& goal,
                 std::vector<geometry_msgs::PoseStamped>& plan, bool try_backing, bool docking = false) {
    plan.clear();if(!map_||start.header.frame_id!=frame_||goal.header.frame_id!=frame_)return false;
    boost::unique_lock<costmap_2d::Costmap2D::mutex_t> lock(*map_->getCostmap()->getMutex());
    if (!planOnGrid(map_->getCostmap(), map_->getRobotFootprint(), start, goal,
                    plan, try_backing, docking)) return false;
    nav_msgs::Path message;message.header.frame_id=frame_;message.header.stamp=ros::Time::now();message.poses=plan;publisher_.publish(message);
    return true;
  }

  bool planOnGrid(costmap_2d::Costmap2D* grid, const std::vector<geometry_msgs::Point>& footprint,
                  const geometry_msgs::PoseStamped& start, const geometry_msgs::PoseStamped& goal,
                  std::vector<geometry_msgs::PoseStamped>& plan, bool try_backing, bool docking) const {
    const auto valid_state = [&](const ob::State* state) {
      const auto* pose = state->as<ob::SE2StateSpace::StateType>();
      return valid(grid, footprint, pose->getX(), pose->getY(), pose->getYaw());
    };
    bool try_forward_again = false;
    for (int phase = try_backing ? 1 : 0; phase < (try_backing ? 2 : 3); ++phase) {
      if (phase == 2 && !try_forward_again) break;
      const int attempt = phase == 1 ? 1 : 0;
      ob::StateSpacePtr space;
      if(!attempt)space=std::make_shared<ob::DubinsStateSpace>(radius_,false);
      else space=std::make_shared<ob::ReedsSheppStateSpace>(radius_);
      ob::RealVectorBounds bounds(2);
      bounds.setLow(0,grid->getOriginX());bounds.setLow(1,grid->getOriginY());
      bounds.setHigh(0,grid->getOriginX()+grid->getSizeInMetersX());bounds.setHigh(1,grid->getOriginY()+grid->getSizeInMetersY());
      space->as<ob::SE2StateSpace>()->setBounds(bounds);
      og::SimpleSetup setup(space);auto si=setup.getSpaceInformation();
      setup.setStateValidityChecker(valid_state);
      si->setStateValidityCheckingResolution(std::min(.01,.025/space->getMaximumExtent()));
      ob::ScopedState<ob::SE2StateSpace> from(space),to(space);
      from->setXY(start.pose.position.x,start.pose.position.y);from->setYaw(yaw(start.pose.orientation));
      to->setXY(goal.pose.position.x,goal.pose.position.y);to->setYaw(yaw(goal.pose.orientation));
      if(!si->isValid(from.get())||!si->isValid(to.get())) {
        ROS_WARN_STREAM("PosePlanner blocked endpoint: start=" << from->getX() << "," << from->getY() << "," << from->getYaw() << " valid=" << si->isValid(from.get()) << " goal=" << to->getX() << "," << to->getY() << "," << to->getYaw() << " valid=" << si->isValid(to.get()));
        return false;
      }
      if (phase == 0 && carlike_maneuvers_ && !docking) {
        ob::ReedsSheppStateSpace reeds(radius_);
        const double shortest = reeds.distance(from.get(), to.get());
        // Check a short multi-point route before sending the vehicle on a long forward loop.
        if (shortest < 3.0 && space->distance(from.get(), to.get()) > shortest + 1.0) {
          try_forward_again = true;
          continue;
        }
      }
      setup.setStartAndGoalStates(from,to,1e-6);setup.setup();
      og::PathGeometric path(si);
      if (try_backing || (phase == 1 && try_forward_again)) {
        if (!findManeuver(si, from.get(), to.get(), path)) {
          ROS_WARN_THROTTLE(1.0, "PosePlanner found no collision-free maneuver with usable gear segments");
          continue;
        }
      } else if(si->checkMotion(from.get(),to.get())) {path.append(from.get());path.append(to.get());}
      else {
        if(!attempt)continue;
        setup.setPlanner(std::make_shared<og::RRTConnect>(si));
        if(!setup.solve(planning_time_)||!setup.haveExactSolutionPath()) {
          ROS_WARN("PosePlanner could not find a collision-free carlike connection");
          continue;
        }
        path=setup.getSolutionPath();
      }
      const auto append_pose = [&](const ob::State* item) {
        if (!valid_state(item)) return false;
        const auto* s=item->as<ob::SE2StateSpace::StateType>();geometry_msgs::PoseStamped p;
        p.header.frame_id=frame_;p.header.stamp=ros::Time::now();p.pose.position.x=s->getX();p.pose.position.y=s->getY();
        p.pose.orientation.z=std::sin(s->getYaw()/2);p.pose.orientation.w=std::cos(s->getYaw()/2);plan.push_back(p);
        return true;
      };
      bool valid_path = append_pose(path.getState(0));
      ob::ScopedState<> sample(space);
      for (std::size_t edge = 1; valid_path && edge < path.getStateCount(); ++edge) {
        const auto* a = path.getState(edge - 1);
        const auto* b = path.getState(edge);
        const auto sample_segment = [&](double start_t, double end_t, double meters) {
          const auto steps = std::max(1u, static_cast<unsigned int>(std::ceil(meters / 0.025)));
          for (unsigned i = 1; i <= steps; ++i) {
            space->interpolate(a, b, start_t + (end_t - start_t) * i / steps, sample.get());
            if (!append_pose(sample.get())) return false;
          }
          return true;
        };
        if (attempt == 0) {
          valid_path = sample_segment(0.0, 1.0, space->distance(a, b));
        } else {
          // Keep the exact Reeds–Shepp direction changes in the sampled path.
          const auto rs = space->as<ob::ReedsSheppStateSpace>()->reedsShepp(a, b);
          double length = 0.0;
          for (double signed_part : rs.length_) {
            const double part = std::abs(signed_part);
            if (part < 1e-9) continue;
            valid_path = sample_segment(length / rs.length(), (length + part) / rs.length(), part * radius_);
            if (!valid_path) break;
            length += part;
          }
        }
      }
      if (!valid_path || plan.empty()) { plan.clear(); continue; }
      if (docking) {
        const double direct = std::hypot(from->getX() - to->getX(), from->getY() - to->getY());
        if (path.length() > direct + 0.60) {
          plan.clear();
          continue;
        }
        int direction = 0;
        for (std::size_t i = 1; i < plan.size(); ++i) {
          const auto& a = plan[i - 1].pose;
          const auto& b = plan[i].pose.position;
          const double theta = yaw(a.orientation);
          const double step = (b.x - a.position.x) * std::cos(theta) +
                              (b.y - a.position.y) * std::sin(theta);
          if (std::abs(step) < 1e-6) continue;
          const int sign = step > 0.0 ? 1 : -1;
          if (direction != 0 && direction != sign) {
            ROS_WARN("Docking requires a continuous single-direction approach");
            plan.clear();
            return false;
          }
          direction = sign;
        }
      }
      plan.front()=start;plan.back()=goal;
      return true;
    }
    return false;
  }
};

PosePreflight::PosePreflight(const ros::NodeHandle& navigation) {
  ros::NodeHandle global(navigation, "global_costmap");
  ros::NodeHandle inflation(global, "inflation_layer");
  ros::NodeHandle static_layer(global, "static_layer");
  ros::NodeHandle planner(navigation, "PosePlanner");
  if (global.hasParam("footprint")) footprint_ = costmap_2d::makeFootprintFromParams(global);
  double padding;
  global.param("footprint_padding", padding, 0.01);
  costmap_2d::padFootprint(footprint_, padding);
  planner.param("min_turning_radius", radius_, 1.22);
  planner.param("planning_time", planning_time_, 1.5);
  planner.param("min_maneuver_leg", min_maneuver_leg_, 0.45);
  navigation.param("carlike_maneuvers", maneuvers_, false);
  inflation.param("enabled", inflation_enabled_, true);
  inflation.param("inflation_radius", inflation_radius_, 0.5);
  static_layer.param("track_unknown_space", track_unknown_, true);
  static_layer.param("lethal_cost_threshold", lethal_threshold_, 100);
  static_layer.param("unknown_cost_value", unknown_value_, -1);
}

bool PosePreflight::buildStaticCostmap(const nav_msgs::OccupancyGrid& map,
                                      costmap_2d::Costmap2D& grid, std::string& error) const {
  const auto& info = map.info;
  if (footprint_.size() < 3 || !std::isfinite(radius_) || radius_ <= 0.0 ||
      !std::isfinite(planning_time_) || planning_time_ <= 0.0 ||
      !std::isfinite(min_maneuver_leg_) || min_maneuver_leg_ <= 0.0 ||
      !std::isfinite(inflation_radius_) || inflation_radius_ < 0.0) {
    error = "车式全局规划参数或车身轮廓缺失或无效";
    return false;
  }
  if (!std::isfinite(info.resolution) || info.resolution <= 0 ||
      info.width == 0 || info.height == 0 ||
      map.data.size() != static_cast<std::size_t>(info.width) * info.height ||
      !std::isfinite(info.origin.position.x) || !std::isfinite(info.origin.position.y) ||
      std::abs(PosePlanner::yaw(info.origin.orientation)) > 1e-6) {
    error = "地图栅格参数无效或原点有旋转，无法按导航代价地图验证";
    return false;
  }
  grid.resizeMap(info.width, info.height, info.resolution, info.origin.position.x, info.origin.position.y);
  auto* cells = grid.getCharMap();
  for (std::size_t i = 0; i < map.data.size(); ++i) {
    const auto value = static_cast<unsigned char>(map.data[i]);
    if (value == static_cast<unsigned char>(unknown_value_)) {
      cells[i] = track_unknown_ ? costmap_2d::NO_INFORMATION : costmap_2d::FREE_SPACE;
    } else {
      cells[i] = value >= std::max(0, std::min(100, lethal_threshold_)) ?
          costmap_2d::LETHAL_OBSTACLE : costmap_2d::FREE_SPACE;
    }
  }
  if (!inflation_enabled_) return true;
  double inscribed, circumscribed;
  costmap_2d::calculateMinAndMaxDistances(footprint_, inscribed, circumscribed);
  // Only inflation costs at or above the footprint collision threshold are needed.
  const double radius = std::min(inscribed / info.resolution,
                                 std::ceil(inflation_radius_ / info.resolution));
  const int max_offset = static_cast<int>(
      std::min(std::floor(radius), static_cast<double>(std::max(info.width, info.height))));
  for (int y = 0; y < static_cast<int>(info.height); ++y) {
    for (int x = 0; x < static_cast<int>(info.width); ++x) {
      if (grid.getCost(x, y) != costmap_2d::LETHAL_OBSTACLE) continue;
      if ((x == 0 || grid.getCost(x - 1, y) == costmap_2d::LETHAL_OBSTACLE) &&
          (x + 1 == static_cast<int>(info.width) || grid.getCost(x + 1, y) == costmap_2d::LETHAL_OBSTACLE) &&
          (y == 0 || grid.getCost(x, y - 1) == costmap_2d::LETHAL_OBSTACLE) &&
          (y + 1 == static_cast<int>(info.height) || grid.getCost(x, y + 1) == costmap_2d::LETHAL_OBSTACLE)) continue;
      for (int dy = std::max(-max_offset, -y);
           dy <= std::min(max_offset, static_cast<int>(info.height) - y - 1); ++dy) {
        const int span = static_cast<int>(std::sqrt(radius * radius - double(dy) * dy));
        for (int dx = std::max(-span, -x);
             dx <= std::min(span, static_cast<int>(info.width) - x - 1); ++dx) {
          if (grid.getCost(x + dx, y + dy) < costmap_2d::INSCRIBED_INFLATED_OBSTACLE) {
            grid.setCost(x + dx, y + dy, costmap_2d::INSCRIBED_INFLATED_OBSTACLE);
          }
        }
      }
    }
  }
  return true;
}

bool PosePreflight::poseIsFree(costmap_2d::Costmap2D& grid,
                              const geometry_msgs::PoseStamped& pose) const {
  return PosePlanner::valid(&grid, footprint_, pose.pose.position.x, pose.pose.position.y,
                            PosePlanner::yaw(pose.pose.orientation));
}

bool PosePreflight::connects(costmap_2d::Costmap2D& grid, const geometry_msgs::PoseStamped& start,
                             const geometry_msgs::PoseStamped& goal, double search_seconds,
                             const std::vector<geometry_msgs::PoseStamped>& vias) const {
  PosePlanner planner;
  planner.frame_ = "map";
  planner.radius_ = radius_;
  planner.planning_time_ = std::min(planning_time_, search_seconds);
  planner.min_maneuver_leg_ = min_maneuver_leg_;
  planner.carlike_maneuvers_ = maneuvers_;
  std::vector<geometry_msgs::PoseStamped> plan;
  if (!vias.empty()) return planner.planVia(&grid, footprint_, start, vias, goal,
                                             std::min(search_seconds, 4.0), plan);
  return planner.planOnGrid(&grid, footprint_, start, goal, plan, false, false);
}
}
PLUGINLIB_EXPORT_CLASS(hybrid_astar_planner::PosePlanner,nav_core::BaseGlobalPlanner)
