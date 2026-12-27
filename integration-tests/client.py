"""Minimal offline loopback client for the isolated 26.3 (protocol 777) fixture."""
import hashlib
import io
import socket
import struct
import threading
import time
import uuid


def number(n):
    return bytes([n]) if n < 128 else bytes([128 | (n & 127)]) + number(n >> 7)


def read_number(stream):
    result = 0
    for shift in range(0, 35, 7):
        b = stream.read(1)
        if not b:
            raise EOFError('connection closed')
        result |= (b[0] & 127) << shift
        if b[0] < 128:
            return result
    raise ValueError('invalid number')


def string(value):
    data = value.encode()
    return number(len(data)) + data


def offline_id(name):
    return uuid.UUID(bytes=hashlib.md5(('OfflinePlayer:' + name).encode()).digest(), version=3)


class Client:
    def send(self, packet, data=b''):
        payload = number(packet) + data
        self.sock.sendall(number(len(payload)) + payload)

    def read(self):
        size = read_number(self.stream)
        if size > 8 << 20:
            raise ValueError(size)
        payload = io.BytesIO(self.stream.read(size))
        return read_number(payload), payload.read()

    def __init__(self, route=False, name='MCTest', view=None):
        self.route = route
        self.chunks = 0
        self.teleports = 0
        self.position = None  # where the server last put the player
        self.asked = 0
        self.waiting = {}  # number of a question -> when it was sent
        self.replies = []  # seconds until each answer
        self.sock = socket.create_connection(('127.0.0.1', 25598), timeout=60)
        # As the game does. Otherwise small packets wait until the server has confirmed the one before.
        self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.stream = self.sock.makefile('rb')
        self.send(0, number(777) + string('localhost') + struct.pack('>H', 25598) + number(2))
        self.send(0, string(name) + offline_id(name).bytes)
        while True:
            packet, data = self.read()
            if packet == 2:
                self.send(3)
                break
            raise RuntimeError(('login', packet, data[:120]))
        if view is not None:
            # Client information. Without it the server assumes a view distance of 2.
            self.send(0, string('en_us') + bytes([view]) + number(0) + b'\x01\x7f' + number(1) + b'\x00\x01' + number(0))
        while True:
            packet, data = self.read()
            if packet == 15:
                self.send(7, b'\x00')
            elif packet == 3:
                self.send(3)
                break
            elif packet == 4:
                self.send(4, data)
            elif packet == 2:
                raise RuntimeError(('configuration', data[:160]))
        while True:
            packet, data = self.read()
            if packet == 73:
                position = io.BytesIO(data)
                teleport = read_number(position)
                xyz = position.read(24)
                position.read(24)  # delta movement
                self.send(0, number(teleport) + xyz + position.read(8))
                self.send(44)
                break
            if packet == 32:
                raise RuntimeError(('play', data[:160]))
        threading.Thread(target=self.listen, daemon=True).start()

    def listen(self):
        try:
            while True:
                packet, data = self.read()
                if self.route and packet == 11:  # 26.3 chunk batch finished
                    self.send(11, struct.pack('>f', 8.0))
                if self.route and packet == 46:
                    self.chunks += 1
                if self.route and packet == 73:
                    position = io.BytesIO(data)
                    teleport = read_number(position)
                    xyz = position.read(24)
                    position.read(24)
                    self.send(0, number(teleport) + xyz + position.read(8))
                    self.position = struct.unpack('>ddd', xyz)
                    self.teleports += 1
                if packet == 4:  # block actions handled up to this number
                    now, last = time.perf_counter(), read_number(io.BytesIO(data))
                    for asked in [n for n in list(self.waiting) if n <= last]:
                        self.replies.append(now - self.waiting.pop(asked))
                if packet == 45:
                    self.send(28, data)
                if packet == 32:
                    print('Disconnected', data[:160])
        except (EOFError, OSError, ValueError):
            pass

    def close(self):
        self.sock.shutdown(socket.SHUT_RDWR)
        self.sock.close()
        self.stream.close()

    def ask(self):
        """Stops digging a block far out of reach. The server does nothing but answer, together with the packets of that tick."""
        self.asked += 1
        self.waiting[self.asked] = time.perf_counter()
        self.send(41, number(1) + struct.pack('>q', 20_000_000 << 38) + b'\x00' + number(self.asked))

    def command(self, cmd):
        self.send(7, string(cmd))
