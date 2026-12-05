#include <math.h>
#include <algorithm>
#include <cmath>
#include <time.h>
#include <stdio.h>
#include <stdlib.h>
#include <thread>
#include <chrono>
#include <ros/ros.h>
#include <locale.h>
#include <memory>

#include <actionlib/client/simple_action_client.h>
#include <move_base_msgs/MoveBaseAction.h>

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
#include <std_srvs/Trigger.h>
#include <std_srvs/SetBool.h>


#include <tf/transform_datatypes.h>
#include <tf/transform_broadcaster.h>
#include <tf/transform_listener.h>


#include <sbus_decoder.h>





using namespace std;

const double PI = 3.1415926;

ros::Publisher pubMovedPath, pubLinear_x, pubAngular_z;
ros::Publisher pubOutElevator;
ros::Publisher pubTinyStop, pubChassisCommand;

nav_msgs::Path pathMoved;
std_msgs::Float32 linear_x_speed;
std_msgs::Float32 angular_z_speed;

int pubSkipNum = 1;
int pubSkipCount = 0;
double cmdVelTimeout = 0.5;
double taskSpeedLimit = 0.2;
void taskSpeedCallback(const std_msgs::Float32::ConstPtr& msg) {
    taskSpeedLimit = std::isfinite(msg->data) ? std::max(0.0, static_cast<double>(msg->data)) : 0.0;
}

bool handleMode = false;
int safetyStop = 0;

geometry_msgs::Twist latestCmdVel;
double cmdVelTime = 0;
double odomTime = 0;
double handleTime = 0;
double stopTime = 0;

bool receivedCmdVel = false;
bool receivedOdom = false;

bool outElevatorMode = false;
double outElevatorStartTime = 0.0;
double outElevatorDuration = 30.0;
double outElevatorGoalDist = 4.0;
double staticOutElevatorTime = 40;
bool navOutElevatorMode = true;

// tinymove 状态机（在主循环中处理，避免服务回调阻塞导致 /stop 消息无法接收）
int tinyMovePhase = 0;       // 0=idle, 1=已发-1等待3s, 2=已发3等待5s, 3=完成发goal
double tinyMoveTime = 0;

float tinymoveX = 0.1;
float tinymoveZ = 0.0;
bool tinymove = false;

// 当前 odom 位姿
double curOdomX = 0;
double curOdomY = 0;
double curOdomYaw = 0;
 
void printCurrentTime() {
    auto now = std::chrono::system_clock::now();
    std::time_t now_time_t = std::chrono::system_clock::to_time_t(now);
    std::tm* local_time = std::localtime(&now_time_t);
    auto duration = now.time_since_epoch();
    auto millis = std::chrono::duration_cast<std::chrono::milliseconds>(duration) % 1000;
    char time_str[100];
    std::strftime(time_str, sizeof(time_str), "%Y-%m-%d %H:%M:%S", local_time);
    printf("%s.%03d", time_str, static_cast<int>(millis.count()));
    printf(" - ");
}



void odomCallback(const nav_msgs::Odometry::ConstPtr& odomIn,
                  const tf::TransformListener& transformListener)
{
    odomTime = odomIn->header.stamp.toSec();
    receivedOdom = true;
    curOdomX = odomIn->pose.pose.position.x;
    curOdomY = odomIn->pose.pose.position.y;
    curOdomYaw = tf::getYaw(odomIn->pose.pose.orientation);

    geometry_msgs::PoseStamped pathPose;
    pathPose.header = odomIn->header;
    pathPose.pose = odomIn->pose.pose;
    if (pathPose.header.frame_id != "map") {
        try {
            geometry_msgs::PoseStamped mapPose;
            transformListener.transformPose("map", pathPose, mapPose);
            pathPose = mapPose;
        } catch (const tf::TransformException& error) {
            ROS_WARN_STREAM_THROTTLE(5.0, "Cannot record moved path in map: " << error.what());
            return;
        }
    }
    pathMoved.header = pathPose.header;
    pathMoved.poses.push_back(pathPose);
}

void cmd_velCallback(const geometry_msgs::Twist::ConstPtr& cmd_vel)
{
    if (handleMode) return;
    latestCmdVel = *cmd_vel;
    cmdVelTime = ros::Time::now().toSec();
    receivedCmdVel = true;
}

