"""Receiver-side signaling client with automatic reconnect (WSS only)."""
import asyncio
import json
import logging

import websockets

log = logging.getLogger("signaling")


def _http_status(exc):
    for obj in (exc, getattr(exc, "response", None)):
        code = getattr(obj, "status_code", None)
        if code:
            return code
    return None


class SignalingClient:
    def __init__(self, server, room_id, pin, on_message):
        self.server = server.rstrip("/")
        self.room_id = room_id
        self.pin = pin
        self.on_message = on_message
        self._ws = None
        self._stop = False

    async def run(self) -> str:
        """Runs until the room is over. Returns a reason string."""
        url = f"{self.server}/ws/{self.room_id}"
        backoff = 1.0
        while not self._stop:
            try:
                async with websockets.connect(
                    url, open_timeout=10, ping_interval=None, max_size=1 << 17
                ) as ws:
                    self._ws = ws
                    await ws.send(json.dumps({"type": "create", "pin": self.pin}))
                    hb = asyncio.create_task(self._heartbeat(ws))
                    try:
                        async for raw in ws:
                            try:
                                msg = json.loads(raw)
                            except ValueError:
                                continue
                            backoff = 1.0
                            kind = msg.get("type")
                            if kind == "closed":
                                await self.on_message(msg)
                                return msg.get("reason") or "closed"
                            if kind == "error":
                                await self.on_message(msg)
                                return "error:" + str(msg.get("code"))
                            await self.on_message(msg)
                    finally:
                        hb.cancel()
                        self._ws = None
            except (OSError, asyncio.TimeoutError, websockets.exceptions.WebSocketException) as exc:
                if _http_status(exc) in (404, 410):
                    return "closed"
                log.warning("signaling connection problem: %s", exc)
            if self._stop:
                break
            await self.on_message({"type": "_offline"})
            await asyncio.sleep(backoff)
            backoff = min(backoff * 2, 10.0)
        return "stopped"

    async def _heartbeat(self, ws):
        try:
            while True:
                await asyncio.sleep(15)
                await ws.send('{"type":"ping"}')
        except Exception:
            pass

    async def send(self, obj):
        ws = self._ws
        if ws is not None:
            await ws.send(json.dumps(obj))

    async def stop(self, bye=True):
        self._stop = True
        ws = self._ws
        if ws is not None:
            try:
                if bye:
                    await ws.send('{"type":"bye"}')
                await ws.close()
            except Exception:
                pass
