#include "tile_scheduler_cpp/scheduler_node.hpp"

#include <ros/ros.h>

int main(int argc, char** argv) {
  ros::init(argc, argv, "tile_scheduler_cpp");
  ros::NodeHandle nh;
  ros::NodeHandle pnh("~");

  tile_scheduler_cpp::SchedulerNode scheduler(nh, pnh);
  scheduler.start();

  ros::spin();
  return 0;
}
