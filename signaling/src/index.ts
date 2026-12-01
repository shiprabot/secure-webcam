/**
 * SecureCam signaling server (Cloudflare Workers + Durable Objects).
 * Relays SDP only. Never sees media. Room state lives in memory and is destroyed
 * when the session ends, times out, or someone fails the PIN too many times.
 */

export interface Env {
  ROOMS: DurableObjectNamespace;
  STUN_URLS?: string;
  TURN_URLS?: string;
  TURN_USERNAME?: string;
  TURN_CREDENTIAL?: string;
  CF_TURN_KEY_ID?: string;
  CF_TURN_API_TOKEN?: string;
  ALLOW_INSECURE?: string;
}

type Role = "receiver" | "sender";
interface Peer { ws: WebSocket; role: Role; lastSeen: number }

const MAX_MSG = 64 * 1024;
const AUTH_TIMEOUT_MS = 10_000;
const SWEEP_MS = 15_000;
const STALE_MS = 45_000;
const GRACE_MS = 30_000;
const LOBBY_MS = 10 * 60_000;
const MAX_SESSION_MS = 12 * 3600_000;
const MAX_FAILED_PINS = 5;

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    if (url.pathname === "/" || url.pathname === "/health") {
      return new Response("securecam signaling ok\n", { status: 200 });
    }
    const m = url.pathname.match(/^\/ws\/([A-Za-z0-9_-]{22,64})$/);
    if (!m) return new Response("Not found", { status: 404 });
    if (url.protocol !== "https:" && env.ALLOW_INSECURE !== "1") {
      return new Response("WSS (TLS) required", { status: 400 });
    }
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("Expected WebSocket", { status: 426 });
    }
    const stub = env.ROOMS.get(env.ROOMS.idFromName(m[1]));
    return stub.fetch(request);
  },
};

export class Room {
  private peers: { receiver?: Peer; sender?: Peer } = {};
  private roomId = "";
  private pinHash: string | null = null;
  private failedPins = 0;
  private destroyed = false;
  private everPaired = false;
  private graceTimer: ReturnType<typeof setTimeout> | null = null;
  private lobbyTimer: ReturnType<typeof setTimeout> | null = null;
  private sessionTimer: ReturnType<typeof setTimeout> | null = null;
  private sweeper: ReturnType<typeof setInterval> | null = null;
  private timersStarted = false;

  constructor(_state: DurableObjectState, private env: Env) {}

  async fetch(request: Request): Promise<Response> {
    if (this.destroyed) return new Response("Room closed", { status: 410 });
    this.roomId = new URL(request.url).pathname.split("/").pop() ?? "";
    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    server.accept();
    this.attach(server);
    return new Response(null, { status: 101, webSocket: client });
  }

  private attach(ws: WebSocket) {
    let peer: Peer | null = null;
    let authing = false;

    const authTimer = setTimeout(() => {
      if (!peer) {
        this.send(ws, { type: "error", code: "auth_timeout" });
        safeClose(ws, 1008, "auth timeout");
      }
    }, AUTH_TIMEOUT_MS);

    ws.addEventListener("message", async (ev: MessageEvent) => {
      const raw = ev.data;
      if (typeof raw !== "string" || raw.length > MAX_MSG) return safeClose(ws, 1009, "bad message");
      let msg: any;
      try { msg = JSON.parse(raw); } catch { return safeClose(ws, 1007, "bad json"); }
      if (!msg || typeof msg !== "object") return safeClose(ws, 1007, "bad json");

      if (!peer) {
        if (authing) return;
        authing = true;
        const p = await this.authenticate(ws, msg);
        authing = false;
        if (p) { peer = p; clearTimeout(authTimer); }
        return;
      }

      peer.lastSeen = Date.now();
      switch (msg.type) {
        case "ping":
          this.send(ws, { type: "pong" });
          break;
        case "signal": {
          const other = this.other(peer.role);
          if (other && msg.data && typeof msg.data === "object") {
            this.send(other.ws, { type: "signal", data: msg.data });
          }
          break;
        }
        case "bye":
          this.destroy("bye");
          break;
      }
    });

    const gone = () => {
      clearTimeout(authTimer);
      if (peer) this.onLeave(peer);
    };
    ws.addEventListener("close", gone);
    ws.addEventListener("error", gone);
  }

