"""PySide6 UI: dashboard with live preview + remote-control panel, pairing / settings modals, tray icon."""
import qrcode
from PySide6.QtCore import QObject, QRectF, Qt, QTimer, Signal
from PySide6.QtGui import QColor, QPainter, QPainterPath, QPixmap
from PySide6.QtWidgets import (
    QApplication, QComboBox, QDialog, QFrame, QHBoxLayout, QLabel, QLineEdit, QMainWindow,
    QMenu, QProgressBar, QSystemTrayIcon, QVBoxLayout, QWidget,
)

import autostart
import theme
from resources import asset_path, load_icon
from session import PRESETS
from widgets import AnimButton, Pill, Segmented, Switch, VideoView, make_card

LEVEL_COLORS = {"ok": theme.EMERALD, "warn": theme.AMBER, "err": theme.RED, "info": theme.MUTED}
ROUTE_STYLE = {
    "LAN": ("LAN", theme.EMERALD),
    "WAN": ("WAN", theme.CYAN),
    "RELAY": ("WAN · relay", theme.AMBER),
    "?": ("Connected", theme.CYAN),
}


class Bridge(QObject):
    """Thread-safe signals from the asyncio thread to the UI thread."""
    session = Signal(object)
    status = Signal(object)
    preview = Signal(object)
    stats = Signal(object)
    vcam = Signal(object)
    vcam_on = Signal(object)
    phase = Signal(object)
    control = Signal(object)
    remote = Signal(object)


