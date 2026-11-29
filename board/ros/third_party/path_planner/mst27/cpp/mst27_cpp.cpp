// mst27 v4.4：边界端点裁剪 + 严格 line_id 连接 + RK3588 稀疏角点
// pybind11 仅在构建 Python 扩展时需要。若找不到其头文件（例如脱离
// Python 单独编译内核算法做单元测试），则自动编译掉 pybind 部分。
// 你们的 catkin/cmake 构建环境带 pybind11，行为与原来完全一致。
#if defined(__has_include)
#  if __has_include(<pybind11/pybind11.h>)
#    define MST27_HAVE_PYBIND 1
#  else
#    define MST27_HAVE_PYBIND 0
#  endif
#else
#  define MST27_HAVE_PYBIND 1
#endif

#if MST27_HAVE_PYBIND
#include <pybind11/numpy.h>
#include <pybind11/pybind11.h>
#endif

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <deque>
#include <limits>
#include <optional>
#include <queue>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#if MST27_HAVE_PYBIND
namespace py = pybind11;
#endif

struct Point {
    int row = 0;
    int col = 0;
};

// 连续坐标点（亚格精度），用于任意角度路径点位输出
struct FPoint {
    double row = 0.0;
    double col = 0.0;
};

struct PathItem {
    double row = 0.0;
    double col = 0.0;
    std::string path_type;
};

struct Grid {
    int rows = 0;
    int cols = 0;
    std::vector<std::uint8_t> blocked;

    bool in_bounds(int row, int col) const {
        return 0 <= row && row < rows && 0 <= col && col < cols;
    }

    bool is_free(int row, int col) const {
        return in_bounds(row, col) && blocked[index(row, col)] == 0;
    }

    std::size_t index(int row, int col) const {
        return static_cast<std::size_t>(row) * static_cast<std::size_t>(cols) +
               static_cast<std::size_t>(col);
    }
};

struct StageInput {
    int stage_id = 0;
    std::vector<Point> boundary;
    std::optional<Point> start_point;
    Point end_point;
    std::string direction;
    std::optional<double> direction_angle;  // 任意角度规划（度），无则轴向扫描
    std::vector<std::uint8_t> region_mask;
};

struct HeapNode {
    double priority = 0.0;
    int row = 0;
    int col = 0;
};

struct HeapCompare {
    bool operator()(const HeapNode& lhs, const HeapNode& rhs) const {
        if (lhs.priority != rhs.priority) {
            return lhs.priority > rhs.priority;
        }
        if (lhs.row != rhs.row) {
            return lhs.row > rhs.row;
        }
        return lhs.col > rhs.col;
    }
};

#if MST27_HAVE_PYBIND
static Point tuple_to_point(const py::handle& obj) {
    auto tuple = py::cast<py::tuple>(obj);
    if (tuple.size() != 2) {
        throw std::runtime_error("Point tuples must contain exactly two values");
    }
    return Point{tuple[0].cast<int>(), tuple[1].cast<int>()};
}
#endif

static std::uint64_t visit_key(int row, int col) {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(row)) << 32U) |
           static_cast<std::uint32_t>(col);
}

static bool mask_at(const StageInput& stage, const Grid& grid, int row, int col) {
    return grid.in_bounds(row, col) && stage.region_mask[grid.index(row, col)] != 0;
}

static Point find_nearest_free_point(const Grid& grid, Point p) {
    if (grid.is_free(p.row, p.col)) {
        return p;
    }

    static const Point moves[] = {
        {0, 1}, {0, -1}, {1, 0}, {-1, 0},
        {1, 1}, {1, -1}, {-1, 1}, {-1, -1},
    };

    std::deque<Point> queue;
    std::unordered_set<std::uint64_t> visited;
    queue.push_back(p);
    visited.insert(visit_key(p.row, p.col));

    const int max_search = 1000;
    int count = 0;

    while (!queue.empty() && count < max_search) {
        Point current = queue.front();
        queue.pop_front();

        if (grid.is_free(current.row, current.col)) {
            return current;
        }

        for (const auto& move : moves) {
            Point next{current.row + move.row, current.col + move.col};
            if (grid.in_bounds(next.row, next.col)) {
                const auto key = visit_key(next.row, next.col);
                if (visited.find(key) == visited.end()) {
                    visited.insert(key);
                    queue.push_back(next);
                }
            }
        }
        ++count;
    }

    return p;
}

static Point find_farthest_corner(const std::vector<Point>& polygon, Point reference_point) {
    if (polygon.empty()) {
        return reference_point;
    }

    double max_dist = -1.0;
    Point farthest = polygon.front();
    for (const auto& point : polygon) {
        const double dr = static_cast<double>(point.row - reference_point.row);
        const double dc = static_cast<double>(point.col - reference_point.col);
        const double dist = std::sqrt(dr * dr + dc * dc);
        if (dist > max_dist) {
            max_dist = dist;
            farthest = point;
        }
    }
    return farthest;
}