  private async authenticate(ws: WebSocket, msg: any): Promise<Peer | null> {
    if (msg.type !== "create" && msg.type !== "join") return this.reject(ws, "bad_request");
    const role: Role = msg.type === "create" ? "receiver" : "sender";
    const pin = typeof msg.pin === "string" ? msg.pin : "";
    if (!/^\d{6}$/.test(pin)) return this.reject(ws, "bad_pin_format");
    if (this.destroyed) return this.reject(ws, "closed");

    const hash = await sha256Hex(`${this.roomId}:${pin}`);
    if (this.destroyed) return this.reject(ws, "closed");

    if (role === "receiver" && this.pinHash === null) {
      this.pinHash = hash; // first receiver defines the PIN for this room
      this.startTimers();
    } else if (this.pinHash === null) {
      return this.reject(ws, "no_such_room");
    } else if (!timingSafeEqual(hash, this.pinHash)) {
      this.failedPins++;
      if (this.failedPins >= MAX_FAILED_PINS) {
        this.reject(ws, "too_many_attempts");
        this.destroy("too_many_attempts");
        return null;
      }
      return this.reject(ws, "bad_pin");
    }

    if (this.peers[role]) return this.reject(ws, "room_full"); // 1-to-1 only

    const iceServers = await this.iceServers();
    if (this.destroyed) return this.reject(ws, "closed");
    if (this.peers[role]) return this.reject(ws, "room_full");

    const peer: Peer = { ws, role, lastSeen: Date.now() };
    this.peers[role] = peer;
    const other = this.other(role);
    if (other) {
      this.everPaired = true;
      if (this.lobbyTimer) { clearTimeout(this.lobbyTimer); this.lobbyTimer = null; }
    }
    this.send(ws, { type: "joined", role, peerPresent: !!other, iceServers });
    if (other) this.send(other.ws, { type: "peer-joined" });
    return peer;
  }

  private reject(ws: WebSocket, code: string): null {
    this.send(ws, { type: "error", code });
    safeClose(ws, 1008, code);
    return null;
  }

  private other(role: Role): Peer | undefined {
    return role === "receiver" ? this.peers.sender : this.peers.receiver;
  }

  private onLeave(peer: Peer) {
    if (this.peers[peer.role] !== peer) return;
    delete this.peers[peer.role];
    const other = this.other(peer.role);
    if (other) this.send(other.ws, { type: "peer-left" });
    safeClose(peer.ws, 1000, "left");
    if (this.destroyed) return;
    if (this.graceTimer) clearTimeout(this.graceTimer);
    this.graceTimer = setTimeout(() => {
      this.graceTimer = null;
      const missing = !this.peers.receiver || (this.everPaired && !this.peers.sender);
      if (missing) this.destroy("peer_timeout");
    }, GRACE_MS);
  }

  private startTimers() {
    if (this.timersStarted) return;
    this.timersStarted = true;
    this.lobbyTimer = setTimeout(() => { if (!this.everPaired) this.destroy("lobby_timeout"); }, LOBBY_MS);
    this.sessionTimer = setTimeout(() => this.destroy("session_expired"), MAX_SESSION_MS);
    this.sweeper = setInterval(() => {
      const now = Date.now();
      for (const p of [this.peers.receiver, this.peers.sender]) {
        if (p && now - p.lastSeen > STALE_MS) { safeClose(p.ws, 1001, "stale"); this.onLeave(p); }
      }
    }, SWEEP_MS);
  }

  private destroy(reason: string) {
    if (this.destroyed) return;
    this.destroyed = true;
    for (const p of [this.peers.receiver, this.peers.sender]) {
      if (p) { this.send(p.ws, { type: "closed", reason }); safeClose(p.ws, 1000, reason); }
    }
    this.peers = {};
    this.pinHash = null;
    for (const t of [this.graceTimer, this.lobbyTimer, this.sessionTimer]) if (t) clearTimeout(t);
    if (this.sweeper) clearInterval(this.sweeper);
    this.graceTimer = this.lobbyTimer = this.sessionTimer = null;
    this.sweeper = null;
  }

  private send(ws: WebSocket, obj: unknown) {
    try { ws.send(JSON.stringify(obj)); } catch { /* socket already closed */ }
  }

  private async iceServers(): Promise<Array<Record<string, unknown>>> {
    const e = this.env;
    const list: Array<Record<string, unknown>> = [];
    const stun = (e.STUN_URLS ?? "stun:stun.cloudflare.com:3478,stun:stun.l.google.com:19302")
      .split(",").map((s) => s.trim()).filter(Boolean);
    if (stun.length) list.push({ urls: stun });

    if (e.TURN_URLS && e.TURN_USERNAME && e.TURN_CREDENTIAL) {
      list.push({
        urls: e.TURN_URLS.split(",").map((s) => s.trim()).filter(Boolean),
        username: e.TURN_USERNAME,
        credential: e.TURN_CREDENTIAL,
      });
    }
    if (e.CF_TURN_KEY_ID && e.CF_TURN_API_TOKEN) {
      try {
        const r = await fetch(
          `https://rtc.live.cloudflare.com/v1/turn/keys/${e.CF_TURN_KEY_ID}/credentials/generate`,
          {
            method: "POST",
            headers: { Authorization: `Bearer ${e.CF_TURN_API_TOKEN}`, "Content-Type": "application/json" },
            body: JSON.stringify({ ttl: 12 * 3600 }),
          },
        );
        if (r.ok) {
          const j = (await r.json()) as { iceServers?: unknown };
          const s = j.iceServers;
          if (Array.isArray(s)) list.push(...(s as Array<Record<string, unknown>>));
          else if (s && typeof s === "object") list.push(s as Record<string, unknown>);
        }
      } catch { /* TURN is optional */ }
    }
    return list;
  }
}

async function sha256Hex(s: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function timingSafeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return d === 0;
}

function safeClose(ws: WebSocket, code: number, reason: string) {
  try { ws.close(code, reason); } catch { /* already closed */ }
}
