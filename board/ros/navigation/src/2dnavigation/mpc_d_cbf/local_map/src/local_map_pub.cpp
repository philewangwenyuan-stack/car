#include <ros/ros.h>
#include <tf/transform_listener.h>
#include <tf_conversions/tf_eigen.h>
#include <std_msgs/Float32MultiArray.h>

#include <pcl/filters/passthrough.h>
#include <pcl/filters/voxel_grid.h>
#include <pcl/segmentation/extract_clusters.h>
#include <pcl_conversions/pcl_conversions.h>
#include <pcl_ros/transforms.h>

#include "ellipse.hpp"

using namespace std;

pcl::PointCloud<pcl::PointXYZ> laserscan_cloud;
pcl::PointCloud<pcl::PointXYZ> laserscan_cloud_global;

pcl::PassThrough<pcl::PointXYZ> pass_x;
pcl::PassThrough<pcl::PointXYZ> pass_y;
pcl::VoxelGrid<pcl::PointXYZ> sor;
pcl::EuclideanClusterExtraction<pcl::PointXYZ> ec;

tf::TransformListener *listener_ptr = nullptr;
tf::StampedTransform base_link_transform;
Eigen::Vector2d robot_position2d;

// ros sub & pub
ros::Subscriber laserscan_sub;
ros::Publisher ellipse_vis_pub;
ros::Publisher local_pcd_pub;
ros::Publisher for_obs_track_pub;

ros::Time msg_time;

// Clustering param
float cluster_tolerance;
int min_cluster_size;
int max_cluster_size;

// robot pose obtain
void updateTF()
{
  while (true)
  {
    try
    {
      listener_ptr->waitForTransform("odom", "base_link", ros::Time(0), ros::Duration(0.1));
      listener_ptr->lookupTransform("odom", "base_link", ros::Time(0), base_link_transform);
      break;
    }
    catch (tf::TransformException &ex)
    {
      ros::Duration(1.0).sleep();
      continue;
    }
  }
}

void pcd_transform()
{
  // 将点云从激光雷达坐标系转换到全局坐标系
  // Eigen::Affine3d affine_transform;
  // tf::transformTFToEigen(base_link_transform, affine_transform);
  // pcl::transformPointCloud(laserscan_cloud, laserscan_cloud_global, affine_transform);
  laserscan_cloud_global = laserscan_cloud;
}