void handle_dataCallback(const std_msgs::Int8::ConstPtr& handle_data)
{
    ROS_INFO("handle_data: %d", handle_data->data);
    handleTime = ros::Time::now().toSec();
    handleMode = handle_data->data == 1;
    if (handleMode) receivedCmdVel = false;
}

void stopHandler(const std_msgs::Int8::ConstPtr& stop)
{
    safetyStop = stop->data;
    stopTime = ros::Time::now().toSec();
}

bool outElevatorCallback(std_srvs::Trigger::Request&, std_srvs::Trigger::Response& res)
{
    tinyMovePhase = 1;
    tinyMoveTime = ros::Time::now().toSec();

    ROS_INFO("Out elevator: exit maneuver started");
    ros::Duration(outElevatorDuration).sleep();

    // tinymove 交给主循环状态机处理，避免服务回调阻塞 /stop 消息
    res.success = true;
    res.message = "Out elevator: exit maneuver started";
    return true;
}

int main(int argc, char** argv)
{
    setlocale(LC_ALL, "");
    ros::init(argc, argv, "controller");
    ros::NodeHandle nh;
    ros::NodeHandle nhPrivate = ros::NodeHandle("~");
    ROS_INFO("控制器启动成功");

    const double maxForwardSpeed = nhPrivate.param("max_forward_speed_mps", 0.25);
    nhPrivate.getParam("pubSkipNum", pubSkipNum);
    nhPrivate.getParam("cmdVelTimeout", cmdVelTimeout);
    nhPrivate.getParam("staticOutElevatorTime", staticOutElevatorTime);
    nhPrivate.getParam("navOutElevatorMode", navOutElevatorMode);
    nhPrivate.getParam("outElevatorDuration", outElevatorDuration);
    nhPrivate.getParam("outElevatorGoalDist", outElevatorGoalDist);
    ROS_INFO("staticOutElevatorTime: %.2f, navOutElevatorMode: %d, outElevatorDuration: %.2f, outElevatorGoalDist: %.2f", staticOutElevatorTime, navOutElevatorMode, outElevatorDuration, outElevatorGoalDist);

    pubChassisCommand = nh.advertise<geometry_msgs::Twist>("/cmd_vel", 1);
    pubMovedPath = nh.advertise<nav_msgs::Path> ("/moved_path", 5);

    pubLinear_x = nh.advertise<std_msgs::Float32> ("/linear_speed", 5);

    pubAngular_z = nh.advertise<std_msgs::Float32> ("/angular_speed", 5);

    pubTinyStop = nh.advertise<std_msgs::Int8> ("/stop", 5);

    pubOutElevator = nh.advertise<geometry_msgs::PoseStamped> ("/out_elevator/goal", 5);

    ros::Subscriber subTaskSpeed = nh.subscribe("/max_speed", 1, taskSpeedCallback);
    tf::TransformListener transformListener;
    ros::Subscriber subOdom = nh.subscribe<nav_msgs::Odometry>("/odom", 5,
        [&transformListener](const nav_msgs::Odometry::ConstPtr& odom) {
            odomCallback(odom, transformListener);
        });

    ros::Subscriber sub_cmd_vel = nh.subscribe("/cmd_control", 5, &cmd_velCallback);

    using ElevatorActionClient = actionlib::SimpleActionClient<move_base_msgs::MoveBaseAction>;
    std::unique_ptr<ElevatorActionClient> elevatorClient;
    std::unique_ptr<geometry_msgs::PoseStamped> pendingElevatorGoal;
    ros::WallTime elevatorGoalReceivedAt;
    bool elevatorActionOutstanding = false;
    bool elevatorActionAccepted = false;
    const double elevatorSpeedLimit = nhPrivate.param("elevator_speed_limit_mps", 0.10);
    auto dockingMode = nh.serviceClient<std_srvs::SetBool>("/move_base/docking_mode");
    const auto setDockingMode = [&](bool enabled) {
        std_srvs::SetBool mode;
        mode.request.data = enabled;
        if (dockingMode.call(mode) && mode.response.success) return true;
        ROS_WARN("Unable to set move_base docking mode to %d", enabled);
        return false;
    };

    const auto cancelElevatorGoal = [&]() {
        pendingElevatorGoal.reset();
        if (elevatorActionOutstanding) {
            elevatorClient->cancelGoal();
            elevatorClient->stopTrackingGoal();
            elevatorActionOutstanding = elevatorActionAccepted = false;
            receivedCmdVel = false;
            setDockingMode(false);
        }
    };

    ros::Subscriber sub_handle_data = nh.subscribe<std_msgs::Int8>("/handle_data", 5,
        [&](const std_msgs::Int8::ConstPtr& status) {
            handle_dataCallback(status);
            if (handleMode) cancelElevatorGoal();
        });
    ros::Subscriber subStop = nh.subscribe<std_msgs::Int8>("/stop", 5,
        [&](const std_msgs::Int8::ConstPtr& stop) {
            stopHandler(stop);
            if (safetyStop != 0) cancelElevatorGoal();
        });

    ros::Subscriber subElevatorGoal;
    const bool useMpcForElevator = nhPrivate.param("mpc_elevator_navigation", false);
    if (useMpcForElevator) {
        elevatorClient.reset(new ElevatorActionClient(nh, "/move_base", false));
        subElevatorGoal = nh.subscribe<geometry_msgs::PoseStamped>(
            nhPrivate.param<std::string>("in_elevator_goal_topic", "/in_elevator/goal"), 1,
            [&](const geometry_msgs::PoseStamped::ConstPtr& goal) {
                const auto& p = goal->pose.position;
                const auto& q = goal->pose.orientation;
                const double normSquared = q.x*q.x + q.y*q.y + q.z*q.z + q.w*q.w;
                if (goal->header.frame_id.empty() || !std::isfinite(p.x) || !std::isfinite(p.y) || !std::isfinite(p.z) ||
                    !std::isfinite(normSquared) || normSquared < 1e-9) {
                    ROS_WARN("Ignoring invalid in-elevator goal");
                    return;
                }
                std::unique_ptr<geometry_msgs::PoseStamped> mapGoal(new geometry_msgs::PoseStamped(*goal));
                if (goal->header.frame_id != "map") {
                    auto source = *goal;
                    source.header.stamp = ros::Time(0);
                    try {
                        transformListener.transformPose("map", source, *mapGoal);
                    } catch (const tf::TransformException& error) {
                        ROS_WARN_STREAM("Ignoring in-elevator goal without a map transform: " << error.what());
                        return;
                    }
                }
                pendingElevatorGoal = std::move(mapGoal);
                elevatorGoalReceivedAt = ros::WallTime::now();
                receivedCmdVel = false;
            });
    }

    // 服务用独立 CallbackQueue + 线程，话题回调仍走主循环 spinOnce
    ros::CallbackQueue serviceQueue;
    ros::NodeHandle serviceNh;
    serviceNh.setCallbackQueue(&serviceQueue);
    ros::ServiceServer outElevatorService = serviceNh.advertiseService("/out_elevator/trigger", &outElevatorCallback);

    std::thread serviceThread([&serviceQueue]() {
        ros::Rate rate(10);
        while (ros::ok()) {
            serviceQueue.callAvailable();
            rate.sleep();
        }
    });

    geometry_msgs::Twist cmd_vel;

    ros::Rate rate(100);
    bool status = ros::ok();
    while (status) {
        ros::spinOnce();

        double currentTime = ros::Time::now().toSec();

        // tinymove 状态机（在主循环中处理，确保 /stop 消息能被 stopHandler 接收）
        if (tinyMovePhase == 1) {
            std_msgs::Int8 stopMsg;
            stopMsg.data = -1;
            pubTinyStop.publish(stopMsg);
            ROS_INFO("TINY MOVE: sent -1 (start)");
            tinyMovePhase = 2;
            tinyMoveTime = currentTime;
        } else if (tinyMovePhase == 2 && currentTime - tinyMoveTime >= staticOutElevatorTime) {
            std_msgs::Int8 stopMsg;
            stopMsg.data = 3;
            pubTinyStop.publish(stopMsg);
            ROS_INFO("TINY MOVE: sent 3 (stop)");
            tinyMovePhase = 3;
            tinyMoveTime = currentTime;
        } else if (tinyMovePhase == 3 && currentTime - tinyMoveTime >= staticOutElevatorTime && navOutElevatorMode) {
            // 发布出梯目标点
            geometry_msgs::PoseStamped goalPose;
            goalPose.header.frame_id = "odom";
            goalPose.header.stamp = ros::Time::now();
            goalPose.pose.position.x = curOdomX + outElevatorGoalDist * cos(curOdomYaw);
            goalPose.pose.position.y = curOdomY + outElevatorGoalDist * sin(curOdomYaw);
            goalPose.pose.position.z = 0.0;
            goalPose.pose.orientation = tf::createQuaternionMsgFromYaw(curOdomYaw);
            pubOutElevator.publish(goalPose);
            outElevatorMode = true;
            outElevatorStartTime = currentTime;
            ROS_INFO("Out elevator: goal (%.2f, %.2f), mode activated",
                goalPose.pose.position.x, goalPose.pose.position.y);
            tinyMovePhase = 0;
        }

        const bool freshOdom = receivedOdom && currentTime - odomTime < 1.0 &&
                               currentTime - odomTime >= -0.1;
        if (elevatorActionOutstanding && !freshOdom) cancelElevatorGoal();
        if (pendingElevatorGoal) {
            if ((ros::WallTime::now() - elevatorGoalReceivedAt).toSec() > 1.0) {
                pendingElevatorGoal.reset();
                ROS_WARN("In-elevator goal expired before MPC was ready");
            } else if (!handleMode && safetyStop == 0 && freshOdom && elevatorClient->isServerConnected()) {
                if (!setDockingMode(true)) {
                    pendingElevatorGoal.reset();
                    receivedCmdVel = false;
                    rate.sleep();
                    continue;
                }
                move_base_msgs::MoveBaseGoal goal;
                goal.target_pose = *pendingElevatorGoal;
                pendingElevatorGoal.reset();
                elevatorActionOutstanding = true;
                elevatorActionAccepted = false;
                receivedCmdVel = false;
                elevatorClient->sendGoal(goal,
                    [&](const actionlib::SimpleClientGoalState& state,
                        const move_base_msgs::MoveBaseResultConstPtr&) {
                        elevatorActionOutstanding = elevatorActionAccepted = false;
                        receivedCmdVel = false;
                        setDockingMode(false);
                        ROS_INFO_STREAM("In-elevator MPC action ended: " << state.toString());
                    },
                    [&]() {
                        elevatorActionAccepted = true;
                        receivedCmdVel = false;
                    });
            }
        }

        double vx = latestCmdVel.linear.x;
        double vw = latestCmdVel.angular.z;

        if (handleMode || !receivedCmdVel || currentTime - cmdVelTime > cmdVelTimeout) {
            if (!handleMode && safetyStop == 0) {
                ROS_WARN_THROTTLE(1.0, "cmd_vel超时，已停车");
            }
            vx = 0;
            vw = 0;
        }
        if ((useMpcForElevator && !freshOdom) || pendingElevatorGoal ||
            (elevatorActionOutstanding && !elevatorActionAccepted) ||
            !std::isfinite(vx) || !std::isfinite(vw)) {
            vx = 0;
            vw = 0;
        }

        vx = std::max(-taskSpeedLimit, std::min(taskSpeedLimit, vx));
        if (elevatorActionOutstanding) {
            const double limit = std::isfinite(elevatorSpeedLimit) ? std::max(0.0, elevatorSpeedLimit) : 0.0;
            vx = std::max(-limit, std::min(limit, vx));
        }
        vx = std::min(vx, maxForwardSpeed);
        if (vx < -0.25) vx = -0.2;
        // if (vw < 0.01) vw = 0.0;
        // if (vw < -0.01) vw = 0.0;

        if (safetyStop < 0)
        {
            vx = tinymoveX;
            vw = tinymoveZ;
        }

        if (safetyStop >= 1) vx = 0;
        if (safetyStop >= 2) vw = 0;
        // ROS_INFO("vx: %f, vw: %f", vx, vw);

        cmd_vel.linear.x = vx;
        cmd_vel.angular.z = vw;

        pubSkipCount--;
        if (pubSkipCount < 0) {
            if (!handleMode)
            {
                pubChassisCommand.publish(cmd_vel);
            }

            linear_x_speed.data = vx;
            angular_z_speed.data = vw;
            pubLinear_x.publish(linear_x_speed);
            pubAngular_z.publish(angular_z_speed);

            pubSkipCount = pubSkipNum;
        }

        if (receivedOdom) {
            pubMovedPath.publish(pathMoved);
        }

        status = ros::ok();
        rate.sleep();
    }




    return 0;
}
