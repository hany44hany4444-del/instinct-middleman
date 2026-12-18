#!/usr/bin/env python3
"""instinct_phone — one command per run, through the relay, no install needed.

The phone keeps an outbound connection to the relay. This tool is the other end:
it connects as the agent, sends one encrypted command, waits for the answer and
disconnects. If the phone is offline, the relay holds the command until it
connects; answers that arrive while this tool is away are held for the next run.

Examples:
    python3 client/instinct_phone.py --relay wss://relay.example.workers.dev \
        --secret <pairing code> --cmd screen.current

    python3 client/instinct_phone.py --relay ... --secret ... \
        --cmd screen.dump --args '{"maxDepth":8}'

    python3 client/instinct_phone.py --relay ... --secret ... --wait   # only drain

Exit codes: 0 ok, 1 the phone reported an error, 2 no answer in time,
            3 connection or decryption problem.
"""

import argparse
import base64
import hashlib
import hmac
import json
import os
import socket
import ssl
import sys
import time
import uuid

from aesgcm import AESGCM

ITERATIONS = 100_000
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


# ---------------------------------------------------------------- crypto


def _b64e(raw):
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _b64d(text):
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def parse_code(code):
    """The pairing code is <salt>.<secret>, both base64url without padding."""
    code = code.strip()
    if "." not in code:
        raise ValueError("pairing code must look like <salt>.<secret>")
    salt, secret = code.split(".", 1)
    return _b64d(salt), _b64d(secret)


def derive_key(code):
    salt, secret = parse_code(code)
    return hashlib.pbkdf2_hmac("sha256", _b64e(secret).encode("ascii"), salt, ITERATIONS, 32)


def room_id(code):
    _, secret = parse_code(code)
    return _b64e(hmac.new(secret, b"room", hashlib.sha256).digest()[:16])


def auth_token(code):
    _, secret = parse_code(code)
    return _b64e(hmac.new(secret, b"auth", hashlib.sha256).digest()[:16])


def seal(key, payload, aad):
    nonce = os.urandom(12)
    body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    return _b64e(nonce + AESGCM(key).encrypt(nonce, body, aad.encode("utf-8")))


def open_frame(key, frame, aad):
    raw = _b64d(frame)
    plain = AESGCM(key).decrypt(raw[:12], raw[12:], aad.encode("utf-8"))
    return json.loads(plain.decode("utf-8"))


# ------------------------------------------------------------- websocket


