#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
电梯控制客户端 - 带图形界面

提供可视化界面控制电梯
"""

import rospy
import threading
import tkinter as tk
from tkinter import ttk, messagebox
from elevator_control.srv import ElevatorControl
from elevator_control.msg import ElevatorStatus
from std_msgs.msg import Int32, String
from geometry_msgs.msg import PoseStamped


class ElevatorGUI:
    """电梯控制图形界面"""
    
    def __init__(self, root):
        """初始化界面"""
        self.root = root
        self.root.title("电梯控制客户端")
        self.root.geometry("520x940")
        self.root.resizable(False, False)
        
        # 当前状态
        self.current_mode = 0
        self.current_device_name = ""
        self.current_message = ""
        self.ros_ready = False

        # 可滚动主区域：窗口高度不够时通过右侧滚动条查看全部内容
        self.canvas = tk.Canvas(root, highlightthickness=0)
        self.scrollbar = ttk.Scrollbar(root, orient=tk.VERTICAL, command=self.canvas.yview)
        self.main_frame = ttk.Frame(self.canvas, padding="10")

        self.frame_window = self.canvas.create_window(
            (0, 0), window=self.main_frame, anchor=tk.NW)
        self.canvas.configure(yscrollcommand=self.scrollbar.set)

        # 内容尺寸变化 -> 更新滚动范围；画布宽度变化 -> 内层框架跟随铺满
        self.main_frame.bind("<Configure>", self._on_content_configure)
        self.canvas.bind("<Configure>", self._on_canvas_configure)

        # 鼠标滚轮（Windows/macOS 用 MouseWheel，Linux 用 Button-4/5）
        self.canvas.bind_all("<MouseWheel>", self._on_mousewheel)
        self.canvas.bind_all("<Button-4>", self._on_wheel_up)
        self.canvas.bind_all("<Button-5>", self._on_wheel_down)

        self.canvas.pack(side=tk.LEFT, fill=tk.BOTH, expand=True)
        self.scrollbar.pack(side=tk.RIGHT, fill=tk.Y)
        
        # 创建界面元素
        self.create_widgets()

        # 窗口右上角 X 按钮同样走确认关闭流程
        self.root.protocol("WM_DELETE_WINDOW", self.close_client)

        # 初始化 ROS
        self.init_ros()

    def _on_content_configure(self, event):
        """内层内容尺寸变化时更新 Canvas 滚动范围"""
        self.canvas.configure(scrollregion=self.canvas.bbox("all"))

    def _on_canvas_configure(self, event):
        """画布宽度变化时让内层框架跟随铺满，保证布局不因滚动条变窄"""
        self.canvas.itemconfigure(self.frame_window, width=event.width)

    def _on_mousewheel(self, event):
        """Windows/macOS 滚轮"""
        self.canvas.yview_scroll(-1 if event.delta > 0 else 1, "units")

    def _on_wheel_up(self, event):
        """Linux 滚轮向上"""
        self.canvas.yview_scroll(-1, "units")

    def _on_wheel_down(self, event):
        """Linux 滚轮向下"""
        self.canvas.yview_scroll(1, "units")

    def create_widgets(self):
        """创建界面组件"""
        # ========== 标题区域 ==========
        title_label = ttk.Label(
            self.main_frame, 
            text="电梯控制中心",
            font=('Arial', 16, 'bold'),
            foreground='#2c3e50'
        )
        title_label.pack(pady=(0, 20))
        
        # ========== 状态显示区域 ==========
        status_frame = ttk.LabelFrame(self.main_frame, text="当前状态", padding="10")
        status_frame.pack(fill=tk.X, pady=5)
        
        # 设备名称
        ttk.Label(status_frame, text="设备编号:").grid(row=0, column=0, sticky=tk.W, pady=5)
        self.device_label = ttk.Label(status_frame, text="未连接", foreground='#7f8c8d')
        self.device_label.grid(row=0, column=1, sticky=tk.W, pady=5)
        
        # 运行模式
        ttk.Label(status_frame, text="运行模式:").grid(row=1, column=0, sticky=tk.W, pady=5)
        self.mode_label = ttk.Label(status_frame, text="未知", foreground='#7f8c8d')
        self.mode_label.grid(row=1, column=1, sticky=tk.W, pady=5)
        
        # 状态消息
        ttk.Label(status_frame, text="状态消息:").grid(row=2, column=0, sticky=tk.W, pady=5)
        self.message_label = ttk.Label(status_frame, text="等待连接...", foreground='#7f8c8d')
        self.message_label.grid(row=2, column=1, sticky=tk.W, pady=5)
        
        # 机器人模式指示灯
        ttk.Label(status_frame, text="机器人模式:").grid(row=3, column=0, sticky=tk.W, pady=5)
        self.robot_mode_indicator = ttk.Label(status_frame, text="○", font=('Arial', 14))
        self.robot_mode_indicator.grid(row=3, column=1, sticky=tk.W, pady=5)
        self.update_robot_mode_indicator(False)
        
        # ========== 模式切换区域 ==========
        mode_frame = ttk.LabelFrame(self.main_frame, text="模式切换", padding="10")
        mode_frame.pack(fill=tk.X, pady=10)
        
        self.switch_to_robot_btn = ttk.Button(
            mode_frame,
            text="切换到机器人模式",
            command=self.switch_to_robot_mode,
            width=25
        )
        self.switch_to_robot_btn.pack(side=tk.LEFT, padx=5)

        # 自动模式即退出机器人模式（mode_switch command=2）
        self.auto_mode_btn = ttk.Button(
            mode_frame,
            text="切换到自动模式",
            command=self.switch_to_auto_mode,
            width=25
        )
        self.auto_mode_btn.pack(side=tk.RIGHT, padx=5)
        
        # ========== 楼层呼叫区域 ==========
        floor_frame = ttk.LabelFrame(self.main_frame, text="楼层呼叫", padding="10")
        floor_frame.pack(fill=tk.X, pady=10)
        
        floor_label_frame = ttk.Frame(floor_frame)
        floor_label_frame.pack(pady=5)
        
        ttk.Label(floor_label_frame, text="目标楼层:").pack(side=tk.LEFT, padx=5)
        
        self.floor_var = tk.StringVar()
        self.floor_entry = ttk.Entry(
            floor_label_frame,
            textvariable=self.floor_var,
            width=10,
            font=('Arial', 12)
        )
        self.floor_entry.pack(side=tk.LEFT, padx=5)
        self.floor_entry.insert(0, "1")
        
        self.call_floor_btn = ttk.Button(
            floor_label_frame,
            text="呼叫电梯",
            command=self.call_floor
        )
        self.call_floor_btn.pack(side=tk.LEFT, padx=5)
        
        # 快速楼层按钮
        quick_floor_frame = ttk.Frame(floor_frame)
        quick_floor_frame.pack(pady=5)
        
        for floor in [1, 2, 3, 4, 5, 6]:
            btn = ttk.Button(
                quick_floor_frame,
                text=f"{floor}F",
                command=lambda f=floor: self.quick_call_floor(f),
                width=6
            )
            btn.pack(side=tk.LEFT, padx=3)
        
        # ========== 上报频率区域 ==========
        interval_frame = ttk.LabelFrame(self.main_frame, text="上报频率设置", padding="10")
        interval_frame.pack(fill=tk.X, pady=10)
        
        interval_label_frame = ttk.Frame(interval_frame)
        interval_label_frame.pack(pady=5)
        
        ttk.Label(interval_label_frame, text="上报间隔:").pack(side=tk.LEFT, padx=5)
        
        self.interval_var = tk.StringVar()
        self.interval_entry = ttk.Entry(
            interval_label_frame,
            textvariable=self.interval_var,
            width=10,
            font=('Arial', 12)
        )
        self.interval_entry.pack(side=tk.LEFT, padx=5)
        self.interval_entry.insert(0, "5")
        
        ttk.Label(interval_label_frame, text="秒 (最小3秒)").pack(side=tk.LEFT, padx=5)
        
        self.set_interval_btn = ttk.Button(
            interval_label_frame,
            text="设置",
            command=self.set_interval
        )
        self.set_interval_btn.pack(side=tk.LEFT, padx=5)

        # ========== 远程控制区域（开门/关门） ==========
        remote_frame = ttk.LabelFrame(self.main_frame, text="远程控制（开门/关门）", padding="10")
        remote_frame.pack(fill=tk.X, pady=10)

        remote_btn_frame = ttk.Frame(remote_frame)
        remote_btn_frame.pack(pady=5)

        self.open_door_btn = ttk.Button(
            remote_btn_frame,
            text="开门",
            command=self.open_door,
            width=15
        )
        self.open_door_btn.pack(side=tk.LEFT, padx=10)

        self.close_door_btn = ttk.Button(
            remote_btn_frame,
            text="关门",
            command=self.close_door,
            width=15
        )
        self.close_door_btn.pack(side=tk.LEFT, padx=10)

        # ========== 梯笼状态切换区域 ==========
        state_frame = ttk.LabelFrame(self.main_frame, text="梯笼状态切换", padding="10")
        state_frame.pack(fill=tk.X, pady=10)

        state_label_frame = ttk.Frame(state_frame)
        state_label_frame.pack(pady=5)

        ttk.Label(state_label_frame, text="状态码:").pack(side=tk.LEFT, padx=5)
        self.state_var = tk.StringVar()
        self.state_entry = ttk.Entry(
            state_label_frame,
            textvariable=self.state_var,
            width=10,
            font=('Arial', 12)
        )
        self.state_entry.pack(side=tk.LEFT, padx=5)
        self.state_entry.insert(0, "1")

        self.state_switch_btn = ttk.Button(
            state_label_frame,
            text="切换状态",
            command=self.switch_state
        )
        self.state_switch_btn.pack(side=tk.LEFT, padx=5)

        # ========== 占用/释放电梯区域 ==========
        release_frame = ttk.LabelFrame(self.main_frame, text="占用/释放电梯", padding="10")
        release_frame.pack(fill=tk.X, pady=10)

        self.acquire_btn = ttk.Button(
            release_frame,
            text="占用电梯（创建任务）",
            command=self.acquire_elevator,
            width=25
        )
        self.acquire_btn.pack(side=tk.LEFT, padx=5, pady=5)

        self.release_btn = ttk.Button(
            release_frame,
            text="释放电梯（完成任务）",
            command=self.release_elevator,
            width=25
        )
        self.release_btn.pack(side=tk.RIGHT, padx=5, pady=5)

        # ========== 电梯编号设置区域 ==========
        device_frame = ttk.LabelFrame(self.main_frame, text="电梯编号设置 (elevator/set_device_name)", padding="10")
        device_frame.pack(fill=tk.X, pady=10)

        device_input_frame = ttk.Frame(device_frame)
        device_input_frame.pack(pady=5)
        ttk.Label(device_input_frame, text="电梯编号:").pack(side=tk.LEFT, padx=5)
        self.device_name_var = tk.StringVar()
        ttk.Entry(device_input_frame, textvariable=self.device_name_var, width=30,
                  font=('Arial', 10)).pack(side=tk.LEFT, padx=5)
        self.set_device_btn = ttk.Button(
            device_input_frame,
            text="设置编号",
            command=self.set_device_name,
            width=10
        )
        self.set_device_btn.pack(side=tk.LEFT, padx=5)

        # ========== 进电梯目标点区域 ==========
        goal_frame = ttk.LabelFrame(self.main_frame, text="进电梯目标点 (/in_elevator/goal)", padding="10")
        goal_frame.pack(fill=tk.X, pady=10)

        # 位置参数
        pos_frame = ttk.Frame(goal_frame)
        pos_frame.pack(fill=tk.X, pady=2)
        ttk.Label(pos_frame, text="Position:").pack(side=tk.LEFT, padx=(0, 5))
        self.goal_x_var = tk.StringVar(value="0.0")
        self.goal_y_var = tk.StringVar(value="0.0")
        self.goal_z_var = tk.StringVar(value="0.0")
        ttk.Label(pos_frame, text="X:").pack(side=tk.LEFT, padx=(2, 2))
        ttk.Entry(pos_frame, textvariable=self.goal_x_var, width=8).pack(side=tk.LEFT, padx=2)
        ttk.Label(pos_frame, text="Y:").pack(side=tk.LEFT, padx=(2, 2))
        ttk.Entry(pos_frame, textvariable=self.goal_y_var, width=8).pack(side=tk.LEFT, padx=2)
        ttk.Label(pos_frame, text="Z:").pack(side=tk.LEFT, padx=(2, 2))
        ttk.Entry(pos_frame, textvariable=self.goal_z_var, width=8).pack(side=tk.LEFT, padx=2)

        # 姿态参数
        ori_frame = ttk.Frame(goal_frame)
        ori_frame.pack(fill=tk.X, pady=2)
        ttk.Label(ori_frame, text="Orientation:").pack(side=tk.LEFT, padx=(0, 5))
        self.goal_ox_var = tk.StringVar(value="0.0")
        self.goal_oy_var = tk.StringVar(value="0.0")
        self.goal_oz_var = tk.StringVar(value="0.0")
        self.goal_ow_var = tk.StringVar(value="1.0")
        ttk.Label(ori_frame, text="X:").pack(side=tk.LEFT, padx=(2, 2))
        ttk.Entry(ori_frame, textvariable=self.goal_ox_var, width=8).pack(side=tk.LEFT, padx=2)
        ttk.Label(ori_frame, text="Y:").pack(side=tk.LEFT, padx=(2, 2))
        ttk.Entry(ori_frame, textvariable=self.goal_oy_var, width=8).pack(side=tk.LEFT, padx=2)
        ttk.Label(ori_frame, text="Z:").pack(side=tk.LEFT, padx=(2, 2))
        ttk.Entry(ori_frame, textvariable=self.goal_oz_var, width=8).pack(side=tk.LEFT, padx=2)
        ttk.Label(ori_frame, text="W:").pack(side=tk.LEFT, padx=(2, 2))
        ttk.Entry(ori_frame, textvariable=self.goal_ow_var, width=8).pack(side=tk.LEFT, padx=2)

        self.send_goal_btn = ttk.Button(
            goal_frame,
            text="发送目标点",
            command=self.send_elevator_goal,
            width=15
        )
        self.send_goal_btn.pack(pady=5)

        # ========== 实时详情区域 ==========
        rt_frame = ttk.LabelFrame(self.main_frame, text="实时详情", padding="10")
        rt_frame.pack(fill=tk.X, pady=5)

        self.rt_text = tk.Text(
            rt_frame,
            height=4,
            width=60,
            font=('Arial', 9),
            state=tk.DISABLED,
            wrap=tk.WORD
        )
        self.rt_text.pack(fill=tk.X)

        # ========== 模式对照表 ==========
        mode_table_frame = ttk.LabelFrame(self.main_frame, text="运行模式对照表", padding="10")
        mode_table_frame.pack(fill=tk.BOTH, expand=True, pady=10)
        
        # 创建滚动条
        scrollbar = ttk.Scrollbar(mode_table_frame)
        scrollbar.pack(side=tk.RIGHT, fill=tk.Y)
        
        # 创建表格
        self.mode_tree = ttk.Treeview(
            mode_table_frame,
            columns=('code', 'name'),
            show='headings',
            yscrollcommand=scrollbar.set,
            height=6
        )
        self.mode_tree.pack(fill=tk.BOTH, expand=True)
        
        scrollbar.config(command=self.mode_tree.yview)
        
        # 设置列标题
        self.mode_tree.heading('code', text='编码')
        self.mode_tree.heading('name', text='模式名称')
        
        # 设置列宽度
        self.mode_tree.column('code', width=60, anchor=tk.CENTER)
        self.mode_tree.column('name', width=200, anchor=tk.W)
        
        # 添加模式数据
        mode_data = [
            ('1', '手柄模式'),
            ('2', '笼顶操作'),
            ('3', '防坠模式'),
            ('4', '货运模式'),
            ('5', '载人模式'),
            ('6', '遥控模式'),
            ('7', '自动测试'),
            ('8', '刹车检测'),
            ('9', '电机自学习'),
            ('10', '平层自学习'),
            ('11', '楼层标定模式'),
            ('12', '停电模式'),
            ('13', '机器人模式')
        ]
        
        for code, name in mode_data:
            tag = 'robot_mode' if code == '13' else ''
            self.mode_tree.insert('', tk.END, values=(code, name), tags=(tag,))
        
        # 设置机器人模式高亮
        self.mode_tree.tag_configure('robot_mode', background='#d5f4e6', font=('Arial', 10, 'bold'))
        
        # ========== 日志区域 ==========
        log_frame = ttk.LabelFrame(self.main_frame, text="操作日志", padding="10")
        log_frame.pack(fill=tk.X, pady=5)
        
        self.log_text = tk.Text(
            log_frame,
            height=6,
            width=60,
            font=('Arial', 9),
            state=tk.DISABLED,
            wrap=tk.WORD
        )
        self.log_text.pack(fill=tk.X)

        # ========== 关闭客户端 ==========
        self.quit_btn = ttk.Button(
            self.main_frame,
            text="关闭客户端",
            command=self.close_client,
            width=15
        )
        self.quit_btn.pack(pady=(10, 5))
        
    def init_ros(self):
        """初始化 ROS 节点和服务，wait_for_service 在后台线程执行避免阻塞 GUI"""
        # init_node 必须在主线程调用（内部注册 signal handler）
        rospy.init_node('elevator_gui_client', anonymous=True)

        def _init_thread():
            try:
                self.root.after(0, lambda: self.log_message("正在连接电梯服务..."))
                rospy.wait_for_service('elevator/mode_switch', timeout=10.0)
                rospy.wait_for_service('elevator/floor_call', timeout=10.0)
                rospy.wait_for_service('elevator/interval_mod', timeout=10.0)
                rospy.wait_for_service('elevator/remote_control', timeout=10.0)
                rospy.wait_for_service('elevator/state_switch', timeout=10.0)
                rospy.wait_for_service('elevator/release', timeout=10.0)
                rospy.wait_for_service('elevator/acquire', timeout=10.0)

                # 创建服务代理
                self.mode_switch = rospy.ServiceProxy('elevator/mode_switch', ElevatorControl)
                self.floor_call = rospy.ServiceProxy('elevator/floor_call', ElevatorControl)
                self.interval_mod = rospy.ServiceProxy('elevator/interval_mod', ElevatorControl)
                self.remote_control = rospy.ServiceProxy('elevator/remote_control', ElevatorControl)
                self.state_switch = rospy.ServiceProxy('elevator/state_switch', ElevatorControl)
                self.release = rospy.ServiceProxy('elevator/release', ElevatorControl)
                self.acquire = rospy.ServiceProxy('elevator/acquire', ElevatorControl)

                # 订阅状态话题（ElevatorStatus 已含实时详情结构化字段）
                rospy.Subscriber('elevator/status', ElevatorStatus, self.status_callback)
                rospy.Subscriber('elevator/mode_status', Int32, self.mode_status_callback)

                # 发布进电梯目标点话题
                self.goal_pub = rospy.Publisher('/in_elevator/goal', PoseStamped, queue_size=10)

                # 发布设置电梯编号话题
                self.device_name_pub = rospy.Publisher('elevator/set_device_name', String, queue_size=10)

                self.ros_ready = True
                self.root.after(0, lambda: self.log_message("✓ 连接成功"))
                self.root.after(0, lambda: self.log_message("✓ 可以开始操作电梯"))

            except rospy.ROSException as e:
                self.root.after(0, lambda: self.log_message(f"✗ 连接失败: {str(e)}"))
                self.root.after(0, lambda: messagebox.showerror("错误", f"无法连接到电梯服务: {str(e)}"))

        threading.Thread(target=_init_thread, daemon=True).start()

    def _call_service_async(self, service_proxy, command, btn, log_prefix, error_prefix, disable_btn=True):
        """
        在后台线程中调用 ROS 服务，结果通过 root.after 回调到主线程，
        避免服务调用阻塞 GUI 事件循环。
        disable_btn=False 时不禁用按钮（适用于耗时较长的占用/释放操作）。
        """
        if not self.ros_ready:
            messagebox.showwarning("警告", "ROS 服务尚未连接，请稍候")
            return
        if disable_btn:
            btn.config(state=tk.DISABLED)
        self.log_message(f"请求{log_prefix}...")

        def worker():
            try:
                resp = service_proxy(command)
                def on_done():
                    if resp.success:
                        self.log_message(f"✓ {log_prefix}: {resp.message}")
                    else:
                        self.log_message(f"✗ {error_prefix}: {resp.message}")
                        messagebox.showwarning("警告", f"{error_prefix}: {resp.message}")
                    if disable_btn:
                        btn.config(state=tk.NORMAL)
                self.root.after(0, on_done)
            except rospy.ServiceException as e:
                def on_error():
                    self.log_message(f"✗ 服务调用失败: {str(e)}")
                    messagebox.showerror("错误", f"服务调用失败: {str(e)}")
                    if disable_btn:
                        btn.config(state=tk.NORMAL)
                self.root.after(0, on_error)

        threading.Thread(target=worker, daemon=True).start()

    def log_message(self, msg):
        """添加日志消息"""
        self.log_text.config(state=tk.NORMAL)
        timestamp = rospy.get_time() if rospy.rostime.is_rostime_initialized() else 0
        time_str = f"[{timestamp:.2f}]"
        self.log_text.insert(tk.END, f"{time_str} {msg}\n")
        self.log_text.see(tk.END)
        self.log_text.config(state=tk.DISABLED)
        
    def update_status(self, device_name, mode, message):
        """更新状态显示"""
        self.current_device_name = device_name
        self.current_mode = mode
        self.current_message = message
        
        self.device_label.config(text=device_name if device_name else "未知")
        self.mode_label.config(text=f"{mode} - {self.get_mode_name(mode)}")
        self.message_label.config(text=message)
        
        # 更新指示灯
        self.update_robot_mode_indicator(mode == 13)
        
        # 高亮当前模式
        for item in self.mode_tree.get_children():
            values = self.mode_tree.item(item)['values']
            if values[0] == str(mode):
                self.mode_tree.selection_set(item)
                self.mode_tree.focus(item)
                break
        
    def update_robot_mode_indicator(self, is_robot_mode):
        """更新机器人模式指示灯"""
        if is_robot_mode:
            self.robot_mode_indicator.config(text="●", foreground='#27ae60')
        else:
            self.robot_mode_indicator.config(text="○", foreground='#e74c3c')
            
    def get_mode_name(self, mode_code):
        """获取模式名称"""
        mode_names = {
            1: '手柄模式',
            2: '笼顶操作',
            3: '防坠模式',
            4: '货运模式',
            5: '载人模式',
            6: '遥控模式',
            7: '自动测试',
            8: '刹车检测',
            9: '电机自学习',
            10: '平层自学习',
            11: '楼层标定',
            12: '停电模式',
            13: '机器人模式'
        }
        return mode_names.get(mode_code, '未知模式')
        
    def status_callback(self, msg):
        """状态消息回调（ElevatorStatus 含结构化实时字段），通过 root.after 转回主线程"""
        self.root.after(0, lambda: self._on_status(msg))

    def _on_status(self, msg):
        """主线程中处理状态更新"""
        self.update_status(msg.device_name, msg.run_mode, msg.message)
        self.update_rt_display(msg)

    def mode_status_callback(self, msg):
        """模式状态消息回调，通过 root.after 转回主线程"""
        self.root.after(0, lambda: self.update_status(
            self.current_device_name, msg.data, self.current_message))

    def switch_to_robot_mode(self):
        """切换到机器人模式"""
        self._call_service_async(self.mode_switch, 1, self.switch_to_robot_btn, '切换到机器人模式', '切换失败')

    def switch_to_auto_mode(self):
        """切换到自动模式（即退出机器人模式，mode_switch command=2）"""
        self._call_service_async(self.mode_switch, 2, self.auto_mode_btn, '切换到自动模式', '切换失败')

    def call_floor(self):
        """呼叫指定楼层（楼层限制：大于等于1）"""
        try:
            floor = int(self.floor_var.get())
            if floor < 1:
                messagebox.showwarning("警告", "楼层必须大于等于1")
                return
        except ValueError:
            messagebox.showwarning("警告", "请输入有效的楼层数字")
            return
        self._call_service_async(self.floor_call, floor, self.call_floor_btn, f'呼叫电梯到 {floor} 楼', '呼叫失败')

    def quick_call_floor(self, floor):
        """快速呼叫楼层"""
        self.floor_var.set(str(floor))
        self.call_floor()

    def set_interval(self):
        """设置上报频率"""
        try:
            interval = int(self.interval_var.get())
            if interval < 3:
                messagebox.showwarning("警告", "上报间隔最小为3秒")
                return
        except ValueError:
            messagebox.showwarning("警告", "请输入有效的数字")
            return
        self._call_service_async(self.interval_mod, interval, self.set_interval_btn,
                                 f'设置上报频率为 {interval} 秒', '设置失败')

    def open_door(self):
        """开门（remote_control command=1）"""
        self._call_service_async(self.remote_control, 1, self.open_door_btn, '开门', '开门失败')

    def close_door(self):
        """关门（remote_control command=2）"""
        self._call_service_async(self.remote_control, 2, self.close_door_btn, '关门', '关门失败')

    def switch_state(self):
        """梯笼状态切换（state_switch）"""
        try:
            state = int(self.state_var.get())
        except ValueError:
            messagebox.showwarning("警告", "请输入有效的状态码数字")
            return
        self._call_service_async(self.state_switch, state, self.state_switch_btn,
                                 f'切换梯笼状态: {state}', '状态切换失败')

    def release_elevator(self):
        """释放电梯（release，任务 APPLIED->FINISHED）"""
        self._call_service_async(self.release, 0, self.release_btn, '释放电梯', '释放失败')

    def acquire_elevator(self):
        """占用电梯（acquire，步骤1+2 创建任务或复用已有任务）"""
        self._call_service_async(self.acquire, 0, self.acquire_btn, '占用电梯', '占用失败')

    def send_elevator_goal(self):
        """发送进电梯目标点到 /in_elevator/goal 话题"""
        try:
            x = float(self.goal_x_var.get())
            y = float(self.goal_y_var.get())
            z = float(self.goal_z_var.get())
            ox = float(self.goal_ox_var.get())
            oy = float(self.goal_oy_var.get())
            oz = float(self.goal_oz_var.get())
            ow = float(self.goal_ow_var.get())
        except ValueError:
            messagebox.showwarning("警告", "请输入有效的数字参数")
            return

        msg = PoseStamped()
        msg.header.stamp = rospy.Time.now()
        msg.header.frame_id = "map"
        msg.pose.position.x = x
        msg.pose.position.y = y
        msg.pose.position.z = z
        msg.pose.orientation.x = ox
        msg.pose.orientation.y = oy
        msg.pose.orientation.z = oz
        msg.pose.orientation.w = ow

        self.goal_pub.publish(msg)
        self.log_message(f"✓ 已发送目标点: pos=({x}, {y}, {z}), ori=({ox}, {oy}, {oz}, {ow})")

    def set_device_name(self):
        """设置电梯编号（发布到 elevator/set_device_name 话题）"""
        name = self.device_name_var.get().strip()
        if not name:
            messagebox.showwarning("警告", "请输入电梯编号")
            return
        self.device_name_pub.publish(name)
        self.log_message(f"✓ 已设置电梯编号: {name}")
        self.device_label.config(text=name)

    def update_rt_display(self, msg):
        """更新实时详情显示（直接读取 ElevatorStatus 结构化字段）"""
        queue_count = len(msg.waiting_robot_queue) if msg.waiting_robot_queue else 0
        rt_info = (
            f"设备: {msg.device_name or '未知'}\n"
            f"门状态: {msg.door_status} | 运行: {msg.move_status} | "
            f"服务: {msg.service_status} | 资源: {msg.resource_status}\n"
            f"占用者: {msg.current_holder or '无'} | "
            f"开始时间: {msg.use_start_at or '无'} | "
            f"等待队列: {queue_count} 人"
        )
        self.rt_text.config(state=tk.NORMAL)
        self.rt_text.delete('1.0', tk.END)
        self.rt_text.insert(tk.END, rt_info)
        self.rt_text.config(state=tk.DISABLED)

    def close_client(self):
        """关闭客户端（确认后清理 ROS 节点并退出窗口）"""
        if not messagebox.askyesno("确认", "确定要关闭客户端吗？"):
            return
        try:
            if rospy.rostime.is_rostime_initialized() and not rospy.is_shutdown():
                rospy.signal_shutdown("用户关闭客户端")
        except Exception:
            pass
        self.root.destroy()


def main():
    """主函数"""
    root = tk.Tk()
    app = ElevatorGUI(root)
    
    # 保持 GUI 运行，同时处理 ROS 消息
    def update_gui():
        if not rospy.is_shutdown():
            root.after(100, update_gui)
    
    root.after(100, update_gui)
    
    try:
        root.mainloop()
    except KeyboardInterrupt:
        rospy.loginfo("GUI 退出")


if __name__ == '__main__':
    main()
