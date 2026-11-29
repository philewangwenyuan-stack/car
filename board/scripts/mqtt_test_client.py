"""Small MQTT 3.1.1 test client, no extra dependency; not used by production nodes."""
import json
import socket
import struct
import threading


def string(value):
    value = value.encode()
    return struct.pack('!H', len(value))+value


class Client:
    def __init__(self, host, port, username, password, client_id):
        self.socket = socket.create_connection((host, port), timeout=8)
        self.socket.settimeout(30)
        self.lock = threading.Lock()
        self.messages = []
        self.error = None
        flags = 2 | (128 if username else 0) | (64 if password else 0)
        body = string('MQTT')+bytes([4, flags])+struct.pack('!H', 120)+string(client_id)
        if username:
            body += string(username)
        if password:
            body += string(password)
        self.send(0x10, body)
        kind, body = self.receive()
        if kind != 0x20 or body != b'\x00\x00':
            raise RuntimeError('MQTT login rejected: '+repr(body))
        self.thread = threading.Thread(target=self.pump, daemon=True)
        self.thread.start()

    def exact(self, count):
        result = b''
        while len(result) < count:
            chunk = self.socket.recv(count-len(result))
            if not chunk:
                raise ConnectionError('MQTT disconnected')
            result += chunk
        return result

    def receive(self):
        kind = self.exact(1)[0]
        length, multiplier = 0, 1
        for _ in range(4):
            byte = self.exact(1)[0]
            length += (byte & 127)*multiplier
            if not byte & 128:
                return kind, self.exact(length)
            multiplier *= 128
        raise ValueError('invalid MQTT length')

    def send(self, kind, body):
        length = len(body)
        encoded = bytearray([kind])
        while True:
            digit = length % 128
            length //= 128
            encoded.append(digit | (128 if length else 0))
            if not length:
                break
        with self.lock:
            self.socket.sendall(encoded+body)

    def subscribe(self, topics):
        self.send(0x82, b'\x00\x01'+b''.join(string(t)+b'\x00' for t in topics))

    def publish(self, topic, payload):
        self.send(0x30, string(topic)+json.dumps(payload).encode())

    def pump(self):
        try:
            while True:
                kind, body = self.receive()
                if kind >> 4 == 3:
                    count = struct.unpack('!H', body[:2])[0]
                    topic = body[2:2+count].decode()
                    index = 2+count
                    if (kind >> 1) & 3:
                        packet = body[index:index+2]
                        index += 2
                        self.send(0x40, packet)
                    self.messages.append((topic, body[index:].decode()))
        except OSError as error:
            self.error = str(error)

    def close(self):
        try:
            self.send(0xE0, b'')
        finally:
            self.socket.close()
