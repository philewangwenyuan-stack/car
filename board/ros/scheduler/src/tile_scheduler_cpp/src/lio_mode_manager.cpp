#include <ros/master.h>
#include <ros/network.h>
#include <ros/ros.h>
#include <ros/service.h>
#include <std_msgs/String.h>
#include <std_srvs/Trigger.h>
#include <xmlrpcpp/XmlRpcClient.h>

#include <atomic>
#include <cerrno>
#include <chrono>
#include <csignal>
#include <cstring>
#include <iomanip>
#include <limits>
#include <map>
#include <mutex>
#include <set>
#include <spawn.h>
#include <sstream>
#include <stdexcept>
#include <sys/wait.h>
#include <thread>
#include <vector>

extern char** environ;

namespace {
using Clock = std::chrono::steady_clock;
using namespace std::chrono_literals;
using ProviderMap = std::map<std::string, std::set<std::string>>;
static_assert(ATOMIC_BOOL_LOCK_FREE == 2, "shutdown flag must be signal-safe");
std::atomic<bool> shutdown_requested{false};

void requestShutdown(int) { shutdown_requested.store(true, std::memory_order_relaxed); }
bool stopping() { return shutdown_requested.load(std::memory_order_relaxed) || !ros::ok(); }
const char* boolean(bool value) { return value ? "true" : "false"; }

ProviderMap providers(const XmlRpc::XmlRpcValue& entries) {
  ProviderMap result;
  for (int i = 0; i < entries.size(); ++i) {
    auto& names = result[static_cast<std::string>(entries[i][0])];
    for (int j = 0; j < entries[i][1].size(); ++j) {
      names.insert(static_cast<std::string>(entries[i][1][j]));
    }
  }
  return result;
}

XmlRpc::XmlRpcValue masterState() {
  XmlRpc::XmlRpcValue args, reply, state;
  args[0] = ros::this_node::getName();
  if (!ros::master::execute("getSystemState", args, reply, state, false)) {
    throw std::runtime_error("ROS master did not return provider state");
  }
  return state;
}

bool reachable(const std::string& name) {
  XmlRpc::XmlRpcValue args, reply, uri;
  args[0] = ros::this_node::getName();
  args[1] = name;
  if (!ros::master::execute("lookupNode", args, reply, uri, false)) return false;
  std::string host;
  uint32_t port;
  if (!ros::network::splitURI(static_cast<std::string>(uri), host, port)) return false;
  XmlRpc::XmlRpcClient client(host.c_str(), port, "/");
  args.setSize(1);
  if (!client.executeNonBlock("getPid", args)) return false;
  client._disp.work(0.5);
  return client.executeCheckDone(reply) && !client.isFault();
}

std::string managedConflict() {
  static const std::set<std::string> managed{
      "/super_lio_node", "/cloud_to_occupancy_grid", "/relocation_node",
      "/pcd2pgm", "/initialize_lio_grid", "/super_lio_rviz"};
  const auto state = masterState();
  std::set<std::string> registered;
  for (int i = 0; i < state.size(); ++i) {
    for (const auto& item : providers(state[i])) {
      registered.insert(item.second.begin(), item.second.end());
    }
  }
  for (const auto& name : managed) {
    if (registered.count(name) && reachable(name)) return name;
  }
  return {};
}

class LioModeManager {
 public:
  LioModeManager() {
    mode_pub_ = nh_.advertise<std_msgs::String>("/tile_lio_mode", 1, true);
    mapping_ = nh_.advertiseService("/tile_lio_mode_manager/enter_mapping", &LioModeManager::mapping, this);
    localization_ = nh_.advertiseService("/tile_lio_mode_manager/enter_localization", &LioModeManager::localization, this);
    idle_ = nh_.advertiseService("/tile_lio_mode_manager/enter_idle", &LioModeManager::idle, this);
    status_ = nh_.advertiseService("/tile_lio_mode_manager/get_status", &LioModeManager::status, this);
    node_.param("binary_map", binary_map_, true);
    setStatus("idle", true, "waiting for APP command");
  }

  void startInitialMode() {
    std::string mode;
    node_.param<std::string>("initial_mode", mode, "idle");
    if (mode != "idle") {
      std_srvs::Trigger::Response response;
      switchMode(mode, response, true);
    }
  }

  void checkChild() {
    std::unique_lock<std::mutex> guard(operation_, std::try_to_lock);
    if (guard && child_ > 0 && childExited()) fail("managed Super-LIO roslaunch exited");
  }

  void shutdown() {
    std::lock_guard<std::mutex> guard(operation_);
    if (!stopChild()) ROS_ERROR("Unable to reap the managed Super-LIO launch");
  }

 private:
  using Request = std_srvs::Trigger::Request;
  using Response = std_srvs::Trigger::Response;

