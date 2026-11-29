#!/bin/bash
# ==============================================================================
# build_2dnavigation.sh
# 按编译依赖顺序编译 2dnavigation 下所有 ROS 功能包
#
# 功能：
#   1. 自动扫描 2dnavigation 下所有 package
#   2. 解析 package.xml 提取依赖关系
#   3. 拓扑排序生成编译顺序
#   4. 使用 catkin_make 完整编译整个工作空间
#   5. 按依赖顺序逐个检查并报告每个包的状态
#
# 说明：
#   使用 catkin_make (而非 catkin_make --pkg) 是因为：
#   - catkin_make --pkg 在 build 目录不存在时会失败
#   - catkin_make 内部已自动按依赖顺序处理
#   - 完整 catkin_make 是 ROS 编译的标准做法
#
# 用法：
#   ./build_2dnavigation.sh                  # 编译整个工作空间
#   ./build_2dnavigation.sh --clean          # 清理后重新编译
#   ./build_2dnavigation.sh --dry-run        # 只打印编译顺序，不实际编译
#   ./build_2dnavigation.sh -j N             # 指定并行度
# ==============================================================================

set -e

# ===== 配置 =====
WORKSPACE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
NAV_DIR="$WORKSPACE_DIR/src/2dnavigation"
ROS_DISTRO="${ROS_DISTRO:-noetic}"
JOBS=2
CLEAN=false
DRY_RUN=false
SPECIFIC_PKGS=()

# ===== 颜色 =====
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
CYAN='\033[0;36m'
NC='\033[0m'

# ===== 参数解析 =====
while [[ $# -gt 0 ]]; do
    case $1 in
        --clean)
            CLEAN=true
            shift
            ;;
        --dry-run)
            DRY_RUN=true
            shift
            ;;
        -j)
            JOBS="$2"
            shift 2
            ;;
        -h|--help)
            echo "用法: $0 [选项] [pkg1 pkg2 ...]"
            echo ""
            echo "选项:"
            echo "  --clean          清理 build/devel 后重新编译"
            echo "  --dry-run        只打印编译顺序，不实际编译"
            echo "  -j N             指定并行编译数 (默认 2)"
            echo "  -h, --help       显示此帮助"
            echo ""
            echo "示例:"
            echo "  $0                            # 编译所有包"
            echo "  $0 move_base                  # 编译 move_base 及其依赖"
            echo "  $0 --clean -j4                # 清理后用 4 核编译"
            echo "  $0 --dry-run                  # 查看编译顺序"
            exit 0
            ;;
        *)
            SPECIFIC_PKGS+=("$1")
            shift
            ;;
    esac
done

# ===== 前置检查 =====
if [ ! -d "$WORKSPACE_DIR" ]; then
    echo -e "${RED}错误: 工作空间不存在: $WORKSPACE_DIR${NC}"
    exit 1
fi

if [ ! -d "$NAV_DIR" ]; then
    echo -e "${RED}错误: 2dnavigation 目录不存在: $NAV_DIR${NC}"
    exit 1
fi

# source ROS
source /opt/ros/$ROS_DISTRO/setup.bash

# 切换到工作空间
cd "$WORKSPACE_DIR"

echo -e "${BLUE}============================================================${NC}"
echo -e "${BLUE} 2dnavigation 自动依赖编译脚本${NC}"
echo -e "${BLUE}============================================================${NC}"
echo -e "${YELLOW}工作空间:${NC}  $WORKSPACE_DIR"
echo -e "${YELLOW}包目录:${NC}    $NAV_DIR"
echo -e "${YELLOW}ROS 版本:${NC}  $ROS_DISTRO"
echo -e "${YELLOW}并行数:${NC}    $JOBS"
echo ""

# ===== 扫描所有包 =====
echo -e "${CYAN}[1/3] 扫描 2dnavigation 下的功能包...${NC}"

