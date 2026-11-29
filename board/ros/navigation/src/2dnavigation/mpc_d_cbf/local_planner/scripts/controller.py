#!/usr/bin/env python3

import numpy as np
import rospy
import tf
import math
from geometry_msgs.msg import PoseStamped, Twist
from nav_msgs.msg import Odometry
from std_msgs.msg import Float32, Float32MultiArray


class Controller():
    def __init__(self):
        self.N = 25
        self.rate = rospy.Rate(50)
        
        # 底盘类型选择: 'differential' (差速底盘) 或 'ackermann' (阿克曼底盘)
        self.chassis_type = rospy.get_param('/local_planner/chassis_type', 'differential')
        rospy.loginfo("[Controller] Using %s chassis type", self.chassis_type)
        
        # 底盘参数
        self.wheelbase = rospy.get_param('/local_planner/wheelbase', 0.4)  # 轴距 (m)
        self.max_speed = rospy.get_param('/local_planner/max_speed', 0.6)  # 最大速度 (m/s)
        self.max_turn_speed = rospy.get_param('/local_planner/max_turn_speed', 0.6)  # 最大旋转速度 (rad/s)
       
        self.local_plan_sub = rospy.Subscriber('/local_plan', Float32MultiArray, self.local_planner_cb)
        self.curr_state_sub = rospy.Subscriber('/odom', Odometry, self.get_current_state_cb)
        self.move_goal_sub = rospy.Subscriber('/move_base_simple/goal', PoseStamped, self.move_goal_cb)
        self.vel_pub = rospy.Publisher('/cmd_control', Twist, queue_size=10)
        self.curr_state_pub = rospy.Publisher('/curr_state', Float32MultiArray, queue_size=10)

        # self.__timer_localization = rospy.Timer(rospy.Duration(0.01), self.get_current_state)
        self.listener = tf.TransformListener()

        self.linear_speed = self.angular_speed = 0.0
        self.linear_vel = self.angular_vel = 0.0  # 里程计速度
        self.local_plan = np.zeros([self.N, 2])
        self.curr_yaw = 0.0  # 当前朝向
        self.curr_x = 0.0  # 当前x坐标
        self.curr_y = 0.0  # 当前y坐标
         # 到达目标标志
        self.at_goal = False  # 是否已到达目标位置
        self.target_yaw = 0.0  # 目标朝向
        self.target_x = 0.0  # 目标x坐标
        self.target_y = 0.0  # 目标y坐标

        self.control_loop()

    def quart_to_rpy(self, x, y, z, w):
        r = math.atan2(2*(w*x+y*z), 1-2*(x*x+y*y))
        p = math.asin(2*(w*y-z*x))
        y = math.atan2(2*(w*z+x*y), 1-2*(z*z+y*y))
        return r, p, y

    def get_current_state(self, event):
        try:
            (trans, rot) = self.listener.lookupTransform('map', 'base_link', rospy.Time(0))
            _, _, yaw = self.quart_to_rpy(rot[0], rot[1], rot[2], rot[3])
            curr_state = Float32MultiArray()
            curr_state.data = [trans[0], trans[1], yaw]
            self.curr_state_pub.publish(curr_state)
        except (tf.LookupException, tf.ConnectivityException, tf.ExtrapolationException):
            pass
    # 订阅里程计状态回调
    def get_current_state_cb(self, msg):
        # 保存原始里程计消息
        self.curr_state = msg
        
        # 提取位置信息
        self.curr_x = msg.pose.pose.position.x
        self.curr_y = msg.pose.pose.position.y
        
        # 提取四元数并转换为航向角
        q = msg.pose.pose.orientation
        siny_cosp = 2 * (q.w * q.z + q.x * q.y)
        cosy_cosp = 1 - 2 * (q.y * q.y + q.z * q.z)
        self.curr_yaw = math.atan2(siny_cosp, cosy_cosp)
        
        # 发布标准化的当前状态（与TF获取的格式一致）
        curr_state_msg = Float32MultiArray()
        curr_state_msg.data = [self.curr_x, self.curr_y, self.curr_yaw]
        self.curr_state_pub.publish(curr_state_msg)
    
    def move_goal_cb(self, msg):
        # 保存目标位置
        self.target_pose = msg

        # 提取目标位置信息
        self.target_x = msg.pose.position.x
        self.target_y = msg.pose.position.y
        # 从四元数提取目标朝向（正确方法）
        q = msg.pose.orientation
        siny_cosp = 2 * (q.w * q.z + q.x * q.y)
        cosy_cosp = 1 - 2 * (q.y * q.y + q.z * q.z)
        self.target_yaw = math.atan2(siny_cosp, cosy_cosp)

    def pub_vel(self):
        # if self.linear_speed < -self.max_speed:
        #     self.linear_speed = -self.max_speed
        # elif self.linear_speed > self.max_speed:
        #     self.linear_speed = self.max_speed
        # if self.angular_speed < -self.max_turn_speed:
        #     self.angular_speed = -self.max_turn_speed
        # elif self.angular_speed > self.max_turn_speed:
        #     self.angular_speed = self.max_turn_speed

        
        control_cmd = Twist()
        control_cmd.linear.x = self.linear_speed
        control_cmd.angular.z = self.angular_speed
        # rospy.loginfo("Linear Speed: %.1f, Angular Speed: %.1f" % (self.linear_speed, self.angular_speed))
        self.vel_pub.publish(control_cmd)


    def control_loop(self):
        while not rospy.is_shutdown():
            self.linear_speed = self.local_plan[0, 0]
            
            if self.chassis_type == 'ackermann':
                delta = self.local_plan[0, 1]
                if self.linear_speed != 0:
                    self.angular_speed = self.linear_speed * math.tan(delta) / self.wheelbase
                else:
                    self.angular_speed = 0.0
            else:
                self.angular_speed = self.local_plan[0, 1]
            
            # 判断是否到达目标位置
            if abs(self.target_x - self.curr_x) < 0.1 and abs(self.target_y - self.curr_y) < 0.3:
                self.at_goal = True
                self.linear_speed = 0.0
                self.angular_speed = 0.0
                print("Arrived at goal")
            else:
                self.at_goal = False
            
            self.pub_vel()
            self.rate.sleep()

    def local_planner_cb(self, msg):
        for i in range(self.N):
            self.local_plan[i, 0] = msg.data[0+2*i]
            self.local_plan[i, 1] = msg.data[1+2*i]


if __name__ == '__main__':
    rospy.init_node('control')
    controller = Controller()
