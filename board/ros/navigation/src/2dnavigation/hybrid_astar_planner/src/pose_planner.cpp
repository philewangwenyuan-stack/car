// Carlike pose connector and bounded sampling fallback using the existing OMPL dependency.
#include <nav_core/base_global_planner.h>
#include <nav_core/maneuver_planner.h>
#include <costmap_2d/costmap_2d_ros.h>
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
class PosePlanner : public nav_core::BaseGlobalPlanner, public nav_core::ManeuverPlanner {
  costmap_2d::Costmap2DROS* map_=nullptr;
  ros::Publisher publisher_;
  double radius_=1.22, planning_time_=1.5;
  double min_maneuver_leg_=0.45;
  bool carlike_maneuvers_{false};
  std::string frame_;
  static double yaw(const geometry_msgs::Quaternion& q) {
    return std::atan2(2*(q.w*q.z+q.x*q.y),1-2*(q.y*q.y+q.z*q.z));
  }
  bool valid(const ob::State* state) const {
    const auto* s=state->as<ob::SE2StateSpace::StateType>();
    const double x=s->getX(),y=s->getY(),a=s->getYaw();
    if(!std::isfinite(x)||!std::isfinite(y)||!std::isfinite(a)) return false;
    auto* grid=map_->getCostmap();
    std::vector<geometry_msgs::Point> footprint=map_->getRobotFootprint();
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
private:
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
    bool try_forward_again = false;
    for (int phase = try_backing ? 1 : 0; phase < (try_backing ? 2 : 3); ++phase) {
      if (phase == 2 && !try_forward_again) break;
      const int attempt = phase == 1 ? 1 : 0;
      ob::StateSpacePtr space;
      if(!attempt)space=std::make_shared<ob::DubinsStateSpace>(radius_,false);
      else space=std::make_shared<ob::ReedsSheppStateSpace>(radius_);
      auto* grid=map_->getCostmap();ob::RealVectorBounds bounds(2);
      bounds.setLow(0,grid->getOriginX());bounds.setLow(1,grid->getOriginY());
      bounds.setHigh(0,grid->getOriginX()+grid->getSizeInMetersX());bounds.setHigh(1,grid->getOriginY()+grid->getSizeInMetersY());
      space->as<ob::SE2StateSpace>()->setBounds(bounds);
      og::SimpleSetup setup(space);auto si=setup.getSpaceInformation();
      setup.setStateValidityChecker([this](const ob::State* s){return valid(s);});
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
        if (!valid(item)) return false;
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
      nav_msgs::Path message;message.header.frame_id=frame_;message.header.stamp=ros::Time::now();message.poses=plan;publisher_.publish(message);
      return true;
    }
    return false;
  }
};
}
PLUGINLIB_EXPORT_CLASS(hybrid_astar_planner::PosePlanner,nav_core::BaseGlobalPlanner)
