/*********************************************************************
 *
 * Software License Agreement (BSD License)
 *
 *  Copyright (c) 2008, 2013, Willow Garage, Inc.
 *  All rights reserved.
 *
 *  Redistribution and use in source and binary forms, with or without
 *  modification, are permitted provided that the following conditions
 *  are met:
 *
 *   * Redistributions of source code must retain the above copyright
 *     notice, this list of conditions and the following disclaimer.
 *   * Redistributions in binary form must reproduce the above
 *     copyright notice, this list of conditions and the following
 *     disclaimer in the documentation and/or other materials provided
 *     with the distribution.
 *   * Neither the name of Willow Garage, Inc. nor the names of its
 *     contributors may be used to endorse or promote products derived
 *     from this software without specific prior written permission.
 *
 *  THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 *  "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
 *  LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS
 *  FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
 *  COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT,
 *  INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING,
 *  BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 *  LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
 *  CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT
 *  LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN
 *  ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 *  POSSIBILITY OF SUCH DAMAGE.
 *
 * Author: Eitan Marder-Eppstein
 *         David V. Lu!!
 *********************************************************************/
#include <global_planner/planner_core.h>
#include <pluginlib/class_list_macros.hpp>
#include <costmap_2d/cost_values.h>
#include <costmap_2d/costmap_2d.h>

#include <global_planner/dijkstra.h>
#include <global_planner/astar.h>
#include <global_planner/grid_path.h>
#include <global_planner/gradient_path.h>
#include <global_planner/quadratic_calculator.h>

//register this planner as a BaseGlobalPlanner plugin
PLUGINLIB_EXPORT_CLASS(global_planner::GlobalPlanner, nav_core::BaseGlobalPlanner)

