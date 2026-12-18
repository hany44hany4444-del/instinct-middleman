import base64, hashlib, socket, struct

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def recv_exact(c, n):
    buf = b""
    while len(buf) < n:
        chunk = c.recv(n - len(buf))
        if not chunk:
            raise EOFError
        buf += chunk
    return buf


def read_frame(c):
    b0, b1 = recv_exact(c, 2)
    op = b0 & 0x0F
    masked = b1 & 0x80
    ln = b1 & 0x7F
    if ln == 126:
        ln = struct.unpack(">H", recv_exact(c, 2))[0]
    elif ln == 127:
        ln = struct.unpack(">Q", recv_exact(c, 8))[0]
    mask = recv_exact(c, 4) if masked else None
    data = recv_exact(c, ln) if ln else b""
    if mask:
        data = bytes(data[i] ^ mask[i % 4] for i in range(len(data)))
    return op, data


def frame(op, payload, fin=True):
    head = bytes([(0x80 if fin else 0) | op])
    n = len(payload)
    if n < 126:
        head += bytes([n])
    elif n <= 0xFFFF:
        head += bytes([126]) + struct.pack(">H", n)
    else:
        head += bytes([127]) + struct.pack(">Q", n)
    return head + payload


srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("127.0.0.1", 8765))
srv.listen(1)
print("server listening", flush=True)
c, _ = srv.accept()
c.settimeout(15)
head = b""
while b"\r\n\r\n" not in head:
    head += c.recv(1)
lines = head.decode().split("\r\n")
path = lines[0].split(" ")[1]
key = [l.split(":", 1)[1].strip() for l in lines if l.lower().startswith("sec-websocket-key")][0]
accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
c.sendall(
    (
        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
        f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
    ).encode()
)
print("path:", path, flush=True)

c.sendall(frame(0x9, b"hi"))

seen_pong = False
text = None
while not (seen_pong and text is not None):
    op, data = read_frame(c)
    if op == 0xA:
        seen_pong = True
        print("pong ok", flush=True)
    elif op == 0x1:
        text = data.decode()
        print("client said:", text[:40], flush=True)
    else:
        print("unexpected opcode", op, flush=True)

half = len(text) // 2
c.sendall(frame(0x1, text[:half].encode(), fin=False))
c.sendall(frame(0x0, text[half:].encode(), fin=True))

try:
    op, data = read_frame(c)
    print("closing opcode:", op, flush=True)
except Exception as exc:
    print("closed", exc, flush=True)
c.close()
srv.close()
print("server done", flush=True)
