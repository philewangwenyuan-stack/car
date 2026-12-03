cmake_minimum_required(VERSION 3.0.2)
project(tile_scheduler_cpp)

add_compile_options(-std=c++14 -Wall -Wextra -Wpedantic)

find_package(catkin REQUIRED COMPONENTS
  actionlib_msgs
  diagnostic_msgs
  message_generation
  geometry_msgs
  hybrid_astar_planner
  nav_msgs
  roscpp
  sensor_msgs
  std_msgs
  std_srvs
  super_lio
  tf2
  tf2_geometry_msgs
  tf2_ros
  xmlrpcpp
)
find_package(OpenCV REQUIRED)
find_package(Boost REQUIRED COMPONENTS filesystem system)
find_package(OpenSSL REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(SQLITE3 REQUIRED IMPORTED_TARGET sqlite3)
find_package(Threads REQUIRED)
find_package(CURL REQUIRED)

add_service_files(FILES SimElevator.srv)
generate_messages()

catkin_package(
  INCLUDE_DIRS include
  CATKIN_DEPENDS message_runtime diagnostic_msgs geometry_msgs nav_msgs roscpp sensor_msgs std_msgs std_srvs super_lio tf2 tf2_geometry_msgs tf2_ros
)

set(SL_LINKA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../third_party/sl_linka")

include_directories(
  include
  ${SL_LINKA_ROOT}/nanopb
  ${SL_LINKA_ROOT}/sdk/embedded/include
  ${SL_LINKA_ROOT}/sdk/embedded/message_gen
  ${OpenCV_INCLUDE_DIRS}
  ${CURL_INCLUDE_DIRS}
  ${catkin_INCLUDE_DIRS}
)

add_executable(tile_scheduler_node
  src/main.cpp
  src/lio_bridge.cpp
  src/chassis_controller.cpp
  src/elevator_client.cpp
  src/elevator_door.cpp
  src/elevator_simulation.cpp
  src/file_management_client.cpp
  src/map_service.cpp
  src/map_save_directory.cpp
  src/modbus_tcp_client.cpp
  src/mqtt_bridge.cpp
  src/planner_adapter.cpp
  src/project_index_store.cpp
  src/radar_controller.cpp
  src/road_network_store.cpp
  src/scheduler_elevator_door.cpp
  src/scheduler_file.cpp
  src/scheduler_map.cpp
  src/scheduler_navigation.cpp
  src/scheduler_node.cpp
  src/scheduler_runtime.cpp
  src/scheduler_task.cpp
  src/scheduler_transport.cpp
  src/transport_preflight.cpp
  src/sl_link_server.cpp
  src/srs_video_streamer.cpp
  src/task_manager.cpp
  src/task_command_journal.cpp
  src/task_execution_logger.cpp
  src/task_point_store.cpp
  ${SL_LINKA_ROOT}/nanopb/pb_common.c
  ${SL_LINKA_ROOT}/nanopb/pb_decode.c
  ${SL_LINKA_ROOT}/nanopb/pb_encode.c
  ${SL_LINKA_ROOT}/sdk/embedded/message_gen/sl_link.pb.c
)

add_dependencies(tile_scheduler_node ${${PROJECT_NAME}_EXPORTED_TARGETS} ${catkin_EXPORTED_TARGETS})

target_link_libraries(tile_scheduler_node
  ${catkin_LIBRARIES}
  ${OpenCV_LIBRARIES}
  ${Boost_LIBRARIES}
  OpenSSL::Crypto
  PkgConfig::SQLITE3
  ${CURL_LIBRARIES}
  Threads::Threads
)

add_executable(lio_mode_manager src/lio_mode_manager.cpp)
target_link_libraries(lio_mode_manager ${catkin_LIBRARIES} Threads::Threads)

add_executable(initialize_lio_grid src/initialize_lio_grid.cpp)
add_dependencies(initialize_lio_grid ${catkin_EXPORTED_TARGETS})
target_link_libraries(initialize_lio_grid ${catkin_LIBRARIES})

install(TARGETS tile_scheduler_node lio_mode_manager initialize_lio_grid
  RUNTIME DESTINATION ${CATKIN_PACKAGE_BIN_DESTINATION}
)

install(DIRECTORY config launch
  DESTINATION ${CATKIN_PACKAGE_SHARE_DESTINATION}
)

option(TRANSCAR_BUILD_SIM_CHECKS "Build local elevator signal validation" OFF)
if(TRANSCAR_BUILD_SIM_CHECKS)
  add_executable(map_bundle_check tests/map_bundle_check.cpp src/map_save_directory.cpp)
  target_link_libraries(map_bundle_check ${Boost_LIBRARIES} ${OpenCV_LIBRARIES} OpenSSL::Crypto)
  add_executable(elevator_door_check tests/elevator_door_check.cpp src/elevator_door.cpp)
  add_executable(transport_preflight_check tests/transport_preflight_check.cpp)
  target_link_libraries(transport_preflight_check ${catkin_LIBRARIES})
  add_executable(heading_goal_check tests/heading_goal_check.cpp src/task_manager.cpp)
  target_link_libraries(heading_goal_check ${catkin_LIBRARIES})
  add_executable(elevator_physics_check tests/elevator_physics_check.cpp src/elevator_client.cpp src/elevator_simulation.cpp)
  add_dependencies(elevator_physics_check ${${PROJECT_NAME}_EXPORTED_TARGETS} ${catkin_EXPORTED_TARGETS})
  target_link_libraries(elevator_physics_check ${catkin_LIBRARIES} ${CURL_LIBRARIES} Threads::Threads "-Wl,--wrap=curl_easy_perform")
  add_executable(elevator_sim_check tests/elevator_sim_check.cpp src/elevator_client.cpp src/elevator_simulation.cpp)
  add_dependencies(elevator_sim_check ${${PROJECT_NAME}_EXPORTED_TARGETS} ${catkin_EXPORTED_TARGETS})
  target_link_libraries(elevator_sim_check ${catkin_LIBRARIES} ${CURL_LIBRARIES} Threads::Threads "-Wl,--wrap=curl_easy_perform")
endif()