def make_qr_pixmap(text: str, size: int = 280) -> QPixmap:
    """QR code on a white rounded card (white margin keeps it scannable on the dark theme)."""
    qr = qrcode.QRCode(border=2, error_correction=qrcode.constants.ERROR_CORRECT_M)
    qr.add_data(text)
    qr.make(fit=True)
    matrix = qr.get_matrix()
    n = len(matrix)
    cell = max(1, size // n)
    side = cell * n
    pm = QPixmap(side, side)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    clip = QPainterPath()
    clip.addRoundedRect(QRectF(0, 0, side, side), 14, 14)
    p.setClipPath(clip)
    p.fillRect(0, 0, side, side, Qt.GlobalColor.white)
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(Qt.GlobalColor.black)
    for y, row in enumerate(matrix):
        for x, v in enumerate(row):
            if v:
                p.drawRect(x * cell, y * cell, cell, cell)
    p.end()
    return pm


def _section(text: str) -> QLabel:
    lbl = QLabel(text.upper())
    lbl.setObjectName("section")
    return lbl


def _copy_to_clipboard(text: str, button: AnimButton):
    QApplication.clipboard().setText(text)
    old = button.text()
    button.setText("Copied")
    QTimer.singleShot(1200, lambda: button.setText(old))


# ====================================================================== pairing modal
class PairDialog(QDialog):
    """Pop-up modal with the QR code and the Room ID / PIN."""

    def __init__(self, api, parent=None):
        super().__init__(parent)
        self.api = api
        self._room = ""
        self._pin = ""
        self.setWindowTitle("Pair your phone")
        self.setWindowIcon(load_icon())
        self.setModal(True)
        self.setFixedWidth(400)

        lay = QVBoxLayout(self)
        lay.setContentsMargins(28, 24, 28, 24)
        lay.setSpacing(12)
        title = QLabel("Pair your phone")
        title.setObjectName("h1")
        lay.addWidget(title)
        hint = QLabel("Open SecureCam on Android and tap “Scan QR from PC”, or type the details manually.")
        hint.setObjectName("muted")
        hint.setWordWrap(True)
        lay.addWidget(hint)

        self.qr_lbl = QLabel("No active session")
        self.qr_lbl.setFixedSize(300, 300)
        self.qr_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.qr_lbl.setObjectName("muted")
        lay.addWidget(self.qr_lbl, 0, Qt.AlignmentFlag.AlignHCenter)

        lay.addWidget(_section("Room ID"))
        room_row = QHBoxLayout()
        self.room_lbl = QLabel("–")
        self.room_lbl.setWordWrap(True)
        self.room_lbl.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        room_row.addWidget(self.room_lbl, 1)
        self.copy_room = AnimButton("Copy", "ghost")
        self.copy_room.setFixedWidth(76)
        self.copy_room.clicked.connect(lambda: _copy_to_clipboard(self._room, self.copy_room))
        room_row.addWidget(self.copy_room)
        lay.addLayout(room_row)

        lay.addWidget(_section("PIN"))
        pin_row = QHBoxLayout()
        self.pin_lbl = QLabel("––––––")
        self.pin_lbl.setObjectName("pin")
        self.pin_lbl.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        pin_row.addWidget(self.pin_lbl, 1)
        self.copy_pin = AnimButton("Copy", "ghost")
        self.copy_pin.setFixedWidth(76)
        self.copy_pin.clicked.connect(lambda: _copy_to_clipboard(self._pin, self.copy_pin))
        pin_row.addWidget(self.copy_pin)
        lay.addLayout(pin_row)

        self.status_lbl = QLabel("")
        self.status_lbl.setWordWrap(True)
        self.status_lbl.setObjectName("muted")
        lay.addWidget(self.status_lbl)

        btns = QHBoxLayout()
        new = AnimButton("New session", "ghost")
        new.clicked.connect(self.api.new_session)
        close = AnimButton("Done", "primary")
        close.clicked.connect(self.accept)
        btns.addWidget(new, 1)
        btns.addWidget(close, 1)
        lay.addLayout(btns)

    def set_session(self, data):
        if not data:
            self.qr_lbl.setPixmap(QPixmap())
            self.qr_lbl.setText("No active session")
            self.room_lbl.setText("–")
            self.pin_lbl.setText("––––––")
            self._room = self._pin = ""
            return
        self._room, self._pin = data["room"], data["pin"]
        self.qr_lbl.setPixmap(make_qr_pixmap(data["uri"], 300))
        self.room_lbl.setText(self._room)
        self.pin_lbl.setText(self._pin)

    def set_status(self, text: str, level: str):
        self.status_lbl.setText(text)
        self.status_lbl.setStyleSheet(f"color: {LEVEL_COLORS.get(level, theme.MUTED)};")


# ====================================================================== settings modal
class SettingsDialog(QDialog):
    """Compact settings pop-up."""

    def __init__(self, api, settings, default_server, parent=None):
        super().__init__(parent)
        self.api, self.settings = api, settings
        self.setWindowTitle("Settings")
        self.setWindowIcon(load_icon())
        self.setModal(True)
        self.setFixedWidth(440)

        lay = QVBoxLayout(self)
        lay.setContentsMargins(26, 22, 26, 22)
        lay.setSpacing(12)
        title = QLabel("Settings")
        title.setObjectName("h1")
        lay.addWidget(title)

        lay.addWidget(_section("Signaling server"))
        row = QHBoxLayout()
        self.server_edit = QLineEdit(settings.value("server", "") or default_server)
        self.server_edit.setPlaceholderText("wss://your-worker.your-subdomain.workers.dev")
        row.addWidget(self.server_edit, 1)
        apply_btn = AnimButton("Apply", "primary")
        apply_btn.setFixedWidth(84)
        apply_btn.clicked.connect(self._apply_server)
        row.addWidget(apply_btn)
        lay.addLayout(row)

        lay.addWidget(_section("Virtual camera"))
        self.vcam_sw = self._switch_row(lay, "Enable virtual camera", "Shows up as a webcam in Zoom, Teams, OBS…",
                                        settings.value("vcam", True, type=bool), self._vcam_toggled)
        self.preset_box = QComboBox()
        self.preset_box.addItems(list(PRESETS))
        saved = settings.value("preset", "")
        if saved in PRESETS:
            self.preset_box.setCurrentText(saved)
        self.preset_box.currentTextChanged.connect(self._preset_changed)
        lay.addWidget(self.preset_box)
        self.vcam_lbl = QLabel("")
        self.vcam_lbl.setObjectName("muted")
        self.vcam_lbl.setWordWrap(True)
        lay.addWidget(self.vcam_lbl)

        lay.addWidget(_section("General"))
        self._switch_row(lay, "Play phone audio on this PC", "Off by default to avoid echo.",
                         settings.value("audio", False, type=bool), self._audio_toggled)
        self.start_sw = self._switch_row(
            lay, "Start with Windows (minimized to tray)", "Launches hidden at sign-in; no admin rights needed.",
            autostart.is_enabled(), self._autostart_toggled,
        )
        if not autostart.is_supported():
            self.start_sw.setEnabled(False)
        self.msg_lbl = QLabel("")
        self.msg_lbl.setWordWrap(True)
        self.msg_lbl.setStyleSheet(f"color: {theme.AMBER};")
        lay.addWidget(self.msg_lbl)

        done = AnimButton("Done", "primary")
        done.clicked.connect(self.accept)
        lay.addWidget(done)

    @staticmethod
    def _switch_row(lay, title, subtitle, checked, slot) -> Switch:
        row = QHBoxLayout()
        col = QVBoxLayout()
        col.setSpacing(0)
        t = QLabel(title)
        t.setStyleSheet("font-weight: 600;")
        s = QLabel(subtitle)
        s.setObjectName("muted")
        s.setWordWrap(True)
        col.addWidget(t)
        col.addWidget(s)
        row.addLayout(col, 1)
        sw = Switch()
        sw.set_checked_silently(checked)
        sw.toggled.connect(slot)
        row.addWidget(sw)
        lay.addLayout(row)
        return sw

    def refresh_autostart(self):
        self.start_sw.set_checked_silently(autostart.is_enabled())

    def _apply_server(self):
        url = self.server_edit.text().strip()
        self.settings.setValue("server", url)
        self.api.set_server(url)

    def _vcam_toggled(self, on):
        self.settings.setValue("vcam", on)
        self.api.set_vcam(on)

    def _preset_changed(self, name):
        self.settings.setValue("preset", name)
        self.api.set_preset(name)

    def _audio_toggled(self, on):
        self.settings.setValue("audio", on)
        self.api.set_audio(on)

    def _autostart_toggled(self, on):
        if autostart.set_enabled(on):
            self.msg_lbl.setText("")
        else:
            self.msg_lbl.setText("Could not update the Windows startup entry.")
            self.start_sw.set_checked_silently(autostart.is_enabled())


# ====================================================================== main window
class MainWindow(QMainWindow):
    def __init__(self, api, bridge, settings, default_server, start_hidden=False):
        super().__init__()
        self.api, self.settings = api, settings
        self._quitting = False
        self._hint_shown = False
        self._auto_pair = not start_hidden
        self._phase = "idle"
        self._control_open = False
        self._remote = None
        self._session = None
        self._icon = load_icon()

        self.setWindowTitle("SecureCam Receiver")
        self.setWindowIcon(self._icon)
        self.resize(1120, 680)
        self.setMinimumSize(900, 560)

        self.pair_dlg = PairDialog(api, self)
        self.settings_dlg = SettingsDialog(api, settings, default_server, self)
        bridge.vcam.connect(self.settings_dlg.vcam_lbl.setText)

        root = QWidget()
        self.setCentralWidget(root)
        outer = QVBoxLayout(root)
        outer.setContentsMargins(18, 16, 18, 16)
        outer.setSpacing(14)
        outer.addWidget(self._build_topbar())

        body = QHBoxLayout()
        body.setSpacing(14)
        outer.addLayout(body, 1)
        body.addWidget(self._build_preview(), 1)
        body.addWidget(self._build_control_panel())

        self._build_tray()

        bridge.session.connect(self.on_session)
        bridge.status.connect(self.on_status)
        bridge.preview.connect(self.on_preview)
        bridge.stats.connect(self.on_stats)
        bridge.vcam_on.connect(self.on_vcam_on)
        bridge.phase.connect(self.on_phase)
        bridge.control.connect(self.on_control)
        bridge.remote.connect(self.on_remote)
        self._update_controls()

    # ---------------------------------------------------------------- construction
    def _build_topbar(self) -> QFrame:
        bar = QFrame()
        bar.setObjectName("topbar")
        lay = QHBoxLayout(bar)
        lay.setContentsMargins(16, 10, 12, 10)
        lay.setSpacing(10)

        logo = QLabel()
        logo.setPixmap(QPixmap(asset_path("png", "icon_32.png")))
        lay.addWidget(logo)
        title = QLabel("SecureCam")
        title.setObjectName("title")
        lay.addWidget(title)
        lay.addSpacing(10)

        self.route_pill = Pill("Not connected", theme.MUTED)
        self.res_pill = Pill("— × —", theme.MUTED)
        self.fps_pill = Pill("— FPS", theme.MUTED)
        self.vcam_pill = Pill("Virtual Camera OFF", theme.MUTED)
        for w in (self.route_pill, self.res_pill, self.fps_pill, self.vcam_pill):
            lay.addWidget(w)
        lay.addStretch(1)

        pair_btn = AnimButton("Pair phone", "primary")
        pair_btn.setFixedWidth(120)
        pair_btn.clicked.connect(self.show_pairing)
        settings_btn = AnimButton("⚙  Settings", "ghost")
        settings_btn.setFixedWidth(120)
        settings_btn.clicked.connect(self.show_settings)
        lay.addWidget(pair_btn)
        lay.addWidget(settings_btn)
        return bar

    def _build_preview(self) -> QFrame:
        card = make_card()
        lay = QVBoxLayout(card)
        lay.setContentsMargins(14, 14, 14, 12)
        lay.setSpacing(10)
        self.video = VideoView()
        lay.addWidget(self.video, 1)
        row = QHBoxLayout()
        self.dot = QLabel("●")
        self.dot.setStyleSheet(f"color: {theme.MUTED};")
        self.status_lbl = QLabel("Starting…")
        self.status_lbl.setWordWrap(True)
        self.status_lbl.setStyleSheet("font-weight: 600;")
        row.addWidget(self.dot)
        row.addWidget(self.status_lbl, 1)
        lay.addLayout(row)
        return card

    def _build_control_panel(self) -> QFrame:
        card = make_card()
        card.setFixedWidth(300)
        lay = QVBoxLayout(card)
        lay.setContentsMargins(18, 16, 18, 16)
        lay.setSpacing(10)

        head = QHBoxLayout()
        head.addWidget(_section("Remote control"))
        head.addStretch(1)
        self.control_pill = Pill("Offline", theme.MUTED)
        head.addWidget(self.control_pill)
        lay.addLayout(head)

        lay.addSpacing(4)
        lay.addWidget(_section("Camera"))
        self.cam_seg = Segmented([("front", "Front"), ("rear", "Rear")])
        self.cam_seg.selected.connect(self._camera_clicked)
        lay.addWidget(self.cam_seg)

        lay.addWidget(_section("Flashlight"))
        self.flash_btn = AnimButton("Flashlight off", "ghost")
        self.flash_btn.clicked.connect(lambda: self.api.command("toggle_flash"))
        lay.addWidget(self.flash_btn)

        lay.addWidget(_section("Microphone"))
        self.mic_btn = AnimButton("Microphone on", "ghost")
        self.mic_btn.clicked.connect(lambda: self.api.command("toggle_audio"))
        lay.addWidget(self.mic_btn)

        lay.addWidget(_section("Resolution"))
        self.res_seg = Segmented([("720p", "720p"), ("1080p", "1080p")])
        self.res_seg.selected.connect(self._resolution_clicked)
        lay.addWidget(self.res_seg)

        lay.addWidget(_section("Phone"))
        self.battery_lbl = QLabel("Battery —")
        lay.addWidget(self.battery_lbl)
        self.battery_bar = QProgressBar()
        self.battery_bar.setRange(0, 100)
        self.battery_bar.setTextVisible(False)
        lay.addWidget(self.battery_bar)
        self.link_lbl = QLabel("")
        self.link_lbl.setObjectName("muted")
        lay.addWidget(self.link_lbl)

        lay.addStretch(1)
        self.reconnect_btn = AnimButton("Reconnect stream", "ghost")
        self.reconnect_btn.clicked.connect(lambda: self.api.command("reconnect"))
        lay.addWidget(self.reconnect_btn)
        self.disconnect_btn = AnimButton("Disconnect", "danger")
        self.disconnect_btn.clicked.connect(self.api.kill)
        lay.addWidget(self.disconnect_btn)

        self._remote_widgets = (self.cam_seg, self.flash_btn, self.mic_btn, self.res_seg, self.reconnect_btn)
        return card

    def _build_tray(self):
        self.tray = QSystemTrayIcon(self._icon, self)
        menu = QMenu()
        self.act_open = menu.addAction("Open Dashboard", self.show_window)
        menu.addSeparator()
        self.act_switch = menu.addAction("Switch Camera (Front/Rear)", lambda: self.api.command("switch_camera"))
        self.act_flash = menu.addAction("Toggle Flash", lambda: self.api.command("toggle_flash"))
        self.act_disconnect = menu.addAction("Disconnect", self.api.kill)
        menu.addSeparator()
        menu.addAction("Exit Completely", self.quit_app)
        self.tray.setContextMenu(menu)
        self._tray_menu = menu  # keep a reference
        self.tray.setToolTip("SecureCam Receiver")
        self.tray.activated.connect(self._tray_activated)
        self.tray.show()

    # ---------------------------------------------------------------- bridge slots
    def on_session(self, data):
        self._session = data
        self.pair_dlg.set_session(data)
        if data and self._auto_pair:
            self._auto_pair = False
            self.show_pairing()

    def on_status(self, payload):
        text, level = payload
        color = LEVEL_COLORS.get(level, theme.MUTED)
        self.status_lbl.setText(text)
        self.dot.setStyleSheet(f"color: {color};")
        self.pair_dlg.set_status(text, level)
        self.tray.setToolTip(f"SecureCam Receiver — {text}")

    def on_preview(self, img):
        if img is None:
            self.video.clear()
        else:
            self.video.set_frame(img)

    def on_stats(self, stats):
        if not stats:
            self.res_pill.set_state("— × —", theme.MUTED)
            self.fps_pill.set_state("— FPS", theme.MUTED)
            if self._phase != "streaming":
                self.route_pill.set_state("Not connected", theme.MUTED)
            return
        label, color = ROUTE_STYLE.get(stats.get("route", "?"), ROUTE_STYLE["?"])
        self.route_pill.set_state(label, color)
        if stats.get("w"):
            self.res_pill.set_state(f"{stats['w']}×{stats['h']}", theme.TEXT)
            self.fps_pill.set_state(f"{stats['fps']:.0f} FPS", theme.TEXT)

    def on_vcam_on(self, on):
        if on:
            self.vcam_pill.set_state("Virtual Camera ON", theme.EMERALD)
        else:
            self.vcam_pill.set_state("Virtual Camera OFF", theme.MUTED)

    def on_phase(self, phase):
        self._phase = phase
        if phase == "streaming" and self.pair_dlg.isVisible():
            self.pair_dlg.accept()  # paired: dismiss the QR modal
        if phase != "streaming":
            self.video.set_placeholder("Waiting for phone…" if phase != "idle" else "Disconnected")
        self._update_controls()

    def on_control(self, is_open):
        self._control_open = bool(is_open)
        if not is_open:
            self._remote = None
        self._update_controls()

    def on_remote(self, status):
        self._remote = status
        self._update_controls()

    # ---------------------------------------------------------------- state -> widgets
    def _update_controls(self):
        live = self._control_open
        for w in self._remote_widgets:
            w.setEnabled(live)
        self.control_pill.set_state("Connected" if live else "Offline", theme.EMERALD if live else theme.MUTED)
        self.disconnect_btn.setEnabled(self._phase != "idle")

        r = self._remote or {}
        cam = r.get("activeCamera")
        self.cam_seg.set_value(cam)
        flash_ok = bool(r.get("flashAvailable")) and live
        self.flash_btn.setEnabled(flash_ok)
        self.flash_btn.set_active(bool(r.get("flashOn")), theme.AMBER, "#1F1300")
        self.flash_btn.setText("Flashlight on" if r.get("flashOn") else "Flashlight off")
        muted = bool(r.get("audioMuted"))
        self.mic_btn.set_active(muted, theme.RED, "#FFFFFF")
        self.mic_btn.setText("Microphone muted" if muted else "Microphone on")
        self.res_seg.set_value(r.get("resolution"))

        level = r.get("batteryLevel", -1)
        if level >= 0:
            self.battery_bar.setValue(level)
            color = theme.RED if level <= 15 and not r.get("charging") else theme.EMERALD
            self.battery_bar.setStyleSheet(f"QProgressBar::chunk {{ background: {color}; border-radius: 4px; }}")
            self.battery_lbl.setText(f"Battery {level}%" + ("  ⚡ charging" if r.get("charging") else ""))
        else:
            self.battery_bar.setValue(0)
            self.battery_lbl.setText("Battery —")
        parts = []
        if r.get("latencyMs", -1) >= 0:
            parts.append(f"{r['latencyMs']} ms")
        if r.get("bitrateKbps", 0) > 0:
            kbps = r["bitrateKbps"]
            parts.append(f"{kbps / 1000:.1f} Mbps" if kbps >= 1000 else f"{kbps} kbps")
        self.link_lbl.setText(" · ".join(parts))

        # tray menu mirrors the panel
        self.act_switch.setEnabled(live)
        if cam == "front":
            self.act_switch.setText("Switch Camera (Front → Rear)")
        elif cam == "rear":
            self.act_switch.setText("Switch Camera (Rear → Front)")
        else:
            self.act_switch.setText("Switch Camera (Front/Rear)")
        self.act_flash.setEnabled(flash_ok)
        self.act_disconnect.setEnabled(self._phase != "idle")

    # ---------------------------------------------------------------- user actions
    def _camera_clicked(self, key):
        current = (self._remote or {}).get("activeCamera")
        if key != current:
            self.api.command("switch_camera")

    def _resolution_clicked(self, key):
        current = (self._remote or {}).get("resolution")
        if key != current:
            self.api.command("set_resolution", key)

    def show_pairing(self):
        self.pair_dlg.set_session(self._session)
        self.pair_dlg.open()
        self.pair_dlg.raise_()

    def show_settings(self):
        self.settings_dlg.refresh_autostart()
        self.settings_dlg.open()

    def show_window(self):
        self.showNormal()
        self.raise_()
        self.activateWindow()

    def _tray_activated(self, reason):
        if reason == QSystemTrayIcon.ActivationReason.Trigger:
            self.show_window()

    def quit_app(self):
        self._quitting = True
        self.tray.hide()
        self.api.quit()
        QApplication.quit()

    def closeEvent(self, event):
        # Close (X) minimizes to the tray; the virtual camera keeps running.
        if not self._quitting and self.tray.isVisible():
            event.ignore()
            self.hide()
            if not self._hint_shown:
                self._hint_shown = True
                self.tray.showMessage(
                    "SecureCam Receiver",
                    "Still running in the system tray. Right-click the icon to control the phone or exit.",
                )
        else:
            event.accept()
