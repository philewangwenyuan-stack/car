#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
电梯控制集成示例

演示如何在机器人导航系统中集成电梯控制
"""

import rospy
import actionlib
from elevator_control.srv import ElevatorControl, ElevatorControlRequest
from move_base_msgs.msg import MoveBaseAction, MoveBaseGoal
from geometry_msgs.msg import PoseStamped
import time


class ElevatorNavigationIntegration:
    """电梯与导航集成控制器"""
    
    def __init__(self):
        """初始化"""
        rospy.init_node('elevator_navigation_integration')
        
        # 等待电梯服务
        rospy.loginfo("等待电梯服务...")
        rospy.wait_for_service('elevator/mode_switch', timeout=10.0)
        rospy.wait_for_service('elevator/floor_call', timeout=10.0)
        
        self.mode_switch = rospy.ServiceProxy('elevator/mode_switch', ElevatorControl)
        self.floor_call = rospy.ServiceProxy('elevator/floor_call', ElevatorControl)
        
        # move_base 客户端
        self.move_base_client = actionlib.SimpleActionClient('move_base', MoveBaseAction)
        rospy.loginfo("等待 move_base 服务器...")
        self.move_base_client.wait_for_server(timeout=rospy.Duration(10.0))
        
        # 配置参数
        self.robot_mode = 1  # 1=机器人模式，2=退出机器人模式
        self.current_floor = 1
        self.target_floor = 5
        
        # 各楼层的导航目标点（需要根据实际环境配置）
        self.floor_goals = {
            1: (0.0, 0.0, 0.0),    # (x, y, yaw)
            2: (0.0, 5.0, 0.0),
            3: (0.0, 10.0, 0.0),
            4: (0.0, 15.0, 0.0),
            5: (0.0, 20.0, 0.0),
        }
        
        rospy.loginfo("电梯导航集成系统初始化完成")
    
    def switch_to_robot_mode(self):
        """切换到机器人模式"""
        rospy.loginfo("切换到机器人模式...")
        try:
            req = ElevatorControlRequest()
            req.command = 1
            resp = self.mode_switch(req)
            
            if resp.success:
                rospy.loginfo("✓ 成功切换到机器人模式")
                return True
            else:
                rospy.logerr(f"✗ 切换失败：{resp.message}")
                return False
        except rospy.ServiceException as e:
            rospy.logerr(f"✗ 服务调用失败：{str(e)}")
            return False
    
    def exit_robot_mode(self):
        """退出机器人模式"""
        rospy.loginfo("退出机器人模式...")
        try:
            req = ElevatorControlRequest()
            req.command = 2
            resp = self.mode_switch(req)
            
            if resp.success:
                rospy.loginfo("✓ 成功退出机器人模式")
                return True
            else:
                rospy.logerr(f"✗ 退出失败：{resp.message}")
                return False
        except rospy.ServiceException as e:
            rospy.logerr(f"✗ 服务调用失败：{str(e)}")
            return False
    
    def call_elevator(self, floor):
        """呼叫电梯到指定楼层"""
        rospy.loginfo(f"呼叫电梯到 {floor} 楼...")
        try:
            req = ElevatorControlRequest()
            req.command = floor
            resp = self.floor_call(req)
            
            if resp.success:
                rospy.loginfo(f"✓ 电梯已呼叫到 {floor} 楼")
                return True
            else:
                rospy.logerr(f"✗ 呼叫失败：{resp.message}")
                return False
        except rospy.ServiceException as e:
            rospy.logerr(f"✗ 服务调用失败：{str(e)}")
            return False
    
    def navigate_to_goal(self, x, y, yaw):
        """导航到目标点"""
        rospy.loginfo(f"导航到目标点：({x}, {y}, {yaw})")
        
        # 创建目标
        goal = MoveBaseGoal()
        goal.target_pose.header.frame_id = "map"
        goal.target_pose.header.stamp = rospy.Time.now()
        goal.target_pose.pose.position.x = x
        goal.target_pose.pose.position.y = y
        goal.target_pose.pose.position.z = 0.0
        
        # 设置朝向（四元数）
        import tf.transformations as tft
        quaternion = tft.quaternion_from_euler(0, 0, yaw)
        goal.target_pose.pose.orientation.x = quaternion[0]
        goal.target_pose.pose.orientation.y = quaternion[1]
        goal.target_pose.pose.orientation.z = quaternion[2]
        goal.target_pose.pose.orientation.w = quaternion[3]
        
        # 发送目标
        self.move_base_client.send_goal(goal)
        
        # 等待结果
        finished_within_time = self.move_base_client.wait_for_result(rospy.Duration(60.0))
        
        if finished_within_time:
            state = self.move_base_client.get_state()
            if state == actionlib.GoalStatus.SUCCEEDED:
                rospy.loginfo("✓ 导航成功")
                return True
            else:
                rospy.logerr(f"✗ 导航失败，状态码：{state}")
                return False
        else:
            rospy.logerr("✗ 导航超时")
            return False
    
    def go_to_floor(self, floor):
        """前往指定楼层的完整流程"""
        rospy.loginfo(f"===== 前往 {floor} 楼 =====")
        
        # 1. 切换到机器人模式
        if not self.switch_to_robot_mode():
            rospy.logerr("无法切换到机器人模式，任务中止")
            return False
        
        rospy.sleep(2.0)  # 等待电梯模式切换完成
        
        # 2. 呼叫电梯
        if not self.call_elevator(floor):
            rospy.logerr("电梯呼叫失败，任务中止")
            self.exit_robot_mode()
            return False
        
        rospy.sleep(3.0)  # 等待电梯到达
        
        # 3. 导航到目标点
        if floor in self.floor_goals:
            x, y, yaw = self.floor_goals[floor]
            if not self.navigate_to_goal(x, y, yaw):
                rospy.logerr("导航失败")
                self.exit_robot_mode()
                return False
        else:
            rospy.logerr(f"未配置 {floor} 楼的目标点")
            self.exit_robot_mode()
            return False
        
        # 4. 退出机器人模式
        rospy.sleep(2.0)
        if not self.exit_robot_mode():
            rospy.logwarn("退出机器人模式失败，但导航已完成")
        
        rospy.loginfo(f"===== 成功到达 {floor} 楼 =====")
        return True
    
    def run_demo(self):
        """运行演示"""
        rospy.loginfo("开始电梯导航演示...")
        
        # 演示：从 1 楼到 5 楼
        if self.go_to_floor(5):
            rospy.loginfo("演示成功完成")
        else:
            rospy.logerr("演示失败")
        
        rospy.loginfo("演示结束")


def main():
    """主函数"""
    try:
        integration = ElevatorNavigationIntegration()
        integration.run_demo()
    except rospy.ROSInterruptException:
        pass
    except Exception as e:
        rospy.logerr(f"程序运行异常：{str(e)}")


if __name__ == '__main__':
    main()
