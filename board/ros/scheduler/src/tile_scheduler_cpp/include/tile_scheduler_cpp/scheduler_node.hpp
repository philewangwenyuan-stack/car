#pragma once

#include "tile_scheduler_cpp/lio_bridge.hpp"
#include "tile_scheduler_cpp/chassis_controller.hpp"
#include "tile_scheduler_cpp/elevator_client.hpp"
#include "tile_scheduler_cpp/elevator_door.hpp"
#include "tile_scheduler_cpp/file_management_client.hpp"
#include "tile_scheduler_cpp/map_service.hpp"
#include "tile_scheduler_cpp/mqtt_bridge.hpp"
#include "tile_scheduler_cpp/planner_adapter.hpp"
#include "tile_scheduler_cpp/project_index_store.hpp"
#include "tile_scheduler_cpp/radar_controller.hpp"
#include "tile_scheduler_cpp/road_network_store.hpp"
#include "tile_scheduler_cpp/sl_link_server.hpp"
#include "tile_scheduler_cpp/srs_video_streamer.hpp"
#include "tile_scheduler_cpp/task_manager.hpp"
#include "tile_scheduler_cpp/task_execution_logger.hpp"
#include "tile_scheduler_cpp/task_point_store.hpp"

#include <nav_msgs/Path.h>
#include <ros/callback_queue.h>
#include <ros/ros.h>
#include <ros/spinner.h>
#include <sensor_msgs/LaserScan.h>
#include <std_msgs/Float32.h>
#include <std_msgs/Int8.h>
#include <tf2_ros/buffer.h>
#include <tf2_ros/transform_listener.h>

#include <atomic>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <thread>

namespace tile_scheduler_cpp {

class SchedulerNode {
public:
  SchedulerNode(ros::NodeHandle& nh, ros::NodeHandle& pnh);
  ~SchedulerNode();

