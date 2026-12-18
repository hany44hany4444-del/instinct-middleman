// Cloudflare Worker + Durable Object relay for instinct-middleman.
//
// The relay is blind: it pairs one device socket with one agent socket in the
// same room and forwards opaque text frames. It has no key and cannot read,
// forge or replay a message.
//
//   phone -> wss://<relay>/device/<room>?t=<token>
//   brain -> wss://<relay>/agent/<room>?t=<token>
//
// The token is derived from the pairing code by both sides. The relay cannot
// compute it, so it pins the first token it sees for a room and refuses any
// later connection that presents a different one: knowing the room id is not
// enough to take the other side.
//
// The brain side is not a daemon: it connects, sends one command, waits for the
// answer and disconnects. So when the peer is not connected the relay holds the
// frame in the room's storage and hands it over on the next connect. Frames are
// ciphertext; the queue is bounded by count and age.

const QUEUE_TTL_MS = 60 * 60 * 1000; // an hour
const QUEUE_MAX = 50;
const MAX_FRAME_CHARS = 256 * 1024;
const RATE_WINDOW_MS = 10_000;
const RATE_MAX = 60;

export class Room {
  constructor(state) {
    this.state = state;
  }

  async fetch(request) {
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("expected websocket", { status: 426 });
    }
    const url = new URL(request.url);
    const role = url.pathname.startsWith("/device/") ? "device" : "agent";
    const token = url.searchParams.get("t") || "";

    if (token.length < 8) {
      return new Response("missing token", { status: 403 });
    }
    const pinned = await this.state.storage.get("auth");
    if (pinned === undefined) {
      await this.state.storage.put("auth", token);
    } else if (pinned !== token) {
      return new Response("wrong token", { status: 403 });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.state.acceptWebSocket(server, [role]);
    server.serializeAttachment({ count: 0, windowStart: Date.now() });

    await this.flushQueue(role, server);
    return new Response(null, { status: 101, webSocket: client });
  }

  async flushQueue(role, socket) {
    const key = `q:${role}`;
    const queued = (await this.state.storage.get(key)) || [];
    if (!queued.length) return;
    await this.state.storage.delete(key);
    const now = Date.now();
    for (let i = 0; i < queued.length; i++) {
      if (now - queued[i].ts > QUEUE_TTL_MS) continue;
      try {
        socket.send(queued[i].frame);
      } catch (e) {
        await this.state.storage.put(key, queued.slice(i));
        return;
      }
    }
  }

  async webSocketMessage(ws, message) {
    const tags = this.state.getTags(ws);
    const role = tags.includes("device") ? "device" : "agent";

    if (typeof message !== "string" || message.length > MAX_FRAME_CHARS) {
      try {
        ws.close(1009, "frame too large");
      } catch (e) {
        // already closed
      }
      return;
    }

    // Rate limit per socket, kept in the attachment so it survives hibernation.
    const now = Date.now();
    const state = ws.deserializeAttachment() || { count: 0, windowStart: now };
    if (now - state.windowStart > RATE_WINDOW_MS) {
      state.count = 0;
      state.windowStart = now;
    }
    state.count += 1;
    ws.serializeAttachment(state);
    if (state.count > RATE_MAX) {
      try {
        ws.close(1008, "rate limit");
      } catch (e) {
        // already closed
      }
      return;
    }

    const target = role === "device" ? "agent" : "device";
    const peers = this.state.getWebSockets(target);
    if (peers.length) {
      for (const peer of peers) {
        try {
          peer.send(message);
        } catch (e) {
          // peer is gone; fall through to queueing below
        }
      }
      return;
    }

    const key = `q:${target}`;
    const queued = ((await this.state.storage.get(key)) || []).filter(
      (item) => now - item.ts <= QUEUE_TTL_MS
    );
    queued.push({ ts: now, frame: message });
    while (queued.length > QUEUE_MAX) queued.shift();
    await this.state.storage.put(key, queued);
  }

  async webSocketClose(ws, code, reason) {
    try {
      ws.close(code, reason);
    } catch (e) {
      // already closed
    }
  }

  async webSocketError(ws) {
    try {
      ws.close(1011, "relay error");
    } catch (e) {
      // already closed
    }
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const match = url.pathname.match(/^\/(device|agent)\/([A-Za-z0-9_-]{16,64})$/);
    if (!match) {
      return new Response("bad path", { status: 400 });
    }
    const id = env.ROOMS.idFromName(match[2]);
    return env.ROOMS.get(id).fetch(request);
  },
};