class WebSocket:
    """Just enough RFC 6455 for one text conversation."""

    def __init__(self, url, connect_timeout=20.0):
        self.url = url
        self.connect_timeout = connect_timeout
        self.sock = None
        self.buffer = b""

    def connect(self):
        if self.url.startswith("wss://"):
            secure, rest, default_port = True, self.url[6:], 443
        elif self.url.startswith("ws://"):
            secure, rest, default_port = False, self.url[5:], 80
        else:
            raise ValueError("relay url must start with wss:// or ws://")
        host_port, _, path = rest.partition("/")
        host, _, port = host_port.partition(":")
        port = int(port) if port else default_port
        path = "/" + path

        raw = socket.create_connection((host, port), timeout=self.connect_timeout)
        if secure:
            ctx = ssl.create_default_context()
            self.sock = ctx.wrap_socket(raw, server_hostname=host)
        else:
            self.sock = raw

        key = _b64e(os.urandom(16))
        request = (
            "GET {path} HTTP/1.1\r\n"
            "Host: {host}\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            "Sec-WebSocket-Key: {key}\r\n"
            "Sec-WebSocket-Version: 13\r\n"
            "\r\n"
        ).format(path=path, host=host, key=key)
        self.sock.sendall(request.encode("ascii"))

        head = b""
        while b"\r\n\r\n" not in head:
            chunk = self.sock.recv(1)
            if not chunk:
                raise ConnectionError("relay closed during handshake")
            head += chunk
        text = head.decode("latin-1")
        if " 101" not in text.split("\r\n")[0]:
            raise ConnectionError("relay refused: " + text.split("\r\n")[0])
        expected = base64.b64encode(
            hashlib.sha1((key + WS_GUID).encode("ascii")).digest()
        ).decode("ascii")
        for line in text.split("\r\n"):
            if line.lower().startswith("sec-websocket-accept:"):
                if line.split(":", 1)[1].strip() != expected:
                    raise ConnectionError("bad Sec-WebSocket-Accept")
                break

    def send_text(self, text):
        payload = text.encode("utf-8")
        header = bytearray([0x81])
        mask = os.urandom(4)
        length = len(payload)
        if length < 126:
            header.append(0x80 | length)
        elif length <= 0xFFFF:
            header.append(0x80 | 126)
            header += length.to_bytes(2, "big")
        else:
            header.append(0x80 | 127)
            header += length.to_bytes(8, "big")
        header += mask
        masked = bytes(payload[i] ^ mask[i % 4] for i in range(length))
        self.sock.sendall(bytes(header) + masked)

    def _read_exact(self, n):
        while len(self.buffer) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise ConnectionError("relay closed the connection")
            self.buffer += chunk
        out, self.buffer = self.buffer[:n], self.buffer[n:]
        return out

    def recv_text(self, timeout):
        """Returns the next text frame, or None when the timeout passes."""
        deadline = time.time() + timeout
        while True:
            remaining = deadline - time.time()
            if remaining <= 0:
                return None
            self.sock.settimeout(remaining)
            try:
                b0, b1 = self._read_exact(2)
            except socket.timeout:
                return None
            opcode = b0 & 0x0F
            masked = b1 & 0x80
            length = b1 & 0x7F
            if length == 126:
                length = int.from_bytes(self._read_exact(2), "big")
            elif length == 127:
                length = int.from_bytes(self._read_exact(8), "big")
            mask = self._read_exact(4) if masked else None
            payload = self._read_exact(length) if length else b""
            if mask:
                payload = bytes(payload[i] ^ mask[i % 4] for i in range(len(payload)))
            if opcode == 0x9:
                self._send_control(0xA, payload)
                continue
            if opcode == 0x8:
                raise ConnectionError("relay closed the connection")
            if opcode == 0x1:
                return payload.decode("utf-8")

    def _send_control(self, opcode, payload):
        header = bytearray([0x80 | opcode])
        mask = os.urandom(4)
        header.append(0x80 | len(payload))
        header += mask
        masked = bytes(payload[i] ^ mask[i % 4] for i in range(len(payload)))
        self.sock.sendall(bytes(header) + masked)

    def close(self):
        try:
            self._send_control(0x8, b"")
        except Exception:
            pass
        try:
            self.sock.close()
        except Exception:
            pass


# ------------------------------------------------------------------- cli


def drain(ws, key, aad, seconds):
    """Print anything the relay was holding for us."""
    found = []
    deadline = time.time() + seconds
    while time.time() < deadline:
        frame = ws.recv_text(max(0.2, deadline - time.time()))
        if frame is None:
            break
        try:
            message = open_frame(key, frame, aad)
        except Exception:
            print("warning: a queued frame did not decrypt", file=sys.stderr)
            continue
        found.append(message)
        print(json.dumps(message, ensure_ascii=False, indent=2))
    return found


def send_audio(ws, key, room, path, chunk=16384, timeout=60.0, verbose=True):
    """Play a voice file on the phone: one say.audio command per chunk.

    The last chunk answers only after the clip has been heard, so its answer is
    the proof it played. The phone keeps nothing afterwards.
    """
    raw = open(path, "rb").read()
    if not raw:
        print("empty audio file", file=sys.stderr)
        return 3
    total = (len(raw) + chunk - 1) // chunk
    clip = uuid.uuid4().hex[:10]
    for index in range(total):
        piece = raw[index * chunk:(index + 1) * chunk]
        request_id = uuid.uuid4().hex[:12]
        request = {
            "id": request_id,
            "ts": int(time.time() * 1000),
            "cmd": "say.audio",
            "args": {
                "id": clip,
                "index": index,
                "total": total,
                "data": _b64e(piece),
            },
        }
        ws.send_text(seal(key, request, room))
        wait = timeout if index == total - 1 else 15.0
        deadline = time.time() + wait
        answer = None
        while time.time() < deadline:
            frame = ws.recv_text(max(0.2, deadline - time.time()))
            if frame is None:
                break
            try:
                message = open_frame(key, frame, room)
            except Exception:
                continue
            if message.get("id") != request_id:
                continue
            answer = message
            break
        if answer is None:
            print("no answer for chunk %d/%d" % (index + 1, total), file=sys.stderr)
            return 3
        if not answer.get("ok"):
            print("chunk %d/%d refused: %s" % (index + 1, total, answer.get("error")),
                  file=sys.stderr)
            return 1
        if verbose and index < total - 1 and (index + 1) % 10 == 0:
            print("sent %d/%d" % (index + 1, total), file=sys.stderr)
    print(json.dumps(answer, ensure_ascii=False, indent=2))
    return 0


