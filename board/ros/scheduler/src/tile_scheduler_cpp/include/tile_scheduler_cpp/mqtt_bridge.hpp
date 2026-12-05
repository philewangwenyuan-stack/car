#pragma once

#include <ros/ros.h>
#include <nav_msgs/Path.h>
#include <sensor_msgs/PointCloud2.h>
#include <std_msgs/String.h>

#include <memory>
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace tile_scheduler_cpp {

class SchedulerNode;
class TaskCommandJournal;

class MqttBridge {
public:
  MqttBridge(ros::NodeHandle& nh, ros::NodeHandle& pnh, SchedulerNode& scheduler);
  ~MqttBridge();

  void start();
  void stop();
  bool enabled() const { return enabled_; }

private:
  class BasicMqttClient;

  void onIncoming(const std_msgs::String::ConstPtr& msg);
  void onGlobalPath(const nav_msgs::Path::ConstPtr& msg);
  void onMovedPath(const nav_msgs::Path::ConstPtr& msg);
  void onPathPoints(const sensor_msgs::PointCloud2::ConstPtr& msg);
  void publishStatus(const ros::TimerEvent&);
  void networkLatencyLoop();
  void publishEnvelope(const std::string& topic, const std::string& payload);
  void publishCachedPathResponse(const std::string& command_suffix,
                                 const std::string& source_topic,
                                 const std::string& ready_message,
                                 const std::string& empty_message,
                                 const std::string& unavailable_message,
                                 const nav_msgs::Path& path,
                                 const ros::Time& received_at,
                                 bool available,
                                 const std::string& request_payload,
                                 int configured_max_points);
  void handleCommand(const std::string& topic, const std::string& payload);
  void handleTaskDispatch(const std::string& action, const std::string& payload);
  bool startProjectTransfer(bool upload,
                            const std::string& project_id,
                            const std::string& same_name_policy,
                            const std::string& token,
                            bool publish_final_reply = false);
  bool startMapLoadWorkflow(const std::string& project_id, const std::string& map_id,
                            const std::string& session);
  bool startMappingModeWorkflow(bool start, const std::string& project_id,
                                const std::string& map_id, const std::string& floor_id,
                                const std::string& session);
  bool startMapSaveWorkflow(const std::string& project_id,
                            const std::string& map_id,
                            const std::string& map_name,
                            const std::string& floor_id,
                            const std::string& floor_name, const std::string& session);
  bool startSetCurrentFloorWorkflow(const std::string& project_id,
                                    const std::string& map_id,
                                    const std::string& floor_id);
  bool startMapUploadWorkflow(const std::string& project_id,
                              const std::string& map_id,
                              const std::string& same_name_policy,
                              const std::string& token);
  bool startSelectedMapDownloadWorkflow(const std::string& project_id,
                                        const std::vector<std::string>& map_ids,
                                        bool include_project_index,
                                        const std::string& token);
  bool startTaskSetIdWorkflow(const std::string& project_id,
                              const std::string& task_id,
                              const std::string& token);
  void appendTrafficLog(const std::string& direction,
                        const std::string& topic,
                        const std::string& payload) const;

  ros::NodeHandle nh_;
  ros::NodeHandle pnh_;
  SchedulerNode& scheduler_;
  double robot_marker_heading_offset_deg_{0.0};
  double robotMarkerHeadingDeg(double yaw) const;
  bool enabled_{false};
  std::string dev_code_;
  std::string broker_host_{"14.18.91.10"};
  int broker_port_{1883};
  std::string client_id_;
  std::string username_;
  std::string password_;
  int keepalive_sec_{60};
  int qos_{1};
  bool use_ros_transport_{false};
  std::vector<std::string> sub_topics_;
  std::string incoming_ros_topic_{"/tile_scheduler/mqtt/incoming"};
  std::string outgoing_ros_topic_{"/tile_scheduler/mqtt/outgoing"};
  double status_period_sec_{1.0};
  bool traffic_log_enabled_{true};
  std::string traffic_log_file_{"temp/logs/mqtt.log"};
  double status_log_period_sec_{10.0};
  bool network_latency_enabled_{true};
  double network_latency_period_sec_{5.0};
  int network_latency_timeout_ms_{1000};
  std::string global_path_topic_{"/move_base/GlobalPlanner/plan"};
  int global_path_max_points_{1000};
  std::string moved_path_topic_{"/moved_path"};
  std::string path_points_topic_{"/free_points"};
  int auxiliary_path_max_points_{5000};
  bool map_delete_sync_file_server_enabled_{false};
  mutable uint64_t last_status_log_ms_{0};
  mutable std::mutex traffic_log_mutex_;
  std::mutex project_transfer_mutex_;
  std::mutex task_dispatch_mutex_;
  std::unique_ptr<TaskCommandJournal> task_command_journal_;
  std::thread project_transfer_thread_;
  bool project_transfer_running_{false};
  std::atomic<bool> network_latency_running_{false};
  std::thread network_latency_thread_;
  std::mutex network_latency_wait_mutex_;
  std::condition_variable network_latency_wait_cv_;
  mutable std::mutex network_latency_mutex_;
  bool network_latency_available_{false};
  double network_latency_ms_{0.0};
  mutable std::mutex global_path_mutex_;
  nav_msgs::Path latest_global_path_;
  ros::Time latest_global_path_received_at_;
  bool global_path_available_{false};
  mutable std::mutex moved_path_mutex_;
  nav_msgs::Path latest_moved_path_;
  ros::Time latest_moved_path_received_at_;
  bool moved_path_available_{false};
  mutable std::mutex path_points_mutex_;
  nav_msgs::Path latest_path_points_;
  ros::Time latest_path_points_received_at_;
  bool path_points_available_{false};

  ros::Subscriber incoming_sub_;
  ros::Subscriber global_path_sub_;
  ros::Subscriber moved_path_sub_;
  ros::Subscriber path_points_sub_;
  ros::Publisher outgoing_pub_;
  ros::Timer status_timer_;
  std::unique_ptr<BasicMqttClient> direct_client_;
};

}  // namespace tile_scheduler_cpp
