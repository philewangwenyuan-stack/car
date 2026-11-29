#include <math.h>
#include <time.h>
#include <stdio.h>
#include <stdlib.h>
#include <ros/ros.h>

#include <message_filters/subscriber.h>
#include <message_filters/synchronizer.h>
#include <message_filters/sync_policies/approximate_time.h>

#include <std_msgs/Int8.h>
#include <std_msgs/Bool.h>
#include <std_msgs/Float32.h>
#include <nav_msgs/Path.h>
#include <nav_msgs/Odometry.h>
#include <geometry_msgs/PointStamped.h>
#include <geometry_msgs/PolygonStamped.h>
#include <sensor_msgs/Imu.h>
#include <sensor_msgs/PointCloud2.h>
#include <sensor_msgs/Joy.h>
#include <sensor_msgs/LaserScan.h>

#include <tf/transform_datatypes.h>
#include <tf/transform_listener.h>
#include <tf/transform_broadcaster.h>

#include <pcl_conversions/pcl_conversions.h>
#include <pcl/point_cloud.h>
#include <pcl/point_types.h>
#include <pcl/filters/voxel_grid.h>
#include <pcl/kdtree/kdtree_flann.h>

using namespace std;

const double PI = 3.1415926;

#define PLOTPATHSET 1

string pathFolder;
double vehicleLength = 0.6;
double vehicleWidth = 0.6;
double sensorOffsetX = 0;
double sensorOffsetY = 0;
bool twoWayDrive = true;
bool twoWayDriveInit = true;
double laserVoxelSize = 0.05;
double terrainVoxelSize = 0.2;
bool useTerrainAnalysis = false;
bool checkObstacle = true;
bool checkRotObstacle = false;
double adjacentRange = 3.5;
double obstacleHeightThre = 0.2;
double groundHeightThre = 0.1;
double costHeightThre = 0.1;
double costScore = 0.02;
bool useCost = false;
const int laserCloudStackNum = 1;
int laserCloudCount = 0;
int pointPerPathThre = 2;
double minRelZ = -0.5;
double maxRelZ = 0.25;
double maxSpeed = 1.0;
double dirWeight = 0.02;
double dirThre = 90.0;
bool dirToVehicle = false;
double pathScale = 1.0;
double minPathScale = 0.75;
double pathScaleStep = 0.25;
bool pathScaleBySpeed = true;
double minPathRange = 1.0;
double pathRangeStep = 0.5;
bool pathRangeBySpeed = true;
bool pathCropByGoal = true;
bool autonomyMode = false;
double autonomySpeed = 1.0;
double joyToSpeedDelay = 2.0;
double joyToCheckObstacleDelay = 5.0;
double goalClearRange = 0.5;
double goalX = 0;
double goalY = 0;
double lastGoalX = 0;
double lastGoalY = 0;
double startGoalX = 0;
double startGoalY = 0;

float joySpeed = 0;
float joySpeedRaw = 0;
float joyDir = 0;

const int pathNum = 343;
const int groupNum = 7;
float gridVoxelSize = 0.02;
float searchRadius = 0.45;
float gridVoxelOffsetX = 3.2;
float gridVoxelOffsetY = 4.5;
const int gridVoxelNumX = 161;
const int gridVoxelNumY = 451;
const int gridVoxelNum = gridVoxelNumX * gridVoxelNumY;