  void start();
  bool requestPlan(const TaskConfig& task);
  bool startTask();
  bool setTaskIdentity(const std::string& project_id,
                       const std::string& task_id,
                       std::string& error);
  bool pauseTask(const std::string& reason = "task_paused");
  bool configureTransportTask(const TaskConfig& task, std::string& error);
  bool preflightTransportTask(TaskConfig task, std::string& error) const;
  bool continueTask(const std::string& project, const std::string& task,
                    const std::string& token, std::string& error);
  bool stopTask(const std::string& reason);
  bool setOperationState(OperationState state);
  bool setControlMode(int mode, const std::string& reason = "mqtt_control_mode");
  int controlMode() const;
  bool applyManualDrive(double remote_x, double remote_y, double speed_ratio, double max_speed_mps);
  void triggerEmergencyStop();
  bool emergencyStopActive() const;
  bool setNavigationMaxSpeed(double speed_mps);
  double navigationMaxSpeed() const;
  void setVideoStreamingEnabled(bool enabled);
  bool videoStreamingEnabled() const;
  bool videoStreamingOnline() const;
  std::string videoPlayUrl() const;
  void setManualSpeedLimit(double speed_mps);
  void setChassisLightingCommand(uint16_t command);
  void requestChassisFaultReset();
  void setChassisCylinderCommand(uint16_t command);
  bool setChassisBrakePosition(double position);
  bool publishInElevatorGoal(double x,
                             double y,
                             double z,
                             double heading_deg,
                             const std::string& frame_id,
                             std::string& error);
  bool publishInElevatorGoal(double x,
                             double y,
                             double z,
                             double qx,
                             double qy,
                             double qz,
                             double qw,
                             const std::string& frame_id,
                             std::string& error);
  bool publishNavigationGoal(double x,
                             double y,
                             double z,
                             double heading_deg,
                             const std::string& frame_id,
                             std::string& error);
  bool publishNavigationGoal(double x,
                             double y,
                             double z,
                             double qx,
                             double qy,
                             double qz,
                             double qw,
                             const std::string& frame_id,
                             std::string& error);
  bool releaseElevator(std::string& message,
                       int64_t& elevator_task_id,
                       bool& task_stopped);
  bool saveMap(const std::string& project_id,
               const std::string& map_id,
               const std::string& map_name = "",
               const std::string& floor_id = "",
               const std::string& floor_name = "",
               const std::string& mapping_session = "");
  bool deleteMap(const std::string& project_id, const std::string& map_id);
  std::vector<LocalMapInfo> listLocalMaps(const std::string& project_id) const;
  bool deleteAllMaps(const std::string& project_id,
                     std::size_t& deleted_count,
                     std::vector<std::string>& failed_map_ids);
  bool importMapToRadar(const std::string& project_id,
                        const std::string& map_id,
                        const geometry_msgs::Pose2D* initial_pose = nullptr,
                        const std::string& session = "");
  bool requestRadarRelocalization(const geometry_msgs::Pose2D* initial_pose = nullptr,
                                  const std::string& session = "", const std::string& attempt = "");
  bool prepareLocalizationMap(const std::string& project_id, const std::string& map_id,
                              const std::string& session);
  bool armRadarRelocalization(const std::string& project_id, const std::string& map_id,
                             const std::string& session, bool armed);
  bool startMappingSession(const std::string& project_id, const std::string& map_id,
                           const std::string& floor_id, const std::string& session);
  bool cancelMappingSession(const std::string& session);
  bool setCurrentFloor(const std::string& project_id,
                       const std::string& map_id,
                       const std::string& floor_id,
                       std::string& error);
  bool selectMap(const std::string& project_id, const std::string& map_id);
  bool hasMap(const std::string& project_id, const std::string& map_id) const;
  bool elevatorSimulationEnabled() const { return elevator_.simulated(); }
  std::string simulatedElevatorDeviceCode() const {
    return elevator_.hasGazeboElevator() ? ElevatorClient::gazeboDeviceCode() : "";
  }
  bool controlElevatorPanel(const std::string& action, uint8_t floor,
                            SimElevator::Response& status, bool& manual,
                            bool& task_controls_elevator, std::string& message);
  bool clearLiveMapCache(const std::string& project_id, bool allow_legacy_start = true);
  bool enterRadarMappingMode();
  bool enterRadarLocalizationMode();
  bool clearRadarMapCache();
  void upsertRegion(const Region& region);
  bool deleteRegion(const std::string& project_id, const std::string& region_id);
  bool getRegion(const std::string& project_id, const std::string& region_id, Region& out) const;
  std::vector<Region> specialRegions(const std::string& project_id, const std::string& map_id) const;
  std::vector<Region> allRegions(const std::string& project_id, const std::string& map_id) const;
  bool renderPreview(const PlannedPath& path, const std::string& session,
                     const std::string& format, uint32_t max_edge, bool include_overlay,
                     nav_msgs::OccupancyGrid& grid, std::vector<uint8_t>& encoded,
                     uint32_t& width, uint32_t& height) const;
  bool createMapPreview(const std::string& format,
                        uint32_t max_edge,
                        bool include_overlay,
                        std::vector<uint8_t>& encoded,
                        uint32_t& width,
                        uint32_t& height) const;
  bool createPathPreview(const std::string& format,
                         uint32_t max_edge,
                         bool include_overlay,
                         std::vector<uint8_t>& encoded,
                         uint32_t& width,
                         uint32_t& height) const;
  RobotStatus currentStatus() const;
  PlannedPath latestPath() const;
  TaskRuntimeStatus taskRuntimeStatus() const;
  bool taskExecutionHistory(const std::string& project_id,
                            std::string& records_json,
                            std::size_t& record_count,
                            std::string& error) const;
  uint32_t mapVersion() const;
  bool mapHistoryDiskLow() const { return map_history_disk_low_.load(); }
  std::string activeMapId() const;
  std::string currentFloorName() const;
  std::string localizedFloorId(const RobotStatus& status) const;
  bool currentMap(nav_msgs::OccupancyGrid& out) const;
  void setPlatformRequestToken(const std::string& token);
  bool persistPlatformRequestToken(const std::string& token,
                                   std::string& error);
  FileManagementResult getFileDocumentTree(const std::string& project_id,
                                           const std::string& parent_id = "");
  FileManagementResult addManagedFileFolder(const std::string& project_id,
                                            const std::string& parent_id,
                                            const std::string& name,
                                            const std::string& code,
                                            int order_num);
  FileManagementResult getManagedFileFolderTree(const std::string& project_id);
  FileManagementResult getManagedFilesByFolder(const std::string& project_id,
                                               const std::string& region_id,
                                               int page_index,
                                               int page_size,
                                               const std::string& file_full_name);
  FileContentResult getManagedFileContent(const std::string& code, bool is_thumbnail);
  FileManagementResult getManagedFileDownloadUrl(const std::string& file_id);
  FileManagementResult uploadManagedFile(const std::string& file_path,
                                         const std::string& project_id,
                                         const std::string& region_id,
                                         const std::string& same_name_policy);
  FileManagementResult softDeleteManagedFile(const std::string& file_id);
  FileManagementResult uploadProject(const std::string& project_id,
                                     const std::string& same_name_policy);
  FileManagementResult uploadMapData(const std::string& project_id,
                                     const std::string& map_id,
                                     const std::string& same_name_policy);
  FileManagementResult downloadProject(const std::string& project_id);
  FileManagementResult downloadSelectedMaps(const std::string& project_id,
                                            const std::vector<std::string>& map_ids,
                                            bool include_project_index);
  FileManagementResult downloadTaskData(const std::string& project_id,
                                        const std::string& task_id);
  bool upsertTaskPoint(const TaskPoint& point, std::string& error);
  bool deleteTaskPoint(const std::string& project_id, const std::string& point_id);
  bool getTaskPoint(const std::string& project_id, const std::string& point_id, TaskPoint& out) const;
  std::vector<TaskPoint> listTaskPoints(const std::string& project_id, const std::string& map_id, const std::string& type) const;
  bool setRoadNetwork(RoadNetwork& network, std::string& error);
  bool getRoadNetwork(const std::string& project_id, const std::string& map_id, RoadNetwork& out) const;
  bool deleteRoadNetwork(const std::string& project_id, const std::string& map_id);
  bool activeTaskMatches(const std::string& project_id, const std::string& task_id = "") const;

private:
  void tick(const ros::TimerEvent&);
  void publishPath(const PlannedPath& path);
  void publishNavigationStop(int8_t value, const std::string& reason);
  void publishNavigationControlMode(int8_t value, const std::string& reason);
  void updateSlowdownSpeedLimit();
  void resetSlowdownSpeedLimit();
  void publishNavigationSpeedLocked(double speed_mps,
                                    const std::string& reason);
  bool publishNavigationMap(const std::string& project_id,
                            const std::string& map_id,
                            std::string& error,
                            const geometry_msgs::Point* target = nullptr,
                            bool wait_for_costmaps = false,
                            bool allow_missing_road_network = false);
  void invalidateNavigationMap();
  ros::Time publishNavigationGrid(nav_msgs::OccupancyGrid& grid);
  bool waitForNavigationCostmaps(const ros::Time& stamp, std::string& error);
  bool prepareStandaloneNavigationMap(const geometry_msgs::PoseStamped& goal, std::string& error,
                                      bool allow_missing_road_network = false);
  bool dispatchNavigationGoal(geometry_msgs::PoseStamped goal, bool from_rviz, std::string& error);
  void handleRvizNavigationGoal(const geometry_msgs::PoseStamped::ConstPtr& goal);
  OperationState completedOperationState() const;
  enum class TransportPhase {
    None,
    ToLoading,
    WaitingLoading,
    ToUnloading,
    WaitingUnloading,
    ToParkingForUnloading,
    WaitingParkingForUnloading,
    ToParkingForLoading,
    WaitingParkingForLoading,
    EnteringElevator,
    ExitingElevator,
    WaitingForLocalization,
    ToWaypoint,
    ToElevatorExit
  };
  enum class ElevatorStage {
    Idle,
    ApproachingParking,
    CheckingStatus,
    Reserving,
    CallingPickupFloor,
    OpeningPickupDoor,
    Entering,
    ClosingDoor,
    Traveling,
    OpeningTargetDoor,
    Exiting,
    WaitingForLocalization,
    Completed,
    Failed,
    Cancelled
  };
  bool prepareDeliveryLeg(const std::string& map_id,
                          const std::string& point_id,
                          TransportPhase phase,
                          std::string& error);
  bool prepareNextWaypoint(std::string& error);
  bool finishConfiguredElevatorExit(std::string& error);
  bool prepareTransportGoal(const std::string& map_id,
                            const std::string& target_point_id,
                            TransportPhase phase,
                            std::string& error,
                            const std::vector<geometry_msgs::PoseStamped>& vias = {});
  bool startPlannedPath();
  bool publishPlannedGoal(bool elevator_maneuver = false, std::size_t first_goal = 0);
  bool resumePausedTransportTarget(std::string& error);
  bool validateTransportTask(const TaskConfig& task, std::string& error) const;
  bool validateTransportRoutes(const TaskConfig& task, std::string& error) const;
  bool applyNavigationConstraints(const std::string& project_id, const std::string& map_id,
                                  nav_msgs::OccupancyGrid& grid, std::string& error,
                                  bool allow_missing_road_network = false) const;
  void resolveTransportBindings(TaskConfig& task) const;
  bool matchesElevatorPair(const TaskConfig& task, const ParkingPointBinding& source,
                           const ParkingPointBinding& target) const;
  bool parkingPointForMap(const std::string& map_id, std::string& point_id) const;
  bool parkingBindingForMap(const TaskConfig& task,
                            const std::string& map_id,
                            ParkingPointBinding& binding) const;
  std::string elevatorDeviceForParkingBinding(
      const TaskConfig& task,
      const ParkingPointBinding& binding) const;
  void populateElevatorGoalsFromPoints(const TaskConfig& task,
                                       ParkingPointBinding& binding) const;
  bool selectElevatorForTransfer(const TaskConfig& task,
                                 const std::string& source_map,
                                 const std::string& target_map,
                                 ParkingPointBinding& source_binding,
                                 ParkingPointBinding& target_binding,
                                 std::string& error) const;
  bool beginElevatorApproach(const std::string& source_map,
                             const std::string& target_map,
                             bool toward_loading,
                             std::string& parking_point_id,
                             std::string& error);
  bool startElevatorPickup(std::string& error);
  bool startElevatorTravel(std::string& error);
  bool startElevatorMotion(const ElevatorMotionGoal& motion_goal,
                           TransportPhase phase,
                           const std::string& reason,
                           std::string& error);
  bool prepareElevatorDoorEntry(const TaskConfig& task, const ParkingPointBinding& binding,
                                ElevatorMotionGoal& goal, std::string& error);
  sensor_msgs::LaserScan::ConstPtr recentElevatorDoorScan(const ros::Time& after);
  bool observeElevatorDoor(const sensor_msgs::LaserScan::ConstPtr& scan,
                           const DoorGeometry& nominal, DoorGeometry& door, std::string& error);
  bool elevatorDoorPassageAtVehicle(const DoorGeometry& door, DoorPassage& passage, std::string& error);
  bool checkElevatorDoorEntry(bool require_full_clearance, std::string& error);
  bool triggerElevatorExit(std::string& error);
  bool dispatchAfterElevatorExit(std::string& error);
  void handleElevatorFailure(const std::string& error, int64_t task_id);
  void cancelElevatorWorkflow(bool release_task);
  void handleTransportLegCompleted();
  void updateTransportRuntimeStatus();
  void finishTaskExecutionIfTerminal();
  bool restoreDownloadedProject(const std::string& project_id,
                                const ProjectIndexSnapshot& previous,
                                std::string& error);
  bool saveActiveTaskIdentity(const std::string& project_id,
                              const std::string& task_id,
                              std::string& error) const;
  void loadActiveTaskIdentity();
  void loadPersistedPlatformRequestToken();
  bool lookupCurrentAlignmentYawDeg(double& yaw_deg) const;

