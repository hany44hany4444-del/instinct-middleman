"""A stand-in for the phone, for testing the relay and the CLI without Android.

It speaks the real protocol: same key derivation, same encrypted frames, same
command shapes and the same timestamp rules as the Kotlin RelayClient.

    python3 selftest/fake_device.py --relay ws://127.0.0.1:8766 --secret <code> --idle 15
"""

import argparse
import json
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "client"))

from instinct_phone import (  # noqa: E402
    WebSocket,
    auth_token,
    derive_key,
    open_frame,
    room_id,
    seal,
)

MAX_AGE_MS = 120_000
MAX_SKEW_MS = 60_000


def answer(request):
    command = request.get("cmd")
    stamp = request.get("ts", 0)
    if not stamp:
        return {"id": request.get("id"), "ok": False, "error": "missing ts"}
    age = int(time.time() * 1000) - int(stamp)
    if age > MAX_AGE_MS:
        return {"id": request.get("id"), "ok": False, "error": "command expired"}
    if age < -MAX_SKEW_MS:
        return {"id": request.get("id"), "ok": False, "error": "timestamp in the future"}
    if command == "ping":
        return {"id": request.get("id"), "ok": True, "result": {"pong": int(time.time() * 1000)}}
    if command == "screen.current":
        return {
            "id": request.get("id"),
            "ok": True,
            "result": {"package": "com.whatsapp", "width": 1080, "height": 2400},
        }
    return {"id": request.get("id"), "ok": False, "error": "unknown command '%s'" % command}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--relay", required=True)
    parser.add_argument("--secret", required=True)
    parser.add_argument("--idle", type=float, default=15.0)
    args = parser.parse_args()

    key = derive_key(args.secret)
    room = room_id(args.secret)
    ws = WebSocket(args.relay.rstrip("/") + "/device/" + room + "?t=" + auth_token(args.secret))
    ws.connect()
    print("[device] connected to room %s" % room, flush=True)

    deadline = time.time() + args.idle
    while time.time() < deadline:
        frame = ws.recv_text(1.0)
        if frame is None:
            continue
        try:
            request = open_frame(key, frame, room)
        except Exception as exc:
            print("[device] undecryptable frame: %s" % exc, flush=True)
            continue
        print("[device] got %s" % json.dumps(request, ensure_ascii=False), flush=True)
        reply = answer(request)
        ws.send_text(seal(key, reply, room))
        print("[device] answered %s" % json.dumps(reply, ensure_ascii=False), flush=True)

    ws.close()
    print("[device] done", flush=True)


if __name__ == "__main__":
    main()
