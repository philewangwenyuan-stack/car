#include <math.h>
#include <time.h>
#include <stdio.h>
#include <stdlib.h>
#include <ros/ros.h>
#include <locale.h>

#include <message_filters/subscriber.h>
#include <message_filters/synchronizer.h>
#include <message_filters/sync_policies/approximate_time.h>

#include <std_msgs/Int8.h>
#include <std_msgs/Float32.h>
#include <std_msgs/Bool.h>
#include <nav_msgs/Path.h>
#include <nav_msgs/Odometry.h>
#include <geometry_msgs/TwistStamped.h>
#include <sensor_msgs/Imu.h>
#include <sensor_msgs/PointCloud2.h>
#include <sensor_msgs/Joy.h>

#include <tf/transform_datatypes.h>
#include <tf/transform_broadcaster.h>
#include <tf/transform_listener.h>

#include <pcl_conversions/pcl_conversions.h>
#include <pcl/point_cloud.h>
#include <pcl/point_types.h>
#include <pcl/filters/voxel_grid.h>
#include <pcl/kdtree/kdtree_flann.h>

#include <sbus_decoder.h>

uint16_t DtoU_Register_[2];

using namespace std;

const double PI = 3.1415926;

// 阿克曼底盘参数
double wheelbase = 1.2;        // 轴距（前后轴距离）
const double minSpeed = 0.2;        // 转弯时最小前进速度
const double maxSteerAngle = 0.8;    // 最大转向角（约 57.4 度）

double sensorOffsetX = 0;
double sensorOffsetY = 0;
int pubSkipNum = 1;
int pubSkipCount = 0;
bool twoWayDrive = true;
bool twoWayDriveInit = true;
double lookAheadDis = 0.5;
double yawRateGain = 7.5;
double stopYawRateGain = 7.5;
double maxYawRate = 45.0;
double maxSpeed = 1.0;
double maxAccel = 1.0;
double switchTimeThre = 1.0;
double dirDiffThre = 0.1;
double stopDisThre = 0.2;
double slowDwnDisThre = 1.0;
bool useInclRateToSlow = false;
double inclRateThre = 120.0;
double slowRate1 = 0.25;
double slowRate2 = 0.5;
double slowTime1 = 2.0;
double slowTime2 = 2.0;
bool useInclToStop = false;
double inclThre = 45.0;
double stopTime = 5.0;
bool noRotAtStop = false;
bool noRotAtGoal = true;
bool autonomyMode = false;
double autonomySpeed = 1.0;
double joyToSpeedDelay = 2.0;

float joySpeed = 0;
float joySpeedRaw = 0;
float joyYaw = 0;
int safetyStop = 0;
bool in_elevator = false;
bool out_elevator = false;
bool T_DIFF = false;
geometry_msgs::PoseStamped targetPose;
float yawDiff = 0;

float vehicleX = 0;
float vehicleY = 0;
float vehicleZ = 0;
float vehicleRoll = 0;
float vehiclePitch = 0;
float vehicleYaw = 0;
float curBodyYaw = 0;

float vehicleXRec = 0;
float vehicleYRec = 0;
float vehicleZRec = 0;
float vehicleRollRec = 0;
float vehiclePitchRec = 0;
float vehicleYawRec = 0;

float vehicleYawRate = 0;
float vehicleSpeed = 0;

double odomTime = 0;
double joyTime = 0;
double slowInitTime = 0;
double stopInitTime = false;
int pathPointID = 0;
bool pathInit = false;
bool hasPath = false;
bool navFwd = true;
double switchTime = 0;

nav_msgs::Path path;
 

void printCurrentTime() {
    // 获取当前时间点
    auto now = std::chrono::system_clock::now();
    
    // 转换为 time_t 格式
    std::time_t now_time_t = std::chrono::system_clock::to_time_t(now);
    
    // 转换为本地时间
    std::tm* local_time = std::localtime(&now_time_t);
    
    // 获取当前时间的毫秒部分
    auto duration = now.time_since_epoch();
    auto millis = std::chrono::duration_cast<std::chrono::milliseconds>(duration) % 1000;
    
    // 缓冲区存储格式化后的时间
    char time_str[100];
    std::strftime(time_str, sizeof(time_str), "%Y-%m-%d %H:%M:%S", local_time);
    
    // 使用 printf 输出时间，精确到ms
    printf("%s.%03d", time_str, static_cast<int>(millis.count()));
    printf(" - ");
}

