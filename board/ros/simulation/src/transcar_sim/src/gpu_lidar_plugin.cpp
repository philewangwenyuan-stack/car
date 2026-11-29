#include <gazebo/common/Console.hh>
#include <gazebo/common/Plugin.hh>
#include <gazebo/sensors/GpuRaySensor.hh>
#include <ignition/math/Vector3.hh>
#include <livox_ros_driver2/CustomMsg.h>
#include <ros/ros.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <memory>
#include <vector>

namespace gazebo {

class TranscarGpuLidar : public SensorPlugin {
 public:
  void Load(sensors::SensorPtr sensor, sdf::ElementPtr settings) override {
    auto lidar = std::dynamic_pointer_cast<sensors::GpuRaySensor>(sensor);
    if (!lidar || !ros::isInitialized()) {
      gzerr << "GPU lidar requires a gpu_ray sensor and gazebo_ros\n";
      return;
    }
    scansPerMessage = settings->Get<unsigned int>("scans_per_message", 2).first;
    if (scansPerMessage == 0 || lidar->UpdateRate() <= 0) {
      gzerr << "GPU lidar requires a positive update rate and scans_per_message\n";
      return;
    }
    const double maxOffset = std::numeric_limits<uint32_t>::max() * 1e-9;
    maxScanSpan = ros::Duration(std::min(maxOffset, (scansPerMessage + 1.0) / lidar->UpdateRate()));
    ros::NodeHandle node;
    publisher = node.advertise<livox_ros_driver2::CustomMsg>("/livox/lidar", 5);
    scan.header.frame_id = "base_laser_link";
    // Gazebo owns both the sensor and its plugin. Keep the callback from extending
    // the sensor's lifetime when the vehicle is deleted or the server shuts down.
    std::weak_ptr<sensors::GpuRaySensor> weakSensor = lidar;
    update = lidar->ConnectUpdated([this, weakSensor]() {
      if (auto sensor = weakSensor.lock()) collect(*sensor);
    });
  }

 private:
  void cacheDirections(const sensors::GpuRaySensor& sensor) {
    const int columns = sensor.RangeCount();
    const int rows = sensor.VerticalRangeCount();
    directions.reserve(columns * rows);
    for (int row = 0; row < rows; ++row) {
      const double elevation = sensor.VerticalAngleMin().Radian() + row * sensor.VerticalAngleResolution();
      const double horizontal = std::cos(elevation);
      for (int col = 0; col < columns; ++col) {
        const double azimuth = sensor.AngleMin().Radian() + col * sensor.AngleResolution();
        directions.emplace_back(horizontal * std::cos(azimuth), horizontal * std::sin(azimuth),
                                std::sin(elevation));
      }
    }
    scan.points.reserve(directions.size() * scansPerMessage);
  }

  void collect(const sensors::GpuRaySensor& sensor) {
    const auto measurement = sensor.LastMeasurementTime();
    const ros::Time stamp(measurement.sec, measurement.nsec);
    if (stamp.isZero() || stamp == lastStamp) return;
    if (stamp < lastStamp) {
      scanCount = 0;
      scan.points.clear();
    }
    lastStamp = stamp;

    // A rendering delay can leave a gap in simulation time. Keep each message
    // bounded and assign every return the timestamp of its actual capture.
    if (scanCount > 0 && stamp - scan.header.stamp >= maxScanSpan) publish();
    if (scanCount == 0) {
      scan.header.stamp = stamp;
      scan.timebase = stamp.toNSec();
    }

    if (directions.empty()) cacheDirections(sensor);
    sensor.Ranges(ranges);
    if (ranges.size() != directions.size()) {
      ROS_ERROR_THROTTLE(5, "Unexpected GPU lidar scan dimensions");
      return;
    }
    const auto offset = static_cast<uint32_t>((stamp - scan.header.stamp).toNSec());
    const double rangeMin = sensor.RangeMin();
    const double rangeMax = sensor.RangeMax();
    const int columns = sensor.RangeCount();
    for (std::size_t i = 0; i < ranges.size(); ++i) {
      const double distance = ranges[i];
      if (!std::isfinite(distance) || distance <= rangeMin || distance >= rangeMax) continue;
      const auto xyz = directions[i] * distance;
      livox_ros_driver2::CustomPoint point;
      point.x = xyz.X();
      point.y = xyz.Y();
      point.z = xyz.Z();
      point.offset_time = offset;
      point.reflectivity = 100;
      point.tag = 0x10;
      point.line = (i / columns) % 4;
      scan.points.push_back(point);
    }
    if (++scanCount >= scansPerMessage) publish();
  }

  void publish() {
    scan.point_num = scan.points.size();
    publisher.publish(scan);
    scan.points.clear();
    scanCount = 0;
  }

  ros::Publisher publisher;
  std::vector<ignition::math::Vector3d> directions;
  std::vector<double> ranges;
  livox_ros_driver2::CustomMsg scan;
  ros::Time lastStamp;
  ros::Duration maxScanSpan;
  unsigned int scanCount = 0;
  unsigned int scansPerMessage = 2;
  event::ConnectionPtr update;
};

GZ_REGISTER_SENSOR_PLUGIN(TranscarGpuLidar)
}  // namespace gazebo
