"""Negative checks against the local relay: the things that must be refused.

    python3 selftest/negative_checks.py --relay ws://127.0.0.1:8766 --secret <code>

Checks, in order:
  1. connecting with no token        -> relay answers 403
  2. connecting with a forged token  -> relay answers 403
  3. a command with no timestamp     -> the phone refuses it
  4. a command older than 2 minutes  -> the phone refuses it

Needs the fake device to be running for checks 3 and 4.
"""

import argparse
import socket
import sys
import time

sys.path.insert(0, "client")

from instinct_phone import WebSocket, auth_token, derive_key, open_frame, room_id, seal


def http_status_for(host, port, path):
    sock = socket.create_connection((host, port), timeout=5)
    sock.sendall(
        (
            "GET %s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            "Sec-WebSocket-Key: AAAAAAAAAAAAAAAAAAAAAA==\r\nSec-WebSocket-Version: 13\r\n\r\n"
        ).encode()
        % (path.encode(), host.encode())
    )
    data = sock.recv(200).decode("latin-1", "replace")
    sock.close()
    return data.split(" ")[1] if " " in data else "none"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--relay", default="ws://127.0.0.1:8766")
    parser.add_argument("--secret", required=True)
    args = parser.parse_args()

    host_port = args.relay.split("://", 1)[1]
    host, _, port = host_port.partition(":")
    port = int(port or 80)

    key = derive_key(args.secret)
    room = room_id(args.secret)
    token = auth_token(args.secret)
    failures = 0

    code = http_status_for(host, port, "/agent/%s" % room)
    print("1) no token      -> %s %s" % (code, "OK" if code == "403" else "FAIL"))
    failures += 0 if code == "403" else 1

    code = http_status_for(host, port, "/agent/%s?t=forgedforged" % room)
    print("2) forged token  -> %s %s" % (code, "OK" if code == "403" else "FAIL"))
    failures += 0 if code == "403" else 1

    ws = WebSocket(args.relay.rstrip("/") + "/agent/" + room + "?t=" + token)
    ws.connect()

    ws.send_text(seal(key, {"id": "no-ts", "cmd": "ping", "args": {}}, room))
    reply = open_frame(key, ws.recv_text(5) or "", room)
    ok = reply.get("ok") is False and reply.get("error") == "missing ts"
    print("3) no timestamp  -> %s %s" % (reply.get("error"), "OK" if ok else "FAIL"))
    failures += 0 if ok else 1

    old = int(time.time() * 1000) - 300_000
    ws.send_text(seal(key, {"id": "old", "ts": old, "cmd": "ping", "args": {}}, room))
    reply = open_frame(key, ws.recv_text(5) or "", room)
    ok = reply.get("ok") is False and reply.get("error") == "command expired"
    print("4) stale command -> %s %s" % (reply.get("error"), "OK" if ok else "FAIL"))
    failures += 0 if ok else 1

    ws.close()
    print("FAILURES: %d" % failures)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
