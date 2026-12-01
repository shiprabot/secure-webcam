"""JSON protocol for the WebRTC DataChannel named "control" (no Qt / aiortc dependencies).

PC -> phone   {"cmd": "switch_camera" | "toggle_flash" | "toggle_audio" | "reconnect" | "disconnect"}
              {"cmd": "set_resolution", "value": "720p" | "1080p"}
phone -> PC   {"type": "status", "activeCamera": "front"|"rear", "flashOn": bool, "flashAvailable": bool,
               "audioMuted": bool, "resolution": "720p"|"1080p", "fps": int, "batteryLevel": 0-100,
               "charging": bool, "latencyMs": int, "bitrateKbps": int}
"""
import json

CHANNEL_LABEL = "control"
MAX_MESSAGE_CHARS = 2048
COMMANDS = ("switch_camera", "toggle_flash", "toggle_audio", "set_resolution", "reconnect", "disconnect")
RESOLUTIONS = ("720p", "1080p")


def build_command(cmd, value=None) -> str:
    """Serialise a command; raises ValueError for anything the phone would reject."""
    if cmd not in COMMANDS:
        raise ValueError(f"unknown command: {cmd!r}")
    msg = {"cmd": cmd}
    if cmd == "set_resolution":
        if value not in RESOLUTIONS:
            raise ValueError(f"bad resolution: {value!r}")
        msg["value"] = value
    return json.dumps(msg, separators=(",", ":"))


def _int(v, lo, hi, default):
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return default
    return max(lo, min(hi, int(v)))


def parse_status(text):
    """Validate a status packet from the phone. Returns a sanitised dict, or None if malformed."""
    if not isinstance(text, str) or not 0 < len(text) <= MAX_MESSAGE_CHARS:
        return None
    try:
        obj = json.loads(text)
    except ValueError:
        return None
    if not isinstance(obj, dict) or obj.get("type") != "status":
        return None
    camera = obj.get("activeCamera")
    res = obj.get("resolution")
    return {
        "activeCamera": camera if camera in ("front", "rear") else None,
        "flashOn": obj.get("flashOn") is True,
        "flashAvailable": obj.get("flashAvailable") is True,
        "audioMuted": obj.get("audioMuted") is True,
        "resolution": res if res in RESOLUTIONS else None,
        "fps": _int(obj.get("fps"), 0, 240, 0),
        "batteryLevel": _int(obj.get("batteryLevel"), 0, 100, -1),
        "charging": obj.get("charging") is True,
        "latencyMs": _int(obj.get("latencyMs"), -1, 60_000, -1),
        "bitrateKbps": _int(obj.get("bitrateKbps"), 0, 1_000_000, 0),
    }
