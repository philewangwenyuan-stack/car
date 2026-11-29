// Carlike pose connector and bounded sampling fallback using the existing OMPL dependency.
#include <nav_core/base_global_planner.h>
#include <costmap_2d/costmap_2d_ros.h>
#include <pluginlib/class_list_macros.h>
#include <nav_msgs/Path.h>
#include <ompl/base/spaces/DubinsStateSpace.h>
#include <ompl/base/spaces/ReedsSheppStateSpace.h>
#include <ompl/geometric/SimpleSetup.h>
#include <ompl/geometric/planners/rrt/RRTConnect.h>
#include <algorithm>
#include <cmath>
#include <memory>
namespace ob=ompl::base;
namespace og=ompl::geometric;
namespace hybrid_astar_planner {
class PosePlanner : public nav_core::BaseGlobalPlanner {
  costmap_2d::Costmap2DROS* map_=nullptr;
  ros::Publisher publisher_;
  double radius_=1.22, planning_time_=1.5;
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
    nh.param("min_turning_radius",radius_,1.22);nh.param("planning_time",planning_time_,1.5);
    if(radius_<=0 || planning_time_<=0) throw std::runtime_error("invalid pose planner settings");
    publisher_=nh.advertise<nav_msgs::Path>("plan",1);
  }
  bool makePlan(const geometry_msgs::PoseStamped& start,const geometry_msgs::PoseStamped& goal,
                std::vector<geometry_msgs::PoseStamped>& plan) override {
    plan.clear();if(!map_||start.header.frame_id!=frame_||goal.header.frame_id!=frame_)return false;
    boost::unique_lock<costmap_2d::Costmap2D::mutex_t> lock(*map_->getCostmap()->getMutex());
    for(int attempt=0;attempt<2;++attempt) {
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
      setup.setStartAndGoalStates(from,to,1e-6);setup.setup();
      og::PathGeometric path(si);
      if(si->checkMotion(from.get(),to.get())) {path.append(from.get());path.append(to.get());}
      else {
        if(!attempt)continue;
        setup.setPlanner(std::make_shared<og::RRTConnect>(si));
        if(!setup.solve(planning_time_)||!setup.haveExactSolutionPath()) { ROS_WARN("PosePlanner could not find a collision-free carlike connection"); return false; }
        path=setup.getSolutionPath();
      }
      path.interpolate(std::max(2u,static_cast<unsigned int>(std::ceil(path.length()/.05))+1));
      for(const auto* item:path.getStates()) {
        if(!valid(item)){ROS_WARN("PosePlanner interpolated path violates footprint constraint");plan.clear();break;}
        const auto* s=item->as<ob::SE2StateSpace::StateType>();geometry_msgs::PoseStamped p;
        p.header.frame_id=frame_;p.header.stamp=ros::Time::now();p.pose.position.x=s->getX();p.pose.position.y=s->getY();
        p.pose.orientation.z=std::sin(s->getYaw()/2);p.pose.orientation.w=std::cos(s->getYaw()/2);plan.push_back(p);
      }
      if(plan.empty())continue;
      plan.front()=start;plan.back()=goal;
      nav_msgs::Path message;message.header.frame_id=frame_;message.header.stamp=ros::Time::now();message.poses=plan;publisher_.publish(message);
      return true;
    }
    return false;
  }
};
}
PLUGINLIB_EXPORT_CLASS(hybrid_astar_planner::PosePlanner,nav_core::BaseGlobalPlanner)
