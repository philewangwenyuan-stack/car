#include <gazebo/gazebo.hh>
#include <gazebo/physics/physics.hh>
#include <algorithm>
#include <array>
#include <cmath>
#include <memory>
#include <mutex>
#include <ros/callback_queue.h>
#include <ros/ros.h>
#include <tile_scheduler_cpp/SimElevator.h>

namespace gazebo {
namespace {
using Elevator = tile_scheduler_cpp::SimElevator;
constexpr double kDoorTolerance = 0.014;
constexpr double kFloorTolerance = 0.015;
constexpr double kFloorSpeedTolerance = 0.022;
constexpr double kStaleSeconds = 3.0;

double limited(double value, double limit) {
  return std::max(-limit, std::min(limit, value));
}
}

class PhysicalElevator : public ModelPlugin {
 public:
  void Load(physics::ModelPtr model, sdf::ElementPtr sdf) override {
    if (!ros::isInitialized()) {
      gzerr << "Physical elevator requires gazebo_ros.\n";
      return;
    }
    model_ = model;
    hoist_ = model->GetJoint("hoist");
    const std::array<std::string, 4> names{{"cage", "f1", "f2", "outer"}};
    for (std::size_t i = 0; i < names.size(); ++i) {
      doors_[i][0] = model->GetJoint(names[i] + "_door_left_slide");
      doors_[i][1] = model->GetJoint(names[i] + "_door_right_slide");
      if (!doors_[i][0] || !doors_[i][1]) {
        gzerr << "Physical elevator door joints are missing.\n";
        return;
      }
    }
    if (!hoist_) {
      gzerr << "Physical elevator hoist joint is missing.\n";
      return;
    }
    floor_height_ = sdf->Get<double>("floor_height");
    cage_x_ = sdf->Get<double>("cage_x");
    cage_length_ = sdf->Get<double>("cage_length");
    cage_width_ = sdf->Get<double>("cage_width");
    doorway_ = sdf->Get<double>("doorway");
    stroke_ = sdf->Get<double>("door_stroke");
    speed_ = sdf->Get<double>("speed");
    door_speed_ = sdf->Get<double>("door_speed");
    cabin_door_x_ = sdf->Get<double>("cabin_door_x");
    landing_door_x_ = sdf->Get<double>("landing_door_x");

    paused_ = model->GetWorld()->IsPaused();
    pause_ = event::Events::ConnectPause([this](bool paused) {
      std::lock_guard<std::mutex> lock(mutex_);
      paused_ = paused;
      if (paused && traveling_) {
        halt("Gazebo paused during travel");
        commanded_velocity_ = 0;
      }
    });
    nh_.reset(new ros::NodeHandle("/sim/elevator"));
    nh_->setCallbackQueue(&queue_);
    service_ = nh_->advertiseService("control", &PhysicalElevator::command, this);
    spinner_.reset(new ros::AsyncSpinner(1, &queue_));
    spinner_->start();
    update_ = event::Events::ConnectWorldUpdateBegin(
        [this](const common::UpdateInfo& info) { step(info.simTime.Double()); });
  }

 private:
  using Door = std::array<physics::JointPtr, 2>;

  bool near(const Door& door, double target) const {
    for (const auto& panel : door) {
      if (std::abs(panel->Position(0) - target) > kDoorTolerance ||
          std::abs(panel->GetVelocity(0)) > .035) return false;
    }
    return true;
  }

  bool allClosed() const {
    return std::all_of(doors_.begin(), doors_.end(),
                       [this](const Door& door) { return near(door, 0); });
  }

  bool doorLeftClosedPosition() const {
    for (const auto& door : doors_)
      for (const auto& panel : door)
        if (std::abs(panel->Position(0)) > kDoorTolerance) return true;
    return false;
  }

  void halt(const char* reason) {
    fault_ = true;
    fault_reason_ = reason;
    traveling_ = false;
    hold_height_ = height_;
    ROS_WARN_STREAM("Gazebo elevator stopped at height " << height_ << ": " << reason);
  }

  void motor(const physics::JointPtr& joint, double velocity, double force) {
    joint->SetParam("fmax", 0, force);
    joint->SetParam("vel", 0, velocity);
  }

