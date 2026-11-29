# 环境安装记录（2026-11-12）

主机：Ubuntu20.04 x86_64 WSL2。

更新：用户已完成ROS/Gazebo安装，当前工程已编译并开始本机仿真验证。以下“未安装/缺权限”内容是前一阶段的历史记录；当前请看 BUILD_AND_TEST.md 和 OPERATION_ORDER.md。

## Miniconda：安装并验证通过

路径 `/home/zhang/miniconda3`；conda26.9.4，base Python3.12.16。
固定安装器 Miniconda3-py312_26.9.4-1-Linux-x86_64.sh 已下载并按官方索引 SHA256 校验通过：
`166b7a31c8526e558857a905735734836e5b7163fae86d0c377e0997171bd467`。
来源：https://repo.anaconda.com/miniconda/

已执行 conda init bash，并在安装目录配置 auto_activate=false。原bashrc备份在 backups/bashrc-before-miniconda-20261112。
新终端可直接使用 conda；当前终端可以 `source /home/zhang/miniconda3/etc/profile.d/conda.sh`。
保持ROS使用系统Python3.8，不在conda base中构建ROS工程。
日志：logs/install/miniconda-install.log、conda-init.log、conda-validation.log。

## ROS Noetic / Gazebo11：等待系统权限，未安装

sudo -n true 实测返回 `sudo: a password is required`。工具批准沙箱外执行不会赋予Linux root权限。
安装脚本已经准备并通过Bash语法检查，包含ROS官方软件源密钥、Noetic desktop-full、Gazebo ROS接口及当前工程所需主要编译依赖。
在本机WSL终端执行一次（sudo会在本机提示输入密码）：

```bash
cd /path/to/board
sudo bash scripts/install_ros_gazebo.sh 2>&1 | tee logs/install/ros-gazebo-install.log
```

安装成功后，在普通用户终端执行：

```bash
source /opt/ros/noetic/setup.bash
rosdep update
rosversion -d
gazebo --version
./scripts/build.sh
```

没有运行成功ROS/Gazebo安装或仿真；本记录不代表依赖和工程构建通过。

官方接口安装说明：https://get.gazebosim.org/tutorials?cat=connect_ros&tut=ros_installing
