#include <ros/ros.h>
#include <super_lio/SetMap.h>

int main(int argc, char** argv) {
  ros::init(argc, argv, "initialize_lio_grid");
  ros::NodeHandle node;
  ros::NodeHandle config("~");
  super_lio::SetMap load;
  if (!config.getParam("map_path", load.request.map_path) ||
      !config.getParam("map_name", load.request.map_name)) {
    ROS_ERROR("Initial grid requires map_path and map_name");
    return 1;
  }
  load.request.create_dir = false;
  auto client = node.serviceClient<super_lio::SetMap>("/pcd2pgm/get_pgm");
  if (!client.waitForExistence(ros::Duration(30.0)) || !client.call(load) || !load.response.success) {
    ROS_ERROR_STREAM("Initial LIO grid load failed: " << load.response.message);
    return 1;
  }
  ROS_INFO_STREAM("Initial LIO grid loaded: " << load.request.map_name);
  return 0;
}