  bool doorwayBlocked(const ignition::math::AxisAlignedBox& box, double x, double z) const {
    return box.Min().X() < x + .15 && box.Max().X() > x - .15 &&
           box.Min().Y() < doorway_ / 2 + stroke_ && box.Max().Y() > -doorway_ / 2 - stroke_ &&
           box.Min().Z() < z + 2.5 && box.Max().Z() > z + .04;
  }

  void step(double now) {
    std::lock_guard<std::mutex> lock(mutex_);
    const auto wall_now = ros::WallTime::now();
    height_ = hoist_->Position(0);
    if (last_sim_ >= 0 && now < last_sim_) {
      halt("simulated clock reset");
      commanded_velocity_ = 0;
    } else if (traveling_ && (wall_now - last_update_).toSec() > kStaleSeconds) {
      halt("physics feedback was interrupted during travel");
      commanded_velocity_ = 0;
    }
    const double dt = last_sim_ < 0 ? .001 : std::max(0.0, now - last_sim_);
    last_sim_ = now;
    last_update_ = wall_now;
    velocity_ = hoist_->GetVelocity(0);
    floor_ = 0;
    if (!traveling_ && std::abs(velocity_) < kFloorSpeedTolerance) {
      if (std::abs(height_) < kFloorTolerance) floor_ = 1;
      if (std::abs(height_ - floor_height_) < kFloorTolerance) floor_ = 2;
    }

    const auto vehicle = model_->GetWorld()->ModelByName("transcar");
    occupied_ = false;
    fully_loaded_ = true;
    vehicle_stopped_ = true;
    blocked_ = false;
    if (vehicle) {
      const auto box = vehicle->BoundingBox();
      const double left = cage_x_ - cage_length_ / 2;
      const double right = cage_x_ + cage_length_ / 2;
      occupied_ = box.Max().X() > left && box.Min().X() < right &&
                  box.Max().Y() > -cage_width_ / 2 && box.Min().Y() < cage_width_ / 2 &&
                  box.Max().Z() > height_ && box.Min().Z() < height_ + 1.5;
      fully_loaded_ = !occupied_ ||
                      (box.Min().X() > left + .22 && box.Max().X() < right - .19 &&
                       box.Min().Y() > -cage_width_ / 2 + .12 &&
                       box.Max().Y() < cage_width_ / 2 - .12);
      vehicle_stopped_ = !occupied_ || vehicle->WorldLinearVel().Length() < .05;
      if (floor_) {
        blocked_ = doorwayBlocked(box, floor_ == 1 ? 2*cage_x_-cabin_door_x_ : cabin_door_x_, height_) ||
                   doorwayBlocked(box, floor_ == 1 ? 2*cage_x_-landing_door_x_ : landing_door_x_, (floor_ - 1) * floor_height_);
      }
    }

    if (door_floor_ && !want_open_ && blocked_) {
      want_open_ = true;
      obstruction_ = true;
    }
    for (std::size_t i = 0; i < doors_.size(); ++i) {
      const bool open = want_open_ && door_floor_ && (i == (door_floor_ == 1 ? 3u : 0u) || i == door_floor_);
      for (const auto& panel : doors_[i]) {
        const double target = open ? stroke_ : 0;
        motor(panel, limited(6 * (target - panel->Position(0)), door_speed_), 1200);
      }
    }
    // A settled door is required at departure. While travelling, the
    // position is the interlock: the hoist can excite the door joint velocity.
    closed_ = traveling_ ? !doorLeftClosedPosition() : allClosed();
    if (closed_ && !want_open_) door_floor_ = 0;
    open_ = floor_ && door_floor_ == floor_ && near(doors_[floor_ == 1 ? 3 : 0], stroke_) &&
            near(doors_[floor_], stroke_);

    if (traveling_) {
      if (!closed_) halt("a door opened during travel");
      else if (now - travel_started_ > 18.0) halt("hoist travel timed out");
    }
    if (traveling_) {
      const double error = hold_height_ - height_;
      if (std::abs(error) < .008 && std::abs(velocity_) < kFloorSpeedTolerance)
        traveling_ = false;
    }
    double desired = limited(4.5 * (hold_height_ - height_), traveling_ ? speed_ : .15);
    commanded_velocity_ += limited(desired - commanded_velocity_, dt * .85);
    motor(hoist_, commanded_velocity_, 28000);
    moving_ = traveling_ || std::abs(velocity_) > kFloorSpeedTolerance;
  }