ALL_PKGS=()
for pkg_dir in "$NAV_DIR"/*/; do
    if [ -f "$pkg_dir/package.xml" ]; then
        pkg_name=$(basename "$pkg_dir")
        # 跳过 metapackage
        if grep -q '<metapackage' "$pkg_dir/package.xml" 2>/dev/null; then
            echo -e "  ${YELLOW}跳过 metapackage:${NC} $pkg_name"
            continue
        fi
        ALL_PKGS+=("$pkg_name")
    fi
done

if [ ${#ALL_PKGS[@]} -eq 0 ]; then
    echo -e "${RED}错误: 未找到任何功能包${NC}"
    exit 1
fi

echo -e "  ${GREEN}找到 ${#ALL_PKGS[@]} 个功能包:${NC}"
printf '    - %s\n' "${ALL_PKGS[@]}"
echo ""

# ===== 解析依赖关系 =====
echo -e "${CYAN}[2/3] 解析依赖关系 (package.xml)...${NC}"

declare -A PKG_DEPS

# 解析 package.xml 中的依赖
parse_dependencies() {
    local pkg_name="$1"
    local pkg_xml="$NAV_DIR/$pkg_name/package.xml"
    local deps=()

    if [ ! -f "$pkg_xml" ]; then
        return
    fi

    # 提取所有 <depend>、<build_depend>、<run_depend>、<exec_depend> 标签
    # 处理格式 1 和格式 2
    local raw_deps
    raw_deps=$(awk '
        /<depend>/        { gsub(/.*<depend>|<\/depend>.*/, ""); print; }
        /<build_depend>/  { gsub(/.*<build_depend>|<\/build_depend>.*/, ""); print; }
        /<run_depend>/    { gsub(/.*<run_depend>|<\/run_depend>.*/, ""); print; }
        /<exec_depend>/   { gsub(/.*<exec_depend>|<\/exec_depend>.*/, ""); print; }
    ' "$pkg_xml" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//' | grep -v '^$')

    # 只保留 2dnavigation 内的依赖
    for d in $raw_deps; do
        if [ -d "$NAV_DIR/$d" ] && [ "$d" != "$pkg_name" ]; then
            # 跳过 metapackage
            if [ -f "$NAV_DIR/$d/package.xml" ] && \
               ! grep -q '<metapackage' "$NAV_DIR/$d/package.xml" 2>/dev/null; then
                deps+=("$d")
            fi
        fi
    done

    PKG_DEPS[$pkg_name]="${deps[*]}"
}

for pkg in "${ALL_PKGS[@]}"; do
    parse_dependencies "$pkg"
done

# 打印依赖图
echo -e "  ${GREEN}依赖关系:${NC}"
for pkg in "${ALL_PKGS[@]}"; do
    if [ -n "${PKG_DEPS[$pkg]}" ]; then
        echo -e "    $pkg -> ${PKG_DEPS[$pkg]}"
    else
        echo -e "    $pkg -> (无内部依赖)"
    fi
done
echo ""

# ===== 拓扑排序 (Kahn 算法) =====
echo -e "${CYAN}[3/3] 拓扑排序生成编译顺序...${NC}"

# 计算每个包的入度
declare -A IN_DEGREE
declare -A ADJ  # ADJ[A] = "B C" 表示 A 依赖 B

# 初始化入度
for pkg in "${ALL_PKGS[@]}"; do
    IN_DEGREE[$pkg]=0
    ADJ[$pkg]=""
done

# 反向建图：边方向 B -> A 表示 A 依赖 B（A 必须在 B 之后）
# 即 B 编译完成后才能编译 A
for pkg in "${ALL_PKGS[@]}"; do
    deps="${PKG_DEPS[$pkg]}"
    for d in $deps; do
        if [ -n "${IN_DEGREE[$d]+isset}" ]; then
            # d 是 pkg 的依赖（pkg 依赖 d，必须先编译 d）
            # 边方向: d -> pkg
            ADJ[$d]="${ADJ[$d]} $pkg"
            IN_DEGREE[$pkg]=$(( ${IN_DEGREE[$pkg]} + 1 ))
        fi
    done
