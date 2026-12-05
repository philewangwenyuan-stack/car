#include "tile_scheduler_cpp/scheduler_node.hpp"
#include <actionlib_msgs/GoalID.h>
#include "tile_scheduler_cpp/scheduler_node_helpers.hpp"

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <algorithm>
#include <cerrno>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <fcntl.h>
#include <fstream>
#include <limits>
#include <set>
#include <sys/stat.h>
#include <unistd.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>
#include <std_srvs/Trigger.h>

namespace tile_scheduler_cpp {

using namespace scheduler_node_helpers;

SchedulerNode::SchedulerNode(ros::NodeHandle& nh, ros::NodeHandle& pnh)
    : nh_(nh),
      pnh_(pnh),
      tf_listener_(tf_buffer_),
      lio_bridge_(pnh_, tf_buffer_),
      map_service_(pnh_),
      project_index_(pnh_),
      task_points_(pnh_),
      road_networks_(pnh_),
      planner_(pnh_),
      task_manager_(pnh_),
      task_execution_logger_(pnh_),
      chassis_(pnh_),
      elevator_(pnh_),
      file_management_(pnh_),
      radar_(pnh_),
      video_streamer_(pnh_) {
  pnh_.param<double>("scheduler_tick_hz", tick_hz_, 5.0);
  pnh_.param<std::string>("navigation_goal_topic", navigation_goal_topic_,
                          "/move_base_simple/goal");
  pnh_.param<std::string>("navigation_stop_topic", navigation_stop_topic_, "/stop");
  pnh_.param<std::string>("navigation_control_mode_topic",
                          navigation_control_mode_topic_, "/handle_data");
  pnh_.param<std::string>("navigation_max_speed_topic", navigation_max_speed_topic_, "/max_speed");
  pnh_.param<std::string>("navigation_map_topic", navigation_map_topic_,
                          "/tile_navigation_map");
  pnh_.param("mpc_elevator_navigation", mpc_elevator_navigation_, false);
  pnh_.param("elevator_door_gate", elevator_door_gate_, false);
  pnh_.param("elevator_door_min_clearance_m", elevator_door_min_clearance_m_, 0.10);
  if (elevator_door_gate_) {
    std::string door_scan_topic;
    pnh_.param<std::string>("elevator_door_scan_topic", door_scan_topic, "/scan");
    elevator_door_scan_sub_ = nh_.subscribe<sensor_msgs::LaserScan>(door_scan_topic, 1,
        [this](const sensor_msgs::LaserScan::ConstPtr& scan) {
          std::lock_guard<std::mutex> lock(elevator_door_mutex_);
          if (!elevator_door_scans_.empty() &&
              elevator_door_scans_.back()->header.stamp > ros::Time::now()) elevator_door_scans_.clear();
          if (!elevator_door_scans_.empty() &&
              scan->header.stamp <= elevator_door_scans_.back()->header.stamp) return;
          elevator_door_scans_.push_back(scan);
          if (elevator_door_scans_.size() > 8) elevator_door_scans_.pop_front();
        });
  }
  pnh_.param<std::string>("in_elevator_goal_topic", in_elevator_goal_topic_,
                          "/in_elevator/goal");
  pnh_.param<std::string>("out_elevator_trigger_service",
                          out_elevator_trigger_service_,
                          "/out_elevator/trigger");
  pnh_.param<double>("navigation_max_speed_mps", navigation_max_speed_mps_, 1.0);
  pnh_.param<double>("navigation_max_speed_limit_mps", navigation_max_speed_limit_mps_, 3.0);
  pnh_.param<double>("navigation_map_live_update_hz",
                     navigation_map_live_update_hz_, 1.0);
  pnh_.param("require_road_network_costmap", require_road_network_costmap_, false);
  pnh_.param<int>("slowdown_region_debounce_cycles",
                  slowdown_region_debounce_cycles_, 3);
  pnh_.param<int>("saved_map_preview_max_edge", saved_map_preview_max_edge_, 640);
  pnh_.param<double>("lio_localization_wait_timeout_sec",
                     localization_wait_timeout_sec_, 120.0);
  pnh_.param<std::string>("persist_state_dir", persist_state_dir_, "temp/tile_scheduler_state");
  pnh_.param("map_history_warn_free_mib", map_history_warn_free_mib_, 2048);
  pnh_.param("map_history_warn_free_percent", map_history_warn_free_percent_, 10);
  loadActiveTaskIdentity();
  loadPersistedPlatformRequestToken();
  saved_map_preview_max_edge_ = std::max(64, saved_map_preview_max_edge_);
  localization_wait_timeout_sec_ = std::max(1.0, localization_wait_timeout_sec_);
  navigation_max_speed_limit_mps_ = std::max(0.01, navigation_max_speed_limit_mps_);
  navigation_max_speed_mps_ = std::max(0.01, std::min(navigation_max_speed_limit_mps_, navigation_max_speed_mps_));
  if (pnh_.param("simulation", false)) {
    pnh_.getParam("sim_default_task_speed_mps", default_task_speed_mps_);
  }
  navigation_base_speed_mps_ = navigation_max_speed_mps_;
  slowdown_region_debounce_cycles_ =
      std::max(1, slowdown_region_debounce_cycles_);
  path_pub_ = nh_.advertise<nav_msgs::Path>("/grinder/GlobalPlanner/plan", 1, true);
  navigation_goal_pub_ = nh_.advertise<geometry_msgs::PoseStamped>(
      navigation_goal_topic_, 1, false);
  navigation_route_pub_ = nh_.advertise<nav_msgs::Path>("/move_base_simple/route", 1, false);
  navigation_cancel_pub_ = nh_.advertise<actionlib_msgs::GoalID>("/move_base/cancel", 1, false);
  navigation_stop_pub_ = nh_.advertise<std_msgs::Int8>(navigation_stop_topic_, 1, true);
  navigation_control_mode_pub_ = nh_.advertise<std_msgs::Int8>(
      navigation_control_mode_topic_, 1, true);
  navigation_max_speed_pub_ = nh_.advertise<std_msgs::Float32>(navigation_max_speed_topic_, 1, true);
  navigation_map_pub_ = nh_.advertise<nav_msgs::OccupancyGrid>(
      navigation_map_topic_, 1, true);
  in_elevator_goal_pub_ = nh_.advertise<geometry_msgs::PoseStamped>(
      in_elevator_goal_topic_, 1, false);
  out_elevator_trigger_client_ =
      nh_.serviceClient<std_srvs::Trigger>(out_elevator_trigger_service_);
  sl_link_server_.reset(new SlLinkServer(pnh_, *this));
  mqtt_bridge_.reset(new MqttBridge(nh_, pnh_, *this));
}

SchedulerNode::~SchedulerNode() {
  rviz_goal_sub_.shutdown();
  rviz_goal_spinner_.stop();
  cancelElevatorWorkflow(true);
  if (task_execution_logger_.active()) {
    task_execution_logger_.finish(task_manager_.runtimeStatus(),
                                  "interrupted", "scheduler_shutdown");
  }
  video_streamer_.stop();
  if (mqtt_bridge_) {
    mqtt_bridge_->stop();
  }
  if (sl_link_server_) {
    sl_link_server_->stop();
  }
}

void SchedulerNode::start() {
  publishNavigationControlMode(1, "scheduler_startup");
  publishNavigationStop(3, "scheduler_startup");
  setNavigationMaxSpeed(navigation_max_speed_mps_);
  invalidateNavigationMap();
  checkMapHistoryStorage();
  map_history_timer_ = nh_.createWallTimer(ros::WallDuration(60.0),
      [this](const ros::WallTimerEvent&) { checkMapHistoryStorage(); });
  video_streamer_.start();
  sl_link_server_->start();
  mqtt_bridge_->start();
  tick_timer_ = nh_.createTimer(ros::Duration(1.0 / std::max(1.0, tick_hz_)),
                               &SchedulerNode::tick,
                               this);
  if (require_road_network_costmap_ &&
      navigation_goal_pub_.getTopic() != nh_.resolveName("/move_base_simple/goal")) {
    // Waiting for costmap acknowledgements must leave the main ROS queue free.
    ros::NodeHandle rviz_nh(nh_);
    rviz_nh.setCallbackQueue(&rviz_goal_queue_);
    rviz_goal_sub_ = rviz_nh.subscribe(
        "/move_base_simple/goal", 1, &SchedulerNode::handleRvizNavigationGoal, this);
    rviz_goal_spinner_.start();
  }
}

void SchedulerNode::setVideoStreamingEnabled(bool enabled) {
  video_streamer_.setEnabled(enabled);
  ROS_INFO_STREAM("Server video streaming " << (video_streamer_.enabled() ? "enabled" : "disabled")
                  << ": online=" << (video_streamer_.online() ? "true" : "false")
                  << " play_url=" << video_streamer_.playUrl());
}

bool SchedulerNode::videoStreamingEnabled() const {
  return video_streamer_.enabled();
}

bool SchedulerNode::videoStreamingOnline() const {
  return video_streamer_.online();
}

std::string SchedulerNode::videoPlayUrl() const {
  return video_streamer_.playUrl();
}

}  // namespace tile_scheduler_cpp