namespace global_planner {

void GlobalPlanner::outlineMap(unsigned char* costarr, int nx, int ny, unsigned char value) {
    unsigned char* pc = costarr;
    for (int i = 0; i < nx; i++)
        *pc++ = value;
    pc = costarr + (ny - 1) * nx;
    for (int i = 0; i < nx; i++)
        *pc++ = value;
    pc = costarr;
    for (int i = 0; i < ny; i++, pc += nx)
        *pc = value;
    pc = costarr + nx - 1;
    for (int i = 0; i < ny; i++, pc += nx)
        *pc = value;
}

GlobalPlanner::GlobalPlanner() :
        costmap_(NULL), initialized_(false), allow_unknown_(true),
        p_calc_(NULL), planner_(NULL), path_maker_(NULL), orientation_filter_(NULL),
        potential_array_(NULL),
        bezier_smoothness_(0.6), 
        bezier_min_key_distance_(0.3), bezier_angle_threshold_(0.3), 
        bezier_points_per_segment_(10),
        smoothing_method_(1),
        bspline_degree_(3), bspline_min_key_distance_(0.3),
        bspline_angle_threshold_(0.5), bspline_points_per_segment_(10),
        bspline_boundary_condition_(0) {
}

GlobalPlanner::GlobalPlanner(std::string name, costmap_2d::Costmap2D* costmap, std::string frame_id) :
        GlobalPlanner() {
    //initialize the planner
    initialize(name, costmap, frame_id);
}

GlobalPlanner::~GlobalPlanner() {
    if (p_calc_)
        delete p_calc_;
    if (planner_)
        delete planner_;
    if (path_maker_)
        delete path_maker_;
    if (dsrv_)
        delete dsrv_;
}

void GlobalPlanner::initialize(std::string name, costmap_2d::Costmap2DROS* costmap_ros) {
    initialize(name, costmap_ros->getCostmap(), costmap_ros->getGlobalFrameID());
}

void GlobalPlanner::initialize(std::string name, costmap_2d::Costmap2D* costmap, std::string frame_id) {
    if (!initialized_) {
        ros::NodeHandle private_nh("~/" + name);
        costmap_ = costmap;
        frame_id_ = frame_id;

        unsigned int cx = costmap->getSizeInCellsX(), cy = costmap->getSizeInCellsY();

        private_nh.param("old_navfn_behavior", old_navfn_behavior_, false);
        if(!old_navfn_behavior_)
            convert_offset_ = 0.5;
        else
            convert_offset_ = 0.0;

        bool use_quadratic;
        private_nh.param("use_quadratic", use_quadratic, true);
        if (use_quadratic)
            p_calc_ = new QuadraticCalculator(cx, cy);
        else
            p_calc_ = new PotentialCalculator(cx, cy);

        bool use_dijkstra;
        private_nh.param("use_dijkstra", use_dijkstra, true);
        if (use_dijkstra)
        {
            DijkstraExpansion* de = new DijkstraExpansion(p_calc_, cx, cy);
            if(!old_navfn_behavior_)
                de->setPreciseStart(true);
            planner_ = de;
        }
        else
            planner_ = new AStarExpansion(p_calc_, cx, cy);

        bool use_grid_path;
        private_nh.param("use_grid_path", use_grid_path, false);
        if (use_grid_path)
            path_maker_ = new GridPath(p_calc_);
        else
            path_maker_ = new GradientPath(p_calc_);

        orientation_filter_ = new OrientationFilter();

        plan_pub_ = private_nh.advertise<nav_msgs::Path>("plan", 1);
        potential_pub_ = private_nh.advertise<nav_msgs::OccupancyGrid>("potential", 1);
        path_state_pub_ = private_nh.advertise<std_msgs::Bool>("get_path", 1);

        private_nh.param("allow_unknown", allow_unknown_, true);
        planner_->setHasUnknown(allow_unknown_);
        private_nh.param("planner_window_x", planner_window_x_, 0.0);
        private_nh.param("planner_window_y", planner_window_y_, 0.0);
        private_nh.param("default_tolerance", default_tolerance_, 0.2);
        private_nh.param("publish_scale", publish_scale_, 100);
        private_nh.param("outline_map", outline_map_, true);

        make_plan_srv_ = private_nh.advertiseService("make_plan", &GlobalPlanner::makePlanService, this);

        dsrv_ = new dynamic_reconfigure::Server<global_planner::GlobalPlannerConfig>(ros::NodeHandle("~/" + name));
        dynamic_reconfigure::Server<global_planner::GlobalPlannerConfig>::CallbackType cb =
                [this](auto& config, auto level){ reconfigureCB(config, level); };
        dsrv_->setCallback(cb);

        initialized_ = true;
    } else
        ROS_WARN("This planner has already been initialized, you can't call it twice, doing nothing");

}

void GlobalPlanner::reconfigureCB(global_planner::GlobalPlannerConfig& config, uint32_t level) {
    planner_->setLethalCost(config.lethal_cost);
    path_maker_->setLethalCost(config.lethal_cost);
    planner_->setNeutralCost(config.neutral_cost);
    planner_->setFactor(config.cost_factor);
    publish_potential_ = config.publish_potential;
    orientation_filter_->setMode(config.orientation_mode);
    orientation_filter_->setWindowSize(config.orientation_window_size);
    
    // Update smoothing method selector
    smoothing_method_ = config.smoothing_method;

    // Update Bezier smoothing parameters
    bezier_smoothness_ = config.bezier_smoothness;
    bezier_min_key_distance_ = config.bezier_min_key_distance;
    bezier_angle_threshold_ = config.bezier_angle_threshold;
    bezier_points_per_segment_ = config.bezier_points_per_segment;

    // Update B-spline smoothing parameters
    bspline_degree_ = config.bspline_degree;
    bspline_min_key_distance_ = config.bspline_min_key_distance;
    bspline_angle_threshold_ = config.bspline_angle_threshold;
    bspline_points_per_segment_ = config.bspline_points_per_segment;
    bspline_boundary_condition_ = config.bspline_boundary_condition;
}

void GlobalPlanner::clearRobotCell(const geometry_msgs::PoseStamped& global_pose, unsigned int mx, unsigned int my) {
    if (!initialized_) {
        ROS_ERROR(
                "This planner has not been initialized yet, but it is being used, please call initialize() before use");
        return;
    }

    //set the associated costs in the cost map to be free
    costmap_->setCost(mx, my, costmap_2d::FREE_SPACE);
}

bool GlobalPlanner::makePlanService(nav_msgs::GetPlan::Request& req, nav_msgs::GetPlan::Response& resp) {
    makePlan(req.start, req.goal, resp.plan.poses);

    resp.plan.header.stamp = ros::Time::now();
    resp.plan.header.frame_id = frame_id_;

    return true;
}

void GlobalPlanner::mapToWorld(double mx, double my, double& wx, double& wy) {
    wx = costmap_->getOriginX() + (mx+convert_offset_) * costmap_->getResolution();
    wy = costmap_->getOriginY() + (my+convert_offset_) * costmap_->getResolution();
}

bool GlobalPlanner::worldToMap(double wx, double wy, double& mx, double& my) {
    double origin_x = costmap_->getOriginX(), origin_y = costmap_->getOriginY();
    double resolution = costmap_->getResolution();

    if (wx < origin_x || wy < origin_y)
        return false;

    mx = (wx - origin_x) / resolution - convert_offset_;
    my = (wy - origin_y) / resolution - convert_offset_;

    if (mx < costmap_->getSizeInCellsX() && my < costmap_->getSizeInCellsY())
        return true;

    return false;
}

bool GlobalPlanner::makePlan(const geometry_msgs::PoseStamped& start, const geometry_msgs::PoseStamped& goal,
                           std::vector<geometry_msgs::PoseStamped>& plan) {
    return makePlan(start, goal, default_tolerance_, plan);
}

bool GlobalPlanner::makePlan(const geometry_msgs::PoseStamped& start, const geometry_msgs::PoseStamped& goal,
                           double tolerance, std::vector<geometry_msgs::PoseStamped>& plan) {
    boost::mutex::scoped_lock lock(mutex_);
    if (!initialized_) {
        ROS_ERROR(
                "This planner has not been initialized yet, but it is being used, please call initialize() before use");
        return false;
    }

    //clear the plan, just in case
    plan.clear();

    ros::NodeHandle n;
    std::string global_frame = frame_id_;

    //until tf can handle transforming things that are way in the past... we'll require the goal to be in our global frame
    if (goal.header.frame_id != global_frame) {
        ROS_ERROR(
                "The goal pose passed to this planner must be in the %s frame.  It is instead in the %s frame.", global_frame.c_str(), goal.header.frame_id.c_str());
        return false;
    }

    if (start.header.frame_id != global_frame) {
        ROS_ERROR(
                "The start pose passed to this planner must be in the %s frame.  It is instead in the %s frame.", global_frame.c_str(), start.header.frame_id.c_str());
        return false;
    }

    double wx = start.pose.position.x;
    double wy = start.pose.position.y;

    unsigned int start_x_i, start_y_i, goal_x_i, goal_y_i;
    double start_x, start_y, goal_x, goal_y;

    if (!costmap_->worldToMap(wx, wy, start_x_i, start_y_i)) {
        ROS_WARN_THROTTLE(1.0,
                "The robot's start position is off the global costmap. Planning will always fail, are you sure the robot has been properly localized?");
        return false;
    }
    if(old_navfn_behavior_){
        start_x = start_x_i;
        start_y = start_y_i;
    }else{
        worldToMap(wx, wy, start_x, start_y);
    }

    wx = goal.pose.position.x;
    wy = goal.pose.position.y;

    if (!costmap_->worldToMap(wx, wy, goal_x_i, goal_y_i)) {
        ROS_WARN_THROTTLE(1.0,
                "The goal sent to the global planner is off the global costmap. Planning will always fail to this goal.");
        return false;
    }
    if(old_navfn_behavior_){
        goal_x = goal_x_i;
        goal_y = goal_y_i;
    }else{
        worldToMap(wx, wy, goal_x, goal_y);
    }

    //clear the starting cell within the costmap because we know it can't be an obstacle
    clearRobotCell(start, start_x_i, start_y_i);

    int nx = costmap_->getSizeInCellsX(), ny = costmap_->getSizeInCellsY();

    //make sure to resize the underlying array that Navfn uses
    p_calc_->setSize(nx, ny);
    planner_->setSize(nx, ny);
    path_maker_->setSize(nx, ny);
    potential_array_ = new float[nx * ny];

    if(outline_map_)
        outlineMap(costmap_->getCharMap(), nx, ny, costmap_2d::LETHAL_OBSTACLE);

    bool found_legal = planner_->calculatePotentials(costmap_->getCharMap(), start_x, start_y, goal_x, goal_y,
                                                    nx * ny * 2, potential_array_);

    if(!old_navfn_behavior_)
        planner_->clearEndpoint(costmap_->getCharMap(), potential_array_, goal_x_i, goal_y_i, 2);
    if(publish_potential_)
        publishPotential(potential_array_);

    if (found_legal) {
        //extract the plan
        if (getPlanFromPotential(start_x, start_y, goal_x, goal_y, goal, plan)) {
            //make sure the goal we push on has the same timestamp as the rest of the plan
            geometry_msgs::PoseStamped goal_copy = goal;
            goal_copy.header.stamp = ros::Time::now();
            plan.push_back(goal_copy);
            std_msgs::Bool msg;
            msg.data = true;
            path_state_pub_.publish(msg);
        } else {
            ROS_ERROR("Failed to get a plan from potential when a legal potential was found. This shouldn't happen.");
            std_msgs::Bool msg;
            msg.data = false;
            path_state_pub_.publish(msg);
        }
    }else{
        ROS_ERROR_THROTTLE(5.0, "Failed to get a plan.");
        std_msgs::Bool msg;
        msg.data = false;
        path_state_pub_.publish(msg);
    }

    // add orientations if needed
    orientation_filter_->processPath(start, plan);

    //publish the plan for visualization purposes
    publishPlan(plan);
    delete[] potential_array_;
    return !plan.empty();
}

void GlobalPlanner::publishPlan(const std::vector<geometry_msgs::PoseStamped>& path) {
    if (!initialized_) {
        ROS_ERROR(
                "This planner has not been initialized yet, but it is being used, please call initialize() before use");
        return;
    }

    //create a message for the plan
    nav_msgs::Path gui_path;
    gui_path.poses.resize(path.size());

    gui_path.header.frame_id = frame_id_;
    gui_path.header.stamp = ros::Time::now();

    // Extract the plan in world co-ordinates, we assume the path is all in the same frame
    for (unsigned int i = 0; i < path.size(); i++) {
        gui_path.poses[i] = path[i];
    }

    plan_pub_.publish(gui_path);
}

bool GlobalPlanner::getPlanFromPotential(double start_x, double start_y, double goal_x, double goal_y,
                                      const geometry_msgs::PoseStamped& goal,
                                       std::vector<geometry_msgs::PoseStamped>& plan) {
    if (!initialized_) {
        ROS_ERROR(
                "This planner has not been initialized yet, but it is being used, please call initialize() before use");
        return false;
    }

    std::string global_frame = frame_id_;

    //clear the plan, just in case
    plan.clear();

    std::vector<std::pair<float, float> > path;

    if (!path_maker_->getPath(potential_array_, start_x, start_y, goal_x, goal_y, path)) {
        ROS_ERROR("NO PATH!");
        return false;
    }

    ros::Time plan_time = ros::Time::now();
    std::vector<geometry_msgs::PoseStamped> raw_plan;
    
    for (int i = path.size() -1; i>=0; i--) {
        std::pair<float, float> point = path[i];
        //convert the plan to world coordinates
        double world_x, world_y;
        mapToWorld(point.first, point.second, world_x, world_y);

        geometry_msgs::PoseStamped pose;
        pose.header.stamp = plan_time;
        pose.header.frame_id = global_frame;
        pose.pose.position.x = world_x;
        pose.pose.position.y = world_y;
        pose.pose.position.z = 0.0;
        pose.pose.orientation.x = 0.0;
        pose.pose.orientation.y = 0.0;
        pose.pose.orientation.z = 0.0;
        pose.pose.orientation.w = 1.0;
        raw_plan.push_back(pose);
    }
    
    // Apply path smoothing to the path (if enabled)
    // smoothing_method_: 0=None, 1=Bezier, 2=BSpline
    if (smoothing_method_ == 1) {
        smoothPathWithBezier(raw_plan, plan);
    } else if (smoothing_method_ == 2) {
        smoothPathWithBSpline(raw_plan, plan);
    } else {
        plan = raw_plan;
    }
    
    if(old_navfn_behavior_){
            plan.push_back(goal);
    }
    return !plan.empty();
}

void GlobalPlanner::publishPotential(float* potential)
{
    int nx = costmap_->getSizeInCellsX(), ny = costmap_->getSizeInCellsY();
    double resolution = costmap_->getResolution();
    nav_msgs::OccupancyGrid grid;
    // Publish Whole Grid
    grid.header.frame_id = frame_id_;
    grid.header.stamp = ros::Time::now();
    grid.info.resolution = resolution;

    grid.info.width = nx;
    grid.info.height = ny;

    double wx, wy;
    costmap_->mapToWorld(0, 0, wx, wy);
    grid.info.origin.position.x = wx - resolution / 2;
    grid.info.origin.position.y = wy - resolution / 2;
    grid.info.origin.position.z = 0.0;
    grid.info.origin.orientation.w = 1.0;

    grid.data.resize(nx * ny);

    float max = 0.0;
    for (unsigned int i = 0; i < grid.data.size(); i++) {
        float potential = potential_array_[i];
        if (potential < POT_HIGH) {
            if (potential > max) {
                max = potential;
            }
        }
    }

    for (unsigned int i = 0; i < grid.data.size(); i++) {
        if (potential_array_[i] >= POT_HIGH) {
            grid.data[i] = -1;
        } else {
            if (fabs(max) < DBL_EPSILON) {
                grid.data[i] = -1;
            } else {
                grid.data[i] = potential_array_[i] * publish_scale_ / max;
            }
        }
    }
    potential_pub_.publish(grid);
}

// ========== Bezier Curve Smoothing Functions ==========

geometry_msgs::Point GlobalPlanner::calculateBezierPoint(const std::vector<geometry_msgs::Point>& control_points, double t) {
    geometry_msgs::Point point;
    point.x = 0;
    point.y = 0;
    point.z = 0;
    
    int n = control_points.size() - 1;
    
    // De Casteljau's algorithm for Bezier curve
    for (int i = 0; i <= n; i++) {
        // Bernstein polynomial coefficient
        double coefficient = 1;
        for (int j = 1; j <= i; j++) {
            coefficient *= (n - j + 1) / (double)j;
        }
        coefficient *= pow(1 - t, n - i) * pow(t, i);
        
        point.x += coefficient * control_points[i].x;
        point.y += coefficient * control_points[i].y;
    }
    
    return point;
}

void GlobalPlanner::extractKeyPoints(const std::vector<geometry_msgs::PoseStamped>& plan,
                                     std::vector<geometry_msgs::Point>& key_points) {
    if (plan.empty()) {
        return;
    }
    
    // Always include start point
    geometry_msgs::Point start_point;
    start_point.x = plan[0].pose.position.x;
    start_point.y = plan[0].pose.position.y;
    start_point.z = 0;
    key_points.push_back(start_point);
    
    // Extract key points based on direction changes and distance
    for (size_t i = 1; i < plan.size() - 1; i++) {
        // Calculate direction change
        double dx1 = plan[i].pose.position.x - plan[i-1].pose.position.x;
        double dy1 = plan[i].pose.position.y - plan[i-1].pose.position.y;
        double dx2 = plan[i+1].pose.position.x - plan[i].pose.position.x;
        double dy2 = plan[i+1].pose.position.y - plan[i].pose.position.y;
        
        // Calculate angle change
        double angle1 = atan2(dy1, dx1);
        double angle2 = atan2(dy2, dx2);
        double angle_diff = fabs(angle2 - angle1);
        if (angle_diff > M_PI) {
            angle_diff = 2 * M_PI - angle_diff;
        }
        
        // Add point if significant direction change or distance threshold
        double dist_from_last = sqrt(pow(plan[i].pose.position.x - key_points.back().x, 2) +
                                     pow(plan[i].pose.position.y - key_points.back().y, 2));
        
        // Use member variables for thresholds
        if (angle_diff > bezier_angle_threshold_ || dist_from_last > bezier_min_key_distance_) {
            geometry_msgs::Point key_point;
            key_point.x = plan[i].pose.position.x;
            key_point.y = plan[i].pose.position.y;
            key_point.z = 0;
            key_points.push_back(key_point);
        }
    }
    
    // Always include end point
    geometry_msgs::Point end_point;
    end_point.x = plan.back().pose.position.x;
    end_point.y = plan.back().pose.position.y;
    end_point.z = 0;
    key_points.push_back(end_point);
}

void GlobalPlanner::smoothPathWithBezier(const std::vector<geometry_msgs::PoseStamped>& plan,
                                         std::vector<geometry_msgs::PoseStamped>& smoothed_plan) {
    if (plan.size() < 3) {
        smoothed_plan = plan;
        return;
    }
    
    // Extract key points from the original path (using member variables)
    std::vector<geometry_msgs::Point> key_points;
    extractKeyPoints(plan, key_points);
    
    if (key_points.size() < 2) {
        smoothed_plan = plan;
        return;
    }
    
    // Generate smoothed path using Bezier curves
    ros::Time plan_time = ros::Time::now();
    smoothed_plan.clear();
    
    // Process each segment between key points
    for (size_t i = 0; i < key_points.size() - 1; i++) {
        // Create control points for this segment
        std::vector<geometry_msgs::Point> segment_control_points;
        
        // Add current key point
        segment_control_points.push_back(key_points[i]);
        
        // Add intermediate control points for smoother curve
        if (i > 0 && i < key_points.size() - 2) {
            // Create smooth transition points
            geometry_msgs::Point cp1, cp2;
            
            // Direction from previous to current
            double dx1 = key_points[i].x - key_points[i-1].x;
            double dy1 = key_points[i].y - key_points[i-1].y;
            double dist1 = sqrt(dx1*dx1 + dy1*dy1);
            
            // Direction from current to next
            double dx2 = key_points[i+1].x - key_points[i].x;
            double dy2 = key_points[i+1].y - key_points[i].y;
            double dist2 = sqrt(dx2*dx2 + dy2*dy2);
            
            // Create control points along the direction (using member variable bezier_smoothness_)
            double offset = 0.3 * bezier_smoothness_ * std::min(dist1, dist2);
            
            cp1.x = key_points[i].x + offset * dx1 / dist1;
            cp1.y = key_points[i].y + offset * dy1 / dist1;
            cp1.z = 0;
            
            cp2.x = key_points[i+1].x - offset * dx2 / dist2;
            cp2.y = key_points[i+1].y - offset * dy2 / dist2;
            cp2.z = 0;
            
            segment_control_points.push_back(cp1);
            segment_control_points.push_back(cp2);
        }
        
        // Add next key point
        segment_control_points.push_back(key_points[i+1]);
        
        // Generate Bezier curve points for this segment (using member variable)
        int num_points_per_segment = bezier_points_per_segment_;
        for (int j = 0; j <= num_points_per_segment; j++) {
            double t = j / (double)num_points_per_segment;
            geometry_msgs::Point bezier_point = calculateBezierPoint(segment_control_points, t);
            
            geometry_msgs::PoseStamped pose;
            pose.header.stamp = plan_time;
            pose.header.frame_id = frame_id_;
            pose.pose.position.x = bezier_point.x;
            pose.pose.position.y = bezier_point.y;
            pose.pose.position.z = 0.0;
            pose.pose.orientation.x = 0.0;
            pose.pose.orientation.y = 0.0;
            pose.pose.orientation.z = 0.0;
            pose.pose.orientation.w = 1.0;
            smoothed_plan.push_back(pose);
        }
    }
    
    // Ensure the smoothed path ends exactly at the goal
    if (!smoothed_plan.empty()) {
        smoothed_plan.back().pose.position.x = plan.back().pose.position.x;
        smoothed_plan.back().pose.position.y = plan.back().pose.position.y;
    }
}

// ========== B-Spline Curve Smoothing Functions ==========

void GlobalPlanner::buildKnotVector(int n, int p, std::vector<double>& knots) {
    // Build a uniform clamped (open) knot vector for n+1 control points (0..n),
    // degree p. The knots have size n+p+2.
    knots.clear();
    knots.reserve(n + p + 2);

    // First p+1 knots are clamped to 0.0
    for (int j = 0; j <= p; j++) {
        knots.push_back(0.0);
    }

    // Internal uniform knots in (0, 1)
    int num_internal = n - p;
    for (int j = 1; j <= num_internal; j++) {
        knots.push_back(static_cast<double>(j) / static_cast<double>(num_internal + 1));
    }

    // Last p+1 knots are clamped to 1.0
    for (int j = 0; j <= p; j++) {
        knots.push_back(1.0);
    }
}

double GlobalPlanner::bsplineBasis(int i, int p, double u, const std::vector<double>& knots) {
    // Cox-de Boor recursion formula for B-spline basis function N_{i,p}(u)
    if (p == 0) {
        // N_{i,0}(u) = 1 if knots[i] <= u < knots[i+1] (or at end-point inclusive)
        if (u >= knots[i] && u < knots[i + 1]) {
            return 1.0;
        }
        // Handle the last point u==1.0 specifically for clamped knot vectors
        int m = knots.size() - 1;
        if (u >= knots[m - 1] && u <= knots[m] && (i + 1) == m) {
            return 1.0;
        }
        return 0.0;
    }

    double denom1 = knots[i + p] - knots[i];
    double denom2 = knots[i + p + 1] - knots[i + 1];

    double term1 = 0.0;
    double term2 = 0.0;

    if (fabs(denom1) > 1e-12) {
        term1 = (u - knots[i]) / denom1 * bsplineBasis(i, p - 1, u, knots);
    }
    if (fabs(denom2) > 1e-12) {
        term2 = (knots[i + p + 1] - u) / denom2 * bsplineBasis(i + 1, p - 1, u, knots);
    }

    return term1 + term2;
}

void GlobalPlanner::smoothPathWithBSpline(const std::vector<geometry_msgs::PoseStamped>& plan,
                                          std::vector<geometry_msgs::PoseStamped>& smoothed_plan) {
    smoothed_plan.clear();

    if (plan.size() < 2) {
        smoothed_plan = plan;
        return;
    }

    // Step 1: Extract key control points from the raw path (same approach as Bezier,
    // but with B-spline-specific thresholds).
    std::vector<geometry_msgs::Point> control_points;

    // Always include start point
    geometry_msgs::Point start_point;
    start_point.x = plan[0].pose.position.x;
    start_point.y = plan[0].pose.position.y;
    start_point.z = 0.0;
    control_points.push_back(start_point);

    for (size_t i = 1; i < plan.size() - 1; i++) {
        double dx1 = plan[i].pose.position.x - plan[i - 1].pose.position.x;
        double dy1 = plan[i].pose.position.y - plan[i - 1].pose.position.y;
        double dx2 = plan[i + 1].pose.position.x - plan[i].pose.position.x;
        double dy2 = plan[i + 1].pose.position.y - plan[i].pose.position.y;

        double angle1 = atan2(dy1, dx1);
        double angle2 = atan2(dy2, dx2);
        double angle_diff = fabs(angle2 - angle1);
        if (angle_diff > M_PI) {
            angle_diff = 2 * M_PI - angle_diff;
        }

        double dist_from_last = sqrt(pow(plan[i].pose.position.x - control_points.back().x, 2) +
                                     pow(plan[i].pose.position.y - control_points.back().y, 2));

        if (angle_diff > bspline_angle_threshold_ || dist_from_last > bspline_min_key_distance_) {
            geometry_msgs::Point key_point;
            key_point.x = plan[i].pose.position.x;
            key_point.y = plan[i].pose.position.y;
            key_point.z = 0.0;
            control_points.push_back(key_point);
        }
    }

    // Always include end point
    geometry_msgs::Point end_point;
    end_point.x = plan.back().pose.position.x;
    end_point.y = plan.back().pose.position.y;
    end_point.z = 0.0;
    control_points.push_back(end_point);

    // Step 2: Determine effective B-spline degree
    // n = control_points.size() - 1; degree p must satisfy p <= n
    int n = static_cast<int>(control_points.size()) - 1;
    int p = std::min(bspline_degree_, n);
    if (p < 1) p = 1;

    // Step 3: Build clamped knot vector
    std::vector<double> knots;
    buildKnotVector(n, p, knots);

    // Step 4: Sample points along the B-spline curve
    // Total parameter range is [knots[p], knots[n+1]] for a clamped B-spline;
    // because we use normalized knots in [0,1], we just sample u in [0,1].
    int total_samples = std::max(2, static_cast<int>(n) * bspline_points_per_segment_);

    ros::Time plan_time = ros::Time::now();

    for (int k = 0; k <= total_samples; k++) {
        double u = static_cast<double>(k) / static_cast<double>(total_samples);

        geometry_msgs::Point pt;
        pt.x = 0.0;
        pt.y = 0.0;
        pt.z = 0.0;

        // C(u) = sum_{i=0..n} N_{i,p}(u) * P_i
        for (int i = 0; i <= n; i++) {
            double N = bsplineBasis(i, p, u, knots);
            pt.x += N * control_points[i].x;
            pt.y += N * control_points[i].y;
        }

        geometry_msgs::PoseStamped pose;
        pose.header.stamp = plan_time;
        pose.header.frame_id = frame_id_;
        pose.pose.position.x = pt.x;
        pose.pose.position.y = pt.y;
        pose.pose.position.z = 0.0;
        pose.pose.orientation.x = 0.0;
        pose.pose.orientation.y = 0.0;
        pose.pose.orientation.z = 0.0;
        pose.pose.orientation.w = 1.0;
        smoothed_plan.push_back(pose);
    }

    // Enforce exact start/end positions
    if (!smoothed_plan.empty()) {
        smoothed_plan.front().pose.position.x = plan.front().pose.position.x;
        smoothed_plan.front().pose.position.y = plan.front().pose.position.y;
        smoothed_plan.back().pose.position.x = plan.back().pose.position.x;
        smoothed_plan.back().pose.position.y = plan.back().pose.position.y;
    }
}

} //end namespace global_planner