  bool command(Elevator::Request& req, Elevator::Response& res) {
    std::lock_guard<std::mutex> lock(mutex_);
    const bool stale = paused_ || last_update_.isZero() ||
                       (ros::WallTime::now() - last_update_).toSec() > kStaleSeconds;
    res.success = false;
    if (req.command == Elevator::Request::STOP) {
      halt("stop requested");
      res.success = true;
    } else if (stale) res.message = "Gazebo elevator feedback is stale or paused";
    else if (req.command == Elevator::Request::STATUS) res.success = true;
    else if (req.command == Elevator::Request::RESET) {
      if (moving_ || !closed_) res.message = "stop the cage and close doors before reset";
      else {
        fault_ = false;
        fault_reason_.clear();
        obstruction_ = false;
        res.success = true;
      }
    } else if (fault_ && req.command != Elevator::Request::CLOSE) {
      res.message = "elevator fault requires reset";
    } else if (req.command == Elevator::Request::CALL) {
      if (req.floor < 1 || req.floor > 2) res.message = "floor must be 1 or 2";
      else if (traveling_ && target_ == req.floor) res.success = true;
      else if (moving_) res.message = "elevator already moving";
      else if (!closed_ || want_open_) res.message = "all doors must be closed";
      else if (!fully_loaded_ || !vehicle_stopped_ || blocked_)
        res.message = "clear the sill and stop the vehicle before moving";
      else {
        target_ = req.floor;
        hold_height_ = (target_ - 1) * floor_height_;
        traveling_ = floor_ != target_;
        travel_started_ = last_sim_;
        res.success = true;
      }
    } else if (req.command == Elevator::Request::OPEN) {
      if (moving_ || !floor_) res.message = "elevator must be stopped at a landing";
      else {
        door_floor_ = floor_;
        want_open_ = true;
        obstruction_ = false;
        res.success = true;
      }
    } else if (req.command == Elevator::Request::CLOSE) {
      if (blocked_) res.message = "doorway blocked";
      else {
        want_open_ = false;
        obstruction_ = false;
        res.success = true;
      }
    } else res.message = "unknown elevator command";

    if (res.success) {
      if (fault_) res.message = fault_reason_;
      else res.message = obstruction_ ? "doorway blocked; reopened" : "ok";
    }
    res.current_floor = stale || traveling_ ? 0 : floor_;
    res.target_floor = target_;
    res.moving = moving_ || traveling_;
    res.door_open = !stale && open_ && want_open_;
    res.door_closed = !stale && closed_ && !want_open_;
    res.occupied = occupied_;
    res.fault = stale || fault_ || obstruction_;
    res.height = height_;
    res.velocity = velocity_;
    return true;
  }

  physics::ModelPtr model_;
  physics::JointPtr hoist_;
  std::array<Door, 4> doors_;
  std::mutex mutex_;
  ros::CallbackQueue queue_;
  std::unique_ptr<ros::NodeHandle> nh_;
  ros::ServiceServer service_;
  ros::WallTime last_update_;
  double floor_height_, cage_x_, cage_length_, cage_width_, doorway_, stroke_, speed_, door_speed_;
  double cabin_door_x_, landing_door_x_;
  double height_{0}, velocity_{0}, hold_height_{0}, commanded_velocity_{0};
  double last_sim_{-1}, travel_started_{0};
  unsigned floor_{0}, target_{1}, door_floor_{0};
  std::string fault_reason_;
  bool moving_{false}, traveling_{false}, open_{false}, closed_{false}, want_open_{false};
  bool occupied_{false}, fully_loaded_{false}, vehicle_stopped_{false};
  bool blocked_{false}, obstruction_{false}, fault_{false}, paused_{false};
  std::unique_ptr<ros::AsyncSpinner> spinner_;
  event::ConnectionPtr update_;
  event::ConnectionPtr pause_;
};
GZ_REGISTER_MODEL_PLUGIN(PhysicalElevator)
}  // namespace gazebo