static std::vector<Point> astar_search(const Grid& grid, Point start, Point goal) {
    if (start.row == goal.row && start.col == goal.col) {
        return {start};
    }
    if (!grid.in_bounds(start.row, start.col) || !grid.in_bounds(goal.row, goal.col)) {
        return {start, goal};
    }

    static const struct {
        int dr;
        int dc;
        double cost;
    } movements[] = {
        {0, 1, 1.0}, {0, -1, 1.0}, {1, 0, 1.0}, {-1, 0, 1.0},
        {1, 1, 1.414}, {1, -1, 1.414}, {-1, 1, 1.414}, {-1, -1, 1.414},
    };

    std::priority_queue<HeapNode, std::vector<HeapNode>, HeapCompare> open_set;
    std::unordered_map<std::uint64_t, double> g_score;
    std::unordered_map<std::uint64_t, Point> came_from;
    open_set.push(HeapNode{0.0, start.row, start.col});
    g_score.emplace(visit_key(start.row, start.col), 0.0);

    const int max_steps = 500000;
    int steps = 0;

    while (!open_set.empty() && steps < max_steps) {
        ++steps;
        const HeapNode heap_current = open_set.top();
        open_set.pop();
        const Point current{heap_current.row, heap_current.col};

        if (current.row == goal.row && current.col == goal.col) {
            std::vector<Point> path;
            Point node = current;
            auto came_it = came_from.find(visit_key(node.row, node.col));
            while (came_it != came_from.end()) {
                path.push_back(node);
                node = came_it->second;
                came_it = came_from.find(visit_key(node.row, node.col));
            }
            path.push_back(node);
            std::reverse(path.begin(), path.end());
            return path;
        }

        const auto current_key = visit_key(current.row, current.col);
        const double current_g = g_score[current_key];
        for (const auto& move : movements) {
            const int nr = current.row + move.dr;
            const int nc = current.col + move.dc;

            if (!grid.in_bounds(nr, nc) || !grid.is_free(nr, nc)) {
                continue;
            }

            if (std::abs(move.dr) == 1 && std::abs(move.dc) == 1) {
                if (!grid.is_free(current.row + move.dr, current.col) ||
                    !grid.is_free(current.row, current.col + move.dc)) {
                    continue;
                }
            }

            const double new_g = current_g + move.cost;
            const auto neighbor_key = visit_key(nr, nc);
            const auto old_g = g_score.find(neighbor_key);
            if (old_g == g_score.end() || new_g < old_g->second) {
                g_score[neighbor_key] = new_g;
                const double priority = new_g + std::abs(nr - goal.row) +
                                        std::abs(nc - goal.col);
                open_set.push(HeapNode{priority, nr, nc});
                came_from[neighbor_key] = current;
            }
        }
    }

    return {start, goal};
}

// A* 连接：连通时返回中间点(去首尾)；不连通(A* 触顶或被隔断，
// astar_search 会返回 {start, goal} 直线哨兵) 时返回 nullopt，以便调用方
// 丢弃该连接、绝不画出穿越障碍的直线。
static std::optional<std::vector<Point>> route_astar(const Grid& grid, Point a, Point b) {
    if (a.row == b.row && a.col == b.col) {
        return std::vector<Point>{};
    }
    const auto route = astar_search(grid, a, b);
    if (route.size() < 2) {
        return std::nullopt;
    }
    for (std::size_t i = 1; i < route.size(); ++i) {
        if (std::abs(route[i].row - route[i - 1].row) > 1 ||
            std::abs(route[i].col - route[i - 1].col) > 1) {
            return std::nullopt;
        }
    }
    if (route.back().row != b.row || route.back().col != b.col) {
        return std::nullopt;
    }
    return std::vector<Point>(route.begin() + 1, route.end() - 1);
}

static std::vector<std::vector<Point>> get_scan_segments(
    const Grid& grid,
    const StageInput& stage,
    int fixed_idx,
    int start_idx,
    int end_idx,
    bool is_row_scan) {
    std::vector<std::vector<Point>> segments;
    std::vector<Point> current_segment;

    for (int moving_idx = start_idx; moving_idx <= end_idx; ++moving_idx+= 6) {
        const int r = is_row_scan ? fixed_idx : moving_idx;
        const int c = is_row_scan ? moving_idx : fixed_idx;

        if (!grid.in_bounds(r, c)) {
            if (!current_segment.empty()) {
                segments.push_back(current_segment);
                current_segment.clear();
            }
            continue;
        }

        const bool is_valid = grid.is_free(r, c) && mask_at(stage, grid, r, c);
        if (is_valid) {
            current_segment.push_back(Point{r, c});
        } else if (!current_segment.empty()) {
            segments.push_back(current_segment);
            current_segment.clear();
        }
    }

    if (!current_segment.empty()) {
        segments.push_back(current_segment);
    }
    return segments;
}

static std::vector<int> make_scan_lines(int start, int end, int path_spacing) {
    std::vector<int> scan_lines;
    if (start <= end) {
        int current = start;
        while (current <= end) {
            scan_lines.push_back(current);
            current += path_spacing;
        }
        if (!scan_lines.empty() && scan_lines.back() != end) {
            if (end - scan_lines.back() > path_spacing / 2.0) {
                scan_lines.push_back(end);
            }
        }
    } else {
        int current = start;
        while (current >= end) {
            scan_lines.push_back(current);
            current -= path_spacing;
        }
        if (!scan_lines.empty() && scan_lines.back() != end) {
            if (scan_lines.back() - end > path_spacing / 2.0) {
                scan_lines.push_back(end);
            }
        }
    }
    return scan_lines;
}

