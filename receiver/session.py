"""Receiver controller: signaling + WebRTC (aiortc) + virtual camera. Runs on the asyncio thread."""
import asyncio
import ipaddress
import logging
import secrets
import time
from urllib.parse import urlencode

from aiortc import RTCConfiguration, RTCIceServer, RTCPeerConnection, RTCSessionDescription
from aiortc.mediastreams import MediaStreamError

import protocol
from audio import AudioPlayer
from signaling import SignalingClient
from vcam import Compositor, VirtualCam

log = logging.getLogger("session")

PRESETS = {
    "720p · 30 fps": (1280, 720, 30),
    "1080p · 30 fps": (1920, 1080, 30),
    "1080p · 60 fps": (1920, 1080, 60),
}


def normalize_server(url: str) -> str:
    url = (url or "").strip().rstrip("/")
    if url.lower().startswith("https://"):
        url = "wss://" + url[8:]
    return url if url.lower().startswith("wss://") else ""


def drop_backlog(track, keep=1):
    """Keep latency low: discard queued frames if we fall behind."""
    q = getattr(track, "_queue", None)
    if q is None:
        return
    try:
        while q.qsize() > keep:
            if q.get_nowait() is None:
                q.put_nowait(None)
                break
    except Exception:
        pass


def route_kind(pc) -> str:
    """Classify the selected ICE path: "LAN", "WAN" (direct internet), "RELAY" or "?"."""
    try:
        for receiver in pc.getReceivers():
            conn = receiver.transport.transport._connection
            pair = conn._nominated.get(1)
            if pair is None:
                continue
            local, remote = pair.local_candidate, pair.remote_candidate
            if "relay" in (local.type, remote.type):
                return "RELAY"
            if ipaddress.ip_address(local.host).is_private and ipaddress.ip_address(remote.host).is_private:
                return "LAN"
            return "WAN"
    except Exception:
        pass
    return "?"


def path_info(pc) -> str:
    """Describe the selected ICE path (LAN / direct internet / relay)."""
    return {
        "LAN": "Local Wi-Fi (LAN)",
        "WAN": "Internet (direct P2P)",
        "RELAY": "Internet (TURN relay)",
    }.get(route_kind(pc), "path unknown")