  bool mapping(Request&, Response& result) { return switchMode("mapping", result); }
  bool localization(Request&, Response& result) { return switchMode("relocation", result); }
  bool idle(Request&, Response& result) { return switchMode("idle", result); }
  bool status(Request&, Response& result) {
    std::lock_guard<std::mutex> guard(status_mutex_);
    result = current_;
    result.message = mode_ + ": " + current_.message;
    return true;
  }

  void setStatus(const std::string& mode, bool success, const std::string& message) {
    std::lock_guard<std::mutex> guard(status_mutex_);
    mode_ = mode;
    current_.success = success;
    current_.message = message;
    if (!stopping()) {
      std_msgs::String msg;
      msg.data = mode;
      mode_pub_.publish(msg);
    }
  }

  void fail(const std::string& message) {
    setStatus("idle", false, message);
    if (!stopChild()) setStatus("idle", false, message + "; managed launch did not exit");
    ROS_ERROR_STREAM("Super-LIO lifecycle: " << current_.message);
  }

  bool childExited() {
    if (child_ <= 0) return true;
    int status;
    const auto result = ::waitpid(child_, &status, WNOHANG);
    if (result == child_ || (result < 0 && errno == ECHILD)) {
      child_ = -1;
      return true;
    }
    return false;
  }

  bool stopChild() {
    if (childExited()) return true;
    const auto stop = [this](int signal, std::chrono::seconds timeout) {
      ::kill(-child_, signal);
      const auto deadline = Clock::now() + timeout;
      while (!childExited() && Clock::now() < deadline) std::this_thread::sleep_for(50ms);
      return childExited();
    };
    return stop(SIGINT, 8s) || stop(SIGTERM, 3s) || stop(SIGKILL, 2s);
  }

  std::vector<std::string> launchArgs(const std::string& mode, bool initialize_grid) const {
    bool simulation, base_link_tf, fusion, rviz;
    double resolution;
    std::string calibration, map_dir, relative, loc_map, base_name, map_topic;
    nh_.param("/transcar/simulation", simulation, false);
    nh_.param("/transcar/lio_base_link_tf", base_link_tf, false);
    nh_.param("/transcar/lio_wheel_fusion_localization", fusion, false);
    nh_.param<std::string>("/transcar/calibration_file", calibration, "");
    node_.param("rviz", rviz, false);
    node_.param("binary_map_resolution", resolution, 0.1);
    node_.param<std::string>("map_directory", map_dir, "");
    node_.param<std::string>("map_relative_dir", relative, "map");
    node_.param<std::string>("relocation_map_name", loc_map, "loc_map.pcd");
    node_.param<std::string>("binary_map_base_name", base_name, "map");
    node_.param<std::string>("map_topic", map_topic, "/map");
    std::ostringstream resolution_arg;
    resolution_arg << std::setprecision(std::numeric_limits<double>::max_digits10) << resolution;
    return {"roslaunch", "--no-summary", "--skip-log-check", "--sigint-timeout=5", "--sigterm-timeout=2",
            "tile_scheduler_cpp", "tile_3d_lio.launch", "managed:=true", "mode:=" + mode,
            std::string("auto_initialize_grid:=") + boolean(initialize_grid),
            "calibration_file:=" + calibration, std::string("simulation:=") + boolean(simulation),
            std::string("base_link_tf:=") + boolean(base_link_tf),
            std::string("wheel_fusion_enabled:=") + boolean(base_link_tf && mode == "relocation" && fusion),
            std::string("rviz:=") + boolean(rviz), std::string("binary_map:=") + boolean(binary_map_),
            "map_relative_dir:=" + relative, "relocation_map_name:=" + loc_map, "map_directory:=" + map_dir,
            "binary_map_base_name:=" + base_name, "binary_map_resolution:=" + resolution_arg.str(),
            "map_topic:=" + map_topic};
  }

  void startChild(const std::string& mode, bool initialize_grid) {
    auto arguments = launchArgs(mode, initialize_grid);
    std::vector<char*> argv;
    for (auto& argument : arguments) argv.push_back(&argument[0]);
    argv.push_back(nullptr);
    posix_spawnattr_t attributes;
    int result = ::posix_spawnattr_init(&attributes);
    if (result) throw std::runtime_error(std::strerror(result));
    // roscpp service workers can block signals. roslaunch must receive
    // SIGINT and SIGTERM so it can shut down the child nodes it owns.
    sigset_t child_mask;
    ::sigemptyset(&child_mask);
    result = ::posix_spawnattr_setpgroup(&attributes, 0);
    if (!result) result = ::posix_spawnattr_setsigmask(&attributes, &child_mask);
    if (!result) result = ::posix_spawnattr_setflags(
        &attributes, POSIX_SPAWN_SETPGROUP | POSIX_SPAWN_SETSIGMASK);
    pid_t spawned = -1;
    if (!result) result = ::posix_spawnp(&spawned, argv[0], nullptr, &attributes, argv.data(), environ);
    ::posix_spawnattr_destroy(&attributes);
    if (result) throw std::runtime_error(std::string("could not start roslaunch: ") + std::strerror(result));
    child_ = spawned;
  }

