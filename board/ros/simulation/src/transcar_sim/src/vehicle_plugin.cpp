#include <gazebo/gazebo.hh>
#include <gazebo/physics/physics.hh>
#include <gazebo/common/common.hh>
#include <ros/ros.h>
#include <geometry_msgs/Twist.h>
#include <sensor_msgs/JointState.h>
#include <sensor_msgs/Imu.h>
#include <nav_msgs/Odometry.h>
#include <livox_ros_driver2/CustomMsg.h>
#include <mutex>
#include <algorithm>
#include <functional>
#include <memory>
#include <cmath>

namespace gazebo {
// Scan points are raycast at their own acquisition time while the vehicle moves.
// Sampling pattern is provisional, NOT a calibrated MID360S optical model.
class TranscarVehicle : public ModelPlugin {
  physics::ModelPtr model;
  physics::JointPtr left, right, front, steer;
  physics::RayShapePtr ray;
  event::ConnectionPtr update;
  std::unique_ptr<ros::NodeHandle> nh;
  ros::Subscriber cmd;
  ros::Publisher joints, lidar, imu, truth;
  std::unique_ptr<ros::AsyncSpinner> spinner;
  std::mutex mutex;
  double v=0, delta=0, radius=.25, track=.8, wheelbase=1.2, lx=1.54, lz=.247, hfov=M_PI;
  double last=0, scanStart=-1, lastImu=-1, lastState=-1;
  bool parking_brake = false;
  ros::WallTime received;
  ignition::math::Vector3d prevVelocity;
  livox_ros_driver2::CustomMsg scan;
  unsigned sequence=0;
 public:
  void Load(physics::ModelPtr m, sdf::ElementPtr settings) override {
    if (!ros::isInitialized()) { gzerr << "gazebo_ros API plugin required\n"; return; }
    model=m; nh.reset(new ros::NodeHandle());
    nh->getParam("/vehicle/wheelbase",wheelbase); nh->getParam("/vehicle/rear_track",track);
    nh->getParam("/vehicle/wheel_radius",radius); nh->getParam("/vehicle/lidar_x",lx);
    nh->getParam("/vehicle/lidar_z",lz);
    double degrees=180; nh->getParam("/vehicle/lidar_hfov",degrees); hfov=degrees*M_PI/180;
    left=m->GetJoint("rear_left_joint"); right=m->GetJoint("rear_right_joint"); steer=m->GetJoint("steering_joint");
    front=m->GetJoint("front_roll_joint");
    if (!left || !right || !front || !steer) {gzerr << "Missing vehicle joints\n"; return;}
    const double min_steering = steer->LowerLimit(0);
    const double max_steering = steer->UpperLimit(0);
    const bool cpuLidar = settings->Get<bool>("cpu_lidar", true).first;
    if (cpuLidar) {
      ray=boost::dynamic_pointer_cast<physics::RayShape>(m->GetWorld()->Physics()->CreateShape("ray",physics::CollisionPtr()));
      if (ray) lidar=nh->advertise<livox_ros_driver2::CustomMsg>("/livox/lidar",5);
      else gzerr << "CPU lidar requires a physics ray shape\n";
    }
    cmd=nh->subscribe<geometry_msgs::Twist>("/sim/actuator_command",1,[this, min_steering, max_steering](const geometry_msgs::Twist::ConstPtr& msg){
      std::lock_guard<std::mutex> guard(mutex);
      if (!std::isfinite(msg->linear.x)||!std::isfinite(msg->angular.z)) {v=delta=0;return;}
      v=std::max(-3.,std::min(3.,msg->linear.x));
      delta=std::max(min_steering,std::min(max_steering,msg->angular.z));
      received=ros::WallTime::now();
    });
    joints=nh->advertise<sensor_msgs::JointState>("/sim/joint_states",5);
    imu=nh->advertise<sensor_msgs::Imu>("/livox/imu",100);
    truth=nh->advertise<nav_msgs::Odometry>("/sim/ground_truth",5);
    spinner.reset(new ros::AsyncSpinner(1));spinner->start();
    update=event::Events::ConnectWorldUpdateBegin(std::bind(&TranscarVehicle::step,this));
  }
  void step() {
    double t=model->GetWorld()->SimTime().Double();
    if(t<last){scan.points.clear();scanStart=-1;lastImu=lastState=-1;prevVelocity=model->WorldLinearVel();}
    last=t;
    double speed, angle;
    {std::lock_guard<std::mutex> guard(mutex);speed=v;angle=delta;
      if((ros::WallTime::now()-received).toSec()>.5) speed=angle=0;}
    const double yaw=speed*std::tan(angle)/wheelbase;
    // ODE's bounded zero-velocity wheel motor supplies static holding torque on grades.
    const bool park = std::abs(speed) < 1e-6;
    if (park != parking_brake) {
      for (const auto& wheel : {left, right, front}) {
        wheel->SetParam("vel", 0, 0.0);
        wheel->SetParam("fmax", 0, park ? 200.0 : 0.0);
      }
      parking_brake = park;
    }
    if (!park) {
      // Only the rear wheels receive drive torque. The front wheel free-rolls.
      left->SetForce(0,std::max(-200.,std::min(200.,40*((speed-yaw*track/2)/radius-left->GetVelocity(0)))));
      right->SetForce(0,std::max(-200.,std::min(200.,40*((speed+yaw*track/2)/radius-right->GetVelocity(0)))));
    }
    steer->SetForce(0,std::max(-150.,std::min(150.,200*(angle-steer->Position(0))-20*steer->GetVelocity(0))));
    ros::Time stamp;stamp.fromSec(t);
    auto pose=model->WorldPose(); auto rot=pose.Rot();
    // SDF model origin is ground projection of rear axle; IMU/lidar colocated.
    ignition::math::Vector3d lever(lx,0,lz);
    auto origin=pose.Pos()+rot.RotateVector(lever);
    auto omega=model->WorldAngularVel();
    auto body=model->GetLink("body");
    auto velocity=body->WorldLinearVel()+omega.Cross(origin-body->WorldPose().Pos());
    const bool imuDue = lastImu < 0 || t-lastImu >= .005-1e-6;
    if(imuDue){
      auto acceleration=lastImu<0 ? ignition::math::Vector3d::Zero : (velocity-prevVelocity)/(t-lastImu);
      auto specific=rot.RotateVectorReverse(acceleration-model->GetWorld()->Gravity());
      auto gyro=rot.RotateVectorReverse(omega);
      sensor_msgs::Imu msg;msg.header.stamp=stamp;msg.header.frame_id="base_laser_link";msg.orientation_covariance[0]=-1;
      msg.linear_acceleration.x=specific.X();msg.linear_acceleration.y=specific.Y();msg.linear_acceleration.z=specific.Z();
      msg.angular_velocity.x=gyro.X();msg.angular_velocity.y=gyro.Y();msg.angular_velocity.z=gyro.Z();imu.publish(msg);
      prevVelocity=velocity;lastImu=t;
    }
    if (ray && imuDue) {
      const std::string own_collision_prefix = model->GetName() + "::";
      const std::string scoped_collision_prefix = "::" + own_collision_prefix;
      if(scanStart<0){scanStart=t;scan.header.stamp=stamp;scan.header.frame_id="base_laser_link";scan.timebase=stamp.toNSec();}
      for(unsigned i=0;i<48;++i){
        double phase=sequence++;
        double az=hfov*(std::fmod(phase*.61803398875,1.)-.5);
        double el=(-7.+59.*std::fmod(phase*.41421356237,1.))*M_PI/180.;
        ignition::math::Vector3d dir(std::cos(el)*std::cos(az),std::cos(el)*std::sin(az),std::sin(el));
        auto worlddir=rot.RotateVector(dir);ray->SetPoints(origin+worlddir*.02,origin+worlddir*60.);
        double distance;std::string entity;ray->GetIntersection(distance,entity);distance+=.02;
        if (entity.empty() || distance < .3 || distance >= 60 ||
            entity.compare(0, own_collision_prefix.size(), own_collision_prefix) == 0 ||
            entity.find(scoped_collision_prefix) != std::string::npos) continue;
        // Do not raycast a single instantaneous cloud and fabricate per-point times.
        livox_ros_driver2::CustomPoint point;point.offset_time=static_cast<uint32_t>((t-scanStart)*1e9);
        point.x=dir.X()*distance;point.y=dir.Y()*distance;point.z=dir.Z()*distance;
        point.reflectivity=100;point.tag=0x10;point.line=i%4;scan.points.push_back(point);
      }
      if(t-scanStart>=.1-1e-6){scan.point_num=scan.points.size();lidar.publish(scan);scan.points.clear();scanStart=-1;}
    }
    if(lastState<0||t-lastState>=.02-1e-6){
      sensor_msgs::JointState js;js.header.stamp=stamp;js.name={"rear_left_joint","rear_right_joint","steering_joint"};
      js.position={left->Position(0),right->Position(0),steer->Position(0)};
      js.velocity={left->GetVelocity(0),right->GetVelocity(0),steer->GetVelocity(0)};joints.publish(js);
      nav_msgs::Odometry od;od.header.stamp=stamp;od.header.frame_id="sim_world";od.child_frame_id="sim_base";
      od.pose.pose.position.x=pose.Pos().X();od.pose.pose.position.y=pose.Pos().Y();od.pose.pose.position.z=pose.Pos().Z();
      od.pose.pose.orientation.x=rot.X();od.pose.pose.orientation.y=rot.Y();od.pose.pose.orientation.z=rot.Z();od.pose.pose.orientation.w=rot.W();truth.publish(od);lastState=t;
    }
  }
};
GZ_REGISTER_MODEL_PLUGIN(TranscarVehicle)
}