class Controller:
    def __init__(self, emit):
        self.emit = emit  # emit(name, payload) -> thread-safe UI notification
        self.server = ""
        self.preset = next(iter(PRESETS))
        self.vcam_enabled = True
        self.vcam = VirtualCam()
        self.comp = Compositor()
        self.audio = AudioPlayer()
        self.room = ""
        self.pin = ""
        self.killed = False
        self.client = None
        self.pc = None
        self.control = None   # RTCDataChannel "control" (phone remote control)
        self.remote = None    # last sanitised status packet from the phone
        self.ice_servers = []
        self._sig_task = None
        self._tasks = set()
        self._pc_tasks = set()
        self._video_info = ((0, 0), 0.0)

    # ------------------------------------------------------------ helpers
    def status(self, text, level="info"):
        self.emit("status", (text, level))

    def _spawn(self, coro, bucket=None):
        task = asyncio.ensure_future(coro)
        for b in (self._tasks, bucket):
            if b is not None:
                b.add(task)
                task.add_done_callback(b.discard)
        return task

    def phase(self, name):
        """idle | waiting | paired | streaming — drives the dashboard hints and tray menu."""
        self.emit("phase", name)

    # ------------------------------------------------------------ lifecycle
    async def boot(self):
        await self.open_vcam()
        await self.start_session()

    async def open_vcam(self):
        if not self.vcam_enabled:
            self.vcam.close()
            self.emit("vcam", "Virtual camera: off")
            self.emit("vcam_on", False)
            return
        w, h, fps = PRESETS[self.preset]
        self.emit("vcam", await asyncio.to_thread(self.vcam.open, w, h, fps))
        self.emit("vcam_on", self.vcam.active)

    async def start_session(self):
        await self._stop_signaling()
        await self._close_pc()
        self.killed = False
        if not self.server:
            self.emit("session", None)
            self.phase("idle")
            self.status("Enter your wss:// signaling server URL in Settings.", "warn")
            return
        self.room = secrets.token_urlsafe(16)  # 128-bit, single-use
        self.pin = f"{secrets.randbelow(1_000_000):06d}"
        uri = "securecam://pair?" + urlencode({"s": self.server, "r": self.room, "p": self.pin})
        self.emit("session", {"room": self.room, "pin": self.pin, "uri": uri})
        self.phase("waiting")
        self.status("Connecting to signaling server…")
        self.client = SignalingClient(self.server, self.room, self.pin, self._on_signal)
        self._sig_task = asyncio.ensure_future(self._run_signaling(self.client))

    async def _run_signaling(self, client):
        reason = await client.run()
        if client is not self.client or self.killed:
            return
        await self._close_pc()
        self.phase("waiting")
        self.status(f"Session ended ({reason}). Creating a new one…", "warn")
        await asyncio.sleep(1.0)
        if client is self.client and not self.killed:
            self._spawn(self.start_session())

    async def _stop_signaling(self):
        client, self.client = self.client, None
        task, self._sig_task = self._sig_task, None
        if client is not None:
            await client.stop(bye=True)  # tells the server to destroy the room
        if task is not None and task is not asyncio.current_task():
            task.cancel()
            try:
                await task
            except BaseException:
                pass

    async def kill(self):
        """Kill switch: destroy the room, drop the stream, blank the virtual camera."""
        self.killed = True
        if self.send_command("disconnect"):
            await asyncio.sleep(0.15)  # let the phone show "Disconnected" before the room disappears
        await self._stop_signaling()
        await self._close_pc()
        self.emit("session", None)
        self.phase("idle")
        self.status("Disconnected (kill switch). Press “New session” to pair again.", "warn")

    async def shutdown(self):
        await self.kill()
        self.vcam.close()
        self.audio.close()

    async def set_server(self, url):
        self.server = url
        await self.start_session()

    async def set_vcam_enabled(self, on):
        self.vcam_enabled = on
        await self.open_vcam()

    async def set_preset(self, name):
        if name in PRESETS:
            self.preset = name
            await self.open_vcam()

    # ------------------------------------------------------------ signaling events
    async def _on_signal(self, msg):
        kind = msg.get("type")
        if kind == "joined":
            self.ice_servers = self._parse_ice(msg.get("iceServers") or [])
            self.status("Ready. Scan the QR code with the SecureCam Android app.", "ok")
        elif kind == "peer-joined":
            self.phase("paired")
            self.status("Phone paired — negotiating…")
        elif kind == "peer-left":
            await self._close_pc()
            self.phase("waiting")
            self.status("Phone disconnected. Waiting up to 30 s for it to return…", "warn")
        elif kind == "signal":
            data = msg.get("data") or {}
            if data.get("kind") == "offer" and isinstance(data.get("sdp"), str):
                await self._answer(data["sdp"])
        elif kind == "_offline":
            self.status("Network down — reconnecting…", "warn")
        elif kind == "closed":
            log.info("room closed: %s", msg.get("reason"))
        elif kind == "error":
            self.status(f"Signaling error: {msg.get('code')}", "err")

    @staticmethod
    def _parse_ice(items):
        out = []
        for s in items:
            try:
                out.append(RTCIceServer(urls=s["urls"], username=s.get("username"), credential=s.get("credential")))
            except Exception:
                log.warning("bad ICE server entry: %r", s)
        return out

    # ------------------------------------------------------------ WebRTC
    async def _answer(self, sdp):
        await self._close_pc()
        try:
            pc = RTCPeerConnection(RTCConfiguration(iceServers=self.ice_servers))
            self.pc = pc

            @pc.on("track")
            def on_track(track):
                if track.kind == "video":
                    self._spawn(self._pump_video(pc, track), self._pc_tasks)
                else:
                    self._spawn(self._pump_audio(track), self._pc_tasks)

            @pc.on("datachannel")
            def on_datachannel(channel):
                if channel.label == protocol.CHANNEL_LABEL and pc is self.pc:
                    self._attach_control(pc, channel)

            @pc.on("connectionstatechange")
            async def on_state():
                if pc is not self.pc:
                    return
                if pc.connectionState == "connected":
                    self.phase("streaming")
                    self.status("Streaming", "ok")
                    self._spawn(self._stats_loop(pc), self._pc_tasks)
                elif pc.connectionState in ("failed", "closed"):
                    self.phase("waiting")
                    self.status("Stream lost — waiting for the phone to reconnect…", "warn")

            await pc.setRemoteDescription(RTCSessionDescription(sdp=sdp, type="offer"))
            await pc.setLocalDescription(await pc.createAnswer())
            await self.client.send(
                {"type": "signal", "data": {"kind": "answer", "sdp": pc.localDescription.sdp}}
            )
        except Exception as exc:
            log.exception("negotiation failed")
            self.status(f"Negotiation failed: {exc}", "err")

    # ------------------------------------------------------------ remote control (DataChannel "control")
    def _attach_control(self, pc, channel):
        self.control = channel

        def opened():
            if self.control is channel:
                self.emit("control", True)

        @channel.on("message")
        def on_message(message):
            if self.control is not channel:
                return
            status = protocol.parse_status(message) if isinstance(message, str) else None
            if status is None:
                return  # ignore malformed / unknown packets
            self.remote = status
            self.emit("remote", status)

        @channel.on("close")
        def on_close():
            if self.control is channel:
                self.control = None
                self.remote = None
                self.emit("control", False)
                self.emit("remote", None)

        @channel.on("open")
        def on_open():
            opened()

        # A channel announced by the remote side is normally already open.
        if channel.readyState == "open":
            opened()

    def send_command(self, cmd, value=None) -> bool:
        """Send one command to the phone. Returns False if the control channel is not open."""
        channel = self.control
        if channel is None or channel.readyState != "open":
            return False
        try:
            channel.send(protocol.build_command(cmd, value))
            return True
        except ValueError as exc:
            log.warning("refusing to send invalid command: %s", exc)
            return False
        except Exception:
            log.exception("control send failed")
            return False

    async def command(self, cmd, value=None):
        if not self.send_command(cmd, value):
            self.status("Phone control is not connected yet.", "warn")

    async def _close_pc(self):
        pc, self.pc = self.pc, None
        had_control = self.control is not None
        self.control = None
        self.remote = None
        if had_control:
            self.emit("control", False)
        self.emit("remote", None)
        for task in list(self._pc_tasks):
            task.cancel()
        self._pc_tasks.clear()
        if pc is not None:
            try:
                await pc.close()
            except Exception:
                log.exception("pc.close failed")
        self.vcam.push_black()  # never leave the last frame frozen in Zoom/Teams
        self.emit("preview", None)
        self.emit("stats", None)

    async def _pump_video(self, pc, track):
        frames, t0, fps, last_prev = 0, time.monotonic(), 0.0, 0.0
        try:
            while pc is self.pc:
                frame = await track.recv()
                drop_backlog(track)
                now = time.monotonic()
                if self.vcam_enabled and self.vcam.active:
                    self.vcam.push(self.comp.compose(frame, self.vcam.width, self.vcam.height))
                if now - last_prev > 0.05:
                    last_prev = now
                    pw = 640
                    ph = max(2, round(pw * frame.height / frame.width) // 2 * 2)
                    self.emit("preview", frame.reformat(width=pw, height=ph, format="rgb24").to_ndarray())
                frames += 1
                if now - t0 >= 1.0:
                    fps, frames, t0 = frames / (now - t0), 0, now
                    self._video_info = ((frame.width, frame.height), fps)
        except (MediaStreamError, asyncio.CancelledError):
            pass
        except Exception:
            log.exception("video pump crashed")

    async def _pump_audio(self, track):
        try:
            while True:
                self.audio.push(await track.recv())
        except (MediaStreamError, asyncio.CancelledError):
            pass
        except Exception:
            log.exception("audio pump crashed")

    async def _stats_loop(self, pc):
        try:
            while pc is self.pc and pc.connectionState == "connected":
                (w, h), fps = self._video_info
                self.emit("stats", {"w": w, "h": h, "fps": fps, "route": route_kind(pc), "path": path_info(pc)})
                await asyncio.sleep(1.0)
        except asyncio.CancelledError:
            pass