static std::vector<Point> plan_subregion_boustrophedon(
    const Grid& grid,
    const StageInput& stage,
    int path_spacing,
    Point start_point,
    Point end_point) {
    if (stage.boundary.empty()) {
        return {};
    }

    int min_row = stage.boundary.front().row;
    int max_row = stage.boundary.front().row;
    int min_col = stage.boundary.front().col;
    int max_col = stage.boundary.front().col;
    for (const auto& point : stage.boundary) {
        min_row = std::min(min_row, point.row);
        max_row = std::max(max_row, point.row);
        min_col = std::min(min_col, point.col);
        max_col = std::max(max_col, point.col);
    }
    min_row = std::max(0, min_row);
    max_row = std::min(grid.rows - 1, max_row);
    min_col = std::max(0, min_col);
    max_col = std::min(grid.cols - 1, max_col);

    std::vector<std::vector<Point>> all_segments;
    std::string direction = stage.direction;
    std::transform(direction.begin(), direction.end(), direction.begin(), [](unsigned char ch) {
        return static_cast<char>(std::tolower(ch));
    });
    const bool is_x = direction == "x";

    if (is_x) {
        const auto scan_lines = make_scan_lines(start_point.row, end_point.row, path_spacing);
        for (std::size_t i = 0; i < scan_lines.size(); ++i) {
            int scan_start_col = min_col;
            int scan_end_col = max_col;
            const bool will_reverse = (i % 2 == 1);

            if (i == 0) {
                if (!will_reverse) {
                    scan_start_col = start_point.col;
                } else {
                    scan_end_col = start_point.col;
                }
            }

            if (i == scan_lines.size() - 1) {
                if (!will_reverse) {
                    scan_end_col = end_point.col;
                } else {
                    scan_start_col = end_point.col;
                }
            }

            auto segments = get_scan_segments(
                grid, stage, scan_lines[i], scan_start_col, scan_end_col, true);
            if (i % 2 == 1) {
                std::reverse(segments.begin(), segments.end());
                for (auto& segment : segments) {
                    std::reverse(segment.begin(), segment.end());
                }
            }
            all_segments.insert(all_segments.end(), segments.begin(), segments.end());
        }
    } else {
        const auto scan_lines = make_scan_lines(start_point.col, end_point.col, path_spacing);
        for (std::size_t i = 0; i < scan_lines.size(); ++i) {
            int scan_start_row = min_row;
            int scan_end_row = max_row;
            const bool will_reverse = (i % 2 == 1);

            if (i == 0) {
                if (!will_reverse) {
                    scan_start_row = start_point.row;
                } else {
                    scan_end_row = start_point.row;
                }
            }

            if (i == scan_lines.size() - 1) {
                if (!will_reverse) {
                    scan_end_row = end_point.row;
                } else {
                    scan_start_row = end_point.row;
                }
            }

            auto segments = get_scan_segments(
                grid, stage, scan_lines[i], scan_start_row, scan_end_row, false);
            if (i % 2 == 1) {
                std::reverse(segments.begin(), segments.end());
                for (auto& segment : segments) {
                    std::reverse(segment.begin(), segment.end());
                }
            }
            all_segments.insert(all_segments.end(), segments.begin(), segments.end());
        }
    }

    if (all_segments.empty()) {
        return {};
    }

    std::vector<Point> full_path = all_segments.front();
    for (std::size_t i = 1; i < all_segments.size(); ++i) {
        const auto& prev_seg = all_segments[i - 1];
        const auto& curr_seg = all_segments[i];
        const Point start_node = prev_seg.back();
        const Point end_node = curr_seg.front();
        const int dist = std::abs(start_node.row - end_node.row) +
                         std::abs(start_node.col - end_node.col);

        if (dist > 1.5) {
            const auto bridge_path = astar_search(grid, start_node, end_node);
            if (bridge_path.size() > 1) {
                full_path.insert(full_path.end(), bridge_path.begin() + 1, bridge_path.end() - 1);
            }
            full_path.insert(full_path.end(), curr_seg.begin(), curr_seg.end());
        } else if (!curr_seg.empty()) {
            full_path.insert(full_path.end(), curr_seg.begin(), curr_seg.end());
        }
    }

    std::vector<Point> filtered_path;
    for (const auto& point : full_path) {
        if (mask_at(stage, grid, point.row, point.col)) {
            filtered_path.push_back(point);
        }
    }

    if (!filtered_path.empty()) {
        const Point last_point = filtered_path.back();
        const int dist_to_end = std::abs(last_point.row - end_point.row) +
                                std::abs(last_point.col - end_point.col);
        if (dist_to_end > 1 && grid.is_free(end_point.row, end_point.col) &&
            mask_at(stage, grid, end_point.row, end_point.col)) {
            filtered_path.push_back(end_point);
        }
    }

    return filtered_path;
}