int main(int argc, char **argv)
{
  ros::init(argc, argv, "local_map_pub");
  ros::NodeHandle nh("~");

  local_pcd_pub = nh.advertise<sensor_msgs::PointCloud2>("/local_pcd", 1);
  ellipse_vis_pub = nh.advertise<visualization_msgs::MarkerArray>("/ellipse_vis", 1);
  for_obs_track_pub = nh.advertise<std_msgs::Float32MultiArray>("/for_obs_track", 1);
  
  laserscan_sub = nh.subscribe<sensor_msgs::LaserScan>("/three_wheel/scan", 1, [&](sensor_msgs::LaserScan::ConstPtr msg)
  { 
    msg_time = msg->header.stamp;
    transformLaserScanToPointCloud(msg, laserscan_cloud);        
    updateTF(); 
  });

  // param
  nh.param<float>("localmap_x_size", localmap_x_size, 10.0);
  nh.param<float>("localmap_y_size", localmap_y_size, 10.0);
  nh.param<float>("cluster_tolerance", cluster_tolerance, 0.5);
  nh.param<int>("min_cluster_size", min_cluster_size, 1);
  nh.param<int>("max_cluster_size", max_cluster_size, 200);

  tf::TransformListener listener;
  listener_ptr = &listener;

  sor.setLeafSize(0.05f, 0.05f, 0.05f);
  
  // 设置聚类参数
  ec.setClusterTolerance(cluster_tolerance);
  ec.setMinClusterSize(min_cluster_size);
  ec.setMaxClusterSize(max_cluster_size);

  // main loop
  ros::Rate rate(10);
  while (ros::ok())
  {
    if (laserscan_cloud.empty())
    {
      ros::spinOnce();
      rate.sleep();
      continue;
    }

    // 获取机器人位置
    robot_position2d << base_link_transform.getOrigin().x(), base_link_transform.getOrigin().y();
    
    // 点云坐标变换
    pcd_transform();

    // 过滤点云（限制在局部地图范围内）
    // pcl::PointCloud<pcl::PointXYZ> filtered_cloud;
    // pass_x.setInputCloud(laserscan_cloud_global.makeShared());
    // pass_x.setFilterFieldName("x");
    // pass_x.setFilterLimits(robot_position2d.x() - localmap_x_size / 2, 
    //                       robot_position2d.x() + localmap_x_size / 2);
    // pass_x.filter(filtered_cloud);

    // pass_y.setInputCloud(filtered_cloud.makeShared());
    // pass_y.setFilterFieldName("y");
    // pass_y.setFilterLimits(robot_position2d.y() - localmap_y_size / 2, 
    //                       robot_position2d.y() + localmap_y_size / 2);
    // pass_y.filter(filtered_cloud);

    // // 体素滤波降采样
    // pcl::PointCloud<pcl::PointXYZ> laserscan_cloud_global;
    // sor.setInputCloud(filtered_cloud.makeShared());
    // sor.filter(laserscan_cloud_global);

    // 使用PCL的EuclideanClusterExtraction进行聚类
    vector<Obstacle> clustered_obs;
    
    if (!laserscan_cloud_global.empty())
    {
      ROS_INFO("[Cluster] Processing %lu raw points", laserscan_cloud_global.size());
      
      // 创建KdTree用于加速搜索
      pcl::search::KdTree<pcl::PointXYZ>::Ptr tree(new pcl::search::KdTree<pcl::PointXYZ>);
      tree->setInputCloud(laserscan_cloud_global.makeShared());
      
      // 存储聚类索引
      std::vector<pcl::PointIndices> cluster_indices;
      ec.setSearchMethod(tree);
      ec.setInputCloud(laserscan_cloud_global.makeShared());
      ec.extract(cluster_indices);
      
      // 将聚类结果转换为Obstacle格式
      clustered_obs.resize(cluster_indices.size());
      for (size_t i = 0; i < cluster_indices.size(); ++i)
      {
        for (const auto &idx : cluster_indices[i].indices)
        {
          const auto &pt = laserscan_cloud_global[idx];
          if (std::isfinite(pt.x) && std::isfinite(pt.y))
          {
            clustered_obs[i].emplace_back(pt.x, pt.y);
          }
        }
      }
    }
    ROS_INFO("[Cluster] Found %lu clusters", clustered_obs.size());    

    // 椭圆拟合
    vector<Ellipse> ellipses_array = get_ellipse_array(clustered_obs);
    
    ROS_INFO("[Ellipse] Found %lu ellipses", ellipses_array.size());

    // publish obstacle info
    std_msgs::Float32MultiArray for_obs_track;
    for (const auto &ellipse : ellipses_array)
    {
      for_obs_track.data.push_back(ellipse.cx);
      for_obs_track.data.push_back(ellipse.cy);
      for_obs_track.data.push_back(ellipse.semimajor);
      for_obs_track.data.push_back(ellipse.semiminor);
      for_obs_track.data.push_back(ellipse.theta);
    }
    for_obs_track_pub.publish(for_obs_track);

    // publish pcd data
    sensor_msgs::PointCloud2 local_laserscan_msg;
    pcl::toROSMsg(laserscan_cloud_global, local_laserscan_msg);
    local_laserscan_msg.header.stamp = msg_time;
    local_laserscan_msg.header.frame_id = "base_link";
    local_pcd_pub.publish(local_laserscan_msg);

    // publish ellipse visualization
    visEllipse(ellipses_array, ellipse_vis_pub, msg_time);

    laserscan_cloud.clear();
    laserscan_cloud_global.clear();
    ellipses_array.clear();
    for_obs_track.data.clear();

    ros::spinOnce();
    rate.sleep();
  }
  return 0;
}