#!/usr/bin/env python3
"""Modbus 03/06 server, independent of ROS for protocol tests. No outbound sockets."""
import argparse
import json
import math
import socketserver
import struct
import threading
import time


def signed(v):
    return v if v < 32768 else v - 65536


class PLC:
    def __init__(self, timeout=1.0):
        self.lock = threading.RLock()
        self.registers = [0] * 859
        self.registers[802] = 2
        self.registers[831:834] = [1, 2, 2]
        self.registers[842] = 100  # synthetic battery, explicitly not a measured value
        self.last_motion = -float('inf')
        self.last_feedback = -float('inf')
        self.timeout = timeout
        self.estop = False
        self.feedback = (0., 0., 0.)

    def request(self, pdu):
        with self.lock:
            if not pdu:
                return bytes([0x80, 3])
            fc = pdu[0]
            if fc not in (3, 6):
                return bytes([fc | 128, 1])
            if len(pdu) != 5:
                return bytes([fc | 128, 3])
            address, value = struct.unpack('>HH', pdu[1:])
            if fc == 3:
                if value < 1 or value > 125:
                    return bytes([0x83, 3])
                if address < 830 or address + value > 859:
                    return bytes([0x83, 2])
                self.update_status()
                return bytes([3, value * 2]) + struct.pack('>' + 'H' * value, *self.registers[address:address+value])
            if address not in (802, 804, 806, 809, 810, 811, 818):
                return bytes([0x86, 2])
            self.registers[address] = value
            if address == 804:
                self.last_motion = time.monotonic()
            if address == 818 and value:
                self.estop = True
            if address == 809 and value:
                self.estop = False  # simulated reset; next fresh command still required
                self.last_motion = -float('inf')
            if address == 811:
                self.registers[846] = value
            return pdu

    def command(self):
        with self.lock:
            fresh = time.monotonic() - self.last_motion <= self.timeout
            sensor_fresh = time.monotonic() - self.last_feedback <= self.timeout
            if self.estop or not fresh or not sensor_fresh or self.registers[802] != 1:
                return 0., 0.
            return -signed(self.registers[804]) / 100., -signed(self.registers[806]) / 100.

    def set_feedback(self, left, right, angle):
        if not all(math.isfinite(v) for v in (left, right, angle)):
            return
        with self.lock:
            self.feedback = left, right, angle
            self.last_feedback = time.monotonic()

    def update_status(self):
        left, right, angle = self.feedback
        fresh = time.monotonic() - self.last_feedback <= self.timeout
        self.registers[830] = int(time.monotonic() * 10) & 32767
        self.registers[831] = 1 if fresh and not self.estop else 2
        self.registers[832] = 1 if max(abs(left), abs(right)) > .01 else 2
        self.registers[834] = round(left * 100) & 65535
        self.registers[836] = round(right * 100) & 65535
        self.registers[838] = round(math.degrees(angle)) & 65535
        self.registers[848] = int(self.estop)


def receive(sock, length):
    data = b''
    while len(data) < length:
        part = sock.recv(length - len(data))
        if not part:
            raise EOFError()
        data += part
    return data


class Handler(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(2.)
        try:
            while True:
                header = receive(self.request, 7)
                tid, proto, length, unit = struct.unpack('>HHHB', header)
                if proto != 0 or not 2 <= length <= 254:
                    return
                pdu = receive(self.request, length - 1)
                if unit != 1:
                    return
                reply = self.server.plc.request(pdu)
                self.request.sendall(struct.pack('>HHHB', tid, 0, len(reply)+1, unit) + reply)
                if self.server.trace_stdout:
                    print(json.dumps({'time': time.time(), 'transaction': tid, 'rx': pdu.hex(), 'tx': reply.hex()}), flush=True)
        except (EOFError, OSError):
            pass


class Server(socketserver.ThreadingTCPServer):
    trace_stdout = False
    allow_reuse_address = True
    daemon_threads = True


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--bind', default='0.0.0.0')
    parser.add_argument('--port', type=int, default=1502)
    parser.add_argument('--standalone', action='store_true', help='protocol-only; no motion feedback, commands remain zero')
    parser.add_argument('--trace-stdout', action='store_true', help='print every transaction for protocol diagnostics')
    args, _ = parser.parse_known_args()
    plc = PLC()
    if not args.standalone:
        import rospy
        from geometry_msgs.msg import Twist
        from sensor_msgs.msg import JointState
        rospy.init_node('simulated_plc')
        radius = rospy.get_param('/vehicle/wheel_radius')
        pub = rospy.Publisher('/sim/actuator_command', Twist, queue_size=1)
        def feedback(msg):
            try:
                idx = {name: i for i, name in enumerate(msg.name)}
                plc.set_feedback(msg.velocity[idx['rear_left_joint']] * radius,
                                 msg.velocity[idx['rear_right_joint']] * radius,
                                 msg.position[idx['steering_joint']])
            except (KeyError, IndexError):
                pass
        rospy.Subscriber('/sim/joint_states', JointState, feedback, queue_size=1)
        def pump():
            while not rospy.is_shutdown():
                msg = Twist()
                msg.linear.x, msg.angular.z = plc.command()
                pub.publish(msg)
                time.sleep(.02)  # wall time: survives paused /clock
        threading.Thread(target=pump, daemon=True).start()
    with Server((args.bind, args.port), Handler) as server:
        server.trace_stdout = args.trace_stdout
        server.plc = plc
        if not args.standalone:
            rospy.on_shutdown(lambda: threading.Thread(target=server.shutdown).start())
        server.serve_forever()


if __name__ == '__main__':
    main()