  ros::NodeHandle nh_;
  ros::NodeHandle pnh_;
  tf2_ros::Buffer tf_buffer_;
  tf2_ros::TransformListener tf_listener_;
  LioBridge lio_bridge_;
  bool manualRadarChangeAllowed() const;
  std::mutex map_persistence_mutex_;
  std::mutex radar_lifecycle_mutex_;
  std::string loaded_localization_version_;
  MapService map_service_;
  ProjectIndexStore project_index_;
  TaskPointStore task_points_;
  RoadNetworkStore road_networks_;
  PlannerAdapter planner_;
  TaskManager task_manager_;
  TaskExecutionLogger task_execution_logger_;
  ChassisController chassis_;
  ElevatorClient elevator_;
  FileManagementClient file_management_;
  RadarController radar_;
  SrsVideoStreamer video_streamer_;
  std::unique_ptr<SlLinkServer> sl_link_server_;
  std::unique_ptr<MqttBridge> mqtt_bridge_;

  ros::Publisher path_pub_;
  ros::Publisher navigation_goal_pub_, navigation_route_pub_;
  ros::Publisher navigation_cancel_pub_;
  ros::Publisher navigation_stop_pub_;
  ros::Publisher navigation_control_mode_pub_;
  ros::Publisher navigation_max_speed_pub_;
  ros::Publisher navigation_map_pub_;
  ros::Publisher in_elevator_goal_pub_;
  ros::ServiceClient out_elevator_trigger_client_;
  ros::Timer tick_timer_;
  ros::WallTimer map_history_timer_;
  PlannedPath latest_path_;
  bool navigation_retry_used_{false};
  double tick_hz_{5.0};
  std::string navigation_goal_topic_{"/move_base_simple/goal"};
  std::string navigation_stop_topic_{"/stop"};
  std::string navigation_control_mode_topic_{"/handle_data"};
  std::string navigation_max_speed_topic_{"/max_speed"};
  std::string navigation_map_topic_{"/tile_navigation_map"};
  std::string in_elevator_goal_topic_{"/in_elevator/goal"};
  bool mpc_elevator_navigation_{false};
  std::string out_elevator_trigger_service_{"/out_elevator/trigger"};
  double taskNavigationSpeed() const;
  double default_task_speed_mps_{TaskConfig{}.run_speed_mps};
  double navigation_max_speed_mps_{1.0};
  double navigation_max_speed_limit_mps_{3.0};
  double navigation_map_live_update_hz_{1.0};
  bool require_road_network_costmap_{false};
  double navigation_base_speed_mps_{1.0};
  bool slowdown_limit_active_{false};
  double slowdown_limit_mps_{0.0};
  std::string slowdown_region_ids_;
  bool slowdown_candidate_active_{false};
  double slowdown_candidate_limit_mps_{0.0};
  std::string slowdown_candidate_region_ids_;
  int slowdown_candidate_cycles_{0};
  int slowdown_region_debounce_cycles_{3};
  int saved_map_preview_max_edge_{640};
  double localization_wait_timeout_sec_{120.0};
  std::string persist_state_dir_{"temp/tile_scheduler_state"};
  std::atomic<bool> map_history_disk_low_{false};
  int map_history_warn_free_mib_{2048};
  int map_history_warn_free_percent_{10};
  void checkMapHistoryStorage();
  mutable std::mutex navigation_control_mutex_;
  mutable std::mutex navigation_map_mutex_;
  ros::Time last_navigation_map_publish_time_;
  ros::Time last_navigation_grid_stamp_;
  std::atomic<bool> emergency_stop_active_{false};
  std::atomic<int> navigation_control_mode_{1};
  mutable std::mutex transport_mutex_;
  TaskConfig transport_task_;
  bool transport_task_active_{false};
  TransportPhase transport_phase_{TransportPhase::None};
  std::vector<std::pair<std::string, bool>> pending_waypoints_;
  std::size_t next_waypoint_index_{0};
  TransportPhase waypoint_final_phase_{TransportPhase::None};
  std::string waypoint_final_point_id_;
  std::string active_route_point_id_;
  std::string active_route_point_type_;
  std::size_t unloading_index_{0};
  int unloading_completed_count_{0};
  std::string current_map_id_;
  std::string current_point_id_;
  std::string pending_target_map_id_;
  ros::WallTime localization_wait_started_at_;
  bool return_to_loading_requested_{false};
  std::string return_to_loading_reason_;
  mutable std::mutex elevator_mutex_;
  std::mutex elevator_control_mutex_;
  bool elevator_manual_{false};  // guarded by elevator_control_mutex_
  // The configured route must reach the exit point before auto-release.
  bool elevator_cabin_may_be_occupied_{false};  // guarded by elevator_mutex_
  std::thread elevator_thread_;
  std::atomic<bool> elevator_cancel_{false};
  ElevatorStage elevator_stage_{ElevatorStage::Idle};
  std::string elevator_workflow_message_{"idle"};
  std::string elevator_device_code_;
  int64_t elevator_task_id_{0};
  ParkingPointBinding selected_source_elevator_;
  ParkingPointBinding selected_target_elevator_;
  bool elevator_toward_loading_{false};
  bool elevator_door_gate_{false};
  double elevator_door_min_clearance_m_{0.10};
  ros::Subscriber elevator_door_scan_sub_;
  std::mutex elevator_door_mutex_;
  std::deque<sensor_msgs::LaserScan::ConstPtr> elevator_door_scans_;
  DoorGeometry elevator_door_reference_;
  DoorGeometry elevator_door_calibration_;
  ros::Time elevator_door_last_accepted_;
  bool elevator_door_monitoring_{false};
  bool elevator_door_cleared_{false};
  ros::CallbackQueue rviz_goal_queue_;
  ros::AsyncSpinner rviz_goal_spinner_{1, &rviz_goal_queue_};
  ros::Subscriber rviz_goal_sub_;
};

}  // namespace tile_scheduler_cpp
