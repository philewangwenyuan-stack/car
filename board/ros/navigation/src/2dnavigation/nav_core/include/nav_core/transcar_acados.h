#ifndef NAV_CORE_TRANSCAR_ACADOS_H_
#define NAV_CORE_TRANSCAR_ACADOS_H_

#include <cstddef>

namespace transcar_acados {
constexpr int abi = 1;
constexpr int horizon = 20;
constexpr double command_period = 0.05;
constexpr double preview_period = 0.25;
constexpr int faces = 4;

struct Config {
  double wheelbase, max_forward, max_reverse, max_steering;
  double acceleration, deceleration, steering_rate;
  double rear, front, right, left, clearance;
};

struct Pose {
  double x, y, yaw;
};

struct State {
  double x, y, yaw, speed, steering;
};

struct Obstacle {
  double x, y;
};

struct Result {
  State samples[horizon + 1];
  double preparation_ms, feedback_ms;
  int status;
};

using Version = int (*)();
using Create = void* (*)(const Config*);
using Destroy = void (*)(void*);
using Reset = void (*)(void*);
using Solve = bool (*)(void*, const State*, const Pose*, std::size_t,
                       const Obstacle*, std::size_t, int, Result*);
}
#endif
