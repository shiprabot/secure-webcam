"""SecureCam Receiver entry point.

    SecureCamReceiver.exe              open the dashboard
    SecureCamReceiver.exe --minimized  start hidden in the system tray (used by "Start with Windows")
    SecureCamReceiver.exe --selftest   headless smoke test used by CI; exit code 0 = healthy
"""
import asyncio
import logging
import os
import sys
import threading

SELFTEST = "--selftest" in sys.argv
if SELFTEST:
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")  # must be set before Qt loads

from PySide6.QtCore import QSettings
from PySide6.QtNetwork import QLocalServer, QLocalSocket
from PySide6.QtWidgets import QApplication

import autostart
import protocol
from resources import load_icon, missing_assets
from session import PRESETS, Controller, normalize_server
from ui import Bridge, MainWindow, PairDialog, SettingsDialog

APP_ID = "SecureCam.Receiver"
INSTANCE_NAME = "SecureCamReceiver-single-instance"


def setup_logging():
    base = os.path.join(os.environ.get("LOCALAPPDATA", os.path.expanduser("~")), "SecureCam")
    os.makedirs(base, exist_ok=True)
    logging.basicConfig(
        level=logging.INFO,
        filename=os.path.join(base, "receiver.log"),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    return base


def default_server() -> str:
    env = os.environ.get("SIGNALING_URL", "")
    if env:
        return normalize_server(env)
    path = os.path.join(getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__))), "default_server.txt")
    try:
        with open(path, encoding="utf-8") as fh:
            return normalize_server(fh.read())
    except OSError:
        return ""


class Runner:
    """Owns the asyncio loop on a background thread."""

    def __init__(self):
        self.loop = asyncio.new_event_loop()
        threading.Thread(target=self._run, daemon=True).start()

    def _run(self):
        asyncio.set_event_loop(self.loop)
        self.loop.run_forever()

    def submit(self, coro):
        return asyncio.run_coroutine_threadsafe(coro, self.loop)


class Api:
    """What the UI calls; every call hops onto the asyncio thread."""

    def __init__(self, runner, ctrl, settings):
        self.r, self.c, self.s = runner, ctrl, settings

    def new_session(self):
        self.r.submit(self.c.start_session())

    def kill(self):
        self.r.submit(self.c.kill())

    def set_server(self, url):
        self.r.submit(self.c.set_server(normalize_server(url)))

    def set_vcam(self, on):
        self.r.submit(self.c.set_vcam_enabled(bool(on)))

    def set_preset(self, name):
        self.r.submit(self.c.set_preset(name))

    def set_audio(self, on):
        self.c.audio.enabled = bool(on)

    def command(self, cmd, value=None):
        """Remote-control the phone over the DataChannel."""
        self.r.submit(self.c.command(cmd, value))

    def quit(self):
        try:
            self.r.submit(self.c.shutdown()).result(timeout=4)
        except Exception:
            pass


def set_taskbar_identity():
    """Gives the process its own taskbar identity so the SecureCam icon is shown (not python's)."""
    if sys.platform != "win32":
        return
    try:
        import ctypes

        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(APP_ID)
    except Exception:
        pass


def claim_single_instance():
    """Returns a QLocalServer if we are the first instance, or None after asking the running one to show itself."""
    sock = QLocalSocket()
    sock.connectToServer(INSTANCE_NAME)
    if sock.waitForConnected(300):
        sock.write(b"show")
        sock.flush()
        sock.waitForBytesWritten(300)
        sock.disconnectFromServer()
        return None
    QLocalServer.removeServer(INSTANCE_NAME)  # stale socket from a crashed run
    server = QLocalServer()
    server.listen(INSTANCE_NAME)
    return server


# ---------------------------------------------------------------------- self test
async def _control_loopback() -> None:
    """Two real aiortc peers: phone-like offerer creates "control"; our Controller must receive its
    status packet, then deliver a command back."""
    from aiortc import RTCPeerConnection, RTCSessionDescription

    events = []
    ctrl = Controller(lambda name, payload: events.append((name, payload)))
    phone, pc = RTCPeerConnection(), RTCPeerConnection()
    received = asyncio.get_running_loop().create_future()
    status = (
        '{"type":"status","activeCamera":"rear","flashOn":true,"flashAvailable":true,"audioMuted":false,'
        '"resolution":"1080p","fps":30,"batteryLevel":87,"charging":false,"latencyMs":12,"bitrateKbps":3400}'
    )
    channel = phone.createDataChannel(protocol.CHANNEL_LABEL, ordered=True)

    @channel.on("open")
    def _open():
        channel.send(status)

    @channel.on("message")
    def _msg(message):
        if not received.done():
            received.set_result(message)

    @pc.on("datachannel")
    def _dc(ch):
        if ch.label == protocol.CHANNEL_LABEL:
            ctrl._attach_control(pc, ch)

    try:
        await phone.setLocalDescription(await phone.createOffer())
        await pc.setRemoteDescription(RTCSessionDescription(phone.localDescription.sdp, "offer"))
        await pc.setLocalDescription(await pc.createAnswer())
        await phone.setRemoteDescription(RTCSessionDescription(pc.localDescription.sdp, "answer"))

        for _ in range(200):  # up to 20 s for status to arrive
            if any(n == "remote" and p for n, p in events):
                break
            await asyncio.sleep(0.1)
        remote = next((p for n, p in events if n == "remote" and p), None)
        assert remote and remote["activeCamera"] == "rear" and remote["batteryLevel"] == 87, f"status not received: {events}"
        assert ("control", True) in events, "control-open event missing"

        assert ctrl.send_command("set_resolution", "720p"), "send_command failed"
        got = await asyncio.wait_for(received, 10)
        assert got == '{"cmd":"set_resolution","value":"720p"}', f"unexpected command on the wire: {got!r}"
    finally:
        await phone.close()
        await pc.close()