// 任意角度 / �������意方向弓字形规划（不旋转栅格）。
// 栅格仅作障碍查询表，扫描线在连续坐标下沿方向向量 d=(cos,sin) 切分。
// 路径点位以 double 保留完整浮点精度（100% 旋转精度，不向整数格吸附）；
// 仅障碍/边界的自由性判定和段间 A* 桥接在栅格精度上进行（受障碍图分辨率限制）。
static std::vector<FPoint> plan_subregion_oriented(
    const Grid& grid,
    const StageInput& stage,
    double angle_deg,
    int path_spacing,
    double step,
    Point start_point,
    Point end_point) {
    if (stage.boundary.empty()) {
        return {};
    }

    // RK3588 稀疏角点模式：5cm 栅格按 1 格逐格检测，避免生成半格冗余点。
    step = std::max(step, 1.0);

    const double kPi = std::acos(-1.0);
    const double theta = angle_deg * kPi / 180.0;
    const double dx = std::cos(theta);
    const double dy = std::sin(theta);
    const double nx = -std::sin(theta);
    const double ny = std::cos(theta);

    double d_min = std::numeric_limits<double>::max();
    double d_max = std::numeric_limits<double>::lowest();
    double n_min = std::numeric_limits<double>::max();
    double n_max = std::numeric_limits<double>::lowest();
    for (const auto& p : stage.boundary) {
        const double x = static_cast<double>(p.col);
        const double y = static_cast<double>(p.row);
        const double pd = x * dx + y * dy;
        const double pn = x * nx + y * ny;
        d_min = std::min(d_min, pd);
        d_max = std::max(d_max, pd);
        n_min = std::min(n_min, pn);
        n_max = std::max(n_max, pn);
    }

    auto is_free_xy = [&](double x, double y) -> bool {
        const int c = static_cast<int>(std::lround(x));
        const int r = static_cast<int>(std::lround(y));
        if (!grid.in_bounds(r, c)) return false;
        if (!grid.is_free(r, c)) return false;
        return mask_at(stage, grid, r, c);
    };
    auto inside_region_xy = [&](double x, double y) -> bool {
        const int c = static_cast<int>(std::lround(x));
        const int r = static_cast<int>(std::lround(y));
        return grid.in_bounds(r, c) && mask_at(stage, grid, r, c);
    };
    auto to_cell = [](const FPoint& p) -> Point {
        return Point{static_cast<int>(std::lround(p.row)),
                     static_cast<int>(std::lround(p.col))};
    };

    // 连续坐标下的定向扫描：点位保留完整浮点精度（100% 旋转精度）。
    std::vector<std::vector<FPoint>> all_segments;
    std::vector<int> segment_line_ids;
    std::vector<double> segment_base_s;
    auto append_oriented_segment = [&](const std::vector<FPoint>& seg,
                                       int line_id, double base_s) {
        if (seg.empty()) return;
        all_segments.push_back(seg);
        segment_line_ids.push_back(line_id);
        segment_base_s.push_back(base_s);
    };
    const double max_off = path_spacing * 2.5;   // 单侧横移上限(格)
    const double o_step = 1.0;                    // 横移搜索粒度(格)
    const double slope = std::max(step, 0.5);     // 每采样点横移变化上限 → 斜坡过渡(约 45°)

    // 某侧每个采样点所需最小横移量；-1 表示该侧无法清空
    auto req_for = [&](const std::vector<double>& ts, double s, double sgn) {
        std::vector<double> req(ts.size(), 0.0);
        for (std::size_t idx = 0; idx < ts.size(); ++idx) {
            const double bx = ts[idx] * dx + s * nx;
            const double by = ts[idx] * dy + s * ny;
            if (is_free_xy(bx, by)) { req[idx] = 0.0; continue; }
            double o = o_step; double hit = -1.0;
            while (o <= max_off) {
                if (is_free_xy(bx + sgn * o * nx, by + sgn * o * ny)) { hit = o; break; }
                o += o_step;
            }
            req[idx] = hit;
        }
        return req;
    };

    auto clamp_value = [](double v, double lo, double hi) {
        return std::max(lo, std::min(hi, v));
    };

    // 仅首末位置自适应：首线锚定起点，末线锚定终点；
    // 中间扫描线严格保持 path_spacing。
    const double start_s = clamp_value(start_point.col * nx + start_point.row * ny,
                                       n_min, n_max);
    const double end_s = clamp_value(end_point.col * nx + end_point.row * ny,
                                     n_min, n_max);
    const double s_dir = end_s >= start_s ? 1.0 : -1.0;
    std::vector<double> scan_s{start_s};
    while ((s_dir > 0.0 && scan_s.back() + path_spacing < end_s - 1e-9) ||
           (s_dir < 0.0 && scan_s.back() - path_spacing > end_s + 1e-9)) {
        scan_s.push_back(scan_s.back() + s_dir * path_spacing);
    }
    if (std::abs(scan_s.back() - end_s) > 1e-9) scan_s.push_back(end_s);

    const double start_t = start_point.col * dx + start_point.row * dy;
    const double end_t = end_point.col * dx + end_point.row * dy;
    const bool first_ascending = std::abs(start_t - d_min) <= std::abs(start_t - d_max);
    const bool wanted_last_ascending = std::abs(end_t - d_max) <= std::abs(end_t - d_min);
    const bool actual_last_ascending =
        (scan_s.size() % 2 == 1) ? first_ascending : !first_ascending;

    // 奇偶不匹配时只调整终点附近的最后一个/两个间隔。
    if (scan_s.size() >= 2 && actual_last_ascending != wanted_last_ascending) {
        const double last_gap = std::abs(scan_s.back() - scan_s[scan_s.size() - 2]);
        if (last_gap >= 0.5 * path_spacing) {
            scan_s.insert(scan_s.end() - 1,
                          0.5 * (scan_s[scan_s.size() - 2] + scan_s.back()));
        } else if (scan_s.size() >= 3) {
            scan_s.erase(scan_s.end() - 2);
        }
    }

    for (std::size_t k = 0; k < scan_s.size(); ++k) {
        const double s = scan_s[k];
        const bool ascending = (k % 2 == 0) ? first_ascending : !first_ascending;
        double t_lo = d_min;
        double t_hi = d_max;
        // 起点直接出发、终点立即停止，不再到边界端点后折返。
        if (k == 0) {
            if (ascending) t_lo = clamp_value(start_t, d_min, d_max);
            else t_hi = clamp_value(start_t, d_min, d_max);
        }
        if (k + 1 == scan_s.size()) {
            if (ascending) t_hi = clamp_value(end_t, d_min, d_max);
            else t_lo = clamp_value(end_t, d_min, d_max);
        }

        std::vector<double> ts;
        for (double t = t_lo; t < t_hi - 1e-9; t += step) {
            ts.push_back(t);
        }
        ts.push_back(t_hi);
        // 先按真实区域裁剪。区域外不作为障碍参与侧让，避免边界尖角/长回接。
        ts.erase(std::remove_if(ts.begin(), ts.end(), [&](double t) {
            return !inside_region_xy(t * dx + s * nx, t * dy + s * ny);
        }), ts.end());
        // 连续边界内、但取整后落到边界外障碍格的首尾点，沿扫掠方向
        // 向内裁剪；禁止把边界量化误差当成柱子做法向侧移。
        auto base_free_t = [&](double t) {
            return is_free_xy(t * dx + s * nx, t * dy + s * ny);
        };
        while (!ts.empty() && !base_free_t(ts.front())) ts.erase(ts.begin());
        while (!ts.empty() && !base_free_t(ts.back())) ts.pop_back();
        if (ts.empty()) continue;
        if (!ascending) {
            std::reverse(ts.begin(), ts.end());
        }

        // 两侧各算一次，自动选“更空”的一侧，整条线保持一致
        const std::vector<double> req_p = req_for(ts, s, 1.0);
        const std::vector<double> req_m = req_for(ts, s, -1.0);
        int none_p = 0, none_m = 0; double sum_p = 0.0, sum_m = 0.0;
        for (double r : req_p) { if (r < 0.0) ++none_p; else sum_p += r; }
        for (double r : req_m) { if (r < 0.0) ++none_m; else sum_m += r; }
        double sgn; const std::vector<double>* req_ptr;
        if (none_p < none_m || (none_p == none_m && sum_p <= sum_m)) { sgn = 1.0; req_ptr = &req_p; }
        else { sgn = -1.0; req_ptr = &req_m; }
        const std::vector<double>& req = *req_ptr;

        std::vector<FPoint> cur;
        const std::size_t n = ts.size();
        std::size_t i = 0;
        while (i < n) {
            if (req[i] < 0.0) {
                // 两侧都无法清空(���柱子贴边界) → 断开，交给 A* 兜底
                if (!cur.empty()) {
                    append_oriented_segment(cur, static_cast<int>(k), s);
                    cur.clear();
                }
                ++i; continue;
            }
            std::size_t j = i;
            while (j < n && req[j] >= 0.0) ++j;
            // run 内斜坡膨胀 → “斜出→平行绕过→斜回”的梯形侧让
            std::vector<double> r(req.begin() + static_cast<std::ptrdiff_t>(i),
                                  req.begin() + static_cast<std::ptrdiff_t>(j));
            double run_slope = slope;
            if (r.size() > 1 && std::abs(r.front()) < 1e-9 &&
                std::abs(r.back()) < 1e-9) {
                const std::size_t last_idx = r.size() - 1;
                for (std::size_t ridx = 0; ridx < r.size(); ++ridx) {
                    if (ridx > 0)
                        run_slope = std::max(run_slope, r[ridx] / ridx);
                    if (ridx < last_idx)
                        run_slope = std::max(run_slope,
                            r[ridx] / static_cast<double>(last_idx - ridx));
                }
            }
            for (std::size_t x = 1; x < r.size(); ++x)
                if (r[x] < r[x - 1] - run_slope) r[x] = r[x - 1] - run_slope;
            for (std::size_t x = r.size(); x-- > 1; )
                if (r[x - 1] < r[x] - run_slope) r[x - 1] = r[x] - run_slope;
            for (std::size_t xi = i; xi < j; ++xi) {
                const double bx = ts[xi] * dx + s * nx;
                const double by = ts[xi] * dy + s * ny;
                double oo = r[xi - i];
                bool ok = is_free_xy(bx + sgn * oo * nx, by + sgn * oo * ny);
                int guard = 0;
                while (!ok && oo <= max_off && guard < 400) {
                    oo += o_step;
                    ok = is_free_xy(bx + sgn * oo * nx, by + sgn * oo * ny);
                    ++guard;
                }
                if (!ok) {
                    if (!cur.empty()) {
                        append_oriented_segment(cur, static_cast<int>(k), s);
                        cur.clear();
                    }
                    continue;
                }
                const double px = bx + sgn * oo * nx;
                const double py = by + sgn * oo * ny;
                if (!cur.empty() &&
                    (std::abs(py - cur.back().row) + std::abs(px - cur.back().col))
                        > 2.2 * std::max(step, 1.0)) {
                    append_oriented_segment(cur, static_cast<int>(k), s);
                    cur.clear();
                }
                cur.push_back(FPoint{py, px});
            }
            i = j;
        }
        if (!cur.empty()) {
            append_oriented_segment(cur, static_cast<int>(k), s);
        }
    }

    if (all_segments.empty()) {
        return {};
    }

    // 强制首末路径点精确等于用户输入的起终点。
    if (!all_segments.front().empty()) {
        all_segments.front().front() = FPoint{static_cast<double>(start_point.row),
                                               static_cast<double>(start_point.col)};
    }
    if (!all_segments.back().empty()) {
        all_segments.back().back() = FPoint{static_cast<double>(end_point.row),
                                             static_cast<double>(end_point.col)};
    }

    std::vector<FPoint> full_path;
    const FPoint first = all_segments.front().front();
    const Point first_cell = to_cell(first);
    if (std::abs(start_point.row - first_cell.row) +
            std::abs(start_point.col - first_cell.col) > 1) {
        const auto mid = route_astar(grid, start_point, first_cell);
        if (mid.has_value()) {  // 只有真连通才接，否则丢弃
            full_path.push_back(FPoint{static_cast<double>(start_point.row),
                                       static_cast<double>(start_point.col)});
            for (const auto& p : *mid) {
                full_path.push_back(FPoint{static_cast<double>(p.row),
                                           static_cast<double>(p.col)});
            }
        }
    }
    full_path.insert(full_path.end(),
                     all_segments.front().begin(), all_segments.front().end());

    auto bridge_line_free = [&](const FPoint& a, const FPoint& b) {
        const double dist = std::hypot(b.col - a.col, b.row - a.row);
        const int count = std::max(1, static_cast<int>(std::ceil(dist / 0.5)));
        for (int q = 1; q <= count; ++q) {
            const double u = static_cast<double>(q) / count;
            if (!is_free_xy(a.col + (b.col - a.col) * u,
                            a.row + (b.row - a.row) * u)) return false;
        }
        return true;
    };

    const double bridge_gap = 1.5 * std::max(step, 1.0);
    std::size_t last_added_idx = 0;
    std::size_t last_segment_start = full_path.size() - all_segments.front().size();

    for (std::size_t i = 1; i < all_segments.size(); ++i) {
        const auto& seg = all_segments[i];
        const FPoint a = full_path.back();
        const FPoint b = seg.front();
        const int prev_line = segment_line_ids[last_added_idx];
        const int curr_line = segment_line_ids[i];
        const double gap = std::abs(a.row - b.row) + std::abs(a.col - b.col);

        if (gap <= bridge_gap) {
            last_segment_start = full_path.size();
            full_path.insert(full_path.end(), seg.begin(), seg.end());
            last_added_idx = i;
            continue;
        }

        bool connected = false;
        if (curr_line == prev_line + 1) {
            // 只允许真实相邻 line_id 做跨线掉头；角点使用原始 base_s。
            const double prev_s = segment_base_s[last_added_idx];
            const double curr_s = segment_base_s[i];
            const bool prev_ascending = (prev_line % 2 == 0)
                ? first_ascending : !first_ascending;
            const bool side_max = prev_ascending;
            auto point_t = [&](const FPoint& p) {
                return p.col * dx + p.row * dy;
            };
            const int max_inset = std::max(2, std::min(12,
                static_cast<int>(std::lround(0.4 * path_spacing))));

            for (int inset_i = 2; inset_i <= max_inset; ++inset_i) {
                const double inset = static_cast<double>(inset_i);
                const double turn_t = side_max ? d_max - inset : d_min + inset;
                const FPoint turn_a{turn_t * dy + prev_s * ny,
                                    turn_t * dx + prev_s * nx};
                const FPoint turn_b{turn_t * dy + curr_s * ny,
                                    turn_t * dx + curr_s * nx};

                std::size_t tail = full_path.size() - 1;
                if (side_max) {
                    while (tail > last_segment_start &&
                           point_t(full_path[tail]) > turn_t) --tail;
                } else {
                    while (tail > last_segment_start &&
                           point_t(full_path[tail]) < turn_t) --tail;
                }

                std::size_t head = 0;
                if (side_max) {
                    while (head + 1 < seg.size() && point_t(seg[head]) > turn_t) ++head;
                } else {
                    while (head + 1 < seg.size() && point_t(seg[head]) < turn_t) ++head;
                }

                if (bridge_line_free(full_path[tail], turn_a) &&
                    bridge_line_free(turn_a, turn_b) &&
                    bridge_line_free(turn_b, seg[head])) {
                    full_path.resize(tail + 1);
                    if (std::hypot(full_path.back().row - turn_a.row,
                                   full_path.back().col - turn_a.col) > 1e-9) {
                        full_path.push_back(turn_a);
                    }
                    full_path.push_back(turn_b);
                    last_segment_start = full_path.size();
                    full_path.insert(full_path.end(),
                                     seg.begin() + static_cast<std::ptrdiff_t>(head),
                                     seg.end());
                    last_added_idx = i;
                    connected = true;
                    break;
                }
            }
        }

        if (connected) continue;

        // 同 line_id 为线内断段；非相邻 line_id 也禁止猜测掉头，统一安全 A*。
        const auto mid = route_astar(grid, to_cell(a), to_cell(b));
        if (!mid.has_value()) continue;
        for (const auto& p_mid : *mid) {
            full_path.push_back(FPoint{static_cast<double>(p_mid.row),
                                       static_cast<double>(p_mid.col)});
        }
        last_segment_start = full_path.size();
        full_path.insert(full_path.end(), seg.begin(), seg.end());
        last_added_idx = i;
    }

    if (!full_path.empty()) {
        const FPoint last = full_path.back();
        if (std::abs(last.row - static_cast<double>(end_point.row)) +
                std::abs(last.col - static_cast<double>(end_point.col)) > 1.0 &&
            grid.is_free(end_point.row, end_point.col) &&
            mask_at(stage, grid, end_point.row, end_point.col)) {
            const auto mid = route_astar(grid, to_cell(last), end_point);
            if (mid.has_value()) {  // 连通才走到终点，否则不追加
                for (const auto& p : *mid) {
                    full_path.push_back(FPoint{static_cast<double>(p.row),
                                               static_cast<double>(p.col)});
                }
                full_path.push_back(FPoint{static_cast<double>(end_point.row),
                                           static_cast<double>(end_point.col)});
            }
        }
    }

    // 安全局部平滑：直线不变，只消除掉头/A* 的锯齿和避障折角；
    // 候选点与相邻短线段全部重新检查，失败即保留原点。
    auto line_free_xy = [&](const FPoint& a, const FPoint& b) {
        const double dist = std::hypot(b.col - a.col, b.row - a.row);
        const int count = std::max(1, static_cast<int>(std::ceil(dist / 0.5)));
        for (int q = 1; q <= count; ++q) {
            const double u = static_cast<double>(q) / count;
            if (!is_free_xy(a.col + (b.col - a.col) * u,
                            a.row + (b.row - a.row) * u)) return false;
        }
        return true;
    };

    const int radius = std::max(4, std::min(24, static_cast<int>(std::lround(
        0.25 * path_spacing / std::max(step, 0.5)))));
    // RK3588 稀疏角点模式：不执行密集全路径平滑，直接安全抽稀。
    for (int pass = 0; pass < 0 && full_path.size() >= 5; ++pass) {
        const std::vector<FPoint> old = full_path;
        std::vector<FPoint> smoothed;
        smoothed.reserve(old.size());
        smoothed.push_back(old.front());
        for (std::size_t idx = 1; idx + 1 < old.size(); ++idx) {
            // 起终点邻域保持原短接入/退出段，避免固定端点与平滑点错位。
            if (idx <= static_cast<std::size_t>(radius) ||
                idx >= old.size() - 1 - static_cast<std::size_t>(radius)) {
                smoothed.push_back(old[idx]);
                continue;
            }
            const std::size_t lo = idx > static_cast<std::size_t>(radius)
                ? idx - static_cast<std::size_t>(radius) : 0;
            const std::size_t hi = std::min(old.size() - 1,
                idx + static_cast<std::size_t>(radius));
            double sw = 0.0, sr = 0.0, sc = 0.0;
            for (std::size_t q = lo; q <= hi; ++q) {
                const double w = radius + 1.0 - std::abs(
                    static_cast<double>(q) - static_cast<double>(idx));
                sw += w; sr += w * old[q].row; sc += w * old[q].col;
            }
            const FPoint cand{sr / sw, sc / sw};
            if (is_free_xy(cand.col, cand.row) &&
                line_free_xy(smoothed.back(), cand) &&
                line_free_xy(cand, old[idx + 1])) {
                smoothed.push_back(cand);
            } else {
                smoothed.push_back(old[idx]);
            }
        }
        smoothed.push_back(old.back());
        full_path.swap(smoothed);
    }

    // 二次安全去毛刺：消除接近轴向角度时 A* 整数格回退形成的
    // 1~3 格短凸点，不拉直正常 U 形掉头。
    const std::size_t endpoint_guard = static_cast<std::size_t>(std::max(
        6, static_cast<int>(std::lround(
            0.25 * path_spacing / std::max(step, 0.5)))));
    for (int pass = 0; pass < 0 && full_path.size() > 2 * endpoint_guard; ++pass) {
        const std::vector<FPoint> old = full_path;
        std::vector<FPoint> cleaned = old;
        for (std::size_t idx = endpoint_guard;
             idx + endpoint_guard < old.size(); ++idx) {
            const FPoint cand{
                0.5 * (old[idx - 1].row + old[idx + 1].row),
                0.5 * (old[idx - 1].col + old[idx + 1].col)};
            const double deviation = std::hypot(cand.row - old[idx].row,
                                                cand.col - old[idx].col);
            if (!(deviation > 0.15 && deviation <= 3.0)) continue;
            if (is_free_xy(cand.col, cand.row) &&
                line_free_xy(old[idx - 1], cand) &&
                line_free_xy(cand, old[idx + 1])) {
                cleaned[idx] = cand;
            }
        }
        full_path.swap(cleaned);
    }

    // 带安全校验的 Douglas-Peucker 抽稀。只有弦线完全无碰撞且位于
    // 边界内时才删除中间点，避免抽稀后切入柱子或越界。
    if (full_path.size() >= 3) {
        const double epsilon = 2.0;  // 5cm 栅格时固定10cm
        std::vector<std::uint8_t> keep(full_path.size(), 0);
        keep.front() = keep.back() = 1;
        std::vector<std::pair<std::size_t, std::size_t>> stack;
        stack.emplace_back(0, full_path.size() - 1);
        while (!stack.empty()) {
            const auto range = stack.back(); stack.pop_back();
            const std::size_t i0 = range.first, i1 = range.second;
            if (i1 <= i0 + 1) continue;
            const FPoint& a = full_path[i0];
            const FPoint& b = full_path[i1];
            const double vx = b.col - a.col, vy = b.row - a.row;
            const double vv = vx * vx + vy * vy;
            double max_d = -1.0;
            std::size_t split = (i0 + i1) / 2;
            for (std::size_t q = i0 + 1; q < i1; ++q) {
                const double px = full_path[q].col - a.col;
                const double py = full_path[q].row - a.row;
                double d;
                if (vv <= 1e-18) {
                    d = std::hypot(px, py);
                } else {
                    const double u = std::max(0.0, std::min(1.0,
                        (px * vx + py * vy) / vv));
                    d = std::hypot(full_path[q].col - (a.col + u * vx),
                                   full_path[q].row - (a.row + u * vy));
                }
                if (d > max_d) { max_d = d; split = q; }
            }
            if (max_d <= epsilon && line_free_xy(a, b)) continue;
            keep[split] = 1;
            stack.emplace_back(i0, split);
            stack.emplace_back(split, i1);
        }
        std::vector<FPoint> thinned;
        thinned.reserve(full_path.size());
        for (std::size_t i = 0; i < full_path.size(); ++i)
            if (keep[i]) thinned.push_back(full_path[i]);
        full_path.swap(thinned);
    }

    return full_path;
}

