#include <nav_core/transcar_acados.h>
#include "acados_solver_transcar_bicycle.h"
#include <acados/utils/types.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <limits>
#include <new>
#include <vector>

namespace {
using namespace transcar_acados;
constexpr double two_pi = 6.283185307179586;
using Clock = std::chrono::steady_clock;

struct Solver {
  Config cfg;
  transcar_bicycle_solver_capsule* capsule = nullptr;
  bool created = false;
  bool warm = false;
  int direction = 0;
  Result previous{};

  ~Solver() {
    if (created) transcar_bicycle_acados_free(capsule);
    if (capsule) transcar_bicycle_acados_free_capsule(capsule);
  }
};

double stageTime(int stage) {
  return stage == 0 ? 0.0 : command_period + (stage - 1) * preview_period;
}

double elapsedMs(Clock::time_point since) {
  return std::chrono::duration<double, std::milli>(Clock::now() - since).count();
}

bool finite(const State& s) {
  return std::isfinite(s.x) && std::isfinite(s.y) && std::isfinite(s.yaw) &&
         std::isfinite(s.speed) && std::isfinite(s.steering);
}

State interpolate(const State& a, const State& b, double ratio) {
  return {a.x + (b.x-a.x)*ratio, a.y + (b.y-a.y)*ratio,
          a.yaw + std::remainder(b.yaw-a.yaw, two_pi)*ratio,
          a.speed + (b.speed-a.speed)*ratio, a.steering + (b.steering-a.steering)*ratio};
}

std::array<double, 21> environment(const Config& cfg, const State& ref, const State& origin,
                                   const Obstacle* obstacles, std::size_t size) {
  std::array<double, 21> result{{cfg.wheelbase, cfg.rear, cfg.front, cfg.right, cfg.left}};
  std::array<double, faces> gaps;
  gaps.fill(0.65);  // Nearby cells affect the OCP. The ROS collision check covers the full costmap.
  const double c = std::cos(ref.yaw), s = std::sin(ref.yaw);
  for (std::size_t i = 0; i < size; ++i) {
    const auto& ob = obstacles[i];
    const double dx = ob.x - ref.x, dy = ob.y - ref.y;
    if (std::abs(dx) > 3.0 || std::abs(dy) > 3.0) continue;
    const double x = c*dx + s*dy, y = -s*dx + c*dy;
    const double clearance[] = {x-cfg.front, cfg.rear-x, y-cfg.left, cfg.right-y};
    const auto side = std::max_element(clearance, clearance+faces)-clearance;
    if (clearance[side] >= gaps[side]) continue;
    const double nx[] = {c, -c, -s, s}, ny[] = {s, -s, c, -c};
    gaps[side] = clearance[side];
    const auto k = 5+side*4;
    result[k] = nx[side];
    result[k+1] = ny[side];
    result[k+2] = nx[side]*(ob.x-origin.x) + ny[side]*(ob.y-origin.y) - cfg.clearance;
    result[k+3] = 1.0;
  }
  return result;
}

bool footprintClear(const Config& cfg, const State& pose, const Obstacle* obstacles, std::size_t size) {
  const double c = std::cos(pose.yaw), s = std::sin(pose.yaw);
  for (std::size_t i = 0; i < size; ++i) {
    const double dx = obstacles[i].x-pose.x, dy = obstacles[i].y-pose.y;
    const double x = c*dx + s*dy, y = -s*dx + c*dy;
    if (x >= cfg.rear-cfg.clearance && x <= cfg.front+cfg.clearance &&
        y >= cfg.right-cfg.clearance && y <= cfg.left+cfg.clearance) return false;
  }
  return true;
}
}

extern "C" int transcar_acados_abi() { return transcar_acados::abi; }

extern "C" void* transcar_acados_create(const transcar_acados::Config* cfg) {
  if (!cfg || !(cfg->wheelbase > 0 && cfg->max_forward > 0 && cfg->max_reverse >= 0 &&
      cfg->max_steering > 0 && cfg->max_steering < 1.5 && cfg->acceleration > 0 &&
      cfg->deceleration > 0 && cfg->steering_rate > 0 && cfg->rear < cfg->front &&
      cfg->right < cfg->left && cfg->clearance >= 0)) return nullptr;
  auto* solver = new (std::nothrow) Solver;
  if (!solver) return nullptr;
  solver->cfg = *cfg;
  solver->capsule = transcar_bicycle_acados_create_capsule();
  if (!solver->capsule || transcar_bicycle_acados_create(solver->capsule) != 0) {
    delete solver;
    return nullptr;
  }
  solver->created = true;
  return solver;
}