def run_selftest() -> int:
    problems = []
    base = setup_logging()

    def check(name, fn):
        try:
            fn()
            print(f"ok   {name}")
        except Exception as exc:  # noqa: BLE001
            problems.append(f"{name}: {exc!r}")
            print(f"FAIL {name}: {exc!r}")

    app = QApplication(sys.argv)
    app.setQuitOnLastWindowClosed(False)

    def assets():
        miss = missing_assets()
        assert not miss, f"missing bundled assets: {miss}"
        assert not load_icon().isNull(), "icon failed to load"

    def autostart_cmd():
        cmd = autostart.launch_command()
        assert cmd.endswith(autostart.MINIMIZED_ARG), cmd

    def ui():
        class FakeApi:
            def __getattr__(self, name):
                return lambda *a, **k: None

        bridge = Bridge()
        settings = QSettings("SecureCam", "ReceiverSelfTest")
        win = MainWindow(FakeApi(), bridge, settings, "", start_hidden=True)
        bridge.session.emit({"room": "r" * 22, "pin": "123456", "uri": "securecam://pair?s=wss%3A%2F%2Fx&r=a&p=1"})
        bridge.status.emit(("Streaming", "ok"))
        bridge.phase.emit("streaming")
        bridge.control.emit(True)
        bridge.remote.emit(protocol.parse_status(
            '{"type":"status","activeCamera":"front","flashOn":false,"flashAvailable":false,"audioMuted":true,'
            '"resolution":"720p","fps":30,"batteryLevel":14,"charging":false,"latencyMs":40,"bitrateKbps":900}'))
        bridge.stats.emit({"w": 1280, "h": 720, "fps": 30.0, "route": "LAN", "path": "Local Wi-Fi (LAN)"})
        bridge.vcam_on.emit(True)
        import numpy as np
        bridge.preview.emit(np.zeros((72, 128, 3), np.uint8))
        app.processEvents()
        assert not win.grab().isNull(), "main window failed to render"
        assert not PairDialog(FakeApi(), win).grab().isNull()
        assert not SettingsDialog(FakeApi(), settings, "", win).grab().isNull()
        win._quitting = True
        win.tray.hide()

    def loopback():
        asyncio.run(asyncio.wait_for(_control_loopback(), 40))

    check("assets bundled", assets)
    check("autostart command", autostart_cmd)
    check("dashboard / modals render", ui)
    check("control DataChannel loopback", loopback)

    out = os.path.join(base, "selftest.txt")
    with open(out, "w", encoding="utf-8") as fh:
        fh.write("OK\n" if not problems else "\n".join(problems) + "\n")
    return 1 if problems else 0


# ---------------------------------------------------------------------- normal run
def main():
    if SELFTEST:
        sys.exit(run_selftest())

    setup_logging()
    set_taskbar_identity()
    app = QApplication(sys.argv)
    app.setApplicationName("SecureCam Receiver")
    app.setQuitOnLastWindowClosed(False)
    from theme import QSS

    app.setStyleSheet(QSS)
    app.setWindowIcon(load_icon())

    instance = claim_single_instance()
    if instance is None:
        sys.exit(0)  # another copy is running; it has been asked to show its window

    start_hidden = "--minimized" in sys.argv
    autostart.refresh()  # keep the Run entry pointing at this .exe if it was moved

    settings = QSettings("SecureCam", "Receiver")
    bridge = Bridge()
    ctrl = Controller(lambda name, payload: getattr(bridge, name).emit(payload))
    ctrl.server = normalize_server(settings.value("server", "") or default_server())
    ctrl.vcam_enabled = settings.value("vcam", True, type=bool)
    ctrl.audio.enabled = settings.value("audio", False, type=bool)
    preset = settings.value("preset", "")
    if preset in PRESETS:
        ctrl.preset = preset

    runner = Runner()
    api = Api(runner, ctrl, settings)
    win = MainWindow(api, bridge, settings, default_server(), start_hidden=start_hidden)

    def on_second_launch():
        conn = instance.nextPendingConnection()
        if conn is not None:
            conn.disconnectFromServer()
        win.show_window()

    instance.newConnection.connect(on_second_launch)

    if not start_hidden:
        win.show()
    runner.submit(ctrl.boot())
    code = app.exec()
    api.quit()
    sys.exit(code)


if __name__ == "__main__":
    main()