done

# 找到所有入度为 0 的节点
queue=()
for pkg in "${ALL_PKGS[@]}"; do
    if [ "${IN_DEGREE[$pkg]}" = "0" ]; then
        queue+=("$pkg")
    fi
done

# BFS 拓扑排序
sorted=()
while [ ${#queue[@]} -gt 0 ]; do
    # 取出第一个
    node="${queue[0]}"
    queue=("${queue[@]:1}")
    sorted+=("$node")

    # 处理该节点的所有邻居
    for neighbor in ${ADJ[$node]}; do
        IN_DEGREE[$neighbor]=$(( ${IN_DEGREE[$neighbor]} - 1 ))
        if [ "${IN_DEGREE[$neighbor]}" = "0" ]; then
            queue+=("$neighbor")
        fi
    done
done

# 检测环
if [ ${#sorted[@]} -ne ${#ALL_PKGS[@]} ]; then
    echo -e "${RED}错误: 检测到循环依赖！${NC}"
    echo -e "  编译顺序缺失: $(( ${#ALL_PKGS[@]} - ${#sorted[@]} )) 个包"
    for pkg in "${ALL_PKGS[@]}"; do
        found=false
        for s in "${sorted[@]}"; do
            if [ "$s" = "$pkg" ]; then
                found=true
                break
            fi
        done
        if [ "$found" = "false" ]; then
            echo -e "  ${RED}未排序: $pkg${NC}"
        fi
    done
    exit 1
fi

# ===== 过滤目标包 =====
if [ ${#SPECIFIC_PKGS[@]} -gt 0 ]; then
    echo -e "${YELLOW}指定编译包:${NC} ${SPECIFIC_PKGS[*]}"
    echo ""

    # 找到所有需要编译的包（包括传递依赖）
    to_build_set=""
    declare -A visited

    add_closure() {
        local p="$1"
        if [ -n "${visited[$p]+isset}" ]; then return; fi
        visited[$p]=1
        to_build_set="$to_build_set $p"
        for d in ${PKG_DEPS[$p]}; do
            add_closure "$d"
        done
    }

    for sp in "${SPECIFIC_PKGS[@]}"; do
        # 验证包存在
        if [ -z "${PKG_DEPS[$sp]+isset}" ]; then
            echo -e "${RED}错误: 包 '$sp' 不在 2dnavigation 下${NC}"
            exit 1
        fi
        add_closure "$sp"
    done

    # 按拓扑顺序过滤
    filtered=()
    for p in "${sorted[@]}"; do
        for tb in $to_build_set; do
            if [ "$p" = "$tb" ]; then
                filtered+=("$p")
                break
            fi
        done
    done
    sorted=("${filtered[@]}")
fi

# ===== 打印编译顺序 =====
echo -e "${GREEN}编译顺序 (共 ${#sorted[@]} 个包):${NC}"
for i in "${!sorted[@]}"; do
    idx=$((i + 1))
    pkg="${sorted[$i]}"
    deps="${PKG_DEPS[$pkg]}"
    if [ -n "$deps" ]; then
        printf "  ${CYAN}%2d.${NC} %-30s ${YELLOW}<- %s${NC}\n" "$idx" "$pkg" "$deps"
    else
        printf "  ${CYAN}%2d.${NC} %-30s ${GREEN}(无依赖, 首批)${NC}\n" "$idx" "$pkg"
    fi
done
echo ""

# ===== dry-run 模式 =====
if [ "$DRY_RUN" = "true" ]; then
    echo -e "${YELLOW}[dry-run 模式] 不实际编译${NC}"
    exit 0
fi

# ===== 清理（可选） =====
if [ "$CLEAN" = "true" ]; then
    echo -e "${YELLOW}清理 build/ 和 devel/ ...${NC}"
    rm -rf build devel
    echo -e "${GREEN}清理完成${NC}"
    echo ""
fi

# ===== 完整 catkin_make 编译 =====
# 说明：使用 catkin_make (而非 catkin_make --pkg) 编译整个工作空间
#       catkin_make 内部已自动按依赖顺序处理
#       我们在编译后按依赖顺序检查每个包的状态
echo -e "${BLUE}============================================================${NC}"
echo -e "${BLUE} catkin_make 编译中...${NC}"
echo -e "${BLUE}============================================================${NC}"
echo ""

start_time=$(date +%s)
overall_success=true

# 执行一次完整 catkin_make
catkin_make -j$JOBS 2>&1 | tee /tmp/catkin_build_all.log
build_exit_code=${PIPESTATUS[0]}

if [ $build_exit_code -eq 0 ]; then
    echo -e "${GREEN}catkin_make 整体编译完成${NC}"
else
    echo -e "${RED}catkin_make 编译出现错误 (exit code: $build_exit_code)${NC}"
    overall_success=false
fi

echo ""
echo -e "${BLUE}============================================================${NC}"
echo -e "${BLUE} 按依赖顺序检查每个包的状态${NC}"
echo -e "${BLUE}============================================================${NC}"
echo ""

success_count=0
fail_count=0
failed_pkgs=()

# 按依赖顺序逐个检查
for i in "${!sorted[@]}"; do
    idx=$((i + 1))
    pkg="${sorted[$i]}"
    total=${#sorted[@]}

    # 检查包是否编译成功
    # 成功的标志：devel/lib/<pkg> 存在 或 devel/share/<pkg>/cmake/<pkg>-config.cmake 存在
    pkg_lib_dir="$WORKSPACE_DIR/devel/lib/$pkg"
    pkg_share_dir="$WORKSPACE_DIR/devel/share/$pkg"

    pkg_status="✓ 成功"
    pkg_color=$GREEN

    if [ ! -d "$pkg_lib_dir" ] && [ ! -d "$pkg_share_dir" ]; then
        pkg_status="✗ 失败"
        pkg_color=$RED
        fail_count=$((fail_count + 1))
        failed_pkgs+=("$pkg")
    else
        success_count=$((success_count + 1))
    fi

    deps="${PKG_DEPS[$pkg]}"
    if [ -n "$deps" ]; then
        printf "  ${CYAN}%2d/${total}${NC} ${pkg_color}%s${NC} %-30s ${YELLOW}<- %s${NC}\n" \
            "$idx" "$pkg_status" "$pkg" "$deps" 2>/dev/null || \
        printf "  %2d/%d %s %-30s <- %s\n" "$idx" "$total" "$pkg_status" "$pkg" "$deps"
    else
        printf "  ${CYAN}%2d/${total}${NC} ${pkg_color}%s${NC} %-30s ${GREEN}(无依赖)${NC}\n" \
            "$idx" "$pkg_status" "$pkg" 2>/dev/null || \
        printf "  %2d/%d %s %-30s (无依赖)\n" "$idx" "$total" "$pkg_status" "$pkg"
    fi
done

# ===== 总结 =====
end_time=$(date +%s)
total_duration=$((end_time - start_time))
total_min=$((total_duration / 60))
total_sec=$((total_duration % 60))

echo ""
echo -e "${BLUE}============================================================${NC}"
echo -e "${BLUE} 编译完成${NC}"
echo -e "${BLUE}============================================================${NC}"
echo -e "  ${GREEN}成功:${NC} $success_count"
echo -e "  ${RED}失败:${NC} $fail_count"
echo -e "  ${YELLOW}总耗时:${NC} ${total_min}m ${total_sec}s"

if [ $fail_count -gt 0 ]; then
    echo -e "  ${RED}失败的包:${NC}"
    for fp in "${failed_pkgs[@]}"; do
        echo -e "    - $fp"
    done
    exit 1
fi

echo ""
echo -e "${GREEN}所有包编译成功！${NC}"
exit 0