extern "C" void transcar_acados_destroy(void* handle) { delete static_cast<Solver*>(handle); }

extern "C" void transcar_acados_reset(void* handle) {
  auto& solver = *static_cast<Solver*>(handle);
  solver.warm = false;
  transcar_bicycle_acados_reset(solver.capsule, 1);
}

extern "C" bool transcar_acados_solve(void* handle, const transcar_acados::State* origin,
                                      const transcar_acados::Pose* plan, std::size_t size,
                                      const transcar_acados::Obstacle* obstacles, std::size_t obstacle_count,
                                      int direction, transcar_acados::Result* result) {
  using namespace transcar_acados;
  static_assert(horizon == TRANSCAR_BICYCLE_N, "Generated horizon mismatch");
  if (!handle || !origin || !finite(*origin) || !plan || size < 2 || !result ||
      (obstacle_count != 0 && !obstacles) || direction < -1 || direction > 1) return false;
  *result = {};
  result->status = -1;
  if (!std::isfinite(plan[0].yaw)) return false;
  auto& solver = *static_cast<Solver*>(handle);
  const auto& cfg = solver.cfg;
  const auto begin = Clock::now();
  std::vector<double> distance(size, 0.0);
  int gear = direction;
  for (std::size_t i = 1; i < size; ++i) {
    const double dx = plan[i].x - plan[i-1].x, dy = plan[i].y - plan[i-1].y;
    const double length = std::hypot(dx, dy);
    if (!std::isfinite(length) || !std::isfinite(plan[i].yaw)) return false;
    distance[i] = distance[i-1] + length;
    // The first pose is live odometry. Infer gear from the planner's
    // segments so a retained point just behind the car cannot flip gear.
    if (gear == 0 && (i > 1 || size == 2) && length > 1e-4)
      gear = dx*std::cos(plan[i-1].yaw) + dy*std::sin(plan[i-1].yaw) < 0 ? -1 : 1;
  }
  if (distance.back() < 1e-5 || gear == 0) return false;
  std::size_t first_reference = 1;
  while (first_reference+1 < size) {
    const auto& reference = plan[first_reference];
    const double projection = (reference.x-origin->x)*std::cos(reference.yaw) +
                              (reference.y-origin->y)*std::sin(reference.yaw);
    if (gear*projection >= -0.005) break;
    ++first_reference;
  }
  double reference_offset = distance[first_reference-1];
  const auto& anchor = plan[first_reference-1];
  const auto& next_reference = plan[first_reference];
  const double sx = next_reference.x-anchor.x, sy = next_reference.y-anchor.y;
  const double length = distance[first_reference]-reference_offset;
  if (length > 1e-6) {
    const double along = ((origin->x-anchor.x)*sx + (origin->y-anchor.y)*sy)/length;
    reference_offset += std::max(0.0, std::min(length, along));
  }
  auto* capsule = solver.capsule;
  auto* conf = transcar_bicycle_acados_get_nlp_config(capsule);
  auto* dims = transcar_bicycle_acados_get_nlp_dims(capsule);
  auto* in = transcar_bicycle_acados_get_nlp_in(capsule);
  auto* out = transcar_bicycle_acados_get_nlp_out(capsule);
  auto* nlp = transcar_bicycle_acados_get_nlp_solver(capsule);
  const double speed_limit = gear > 0 ? cfg.max_forward : cfg.max_reverse;
  const double vmax = direction == 0 ? speed_limit : std::min(speed_limit, 0.10);
  if (vmax <= 0.0) return false;
  double lower[] = {gear > 0 ? 0.0 : -vmax, -cfg.max_steering};
  double upper[] = {gear > 0 ? vmax : 0.0, cfg.max_steering};
  double input_lower[] = {-cfg.deceleration, -cfg.steering_rate};
  double input_upper[] = {cfg.acceleration, cfg.steering_rate};
  bool warm = solver.warm && solver.direction == gear &&
      std::hypot(solver.previous.samples[1].x-origin->x, solver.previous.samples[1].y-origin->y) < 0.20;
  if (!warm) transcar_acados_reset(handle);
  solver.direction = gear;
  double x0[] = {0.0, 0.0, origin->yaw, origin->speed, origin->steering};
  ocp_nlp_constraints_model_set(conf, dims, in, 0, "lbx", x0);
  ocp_nlp_constraints_model_set(conf, dims, in, 0, "ubx", x0);
  double progress = reference_offset;
  for (int stage = 0; stage <= horizon; ++stage) {
    const auto it = std::upper_bound(distance.begin()+1, distance.end(), progress);
    const auto i = std::min<std::size_t>(std::distance(distance.begin(), it), size-1);
    const double length = distance[i]-distance[i-1];
    const double fraction = length > 1e-6 ? (progress-distance[i-1])/length : 1.0;
    const auto& a = plan[i-1]; const auto& b = plan[i];
    const double dyaw = std::remainder(b.yaw-a.yaw, two_pi);
    State ref = {a.x+(b.x-a.x)*fraction, a.y+(b.y-a.y)*fraction,
                 origin->yaw + std::remainder(a.yaw + dyaw*fraction-origin->yaw, two_pi),
                 gear * std::min(vmax, std::sqrt(2.0*0.18*std::max(0.0, distance.back()-progress))),
                 length > 1e-6 ? std::atan(cfg.wheelbase*dyaw/(gear*length)) : 0.0};
    ref.steering = std::max(-cfg.max_steering, std::min(cfg.max_steering, ref.steering));
    double yref[] = {ref.x-origin->x, ref.y-origin->y, ref.yaw, ref.speed, ref.steering, 0.0, 0.0};
    ocp_nlp_cost_model_set(conf, dims, in, stage, "yref", yref);
    if (stage > 0) {
      ocp_nlp_constraints_model_set(conf, dims, in, stage, "lbx", lower);
      ocp_nlp_constraints_model_set(conf, dims, in, stage, "ubx", upper);
    }
    if (stage < horizon) {
      ocp_nlp_constraints_model_set(conf, dims, in, stage, "lbu", input_lower);
      ocp_nlp_constraints_model_set(conf, dims, in, stage, "ubu", input_upper);
    }
    auto parameters = environment(cfg, ref, *origin, obstacles, obstacle_count);
    transcar_bicycle_acados_update_params(capsule, stage, parameters.data(), parameters.size());
    if (warm) {
      const auto& old = solver.previous.samples;
      if (stage == 0) ref = old[1];
      else if (stage < horizon) ref = interpolate(old[stage], old[stage+1], command_period/preview_period);
      else ref = old[horizon];
    }
    double guess[] = {ref.x-origin->x, ref.y-origin->y,
                      origin->yaw + std::remainder(ref.yaw-origin->yaw, two_pi), ref.speed, ref.steering};
    ocp_nlp_out_set(conf, dims, out, stage, "x", stage == 0 ? x0 : guess);
    if (stage < horizon) {
      double input[] = {0.0, 0.0};
      ocp_nlp_out_set(conf, dims, out, stage, "u", input);
      progress = std::min(distance.back(), progress + std::abs(yref[3])*(stageTime(stage+1)-stageTime(stage)));
    }
  }
  // Run both RTI phases together. Preparation alone may expose the stale
  // status of the previous feedback step after an infeasible solve.
  const double reference_ms = elapsedMs(begin);
  result->status = transcar_bicycle_acados_solve(capsule);
  ocp_nlp_get(nlp, "time_preparation", &result->preparation_ms);
  ocp_nlp_get(nlp, "time_feedback", &result->feedback_ms);
  result->preparation_ms = reference_ms + 1000.0*result->preparation_ms;
  result->feedback_ms *= 1000.0;
  solver.warm = false;
  if (result->status != ACADOS_SUCCESS) return false;
  for (int i = 0; i <= horizon; ++i) {
    double x[5];
    ocp_nlp_out_get(conf, dims, out, i, "x", x);
    result->samples[i] = {origin->x+x[0], origin->y+x[1], x[2], x[3], x[4]};
    if (!finite(result->samples[i]) || (i > 0 && (x[3] < lower[0]-1e-4 || x[3] > upper[0]+1e-4 ||
          std::abs(x[4]) > cfg.max_steering+1e-4))) {
      result->status = -2;
      return false;
    }
    if (!footprintClear(cfg, result->samples[i], obstacles, obstacle_count)) {
      result->status = -4;
      return false;
    }
  }
  const auto& command = result->samples[1];
  const double dv = command.speed-origin->speed;
  if (dv < -cfg.deceleration*command_period-1e-4 || dv > cfg.acceleration*command_period+1e-4 ||
      std::abs(command.steering-origin->steering) > cfg.steering_rate*command_period+1e-4) {
    result->status = -3;
    return false;
  }
  solver.previous = *result;
  solver.warm = true;
  return true;
}