static std::vector<PathItem> plan_all_stages(
    const Grid& grid,
    const std::vector<StageInput>& stages,
    int spacing_pixels) {
    std::vector<PathItem> complete_path;
    std::optional<Point> last_stage_end;

    for (const auto& stage : stages) {
        Point curr_start = stage.start_point.has_value()
                               ? *stage.start_point
                               : find_farthest_corner(stage.boundary, stage.end_point);
        curr_start = find_nearest_free_point(grid, curr_start);

        if (last_stage_end.has_value()) {
            const int dist = std::abs(last_stage_end->row - curr_start.row) +
                             std::abs(last_stage_end->col - curr_start.col);
            if (dist > 2) {
                const auto conn_pts = astar_search(grid, *last_stage_end, curr_start);
                if (conn_pts.size() > 2) {
                    for (std::size_t i = 1; i + 1 < conn_pts.size(); ++i) {
                        complete_path.push_back(PathItem{
                            static_cast<double>(conn_pts[i].row),
                            static_cast<double>(conn_pts[i].col), "connection"});
                    }
                }
            }
        }

        const std::string path_type = "stage_" + std::to_string(stage.stage_id);
        if (stage.direction_angle.has_value()) {
            const auto region_pts = plan_subregion_oriented(
                grid, stage, *stage.direction_angle, spacing_pixels, 0.5,
                curr_start, stage.end_point);
            if (!region_pts.empty()) {
                for (const auto& p : region_pts) {
                    complete_path.push_back(PathItem{p.row, p.col, path_type});
                }
                const auto& back = region_pts.back();
                last_stage_end = Point{static_cast<int>(std::lround(back.row)),
                                       static_cast<int>(std::lround(back.col))};
            } else {
                last_stage_end = curr_start;
            }
        } else {
            const auto region_pts = plan_subregion_boustrophedon(
                grid, stage, spacing_pixels, curr_start, stage.end_point);
            if (!region_pts.empty()) {
                for (const auto& point : region_pts) {
                    complete_path.push_back(PathItem{
                        static_cast<double>(point.row),
                        static_cast<double>(point.col), path_type});
                }
                last_stage_end = region_pts.back();
            } else {
                last_stage_end = curr_start;
            }
        }
    }

    return complete_path;
}

