#pragma once

#include <geometry_msgs/Pose2D.h>
#include <geometry_msgs/PoseWithCovarianceStamped.h>
#include <ros/ros.h>
#include <std_srvs/Trigger.h>
#include <super_lio/GetMap.h>
#include <super_lio/SetMap.h>

#include <string>

namespace tile_scheduler_cpp {

class RadarController {
public:
  explicit RadarController(ros::NodeHandle& nh);

  bool enterMappingMode();
  bool enterLocalizationMode();
  bool enterIdleMode();
  bool freezeLioMap(ros::Time& grid_stamp, std::string& error);
  bool requestRelocalization(const geometry_msgs::Pose2D& initial_pose,
                             std::string& error);
  bool saveLioMap(const std::string& map_directory,
                  const std::string& map_name,
                  std::string& error);
  bool loadLioMap(const std::string& map_directory,
                  const std::string& map_name,
                  std::string& error);
  bool loadLioGridMap(const std::string& map_directory,
                      const std::string& map_name,
                      std::string& error);

private:
  ros::ServiceClient lio_mapping_mode_client_;
  ros::ServiceClient lio_idle_mode_client_;
  ros::ServiceClient lio_freeze_client_;
  ros::ServiceClient grid_freeze_client_;
  ros::ServiceClient lio_localization_mode_client_;
  ros::ServiceClient lio_save_map_client_;
  ros::ServiceClient lio_load_localization_map_client_;
  ros::ServiceClient lio_load_grid_map_client_;
  ros::Publisher initial_pose_pub_;
};

}  // namespace tile_scheduler_cpp