void odomHandler(const nav_msgs::Odometry::ConstPtr& odomIn)
{
  odomTime = odomIn->header.stamp.toSec();

  double roll, pitch, yaw;
  geometry_msgs::Quaternion geoQuat = odomIn->pose.pose.orientation;
  tf::Matrix3x3(tf::Quaternion(geoQuat.x, geoQuat.y, geoQuat.z, geoQuat.w)).getRPY(roll, pitch, yaw);

  vehicleRoll = roll;
  vehiclePitch = pitch;
  vehicleYaw = yaw;
  vehicleX = odomIn->pose.pose.position.x - cos(yaw) * sensorOffsetX + sin(yaw) * sensorOffsetY;
  vehicleY = odomIn->pose.pose.position.y - sin(yaw) * sensorOffsetX - cos(yaw) * sensorOffsetY;  
  vehicleZ = odomIn->pose.pose.position.z;

  if ((fabs(roll) > inclThre * PI / 180.0 || fabs(pitch) > inclThre * PI / 180.0) && useInclToStop) {
    stopInitTime = odomIn->header.stamp.toSec();
  }

  if ((fabs(odomIn->twist.twist.angular.x) > inclRateThre * PI / 180.0 || fabs(odomIn->twist.twist.angular.y) > inclRateThre * PI / 180.0) && useInclRateToSlow) {
    slowInitTime = odomIn->header.stamp.toSec();
 }
 curBodyYaw = yaw;

}

void pathHandler(const nav_msgs::Path::ConstPtr& pathIn)
{
  int pathSize = pathIn->poses.size();
  if (pathSize == 0) {
    // 空路径（上游无可行路径）：清除路径状态并停车，
    // 避免主循环 path.poses[pathSize-1] / path.poses[0] 越界导致段错误
    pathInit = false;
    hasPath = false;
    vehicleSpeed = 0;
    vehicleYawRate = 0;
    return;
  }
  path.poses.resize(pathSize);
  for (int i = 0; i < pathSize; i++) {
    path.poses[i].pose.position.x = pathIn->poses[i].pose.position.x;
    path.poses[i].pose.position.y = pathIn->poses[i].pose.position.y;
    path.poses[i].pose.position.z = pathIn->poses[i].pose.position.z;
  }

  vehicleXRec = vehicleX;
  vehicleYRec = vehicleY;
  vehicleZRec = vehicleZ;
  vehicleRollRec = vehicleRoll;
  vehiclePitchRec = vehiclePitch;
  vehicleYawRec = vehicleYaw;

  pathPointID = 0;
  pathInit = true;
  hasPath = true;
}

