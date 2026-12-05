#!/usr/bin/env python3
"""Verify direct MQTT recovery against a loopback broker, with no motion commands."""
import json
import os
from pathlib import Path
import signal
import socket
import subprocess
import tempfile
import time

import rosgraph


def read_exact(peer, size):
    data = bytearray()
    while len(data) < size:
        part = peer.recv(size - len(data))
        if not part:
            raise EOFError("peer closed")
        data.extend(part)
    return bytes(data)


def read_packet(peer):
    header = read_exact(peer, 1)[0]
    size = 0
    for shift in range(0, 28, 7):
        digit = read_exact(peer, 1)[0]
        size += (digit & 127) << shift
        if digit < 128:
            return header, read_exact(peer, size)
    raise AssertionError("invalid remaining length")


def packet(header, body=b""):
    size = len(body)
    prefix = bytearray([header])
    while size >= 128:
        prefix.append((size % 128) | 128)
        size //= 128
    prefix.append(size)
    return bytes(prefix) + body


def accept_client(broker, subscription_code=1):
    peer, _ = broker.accept()
    peer.settimeout(18)
    assert read_packet(peer)[0] == 0x10
    peer.sendall(packet(0x20, bytes([0, 0])))
    header, subscription = read_packet(peer)
    assert header == 0x82
    peer.sendall(packet(0x90, subscription[:2] + bytes([subscription_code])))
    return peer


def wait_for_disconnect(peer):
    deadline = time.monotonic() + 18
    try:
        while time.monotonic() < deadline:
            read_packet(peer)
    except (EOFError, ConnectionResetError):
        return
    raise AssertionError("MQTT connection did not recover")


def main():
    with socket.socket() as reserved:
        reserved.bind(("127.0.0.1", 0))
        ros_port = reserved.getsockname()[1]
    master_uri = f"http://127.0.0.1:{ros_port}"
    with socket.socket() as broker, tempfile.TemporaryDirectory(prefix="transcar-mqtt-") as directory:
        broker.bind(("127.0.0.1", 0))
        broker.listen(4)
        broker.settimeout(60)
        os.environ.update(ROS_MASTER_URI=master_uri, ROS_IP="127.0.0.1", ROS_LOG_DIR=directory)
        os.environ.pop("ROS_HOSTNAME", None)
        board = Path(__file__).resolve().parents[5]
        binary = board / "ros/scheduler/devel_sim/lib/tile_scheduler_cpp/tile_scheduler_node"
        processes = []
        with (Path(directory) / "fixture.log").open("w+") as log:
            def start(*args):
                processes.append(subprocess.Popen(
                    args, cwd=directory, stdout=log, stderr=subprocess.STDOUT, start_new_session=True))

            try:
                start("roscore", "-p", str(ros_port))
                deadline = time.monotonic() + 60
                while not rosgraph.is_master_online():
                    assert time.monotonic() < deadline, "isolated ROS master did not start"
                    time.sleep(.05)
                rosgraph.Master("/mqtt_fixture").setParam("/tile_scheduler_cpp", dict(
                    persist_state_dir=directory, device_code="LOCAL_MQTT_FRAME",
                    mqtt_enabled=True, mqtt_use_ros_transport=False, mqtt_broker_host="127.0.0.1",
                    mqtt_broker_port=broker.getsockname()[1], mqtt_keepalive_sec=10, mqtt_username="",
                    mqtt_password="", mqtt_traffic_log_enabled=False, mqtt_network_latency_enabled=False,
                    file_management_enabled=False, chassis_modbus_tcp_enabled=False,
                    elevator_enabled=False, sl_linka_port=0,
                ))
                start(str(binary))
                with accept_client(broker) as peer:
                    # Incomplete PUBLISH body. The next byte on this connection must
                    # never be treated as the start of a new packet.
                    peer.sendall(bytes([0x30, 0x06, 0x00]))
                    wait_for_disconnect(peer)
                with accept_client(broker, subscription_code=0x80) as peer:
                    wait_for_disconnect(peer)
                with accept_client(broker) as peer:
                    # Deliberately omit PINGRESP while leaving TCP open.
                    wait_for_disconnect(peer)
                with accept_client(broker) as peer:
                    retained_topic = b"rg/cloud/deviceCtrl/LOCAL_MQTT_FRAME/control/manual"
                    retained = json.dumps({"requestId": "retained-manual", "remoteY": 0}).encode()
                    peer.sendall(packet(0x31, len(retained_topic).to_bytes(2, "big") + retained_topic + retained))
                    topic = b"rg/cloud/deviceCtrl/LOCAL_MQTT_FRAME/status/get"
                    command = json.dumps({"requestId": "after-reconnect"}).encode()
                    peer.sendall(packet(0x30, len(topic).to_bytes(2, "big") + topic + command))
                    deadline = time.monotonic() + 10
                    while time.monotonic() < deadline:
                        header, body = read_packet(peer)
                        if header == 0xC0:
                            peer.sendall(packet(0xD0))
                        if header != 0x30:
                            continue
                        topic_size = int.from_bytes(body[:2], "big")
                        assert body[2:2 + topic_size] != retained_topic + b"/reply"
                        if body[2:2 + topic_size] == topic + b"/reply":
                            reply = json.loads(body[2 + topic_size:])
                            assert reply["result"] == "success" and reply["requestId"] == "after-reconnect"
                            break
                    else:
                        raise AssertionError("status request did not reach recovered command subscription")
                    deadline = time.monotonic() + 10
                    while time.monotonic() < deadline:
                        if read_packet(peer)[0] == 0xC0:
                            peer.sendall(packet(0xD0))
                            break
                    else:
                        raise AssertionError("recovered connection did not send heartbeat")
                    preview = b"rg/cloud/deviceCtrl/LOCAL_MQTT_FRAME/map/preview"
                    request = json.dumps({"projectId": "fixture", "mapId": "LIVE_MAP",
                                          "requestId": "preview-trace"}).encode()
                    peer.sendall(packet(0x30, len(preview).to_bytes(2, "big") + preview + request))
                    deadline = time.monotonic() + 10
                    while time.monotonic() < deadline:
                        header, body = read_packet(peer)
                        if header != 0x30:
                            continue
                        topic_size = int.from_bytes(body[:2], "big")
                        if body[2:2 + topic_size] == preview + b"/reply":
                            break
                    else:
                        raise AssertionError("preview diagnostic request did not receive a reply")
            finally:
                for process in reversed(processes):
                    if process.poll() is None:
                        os.killpg(process.pid, signal.SIGINT)
                    process.wait(timeout=15)
            log.seek(0)
            diagnostics = log.read()
            for marker in ("MQTT heartbeat tx:", "MQTT heartbeat rx:",
                           "MQTT preview response prepared:", "MQTT preview socket tx:",
                           "outcome=socket_written", "mqtt ping response timed out",
                           "last_publish_age_ms="):
                assert marker in diagnostics, f"missing MQTT diagnostic marker: {marker}"
            print("PASS: direct MQTT reconnect, retained drive discarded, status round trip and diagnostic logs")


if __name__ == "__main__":
    main()