#if MST27_HAVE_PYBIND
static Grid parse_grid(const py::array_t<int, py::array::c_style | py::array::forcecast>& grid_array) {
    const auto info = grid_array.request();
    if (info.ndim != 2) {
        throw std::runtime_error("grid_map must be a 2D numpy array");
    }

    Grid grid;
    grid.rows = static_cast<int>(info.shape[0]);
    grid.cols = static_cast<int>(info.shape[1]);
    grid.blocked.resize(static_cast<std::size_t>(grid.rows) * static_cast<std::size_t>(grid.cols));

    const auto* ptr = static_cast<const int*>(info.ptr);
    for (std::size_t i = 0; i < grid.blocked.size(); ++i) {
        grid.blocked[i] = ptr[i] != 0 ? 1 : 0;
    }
    return grid;
}

static std::vector<StageInput> parse_stages(const py::list& stage_specs, const Grid& grid) {
    std::vector<StageInput> stages;
    stages.reserve(stage_specs.size());

    for (const auto& item : stage_specs) {
        auto spec = py::cast<py::dict>(item);
        StageInput stage;
        stage.stage_id = spec["stage_id"].cast<int>();
        stage.direction = spec["direction"].cast<std::string>();
        if (spec.contains("direction_angle")) {
            py::handle da = spec["direction_angle"];
            if (!da.is_none()) {
                stage.direction_angle = da.cast<double>();
            }
        }
        stage.end_point = tuple_to_point(spec["end_point"]);

        auto boundary = py::cast<py::list>(spec["boundary"]);
        stage.boundary.reserve(boundary.size());
        for (const auto& point_obj : boundary) {
            stage.boundary.push_back(tuple_to_point(point_obj));
        }

        py::handle start_obj = spec["start_point"];
        if (!start_obj.is_none()) {
            stage.start_point = tuple_to_point(start_obj);
        }

        auto mask_array = py::cast<py::array_t<bool, py::array::c_style | py::array::forcecast>>(
            spec["region_mask"]);
        const auto mask_info = mask_array.request();
        if (mask_info.ndim != 2 ||
            static_cast<int>(mask_info.shape[0]) != grid.rows ||
            static_cast<int>(mask_info.shape[1]) != grid.cols) {
            throw std::runtime_error("region_mask shape must match grid_map shape");
        }

        const auto* mask_ptr = static_cast<const bool*>(mask_info.ptr);
        stage.region_mask.resize(static_cast<std::size_t>(grid.rows) *
                                 static_cast<std::size_t>(grid.cols));
        for (std::size_t i = 0; i < stage.region_mask.size(); ++i) {
            stage.region_mask[i] = mask_ptr[i] ? 1 : 0;
        }

        stages.push_back(std::move(stage));
    }

    return stages;
}

static py::list plan_core(
    const py::array_t<int, py::array::c_style | py::array::forcecast>& grid_array,
    const py::list& stage_specs,
    int spacing_pixels) {
    if (spacing_pixels < 1) {
        throw std::runtime_error("spacing_pixels must be >= 1");
    }

    const Grid grid = parse_grid(grid_array);
    const auto stages = parse_stages(stage_specs, grid);
    const auto path = plan_all_stages(grid, stages, spacing_pixels);

    py::list result;
    for (const auto& point : path) {
        result.append(py::make_tuple(point.row, point.col, point.path_type));
    }
    return result;
}

PYBIND11_MODULE(_mst27_cpp, module) {
    module.doc() = "C++ planning kernel for mst27";
    module.attr("__version__") = "4.4.0";
    module.def("plan_core", &plan_core, py::arg("grid_map"), py::arg("stage_specs"),
               py::arg("spacing_pixels"));
}
#endif  // MST27_HAVE_PYBIND