  bool ready(const std::string& mode) const {
    const auto state = masterState();
    const auto pubs = providers(state[0]);
    const auto lidar = pubs.find("/livox/lidar");
    const auto imu = pubs.find("/livox/imu");
    if (lidar == pubs.end() || imu == pubs.end() || lidar->second.size() != 1 || lidar->second != imu->second) {
      return false;
    }
    const auto services = providers(state[2]);
    const auto serves = [&services](const std::string& service, const std::string& node) {
      const auto provider = services.find(service);
      return provider != services.end() && provider->second == std::set<std::string>{node} &&
             ros::service::exists(service, false);
    };
    if (mode == "mapping") {
      return serves("/lio/get_3dmap", "/super_lio_node") &&
             serves("/cloud_to_occupancy_grid/freeze_map", "/cloud_to_occupancy_grid");
    }
    return serves("/lio/set_loc_map", "/relocation_node") &&
           (!binary_map_ || serves("/pcd2pgm/get_pgm", "/pcd2pgm"));
  }

  bool switchMode(const std::string& mode, Response& result, bool initialize_grid = false) {
    std::lock_guard<std::mutex> guard(operation_);
    if (stopping()) {
      result.success = false;
      result.message = "Super-LIO manager is shutting down";
      return true;
    }
    try {
      if (mode != "mapping" && mode != "relocation" && mode != "idle") {
        throw std::runtime_error("unsupported Super-LIO mode: " + mode);
      }
      if (mode == "relocation" && mode_ == mode && !childExited() && ready(mode)) {
        result.success = true;
        result.message = "already in relocation mode";
        return true;
      }
      const bool had_child = child_ > 0;
      const auto started = Clock::now();
      setStatus("idle", false, "switching to " + mode);
      if (!stopChild()) throw std::runtime_error("previous managed launch did not exit");
      const auto cleanup_deadline = Clock::now() + 2s;
      auto conflict = managedConflict();
      while (had_child && !conflict.empty() && !stopping() && Clock::now() < cleanup_deadline) {
        std::this_thread::sleep_for(100ms);
        conflict = managedConflict();
      }
      if (!conflict.empty()) throw std::runtime_error("Super-LIO node still running: " + conflict);
      if (stopping()) throw std::runtime_error("Super-LIO manager is shutting down");
      const auto cleanup_done = Clock::now();
      if (mode != "idle") {
        startChild(mode, initialize_grid);
        bool simulation;
        nh_.param("/transcar/simulation", simulation, false);
        const auto deadline = Clock::now() + (simulation ? 90s : 15s);
        while (!stopping() && Clock::now() < deadline) {
          if (childExited()) throw std::runtime_error("managed Super-LIO roslaunch exited");
          if (ready(mode)) break;
          std::this_thread::sleep_for(100ms);
        }
        if (stopping() || Clock::now() >= deadline) {
          throw std::runtime_error(mode + " did not become ready (services or shared Livox driver)");
        }
      }
      setStatus(mode, true, "entered " + mode + " mode");
      ROS_INFO_STREAM("Super-LIO " << mode << " startup: cleanup_ms="
                      << std::chrono::duration_cast<std::chrono::milliseconds>(cleanup_done - started).count()
                      << " launch_and_ready_ms="
                      << std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - cleanup_done).count());
    } catch (const std::exception& error) {
      fail(error.what());
    }
    result = current_;
    return true;
  }

  ros::NodeHandle nh_, node_{"~"};
  ros::Publisher mode_pub_;
  ros::ServiceServer mapping_, localization_, idle_, status_;
  std::mutex operation_, status_mutex_;
  std::string mode_;
  Response current_;
  pid_t child_{-1};
  bool binary_map_;
};
}  // namespace

int main(int argc, char** argv) {
  ros::init(argc, argv, "tile_lio_mode_manager", ros::init_options::NoSigintHandler);
  std::signal(SIGINT, requestShutdown);
  std::signal(SIGTERM, requestShutdown);
  std::signal(SIGHUP, requestShutdown);
  LioModeManager manager;
  manager.startInitialMode();
  ros::AsyncSpinner spinner(3);
  spinner.start();
  while (!stopping()) {
    manager.checkChild();
    std::this_thread::sleep_for(100ms);
  }
  manager.shutdown();
  ros::shutdown();
  return 0;
}
