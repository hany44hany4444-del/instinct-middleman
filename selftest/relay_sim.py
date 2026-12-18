"""Local stand-in for the Cloudflare relay: same paths, same queueing rules.

Used by the selftest so the CLI and the phone side can be exercised without
deploying anything.

    python3 selftest/relay_sim.py --port 8766
"""

import argparse
import base64
import hashlib
import socket
import struct
import threading
import time

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
QUEUE_TTL_MS = 60 * 60 * 1000
QUEUE_MAX = 50


def recv_exact(conn, n):
    buf = b""
    while len(buf) < n:
        chunk = conn.recv(n - len(buf))
        if not chunk:
            raise EOFError
        buf += chunk
    return buf


def read_frame(conn):
    b0, b1 = recv_exact(conn, 2)
    op = b0 & 0x0F
    masked = b1 & 0x80
    length = b1 & 0x7F
    if length == 126:
        length = struct.unpack(">H", recv_exact(conn, 2))[0]
    elif length == 127:
        length = struct.unpack(">Q", recv_exact(conn, 8))[0]
    mask = recv_exact(conn, 4) if masked else None
    data = recv_exact(conn, length) if length else b""
    if mask:
        data = bytes(data[i] ^ mask[i % 4] for i in range(len(data)))
    return op, data


def frame(op, payload):
    head = bytes([0x80 | op])
    n = len(payload)
    if n < 126:
        head += bytes([n])
    elif n <= 0xFFFF:
        head += bytes([126]) + struct.pack(">H", n)
    else:
        head += bytes([127]) + struct.pack(">Q", n)
    return head + payload


class Room:
    def __init__(self):
        self.lock = threading.Lock()
        self.peers = {}
        self.queues = {"device": [], "agent": []}
        self.token = None

    def check_token(self, token):
        with self.lock:
            if len(token) < 8:
                return False
            if self.token is None:
                self.token = token
                return True
            return token == self.token

    def join(self, role, conn):
        with self.lock:
            self.peers[role] = conn
            held, self.queues[role] = self.queues[role], []
        now = time.time() * 1000
        for item in held:
            if now - item["ts"] <= QUEUE_TTL_MS:
                conn.sendall(frame(0x1, item["frame"].encode()))

    def leave(self, role, conn):
        with self.lock:
            if self.peers.get(role) is conn:
                del self.peers[role]

    def route(self, role, text):
        target = "agent" if role == "device" else "device"
        with self.lock:
            peer = self.peers.get(target)
            if peer is not None:
                try:
                    peer.sendall(frame(0x1, text.encode()))
                    return "delivered"
                except OSError:
                    self.peers.pop(target, None)
            queue = [i for i in self.queues[target] if time.time() * 1000 - i["ts"] <= QUEUE_TTL_MS]
            queue.append({"ts": time.time() * 1000, "frame": text})
            self.queues[target] = queue[-QUEUE_MAX:]
            return "queued"


ROOMS = {}
ROOMS_LOCK = threading.Lock()


def room_for(name):
    with ROOMS_LOCK:
        if name not in ROOMS:
            ROOMS[name] = Room()
        return ROOMS[name]


def handle(conn, addr):
    try:
        head = b""
        while b"\r\n\r\n" not in head:
            chunk = conn.recv(1)
            if not chunk:
                return
            head += chunk
        lines = head.decode("latin-1").split("\r\n")
        path = lines[0].split(" ")[1]
        key = [
            line.split(":", 1)[1].strip()
            for line in lines
            if line.lower().startswith("sec-websocket-key")
        ][0]
        path_only, _, query = path.partition("?")
        params = dict(p.split("=", 1) for p in query.split("&") if "=" in p)
        token = params.get("t", "")

        parts = path_only.strip("/").split("/")
        if len(parts) != 2 or parts[0] not in ("device", "agent"):
            conn.sendall(b"HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n")
            conn.close()
            return
        role, room_name = parts
        room = room_for(room_name)
        if not room.check_token(token):
            print("[relay] refused %s: bad token" % role, flush=True)
            conn.sendall(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n")
            conn.close()
            return

        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        conn.sendall(
            (
                "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                "Connection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n\r\n" % accept
            ).encode()
        )
        room.join(role, conn)
        print("[relay] %s joined %s" % (role, room_name[:8]), flush=True)

        while True:
            op, data = read_frame(conn)
            if op == 0x8:
                break
            if op == 0x9:
                conn.sendall(frame(0xA, data))
                continue
            if op == 0x1:
                result = room.route(role, data.decode())
                print("[relay] %s -> %s" % (role, result), flush=True)
    except (EOFError, OSError):
        pass
    finally:
        try:
            room.leave(role, conn)
        except Exception:
            pass
        try:
            conn.close()
        except Exception:
            pass


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8766)
    args = parser.parse_args()
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", args.port))
    srv.listen(8)
    print("[relay] listening on %d" % args.port, flush=True)
    while True:
        conn, addr = srv.accept()
        threading.Thread(target=handle, args=(conn, addr), daemon=True).start()


if __name__ == "__main__":
    main()