void joystickHandler(const sensor_msgs::Joy::ConstPtr& joy)
{
  joyTime = ros::Time::now().toSec();

  joySpeedRaw = sqrt(joy->axes[3] * joy->axes[3] + joy->axes[4] * joy->axes[4]);
  joySpeed = joySpeedRaw;
  if (joySpeed > 1.0) joySpeed = 1.0;
  if (joy->axes[4] == 0) joySpeed = 0;
  joyYaw = joy->axes[3];
  if (joySpeed == 0 && noRotAtStop) joyYaw = 0;

  if (joy->axes[4] < 0 && !twoWayDrive) {
    joySpeed = 0;
    joyYaw = 0;
  }

  if (joy->axes[2] > -0.1) {
    autonomyMode = false;
  } else {
    autonomyMode = true;
  }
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

// void stopHandler(const std_msgs::Int8::ConstPtr& stop)
// {
//   safetyStop = stop->data;
// }

void inElevatorHandler(const std_msgs::Bool::ConstPtr& inElevator)
{
  in_elevator = inElevator->data;
  T_DIFF = true;
  if (in_elevator) {
    twoWayDrive = false;
  }
}

void outElevatorHandler(const std_msgs::Bool::ConstPtr& outElevator)
{
  out_elevator = outElevator->data;
  if (out_elevator) {
    twoWayDrive = false;
  }

}

void goalHandler(const geometry_msgs::PoseStamped::ConstPtr& goal)
{
  targetPose.pose.position.x = goal->pose.position.x;
  targetPose.pose.position.y = goal->pose.position.y;
  targetPose.pose.position.z =  goal->pose.position.z;
  targetPose.pose.orientation.x = goal->pose.orientation.x;
  targetPose.pose.orientation.y = goal->pose.orientation.y;
  targetPose.pose.orientation.z = goal->pose.orientation.z;
  targetPose.pose.orientation.w = goal->pose.orientation.w;
   
}



int main(int argc, char** argv)
{
  setlocale(LC_ALL, "");
  ros::init(argc, argv, "pathFollower");
  ros::NodeHandle nh;
  nh.param<double>("/vehicle/wheelbase", wheelbase, 1.2);
  ros::NodeHandle nhPrivate = ros::NodeHandle("~");

  nhPrivate.getParam("sensorOffsetX", sensorOffsetX);
  nhPrivate.getParam("sensorOffsetY", sensorOffsetY);
  nhPrivate.getParam("pubSkipNum", pubSkipNum);
  nhPrivate.getParam("twoWayDrive", twoWayDrive);
  twoWayDriveInit = twoWayDrive;
  nhPrivate.getParam("lookAheadDis", lookAheadDis);
  nhPrivate.getParam("yawRateGain", yawRateGain);
  nhPrivate.getParam("stopYawRateGain", stopYawRateGain);
  nhPrivate.getParam("maxYawRate", maxYawRate);
  nhPrivate.getParam("maxSpeed", maxSpeed);
  nhPrivate.getParam("maxAccel", maxAccel);
  nhPrivate.getParam("switchTimeThre", switchTimeThre);
  nhPrivate.getParam("dirDiffThre", dirDiffThre);
  nhPrivate.getParam("stopDisThre", stopDisThre);
  nhPrivate.getParam("slowDwnDisThre", slowDwnDisThre);
  nhPrivate.getParam("useInclRateToSlow", useInclRateToSlow);
  nhPrivate.getParam("inclRateThre", inclRateThre);
  nhPrivate.getParam("slowRate1", slowRate1);
  nhPrivate.getParam("slowRate2", slowRate2);
  nhPrivate.getParam("slowTime1", slowTime1);
  nhPrivate.getParam("slowTime2", slowTime2);
  nhPrivate.getParam("useInclToStop", useInclToStop);
  nhPrivate.getParam("inclThre", inclThre);
  nhPrivate.getParam("stopTime", stopTime);
  nhPrivate.getParam("noRotAtStop", noRotAtStop);
  nhPrivate.getParam("noRotAtGoal", noRotAtGoal);
  nhPrivate.getParam("autonomyMode", autonomyMode);
  nhPrivate.getParam("autonomySpeed", autonomySpeed);
  nhPrivate.getParam("joyToSpeedDelay", joyToSpeedDelay);

  ros::Subscriber subOdom = nh.subscribe<nav_msgs::Odometry> ("/odom", 5, odomHandler);

  ros::Subscriber subGoal = nh.subscribe<geometry_msgs::PoseStamped> ("/in_elevator/goal", 5, goalHandler);

  ros::Subscriber subPath = nh.subscribe<nav_msgs::Path> ("/local_path", 5, pathHandler);

  ros::Subscriber subJoystick = nh.subscribe<sensor_msgs::Joy> ("/joy", 5, joystickHandler);

  ros::Subscriber subSpeed = nh.subscribe<std_msgs::Float32> ("/speed", 5, speedHandler);

  // ros::Subscriber subStop = nh.subscribe<std_msgs::Int8> ("/stop", 5, stopHandler);

  ros::Subscriber subInElevator = nh.subscribe<std_msgs::Bool> ("/in_elevator", 5, inElevatorHandler);

  ros::Subscriber subOutElevator = nh.subscribe<std_msgs::Bool> ("/out_elevator", 5, outElevatorHandler);

  ros::Publisher pubStop = nh.advertise<std_msgs::Int8> ("/stop", 5);

  ros::Publisher pubSpeed = nh.advertise<geometry_msgs::Twist> ("/cmd_control", 5);
  geometry_msgs::Twist cmd_vel;

  

  if (autonomyMode) {
    joySpeed = autonomySpeed / maxSpeed;

    if (joySpeed < 0) joySpeed = 0;
    else if (joySpeed > 1.0) joySpeed = 1.0;
  }

  ros::Rate rate(100);
  bool status = ros::ok();
  while (status) {
    ros::spinOnce();

    if (pathInit && !T_DIFF && !path.poses.empty()) {
      float vehicleXRel = cos(vehicleYawRec) * (vehicleX - vehicleXRec) 
                        + sin(vehicleYawRec) * (vehicleY - vehicleYRec);
      float vehicleYRel = -sin(vehicleYawRec) * (vehicleX - vehicleXRec) 
                        + cos(vehicleYawRec) * (vehicleY - vehicleYRec);

      int pathSize = path.poses.size();
      float endDisX = path.poses[pathSize - 1].pose.position.x - vehicleXRel;
      float endDisY = path.poses[pathSize - 1].pose.position.y - vehicleYRel;
      float endDis = sqrt(endDisX * endDisX + endDisY * endDisY);

      float disX, disY, dis;
      while (pathPointID < pathSize - 1) {
        disX = path.poses[pathPointID].pose.position.x - vehicleXRel;
        disY = path.poses[pathPointID].pose.position.y - vehicleYRel;
        dis = sqrt(disX * disX + disY * disY);
        if (dis < lookAheadDis) {
          pathPointID++;
        } else {
          break;
        }
      }

      disX = path.poses[pathPointID].pose.position.x - vehicleXRel;
      disY = path.poses[pathPointID].pose.position.y - vehicleYRel;
      dis = sqrt(disX * disX + disY * disY);
      float pathDir = atan2(disY, disX);

      float dirDiff = vehicleYaw - vehicleYawRec - pathDir;
      if (dirDiff > PI) dirDiff -= 2 * PI;
      else if (dirDiff < -PI) dirDiff += 2 * PI;
      if (dirDiff > PI) dirDiff -= 2 * PI;
      else if (dirDiff < -PI) dirDiff += 2 * PI;

      if (twoWayDrive) {
        double time = ros::Time::now().toSec();
        if (fabs(dirDiff) > PI / 2 && navFwd && time - switchTime > switchTimeThre) {
          navFwd = false;
          switchTime = time;
        } else if (fabs(dirDiff) < PI / 2 && !navFwd && time - switchTime > switchTimeThre) {
          navFwd = true;
          switchTime = time;
        }
      }

      float joySpeed2 = maxSpeed * joySpeed;
      if (!navFwd) {
        dirDiff += PI;
        if (dirDiff > PI) dirDiff -= 2 * PI;
        joySpeed2 *= -1;
      }

      if (fabs(vehicleSpeed) < 2.0 * maxAccel / 100.0) vehicleYawRate = -stopYawRateGain * dirDiff;
      else vehicleYawRate = -yawRateGain * dirDiff;

      if (vehicleYawRate > maxYawRate * PI / 180.0) vehicleYawRate = maxYawRate * PI / 180.0;
      else if (vehicleYawRate < -maxYawRate * PI / 180.0) vehicleYawRate = -maxYawRate * PI / 180.0;

      if (joySpeed2 == 0 && !autonomyMode) {
        vehicleYawRate = maxYawRate * joyYaw * PI / 180.0;
      } else if (pathSize <= 1 || (dis < stopDisThre && noRotAtGoal)) {
        vehicleYawRate = 0;
      }

      if (pathSize <= 1) {
        joySpeed2 = 0;
      } else if (endDis / slowDwnDisThre < joySpeed) {
        joySpeed2 *= endDis / slowDwnDisThre;
      }

      float joySpeed3 = joySpeed2;
      if (odomTime < slowInitTime + slowTime1 && slowInitTime > 0) joySpeed3 *= slowRate1;
      else if (odomTime < slowInitTime + slowTime1 + slowTime2 && slowInitTime > 0) joySpeed3 *= slowRate2;

      if (fabs(dirDiff) < dirDiffThre && dis > stopDisThre) {
        if (vehicleSpeed < joySpeed3) vehicleSpeed += maxAccel / 100.0;
        else if (vehicleSpeed > joySpeed3) vehicleSpeed -= maxAccel / 100.0;
      } else {
        // 阿克曼底盘：转弯时不能停车，保持最小速度继续前进/倒车
        if (fabs(joySpeed3) > 0.01) {
          // 仅减速而不停车，朝 joySpeed3 方向保持最小速度
          if (joySpeed3 > 0) {
            if (vehicleSpeed > joySpeed3) vehicleSpeed -= maxAccel / 100.0;
            else if (vehicleSpeed < minSpeed) vehicleSpeed = minSpeed;
          } else {
            // 倒车：朝 -minSpeed 方向保持最小速度
            if (vehicleSpeed < joySpeed3) vehicleSpeed += maxAccel / 100.0;
            else if (vehicleSpeed > -minSpeed) vehicleSpeed = -minSpeed;
          }
        } else {
          // 没有目标速度时正常停车
          if (vehicleSpeed > 0) vehicleSpeed -= maxAccel / 100.0;
          else if (vehicleSpeed < 0) vehicleSpeed += maxAccel / 100.0;
        }
      }

      // 阿克曼底盘：跟踪路径时保证最小前进/倒车速度
      if (pathSize > 1 && dis > stopDisThre && fabs(joySpeed3) > 0.01) {
        if (fabs(vehicleSpeed) < minSpeed) {
          // 速度过低，根据 joySpeed3 方向决定加速方向
          if (joySpeed3 > 0) vehicleSpeed = minSpeed;
          else vehicleSpeed = -minSpeed;
        }
      }

      if (odomTime < stopInitTime + stopTime && stopInitTime > 0) {
        vehicleSpeed = 0;
        vehicleYawRate = 0;
      }

      // if (safetyStop >= 1) vehicleSpeed = 0;
      // if (safetyStop >= 2) vehicleYawRate = 0;
      if (dis < stopDisThre) 
      {
        vehicleSpeed = 0; vehicleYawRate = 0; twoWayDrive = twoWayDriveInit;in_elevator = false;out_elevator = false;
        std_msgs::Int8 stopMsg;
        stopMsg.data = 3;
        pubStop.publish(stopMsg);
      }
      
      // if (std::sqrt(std::pow(vehicleX- targetPose.pose.position.x, 2) + std::pow(vehicleY- targetPose.pose.position.y, 2)) < stopDisThre) 
      // {in_elevator = false;}

      pubSkipCount--;
      if (pubSkipCount < 0) {
        if (fabs(vehicleSpeed) <= maxAccel / 100.0) {
          cmd_vel.linear.x = 0;
          // 速度为0时输出0转向
          cmd_vel.angular.z = 0;
        } else {
          cmd_vel.linear.x = vehicleSpeed;
          // 阿克曼底盘：将期望 yaw rate 转换为前轮转向角
          // 公式: delta = atan(wheelbase * yaw_rate / speed)
          double steerAngle = atan(wheelbase * vehicleYawRate / vehicleSpeed);
          // 限幅到最大转向角
          if (steerAngle > maxSteerAngle) steerAngle = maxSteerAngle;
          else if (steerAngle < -maxSteerAngle) steerAngle = -maxSteerAngle;
          if (fabs(steerAngle) < 0.08) steerAngle = 0;
          cmd_vel.angular.z = steerAngle;
        }
        if (in_elevator || out_elevator) {cmd_vel.linear.x = 0.1;}
        double vx = cmd_vel.linear.x;
        double vw = cmd_vel.angular.z;
        pubSpeed.publish(cmd_vel);

        pubSkipCount = pubSkipNum;
      }
    } else if (!pathInit && !T_DIFF) {
      // 无有效路径（路径为空或尚未收到）：持续发布零速指令，确保底盘停止
      cmd_vel.linear.x = 0.0;
      cmd_vel.angular.z = 0.0;
      vehicleSpeed = 0;
      vehicleYawRate = 0;
      pubSpeed.publish(cmd_vel);
    }

    // 判断朝向是否与目标点一致，进行固定速度，转角调整
    if (T_DIFF && in_elevator)
    { 
      ROS_INFO("in_elevator");
      yawDiff = curBodyYaw - tf::getYaw(targetPose.pose.orientation);
      // 归一化到 [-PI, PI]，保证旋转不超过180度
      while (yawDiff > M_PI) yawDiff -= 2.0 * M_PI;
      while (yawDiff < -M_PI) yawDiff += 2.0 * M_PI;
      
      if (fabs(yawDiff) < 0.1)
      {
        ROS_INFO("curBodyYaw:%.2f,targetYaw:%.2f,yawDiff:%.2f", vehicleYaw, tf::getYaw(targetPose.pose.orientation), yawDiff);
        cmd_vel.angular.z = 0.0;
        cmd_vel.linear.x = 0.0;
        pubSpeed.publish(cmd_vel);
        T_DIFF = false;
        // in_elevator = false;
        sleep(1);

      }
      else if (yawDiff > 0 && T_DIFF)
      {
        cmd_vel.angular.z = -1.0;
        cmd_vel.linear.x = 0.1;
        pubSpeed.publish(cmd_vel);
      }
      else if (yawDiff < 0 && T_DIFF)
      {
        cmd_vel.angular.z = 1.0;
        cmd_vel.linear.x = 0.1;
        pubSpeed.publish(cmd_vel);
      }
      
    }
      

    status = ros::ok();
    rate.sleep();
  }

  return 0;
}