pcl::PointCloud<pcl::PointXYZI>::Ptr laserCloudCrop(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr laserCloudDwz(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr terrainCloud(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr terrainCloudCrop(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr terrainCloudDwz(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr laserCloudStack[laserCloudStackNum];
pcl::PointCloud<pcl::PointXYZI>::Ptr plannerCloud(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr plannerCloudCrop(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr boundaryCloud(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZI>::Ptr addedObstacles(new pcl::PointCloud<pcl::PointXYZI>());
pcl::PointCloud<pcl::PointXYZ>::Ptr startPaths[groupNum];
#if PLOTPATHSET == 1
pcl::PointCloud<pcl::PointXYZI>::Ptr paths[pathNum];
pcl::PointCloud<pcl::PointXYZI>::Ptr freePaths(new pcl::PointCloud<pcl::PointXYZI>());
#endif

int pathList[pathNum] = {0};
float endDirPathList[pathNum] = {0};
int clearPathList[36 * pathNum] = {0};
float pathPenaltyList[36 * pathNum] = {0};
float clearPathPerGroupScore[36 * groupNum] = {0};
std::vector<int> correspondences[gridVoxelNum];

bool newLaserCloud = false;
bool newTerrainCloud = false;

double odomTime = 0;
double joyTime = 0;

float vehicleRoll = 0, vehiclePitch = 0, vehicleYaw = 0;
float vehicleX = 0, vehicleY = 0, vehicleZ = 0;

pcl::VoxelGrid<pcl::PointXYZI> laserDwzFilter, terrainDwzFilter;

nav_msgs::Odometry odomMsg;
ros::Publisher pubPlannerCloud;
ros::Publisher pubPathPoint;
ros::Publisher pubTemGoal;
ros::Publisher pubInElevator, pubOutElevator;

// 临时目标点（按 8m 间隔从全局路径采样），用于增量式发布
std::vector<Eigen::Vector3d> temGoalVec;
int currentTemGoalIdx = 0;
const float temGoalInterval = 8.0;    // 临时目标点之间的距离间隔（米）
const float temGoalReachThre = 1.2;    // 判定当前临时目标点已到达的距离阈值（米）
const float turnAngleThre = 10.0 * M_PI / 180.0;  // 转弯判定阈值（航向变化，弧度），超过则直接取该路径点
const float minGuideDist = 1.0;       // 相邻引导点之间最小距 离（米），转弯点优先级高于直线采样点
bool temGoalInit = false;
bool finalGoalReached = false;
bool in_elevator = false;
bool out_elevator = false;
bool loadingGoalInit = false;
bool path_state = true;

void odometryHandler(const nav_msgs::Odometry::ConstPtr& odom)
{
  odomTime = odom->header.stamp.toSec();

  double roll, pitch, yaw;
  geometry_msgs::Quaternion geoQuat = odom->pose.pose.orientation;
  tf::Matrix3x3(tf::Quaternion(geoQuat.x, geoQuat.y, geoQuat.z, geoQuat.w)).getRPY(roll, pitch, yaw);

  vehicleRoll = roll;
  vehiclePitch = pitch;
  vehicleYaw = yaw;
  vehicleX = odom->pose.pose.position.x - cos(yaw) * sensorOffsetX + sin(yaw) * sensorOffsetY;
  vehicleY = odom->pose.pose.position.y - sin(yaw) * sensorOffsetX - cos(yaw) * sensorOffsetY;

  vehicleZ = odom->pose.pose.position.z;
}

void laserScanHandler(const sensor_msgs::LaserScan::ConstPtr& laserScan)
{

  static tf::TransformListener listener;
  tf::StampedTransform sensor_to_base;
  try {
    listener.lookupTransform("base_link", laserScan->header.frame_id,
                             laserScan->header.stamp, sensor_to_base);
  } catch (const tf::TransformException& ex) {
    laserCloudCrop->clear();
    newLaserCloud = false;
    ROS_WARN_THROTTLE(1.0, "Scan transform unavailable: %s", ex.what());
    return;
  }
  // 2D 激光雷达数据：极坐标转笛卡尔坐标
    int numPoints = laserScan->ranges.size();
    float angle = laserScan->angle_min;
    float angleIncrement = laserScan->angle_increment;

    pcl::PointXYZI point;
    laserCloudCrop->clear();
    for (int i = 0; i < numPoints; i++) {
      float range = laserScan->ranges[i];

      // 过滤无效数据（inf、nan、范围外）
      if (!std::isfinite(range) || range < 0.2 || range > 30) {
        angle += angleIncrement;
        continue;
      }

      // 过滤太近和太远的点
      // if (range < 0.2) {
      //   angle += angleIncrement;
      //   continue;
      // }

      // 极坐标转笛卡尔坐标（在 base_link 坐标系中）
      point.x = range * cos(angle);
      point.y = range * sin(angle);
      const tf::Vector3 transformed = sensor_to_base * tf::Vector3(point.x, point.y, 0.0);
      point.x = transformed.x();
      point.y = transformed.y();
      point.z = transformed.z();
      point.intensity = 255.0;
      
      // if (angle > -M_PI && angle < M_PI && std::sqrt(point.x * point.x + point.y * point.y) > 0.4)
    if (angle > -M_PI && angle < M_PI && point.x > 0.3)
      laserCloudCrop->push_back(point);
      angle += angleIncrement;
    }

    sensor_msgs::PointCloud2 laserCloudCropMsg;
    pcl::toROSMsg(*laserCloudCrop, laserCloudCropMsg);
    laserCloudCropMsg.header.frame_id = "base_link";
    laserCloudCropMsg.header.stamp = laserScan->header.stamp;
    pubPlannerCloud.publish(laserCloudCropMsg);

    // 激光数据直接在 base_link 坐标系中使用，不需要 TF 转换
    // ROS_INFO("laserCloudCrop size: %d", laserCloudCrop->points.size());

  // if (!useTerrainAnalysis) { 
    laserCloudDwz->clear();
    *laserCloudDwz = *laserCloudCrop;

    newLaserCloud = true;
  // }

  // if (useTerrainAnalysis) {
    terrainCloud->clear();
    *terrainCloud = *laserCloudCrop;

    pcl::PointXYZI point_terrain;
    terrainCloudCrop->clear();
    int terrainCloudSize = terrainCloud->points.size();
    for (int i = 0; i < terrainCloudSize; i++) {
      point_terrain = terrainCloud->points[i];

      float pointX = point_terrain.x;
      float pointY = point_terrain.y;
      float pointZ = point_terrain.z;

      float dis = sqrt((pointX - vehicleX) * (pointX - vehicleX) + (pointY - vehicleY) * (pointY - vehicleY));
      // ROS_INFO("dis: %f", dis);
      if (dis < adjacentRange && (point_terrain.intensity > obstacleHeightThre || useCost)) {
        point_terrain.x = pointX;
        point_terrain.y = pointY;
        point_terrain.z = pointZ;
        terrainCloudCrop->push_back(point_terrain); 
      }
    }
    // ROS_INFO("terrainCloudCrop size: %d", terrainCloudCrop->points.size());

    terrainCloudDwz->clear();
    *terrainCloudDwz = *terrainCloudCrop;

    newTerrainCloud = true;
  // }
}

void joystickHandler(const sensor_msgs::Joy::ConstPtr& joy)
{
  joyTime = ros::Time::now().toSec();

  joySpeedRaw = sqrt(joy->axes[3] * joy->axes[3] + joy->axes[4] * joy->axes[4]);
  joySpeed = joySpeedRaw;
  if (joySpeed > 1.0) joySpeed = 1.0;
  if (joy->axes[4] == 0) joySpeed = 0;

  if (joySpeed > 0) {
    joyDir = atan2(joy->axes[3], joy->axes[4]) * 180 / PI;
    if (joy->axes[4] < 0) joyDir *= -1;
  }

  if (joy->axes[4] < 0 && !twoWayDrive) joySpeed = 0;

  if (joy->axes[2] > -0.1) {
    autonomyMode = false;
  } else {
    autonomyMode = true;
  }

  if (joy->axes[5] > -0.1) {
    checkObstacle = true;
  } else {
    checkObstacle = false;
  }
}

void inElevatorGoalHandler(const geometry_msgs::PoseStamped::ConstPtr& goal)
{
  goalX = goal->pose.position.x;
  goalY = goal->pose.position.y;
  in_elevator = true;
  twoWayDrive = false;
  std_msgs::Bool inElevatorMsg;
  inElevatorMsg.data = in_elevator;
  pubInElevator.publish(inElevatorMsg);
}

void outElevatorGoalHandler(const geometry_msgs::PoseStamped::ConstPtr& goal)
{
  startGoalX = goal->pose.position.x;
  startGoalY = goal->pose.position.y;
  out_elevator = true;
  path_state = false;
  loadingGoalInit = true;
  twoWayDrive = false;
  std_msgs::Bool outElevatorMsg;
  outElevatorMsg.data = out_elevator;
  pubOutElevator.publish(outElevatorMsg);
}



void loadingGoalHandler(const geometry_msgs::PoseStamped::ConstPtr& goal)
{
    startGoalX = goal->pose.position.x;
    startGoalY = goal->pose.position.y;
    loadingGoalInit = true;
}

void pathStateHandler(const std_msgs::Bool::ConstPtr& msg)
{

  path_state = msg->data;
  in_elevator = false;
  
  twoWayDrive = twoWayDriveInit;

}

void pathHandler(const nav_msgs::Path::ConstPtr& path)
{
  ROS_INFO("path size: %d", path->poses.size());

  // 根据全局路径生成临时目标点序列：直线段按 temGoalInterval 距离间隔采样，转弯处直接取路径点
  // 最后一个临时目标点为路径终点
  temGoalVec.clear();
  currentTemGoalIdx = 0;
  finalGoalReached = false;
  temGoalInit = false;

  if (path->poses.size() == 0) {
    return;
  } else if (path->poses.size() == 1) {
    // 路径只有一个点，直接作为临时目标
    temGoalVec.push_back(Eigen::Vector3d(
      path->poses[0].pose.position.x,
      path->poses[0].pose.position.y,
      0.0));
    temGoalInit = true;
    return;
  }

  // 沿路径累积距离，直线段按 temGoalInterval 间隔采样
  // 转弯点（dYaw > turnAngleThre）必为引导点；相邻引导点间距不小于 minGuideDist
  //   - 转弯点优先级高于直线采样点：距离太近时转弯点替换前一个点
  //   - 直线采样点距离太近时跳过
  float cumulativeDis = 0.0;
  float nextSampleDis = temGoalInterval;
  float prevX = path->poses[0].pose.position.x;
  float prevY = path->poses[0].pose.position.y;

  // 引导点加入逻辑：
  //   - 直线采样点：直接加入，间隔由 temGoalInterval 控制
  //   - 转弯点：检查与上一个转弯点的距离，< minGuideDist 则替换，否则加入
  int lastTurnIdx = -1;  // 上一个转弯引导点在 temGoalVec 中的索引
  auto addGuidePoint = [&](float x, float y, float yaw, bool isTurn) {
    if (isTurn) {
      if (lastTurnIdx >= 0) {
        const Eigen::Vector3d& lastTurnP = temGoalVec[lastTurnIdx];
        float dx = x - lastTurnP.x();
        float dy = y - lastTurnP.y();
        if (sqrt(dx * dx + dy * dy) < minGuideDist) {
          temGoalVec[lastTurnIdx] = Eigen::Vector3d(x, y, yaw);
          return;
        }
      }
      temGoalVec.push_back(Eigen::Vector3d(x, y, yaw));
      lastTurnIdx = temGoalVec.size() - 1;
    } else {
      temGoalVec.push_back(Eigen::Vector3d(x, y, yaw));
    }
  };

  for (int i = 1; i < (int)path->poses.size(); i++) {
    float px = path->poses[i].pose.position.x;
    float py = path->poses[i].pose.position.y;
    float segDis = sqrt((px - prevX) * (px - prevX) + (py - prevY) * (py - prevY));
    cumulativeDis += segDis;

    float inYaw = atan2(py - prevY, px - prevX);

    // 检测转弯点：当前段航向与下一段航向的偏差超过阈值
    bool isTurnPoint = false;
    if (i < (int)path->poses.size() - 1) {
      float nextX = path->poses[i + 1].pose.position.x;
      float nextY = path->poses[i + 1].pose.position.y;
      float outYaw = atan2(nextY - py, nextX - px);
      float dYaw = outYaw - inYaw;
      while (dYaw > M_PI) dYaw -= 2.0f * (float)M_PI;
      while (dYaw < -M_PI) dYaw += 2.0f * (float)M_PI;
      isTurnPoint = (fabs(dYaw) > turnAngleThre);
    }

    if (isTurnPoint) {
      // 转弯点：必为引导点，距离太近则替换前一个
      addGuidePoint(px, py, inYaw, true);
      cumulativeDis = 0.0f;
      nextSampleDis = temGoalInterval;
    } else {
      // 直线段：按距离间隔插值采样
      while (cumulativeDis >= nextSampleDis) {
        float ratio = (nextSampleDis - (cumulativeDis - segDis)) / segDis;
        if (ratio < 0) ratio = 0;
        if (ratio > 1) ratio = 1;
        float sampleX = prevX + ratio * (px - prevX);
        float sampleY = prevY + ratio * (py - prevY);
        addGuidePoint(sampleX, sampleY, inYaw, false);
        nextSampleDis += temGoalInterval;
      }
    }

    prevX = px;
    prevY = py;
  }

  // 最后加入路径终点
  int lastIdx = path->poses.size() - 1;
  float lastX = path->poses[lastIdx].pose.position.x;
  float lastY = path->poses[lastIdx].pose.position.y;
  float prevX2 = path->poses[lastIdx - 1].pose.position.x;
  float prevY2 = path->poses[lastIdx - 1].pose.position.y;
  float lastYaw = atan2(lastY - prevY2, lastX - prevX2);

  if (temGoalVec.empty()) {
    // 整条路径都不够一个 temGoalInterval，直接用终点
    temGoalVec.push_back(Eigen::Vector3d(lastX, lastY, lastYaw));
  } else {
    // 若最后一个采样点与终点很近，替换为终点；否则追加终点
    Eigen::Vector3d lastSample = temGoalVec.back();
    float lastSegDis = sqrt((lastX - lastSample.x()) * (lastX - lastSample.x())
                          + (lastY - lastSample.y()) * (lastY - lastSample.y()));
    if (lastSegDis > 0.1) {
      temGoalVec.push_back(Eigen::Vector3d(lastX, lastY, lastYaw));
    } else {
      temGoalVec.back() = Eigen::Vector3d(lastX, lastY, lastYaw);
    }

    pcl::PointCloud<pcl::PointXYZ> path_points;
    for (auto &pt : temGoalVec)
    {
      pcl::PointXYZ p;
      p.x = pt[0];
      p.y = pt[1];
      p.z = 0.0;
      path_points.points.push_back(p);
    }

    sensor_msgs::PointCloud2 path_points_msg;
    pcl::toROSMsg(path_points, path_points_msg);
    path_points_msg.header.frame_id = "map";
    path_points_msg.header.stamp = path->header.stamp;
    pubPathPoint.publish(path_points_msg);
  }

  temGoalInit = true;
  ROS_INFO("temGoalVec size: %d (interval=%.2fm)", (int)temGoalVec.size(), temGoalInterval);
}

void speedHandler(const std_msgs::Float32::ConstPtr& speed)
{
  double speedTime = ros::Time::now().toSec();

  if (autonomyMode && speedTime - joyTime > joyToSpeedDelay && joySpeedRaw == 0) {
    joySpeed = speed->data / maxSpeed;

    if (joySpeed < 0) joySpeed = 0;
    else if (joySpeed > 1.0) joySpeed = 1.0;
  }
}

void boundaryHandler(const geometry_msgs::PolygonStamped::ConstPtr& boundary)
{
  boundaryCloud->clear();
  pcl::PointXYZI point, point1, point2;
  int boundarySize = boundary->polygon.points.size();

  if (boundarySize >= 1) {
    point2.x = boundary->polygon.points[0].x;
    point2.y = boundary->polygon.points[0].y;
    point2.z = boundary->polygon.points[0].z;
  }

  for (int i = 0; i < boundarySize; i++) {
    point1 = point2;

    point2.x = boundary->polygon.points[i].x;
    point2.y = boundary->polygon.points[i].y;
    point2.z = boundary->polygon.points[i].z;

    if (point1.z == point2.z) {
      float disX = point1.x - point2.x;
      float disY = point1.y - point2.y;
      float dis = sqrt(disX * disX + disY * disY);

      int pointNum = int(dis / terrainVoxelSize) + 1;
      for (int pointID = 0; pointID < pointNum; pointID++) {
        point.x = float(pointID) / float(pointNum) * point1.x + (1.0 - float(pointID) / float(pointNum)) * point2.x;
        point.y = float(pointID) / float(pointNum) * point1.y + (1.0 - float(pointID) / float(pointNum)) * point2.y;
        point.z = 0;
        point.intensity = 100.0;

        for (int j = 0; j < pointPerPathThre; j++) {
          boundaryCloud->push_back(point);
        }
      }
    }
  }
}

void addedObstaclesHandler(const sensor_msgs::PointCloud2ConstPtr& addedObstacles2)
{
  addedObstacles->clear();
  pcl::fromROSMsg(*addedObstacles2, *addedObstacles);

  int addedObstaclesSize = addedObstacles->points.size();
  for (int i = 0; i < addedObstaclesSize; i++) {
    addedObstacles->points[i].intensity = 200.0;
  }
}

void checkObstacleHandler(const std_msgs::Bool::ConstPtr& checkObs)
{
  double checkObsTime = ros::Time::now().toSec();

  if (autonomyMode && checkObsTime - joyTime > joyToCheckObstacleDelay) {
    checkObstacle = checkObs->data;
  }
}

int readPlyHeader(FILE *filePtr)
{
  char str[50];
  int val, pointNum;
  string strCur, strLast;
  while (strCur != "end_header") {
    val = fscanf(filePtr, "%s", str);
    if (val != 1) {
      printf ("\nError reading input files, exit.\n\n");
      exit(1);
    }

    strLast = strCur;
    strCur = string(str);

    if (strCur == "vertex" && strLast == "element") {
      val = fscanf(filePtr, "%d", &pointNum);
      if (val != 1) {
        printf ("\nError reading input files, exit.\n\n");
        exit(1);
      }
    }
  }

  return pointNum;
}

void readStartPaths()
{
  string fileName = pathFolder + "/startPaths.ply";

  FILE *filePtr = fopen(fileName.c_str(), "r");
  if (filePtr == NULL) {
    printf ("\nCannot read input files, exit.\n\n");
    exit(1);
  }

  int pointNum = readPlyHeader(filePtr);

  pcl::PointXYZ point;
  int val1, val2, val3, val4, groupID;
  for (int i = 0; i < pointNum; i++) {
    val1 = fscanf(filePtr, "%f", &point.x);
    val2 = fscanf(filePtr, "%f", &point.y);
    val3 = fscanf(filePtr, "%f", &point.z);
    val4 = fscanf(filePtr, "%d", &groupID);

    if (val1 != 1 || val2 != 1 || val3 != 1 || val4 != 1) {
      printf ("\nError reading input files, exit.\n\n");
        exit(1);
    }

    if (groupID >= 0 && groupID < groupNum) {
      startPaths[groupID]->push_back(point);
    }
  }

  fclose(filePtr);
}

#if PLOTPATHSET == 1
void readPaths()
{
  string fileName = pathFolder + "/paths.ply";

  FILE *filePtr = fopen(fileName.c_str(), "r");
  if (filePtr == NULL) {
    printf ("\nCannot read input files, exit.\n\n");
    exit(1);
  }

  int pointNum = readPlyHeader(filePtr);

  pcl::PointXYZI point;
  int pointSkipNum = 30;
  int pointSkipCount = 0;
  int val1, val2, val3, val4, val5, pathID;
  for (int i = 0; i < pointNum; i++) {
    val1 = fscanf(filePtr, "%f", &point.x);
    val2 = fscanf(filePtr, "%f", &point.y);
    val3 = fscanf(filePtr, "%f", &point.z);
    val4 = fscanf(filePtr, "%d", &pathID);
    val5 = fscanf(filePtr, "%f", &point.intensity);

    if (val1 != 1 || val2 != 1 || val3 != 1 || val4 != 1 || val5 != 1) {
      printf ("\nError reading input files, exit.\n\n");
        exit(1);
    }

    if (pathID >= 0 && pathID < pathNum) {
      pointSkipCount++;
      if (pointSkipCount > pointSkipNum) {
        paths[pathID]->push_back(point);
        pointSkipCount = 0;
      }
    }
  }

  fclose(filePtr);
}
#endif

void readPathList()
{
  string fileName = pathFolder + "/pathList.ply";

  FILE *filePtr = fopen(fileName.c_str(), "r");
  if (filePtr == NULL) {
    printf ("\nCannot read input files, exit.\n\n");
    exit(1);
  }

  if (pathNum != readPlyHeader(filePtr)) {
    printf ("\nIncorrect path number, exit.\n\n");
    exit(1);
  }

  int val1, val2, val3, val4, val5, pathID, groupID;
  float endX, endY, endZ;
  for (int i = 0; i < pathNum; i++) {
    val1 = fscanf(filePtr, "%f", &endX);
    val2 = fscanf(filePtr, "%f", &endY);
    val3 = fscanf(filePtr, "%f", &endZ);
    val4 = fscanf(filePtr, "%d", &pathID);
    val5 = fscanf(filePtr, "%d", &groupID);

    if (val1 != 1 || val2 != 1 || val3 != 1 || val4 != 1 || val5 != 1) {
      printf ("\nError reading input files, exit.\n\n");
        exit(1);
    }

    if (pathID >= 0 && pathID < pathNum && groupID >= 0 && groupID < groupNum) {
      pathList[pathID] = groupID;
      endDirPathList[pathID] = 2.0 * atan2(endY, endX) * 180 / PI;
    }
  }

  fclose(filePtr);
}

void readCorrespondences()
{
  string fileName = pathFolder + "/correspondences.txt";

  FILE *filePtr = fopen(fileName.c_str(), "r");
  if (filePtr == NULL) {
    printf ("\nCannot read input files, exit.\n\n");
    exit(1);
  }

  int val1, gridVoxelID, pathID;
  for (int i = 0; i < gridVoxelNum; i++) {
    val1 = fscanf(filePtr, "%d", &gridVoxelID);
    if (val1 != 1) {
      printf ("\nError reading input files, exit.\n\n");
        exit(1);
    }

    while (1) {
      val1 = fscanf(filePtr, "%d", &pathID);
      if (val1 != 1) {
        printf ("\nError reading input files, exit.\n\n");
          exit(1);
      }

      if (pathID != -1) {
        if (gridVoxelID >= 0 && gridVoxelID < gridVoxelNum && pathID >= 0 && pathID < pathNum) {
          correspondences[gridVoxelID].push_back(pathID);
        }
      } else {
        break;
      }
    }
  }

  fclose(filePtr);
}

int main(int argc, char** argv)
{
  ros::init(argc, argv, "localPlanner");
  ros::NodeHandle nh;
  ros::NodeHandle nhPrivate = ros::NodeHandle("~");

  nhPrivate.getParam("pathFolder", pathFolder);
  nhPrivate.getParam("vehicleLength", vehicleLength);
  nhPrivate.getParam("vehicleWidth", vehicleWidth);
  nhPrivate.getParam("sensorOffsetX", sensorOffsetX);
  nhPrivate.getParam("sensorOffsetY", sensorOffsetY);
  nhPrivate.getParam("twoWayDrive", twoWayDrive);
  twoWayDriveInit = twoWayDrive;
  nhPrivate.getParam("laserVoxelSize", laserVoxelSize);
  nhPrivate.getParam("terrainVoxelSize", terrainVoxelSize);
  nhPrivate.getParam("useTerrainAnalysis", useTerrainAnalysis);
  nhPrivate.getParam("checkObstacle", checkObstacle);
  nhPrivate.getParam("checkRotObstacle", checkRotObstacle);
  nhPrivate.getParam("adjacentRange", adjacentRange);
  nhPrivate.getParam("obstacleHeightThre", obstacleHeightThre);
  nhPrivate.getParam("groundHeightThre", groundHeightThre);
  nhPrivate.getParam("costHeightThre", costHeightThre);
  nhPrivate.getParam("costScore", costScore);
  nhPrivate.getParam("useCost", useCost);
  nhPrivate.getParam("pointPerPathThre", pointPerPathThre);
  nhPrivate.getParam("minRelZ", minRelZ);
  nhPrivate.getParam("maxRelZ", maxRelZ);
  nhPrivate.getParam("maxSpeed", maxSpeed);
  nhPrivate.getParam("dirWeight", dirWeight);
  nhPrivate.getParam("dirThre", dirThre);
  nhPrivate.getParam("dirToVehicle", dirToVehicle);
  nhPrivate.getParam("pathScale", pathScale);
  nhPrivate.getParam("minPathScale", minPathScale);
  nhPrivate.getParam("pathScaleStep", pathScaleStep);
  nhPrivate.getParam("pathScaleBySpeed", pathScaleBySpeed);
  nhPrivate.getParam("minPathRange", minPathRange);
  nhPrivate.getParam("pathRangeStep", pathRangeStep);
  nhPrivate.getParam("pathRangeBySpeed", pathRangeBySpeed);
  nhPrivate.getParam("pathCropByGoal", pathCropByGoal);
  nhPrivate.getParam("autonomyMode", autonomyMode);
  nhPrivate.getParam("autonomySpeed", autonomySpeed);
  nhPrivate.getParam("joyToSpeedDelay", joyToSpeedDelay);
  nhPrivate.getParam("joyToCheckObstacleDelay", joyToCheckObstacleDelay);
  nhPrivate.getParam("goalClearRange", goalClearRange);
  nhPrivate.getParam("goalX", goalX);
  nhPrivate.getParam("goalY", goalY);

  ros::Subscriber subOdometry = nh.subscribe<nav_msgs::Odometry>
                                ("/odom", 10, odometryHandler);

  ros::Subscriber subLaserCloud = nh.subscribe<sensor_msgs::LaserScan>
                                  ("/scan", 10, laserScanHandler);

  ros::Subscriber subJoystick = nh.subscribe<sensor_msgs::Joy> ("/joy", 5, joystickHandler);

  ros::Subscriber subElevatorGoal = nh.subscribe<geometry_msgs::PoseStamped> ("/in_elevator/goal", 5, inElevatorGoalHandler);

  ros::Subscriber subOutElevatorGoal = nh.subscribe<geometry_msgs::PoseStamped> ("/out_elevator/goal", 5, outElevatorGoalHandler);

  ros::Subscriber subGoal = nh.subscribe<geometry_msgs::PoseStamped> ("/move_base_simple/goal", 5, loadingGoalHandler);
  
  ros::Subscriber subPath = nh.subscribe<nav_msgs::Path> ("/move_base/GlobalPlanner/plan", 5, pathHandler);
 
  ros::Subscriber subPathState = nh.subscribe<std_msgs::Bool> ("/move_base/GlobalPlanner/get_path", 5, pathStateHandler);
  
  pubTemGoal = nh.advertise<geometry_msgs::PointStamped> ("/temp_goal", 5);
  
  pubInElevator = nh.advertise<std_msgs::Bool> ("/in_elevator", 5);

  pubOutElevator = nh.advertise<std_msgs::Bool> ("/out_elevator", 5);

  ros::Subscriber subSpeed = nh.subscribe<std_msgs::Float32> ("/speed", 5, speedHandler);

  ros::Subscriber subBoundary = nh.subscribe<geometry_msgs::PolygonStamped> ("/navigation_boundary", 5, boundaryHandler);

  ros::Subscriber subAddedObstacles = nh.subscribe<sensor_msgs::PointCloud2> ("/added_obstacles", 5, addedObstaclesHandler);

  ros::Subscriber subCheckObstacle = nh.subscribe<std_msgs::Bool> ("/check_obstacle", 5, checkObstacleHandler);

  ros::Publisher pubPath = nh.advertise<nav_msgs::Path> ("/local_path", 5);
  nav_msgs::Path path;

  pubPlannerCloud = nh.advertise<sensor_msgs::PointCloud2> ("/planner_cloud", 5);

  pubPathPoint = nh.advertise<sensor_msgs::PointCloud2> ("/path_points_", 5);

  ros::Publisher pubStop = nh.advertise<std_msgs::Int8> ("/stop", 5);

  #if PLOTPATHSET == 1
  ros::Publisher pubFreePaths = nh.advertise<sensor_msgs::PointCloud2> ("/free_paths", 2);
  #endif

  //ros::Publisher pubLaserCloud = nh.advertise<sensor_msgs::PointCloud2> ("/stacked_scans", 2);

  printf ("\nReading path files.\n");

  if (autonomyMode) {
    joySpeed = autonomySpeed / maxSpeed;

    if (joySpeed < 0) joySpeed = 0;
    else if (joySpeed > 1.0) joySpeed = 1.0;
  }

  for (int i = 0; i < laserCloudStackNum; i++) {
    laserCloudStack[i].reset(new pcl::PointCloud<pcl::PointXYZI>());
  }
  for (int i = 0; i < groupNum; i++) {
    startPaths[i].reset(new pcl::PointCloud<pcl::PointXYZ>());
  }
  #if PLOTPATHSET == 1
  for (int i = 0; i < pathNum; i++) {
    paths[i].reset(new pcl::PointCloud<pcl::PointXYZI>());
  }
  #endif
  for (int i = 0; i < gridVoxelNum; i++) {
    correspondences[i].resize(0);
  }


  readStartPaths();
  #if PLOTPATHSET == 1
  readPaths();
  #endif
  readPathList();
  readCorrespondences();

  printf ("\nInitialization complete.\n\n");

  ros::Rate rate(100);
  bool status = ros::ok();
  while (status) {
    ros::spinOnce();

    // 增量式临时目标点更新：检查当前位置是否到达当前临时目标点附近
    // 到达后切换到下一个临时目标点，最后一个就是路径终点
    if ( !in_elevator && temGoalInit && !temGoalVec.empty() && currentTemGoalIdx < (int)temGoalVec.size()) {
      Eigen::Vector3d curTem = temGoalVec[currentTemGoalIdx];
      float dx = curTem.x() - vehicleX;
      float dy = curTem.y() - vehicleY;
      float disToCur = sqrt(dx * dx + dy * dy);

      if (disToCur < temGoalReachThre) {
        currentTemGoalIdx++;
        if (currentTemGoalIdx < (int)temGoalVec.size()) {
          ROS_INFO("Reach temGoal[%d/%d], move to next: (%.2f, %.2f)",
                   currentTemGoalIdx, (int)temGoalVec.size(),
                   temGoalVec[currentTemGoalIdx].x(), temGoalVec[currentTemGoalIdx].y());
        } else {
          currentTemGoalIdx = (int)temGoalVec.size() - 1;  // 保持在终点
          if (!finalGoalReached) {
            finalGoalReached = true;
            ROS_INFO("Reach final temGoal[%d], path done", currentTemGoalIdx);
          }
        }
      }

      if (currentTemGoalIdx < (int)temGoalVec.size()) {
        Eigen::Vector3d pubGoal = temGoalVec[currentTemGoalIdx];
        goalX = pubGoal.x();
        goalY = pubGoal.y();
      }
    }
    // 处理当前车辆不在路网内但离装货点不远的情况
    if (!path_state && loadingGoalInit)
    {
      goalX = startGoalX;
      goalY = startGoalY;
      loadingGoalInit = false;
    }
    // 可视化当前临时目标点
    {
      geometry_msgs::PointStamped tempGoal;
      tempGoal.header.frame_id = "map";
      tempGoal.header.stamp = ros::Time::now();
      tempGoal.point.x = goalX;
      tempGoal.point.y = goalY;
      tempGoal.point.z = 0.0;
      pubTemGoal.publish(tempGoal);

      if (goalX != lastGoalX || goalY != lastGoalY)
      {
        std_msgs::Int8 stopMsg;
        stopMsg.data = 0;
        pubStop.publish(stopMsg);
      }

      lastGoalX = goalX;
      lastGoalY = goalY;
    }

    if (newLaserCloud || newTerrainCloud) {
      if (newLaserCloud) {
        newLaserCloud = false;

        laserCloudStack[laserCloudCount]->clear();
        *laserCloudStack[laserCloudCount] = *laserCloudDwz;
        laserCloudCount = (laserCloudCount + 1) % laserCloudStackNum;

        plannerCloud->clear();
        for (int i = 0; i < laserCloudStackNum; i++) {
          *plannerCloud += *laserCloudStack[i];
        }
      }

      if (newTerrainCloud) {
        newTerrainCloud = false;

        if (useTerrainAnalysis) {
          plannerCloud->clear();
          *plannerCloud = *terrainCloudDwz;
        }
      }

      // 2D 激光数据已在 base_link 坐标系中，不需要做坐标变换
      pcl::PointXYZI point;
      plannerCloudCrop->clear();
      int plannerCloudSize = plannerCloud->points.size();
      for (int i = 0; i < plannerCloudSize; i++) {
        float x = plannerCloud->points[i].x;
        float y = plannerCloud->points[i].y;
        float z = plannerCloud->points[i].z;

        point.x = x;
        point.y = y;
        point.z = z;
        point.intensity = plannerCloud->points[i].intensity;

        float dis = sqrt(point.x * point.x + point.y * point.y);
        if (dis < adjacentRange && dis > 0.1) {
          plannerCloudCrop->push_back(point);
        }
      }

      int addedObstaclesSize = addedObstacles->points.size();
      for (int i = 0; i < addedObstaclesSize; i++) {
        // addedObstacles 同样视为 base_link 坐标系
        point.x = addedObstacles->points[i].x;
        point.y = addedObstacles->points[i].y;
        point.z = addedObstacles->points[i].z;
        point.intensity = addedObstacles->points[i].intensity;

        float dis = sqrt(point.x * point.x + point.y * point.y);
        if (dis < adjacentRange) {
          plannerCloudCrop->push_back(point);
        }
      }

      float pathRange = adjacentRange;
      if (pathRangeBySpeed) pathRange = adjacentRange * joySpeed;
      if (pathRange < minPathRange) pathRange = minPathRange;
      float relativeGoalDis = adjacentRange;

      if (autonomyMode) {
        // 直接计算目标点相对车辆位置（odom -> base_link 手动转换）
        float deltaX = goalX - vehicleX;
        float deltaY = goalY - vehicleY;
        float relativeGoalX = deltaX * cos(vehicleYaw) + deltaY * sin(vehicleYaw);
        float relativeGoalY = -deltaX * sin(vehicleYaw) + deltaY * cos(vehicleYaw);

        relativeGoalDis = sqrt(relativeGoalX * relativeGoalX + relativeGoalY * relativeGoalY);
        joyDir = atan2(relativeGoalY, relativeGoalX) * 180 / PI;

        if (!twoWayDrive) {
          if (joyDir > 90.0) joyDir = 90.0;
          else if (joyDir < -90.0) joyDir = -90.0;
        }
      }

      bool pathFound = false;
      float defPathScale = pathScale;
      if (pathScaleBySpeed) pathScale = defPathScale * joySpeed;
      if (pathScale < minPathScale) pathScale = minPathScale;

      while (pathScale >= minPathScale && pathRange >= minPathRange) {
        for (int i = 0; i < 36 * pathNum; i++) {
          clearPathList[i] = 0;
          pathPenaltyList[i] = 0;
        }
        for (int i = 0; i < 36 * groupNum; i++) {
          clearPathPerGroupScore[i] = 0;
        }

        float minObsAngCW = -180.0;
        float minObsAngCCW = 180.0;
        float diameter = sqrt(vehicleLength / 2.0 * vehicleLength / 2.0 + vehicleWidth / 2.0 * vehicleWidth / 2.0);
        float angOffset = atan2(vehicleWidth, vehicleLength) * 180.0 / PI;
        int plannerCloudCropSize = plannerCloudCrop->points.size();
        int processedCount = 0;
        int skippedRange = 0;
        int skippedGoal = 0;
        for (int i = 0; i < plannerCloudCropSize; i++) {
          float x = plannerCloudCrop->points[i].x / pathScale;
          float y = plannerCloudCrop->points[i].y / pathScale;
          float h = plannerCloudCrop->points[i].intensity;
          float dis = sqrt(x * x + y * y);

          // 距离过滤：超出路径搜索范围或目标范围则跳过
          bool inPathRange = (dis < pathRange / pathScale);
          bool inGoalRange = (dis <= (relativeGoalDis + goalClearRange) / pathScale);
          if (!inPathRange) {
            skippedRange++;
            continue;
          }
          if (pathCropByGoal && !inGoalRange) {
            skippedGoal++;
            continue;
          }
          if (!checkObstacle) continue;

          processedCount++;

          // 对所有 36 个方向都考虑该障碍点（不进行方向过滤，确保完整避障）
          for (int rotDir = 0; rotDir < 36; rotDir++) {
            float rotAng = (10.0 * rotDir - 180.0) * PI / 180;

            float x2 = cos(rotAng) * x + sin(rotAng) * y;
            float y2 = -sin(rotAng) * x + cos(rotAng) * y;

            float scaleY = x2 / gridVoxelOffsetX + searchRadius / gridVoxelOffsetY 
                           * (gridVoxelOffsetX - x2) / gridVoxelOffsetX;

            int indX = int((gridVoxelOffsetX + gridVoxelSize / 2 - x2) / gridVoxelSize);
            int indY = int((gridVoxelOffsetY + gridVoxelSize / 2 - y2 / scaleY) / gridVoxelSize);
            if (indX >= 0 && indX < gridVoxelNumX && indY >= 0 && indY < gridVoxelNumY) {
              int ind = gridVoxelNumY * indX + indY;
              int blockedPathByVoxelNum = correspondences[ind].size();
              for (int j = 0; j < blockedPathByVoxelNum; j++) {
                if (h > obstacleHeightThre || !useTerrainAnalysis) {
                  clearPathList[pathNum * rotDir + correspondences[ind][j]]++;
                } else {
                  if (pathPenaltyList[pathNum * rotDir + correspondences[ind][j]] < h && h > groundHeightThre) {
                    pathPenaltyList[pathNum * rotDir + correspondences[ind][j]] = h;
                  }
                }
              }
            }
          }

          if (dis < diameter / pathScale && (fabs(x) > vehicleLength / pathScale / 2.0 || fabs(y) > vehicleWidth / pathScale / 2.0) && 
              (h > obstacleHeightThre || !useTerrainAnalysis) && checkRotObstacle) {
            float angObs = atan2(y, x) * 180.0 / PI;
            if (angObs > 0) {
              if (minObsAngCCW > angObs - angOffset) minObsAngCCW = angObs - angOffset;
              if (minObsAngCW < angObs + angOffset - 180.0) minObsAngCW = angObs + angOffset - 180.0;
            } else {
              if (minObsAngCW < angObs + angOffset) minObsAngCW = angObs + angOffset;
              if (minObsAngCCW > 180.0 + angObs - angOffset) minObsAngCCW = 180.0 + angObs - angOffset;
            }
          }
        }

        if (minObsAngCW > 0) minObsAngCW = 0;
        if (minObsAngCCW < 0) minObsAngCCW = 0;

        // ROS_INFO("Obstacles: total=%d, processed=%d, skipRange=%d, skipGoal=%d, pathRange=%.2f, goalDis=%.2f",
        //          plannerCloudCropSize, processedCount, skippedRange, skippedGoal, pathRange, relativeGoalDis);

        for (int i = 0; i < 36 * pathNum; i++) {
          int rotDir = int(i / pathNum);

          if (clearPathList[i] < pointPerPathThre) {
            float penaltyScore = 1.0 - pathPenaltyList[i] / costHeightThre;
            if (penaltyScore < costScore) penaltyScore = costScore;

            float dirDiff = fabs(joyDir - endDirPathList[i % pathNum] - (10.0 * rotDir - 180.0));
            if (dirDiff > 360.0) {
              dirDiff -= 360.0;
            }
            if (dirDiff > 180.0) {
              dirDiff = 360.0 - dirDiff;
            }

            float rotDirW;
            if (rotDir < 18) rotDirW = fabs(fabs(rotDir - 9) + 1);
            else rotDirW = fabs(fabs(rotDir - 27) + 1);
            float score = (1 - sqrt(sqrt(dirWeight * dirDiff))) * rotDirW * rotDirW * rotDirW * rotDirW * penaltyScore;
            if (score > 0) {
              clearPathPerGroupScore[groupNum * rotDir + pathList[i % pathNum]] += score;
            }
          }
        }

        float maxScore = 0;
        int selectedGroupID = -1;
        for (int i = 0; i < 36 * groupNum; i++) {
          int rotDir = int(i / groupNum);
          float rotAng = (10.0 * rotDir - 180.0) * PI / 180;
          float rotDeg = 10.0 * rotDir;
          if (rotDeg > 180.0) rotDeg -= 360.0;
          if (maxScore < clearPathPerGroupScore[i] && ((rotAng * 180.0 / PI > minObsAngCW && rotAng * 180.0 / PI < minObsAngCCW) || 
              (rotDeg > minObsAngCW && rotDeg < minObsAngCCW && twoWayDrive) || !checkRotObstacle)) {
            maxScore = clearPathPerGroupScore[i];
            selectedGroupID = i;
          }
        }

         if ((selectedGroupID >= 0 && temGoalInit ) || in_elevator || !path_state)  {
          int rotDir = int(selectedGroupID / groupNum);
          float rotAng = (10.0 * rotDir - 180.0) * PI / 180;

          selectedGroupID = selectedGroupID % groupNum;
          int selectedPathLength = startPaths[selectedGroupID]->points.size();
          path.poses.resize(selectedPathLength);
          for (int i = 0; i < selectedPathLength; i++) {
            float x = startPaths[selectedGroupID]->points[i].x;
            float y = startPaths[selectedGroupID]->points[i].y;
            float z = startPaths[selectedGroupID]->points[i].z;
            float dis = sqrt(x * x + y * y);

            if (dis <= pathRange / pathScale && dis <= relativeGoalDis / pathScale) {
              path.poses[i].pose.position.x = pathScale * (cos(rotAng) * x - sin(rotAng) * y);
              path.poses[i].pose.position.y = pathScale * (sin(rotAng) * x + cos(rotAng) * y);
              path.poses[i].pose.position.z = pathScale * z;
            } else {
              path.poses.resize(i);
              break;
            }
          }

          path.header.stamp = ros::Time().fromSec(odomTime);
          path.header.frame_id = "base_link";
          pubPath.publish(path);

          #if PLOTPATHSET == 1
          freePaths->clear();
          for (int i = 0; i < 36 * pathNum; i++) {
            int rotDir = int(i / pathNum);
            float rotAng = (10.0 * rotDir - 180.0) * PI / 180;
            float rotDeg = 10.0 * rotDir;
            if (rotDeg > 180.0) rotDeg -= 360.0;

            if (clearPathList[i] < pointPerPathThre) {
              int freePathLength = paths[i % pathNum]->points.size();
              for (int j = 0; j < freePathLength; j++) {
                point = paths[i % pathNum]->points[j];

                float x = point.x;
                float y = point.y;
                float z = point.z;

                float dis = sqrt(x * x + y * y);
                if (dis <= pathRange / pathScale && (dis <= (relativeGoalDis + goalClearRange) / pathScale || !pathCropByGoal)) {
                  point.x = pathScale * (cos(rotAng) * x - sin(rotAng) * y);
                  point.y = pathScale * (sin(rotAng) * x + cos(rotAng) * y);
                  point.z = pathScale * z;
                  point.intensity = 1.0;

                  freePaths->push_back(point);
                }
              }
            }
          }

          sensor_msgs::PointCloud2 freePaths2;
          pcl::toROSMsg(*freePaths, freePaths2);
          freePaths2.header.stamp = ros::Time().fromSec(odomTime);
          freePaths2.header.frame_id = "base_link";
          pubFreePaths.publish(freePaths2);
          #endif
        }

        if (selectedGroupID < 0) {
          if (pathScale >= minPathScale + pathScaleStep) {
            pathScale -= pathScaleStep;
            pathRange = adjacentRange * pathScale / defPathScale;
          } else {
            pathRange -= pathRangeStep;
          }
        } else {
          pathFound = true;
          break;
        }
      }
      pathScale = defPathScale;

      // if (!pathFound) {
      //   path.poses.resize(1);
      //   path.poses[0].pose.position.x = 0;
      //   path.poses[0].pose.position.y = 0;
      //   path.poses[0].pose.position.z = 0;

      //   path.header.stamp = ros::Time().fromSec(odomTime);
      //   path.header.frame_id = "base_link";
      //   pubPath.publish(path);

      //   #if PLOTPATHSET == 1
      //   freePaths->clear();
      //   sensor_msgs::PointCloud2 freePaths2;
      //   pcl::toROSMsg(*freePaths, freePaths2);
      //   freePaths2.header.stamp = ros::Time().fromSec(odomTime);
      //   freePaths2.header.frame_id = "base_link";
      //   pubFreePaths.publish(freePaths2);
      //   #endif
      // }

      /*sensor_msgs::PointCloud2 plannerCloud2;
      pcl::toROSMsg(*plannerCloudCrop, plannerCloud2);
      plannerCloud2.header.stamp = ros::Time().fromSec(odomTime);
      plannerCloud2.header.frame_id = "base_link";
      pubLaserCloud.publish(plannerCloud2);*/
    }

    status = ros::ok();
    rate.sleep();
  }

  return 0;
}