def main(argv):
    parser = argparse.ArgumentParser(description="send one command to the phone through the relay")
    parser.add_argument("--relay", required=True, help="wss://host (the deployed worker)")
    parser.add_argument("--secret", default=os.environ.get("INSTINCT_PHONE_SECRET"),
                        help="pairing code from the phone screen (or INSTINCT_PHONE_SECRET)")
    parser.add_argument("--cmd", help="command, e.g. screen.dump")
    parser.add_argument("--audio", help="play this audio file (ogg/opus or wav) on the phone")
    parser.add_argument("--args", default="{}", help="JSON object of arguments")
    parser.add_argument("--timeout", type=float, default=60.0, help="seconds to wait for the answer")
    parser.add_argument("--wait", action="store_true", help="only print held answers, send nothing")
    parser.add_argument("--allow-insecure", action="store_true",
                        help="allow ws:// (local testing only; refused by default)")
    parser.add_argument("--id", help="request id to look for among held answers")
    args = parser.parse_args(argv)

    if not args.secret:
        print("missing --secret (the pairing code shown on the phone)", file=sys.stderr)
        return 3
    if not args.cmd and not args.wait and not args.audio:
        print("missing --cmd", file=sys.stderr)
        return 3

    try:
        payload_args = json.loads(args.args)
        if not isinstance(payload_args, dict):
            raise ValueError
    except ValueError:
        print("--args must be a JSON object", file=sys.stderr)
        return 3

    if args.relay.startswith("ws://") and not args.allow_insecure:
        print("refusing ws:// (unencrypted); use wss:// or pass --allow-insecure for local tests",
              file=sys.stderr)
        return 3
    if not args.relay.startswith("wss://") and not args.relay.startswith("ws://"):
        print("relay url must start with wss://", file=sys.stderr)
        return 3

    try:
        key = derive_key(args.secret)
        room = room_id(args.secret)
        token = auth_token(args.secret)
    except Exception as exc:
        print("bad pairing code: %s" % exc, file=sys.stderr)
        return 3
    url = args.relay.rstrip("/") + "/agent/" + room + "?t=" + token

    ws = WebSocket(url)
    try:
        ws.connect()
    except Exception as exc:
        print("cannot reach the relay: %s" % exc, file=sys.stderr)
        return 3

    try:
        held = drain(ws, key, room, 1.5)
        if args.wait:
            return 0
        if args.audio:
            return send_audio(ws, key, room, args.audio, timeout=args.timeout)
        if args.id:
            for message in held:
                if message.get("id") == args.id:
                    return 0 if message.get("ok") else 1

        request_id = uuid.uuid4().hex[:12]
        request = {
            "id": request_id,
            "ts": int(time.time() * 1000),
            "cmd": args.cmd,
            "args": payload_args,
        }
        ws.send_text(seal(key, request, room))

        deadline = time.time() + args.timeout
        while time.time() < deadline:
            frame = ws.recv_text(max(0.2, deadline - time.time()))
            if frame is None:
                break
            try:
                message = open_frame(key, frame, room)
            except Exception:
                print("warning: a frame did not decrypt", file=sys.stderr)
                continue
            if message.get("id") != request_id:
                # an answer to an earlier run: show it, keep waiting for ours
                print(json.dumps(message, ensure_ascii=False, indent=2))
                continue
            print(json.dumps(message, ensure_ascii=False, indent=2))
            return 0 if message.get("ok") else 1

        print(
            "no answer within %ss. The phone may be offline; the relay holds the "
            "command and the answer will be kept for the next run (use --wait)." % args.timeout,
            file=sys.stderr,
        )
        return 2
    finally:
        ws.close()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
