"""Small custom widgets: animated buttons, switch, segmented control, status pill, video view."""
import numpy as np
from PySide6.QtCore import QRectF, Qt, QVariantAnimation, Signal
from PySide6.QtGui import QColor, QImage, QPainter, QPainterPath, QPen
from PySide6.QtWidgets import QAbstractButton, QFrame, QHBoxLayout, QLabel, QPushButton, QWidget

import theme


def lerp_color(a: QColor, b: QColor, t: float) -> QColor:
    t = max(0.0, min(1.0, t))
    return QColor(
        round(a.red() + (b.red() - a.red()) * t),
        round(a.green() + (b.green() - a.green()) * t),
        round(a.blue() + (b.blue() - a.blue()) * t),
        round(a.alpha() + (b.alpha() - a.alpha()) * t),
    )


class AnimButton(QPushButton):
    """Rounded button with an animated hover colour. Variants: primary, success, danger, ghost.
    set_active(True) turns it into a lit "on" toggle (used for the flashlight / mic buttons)."""

    VARIANTS = {
        "primary": dict(bg=theme.CYAN, hover=theme.CYAN_HI, fg=theme.ON_CYAN, border=None),
        "success": dict(bg=theme.EMERALD, hover=theme.EMERALD_HI, fg="#03241B", border=None),
        "danger": dict(bg=theme.RED, hover=theme.RED_HI, fg="#FFFFFF", border=None),
        "ghost": dict(bg=theme.CARD, hover=theme.CARD_HI, fg=theme.TEXT, border=theme.STROKE),
    }

    def __init__(self, text="", variant="ghost", parent=None):
        super().__init__(text, parent)
        self._variant = variant if variant in self.VARIANTS else "ghost"
        self._t = 0.0
        self._active = False
        self._active_color = theme.CYAN
        self._active_fg = theme.ON_CYAN
        self._anim = QVariantAnimation(self)
        self._anim.setDuration(140)
        self._anim.valueChanged.connect(self._on_anim)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setMinimumHeight(40)

    def set_active(self, on: bool, color=None, fg=None):
        self._active = bool(on)
        if color:
            self._active_color = color
        if fg:
            self._active_fg = fg
        self.update()

    def _go(self, end: float):
        self._anim.stop()
        self._anim.setStartValue(float(self._t))
        self._anim.setEndValue(float(end))
        self._anim.start()

    def _on_anim(self, value):
        self._t = float(value)
        self.update()

    def enterEvent(self, event):
        self._go(1.0)
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._go(0.0)
        super().leaveEvent(event)

    def paintEvent(self, _event):
        v = self.VARIANTS[self._variant]
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if self._active:
            base, hover, fg = QColor(self._active_color), QColor(self._active_color).lighter(115), QColor(self._active_fg)
        else:
            base, hover, fg = QColor(v["bg"]), QColor(v["hover"]), QColor(v["fg"])
        if not self.isEnabled():
            bg = QColor(theme.CARD)
            bg.setAlpha(150)
            fg = QColor(theme.MUTED)
            fg.setAlpha(140)
        else:
            bg = lerp_color(base, hover, self._t)
            if self.isDown():
                bg = bg.darker(112)
        rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
        if v["border"] and not self._active:
            p.setPen(QPen(QColor(v["border"]), 1))
        else:
            p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(bg)
        p.drawRoundedRect(rect, 12, 12)
        p.setPen(fg)
        font = self.font()
        font.setBold(True)
        p.setFont(font)
        p.drawText(self.rect(), Qt.AlignmentFlag.AlignCenter, self.text())
        p.end()


class Switch(QAbstractButton):
    """iOS-style toggle with an animated knob."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setCheckable(True)
        self.setFixedSize(46, 26)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self._pos = 0.0
        self._anim = QVariantAnimation(self)
        self._anim.setDuration(150)
        self._anim.valueChanged.connect(self._on_anim)
        self.toggled.connect(self._animate)

    def set_checked_silently(self, on: bool):
        was = self.blockSignals(True)
        self.setChecked(bool(on))
        self.blockSignals(was)
        self._pos = 1.0 if on else 0.0
        self.update()

    def _animate(self, on: bool):
        self._anim.stop()
        self._anim.setStartValue(float(self._pos))
        self._anim.setEndValue(1.0 if on else 0.0)
        self._anim.start()

    def _on_anim(self, value):
        self._pos = float(value)
        self.update()

    def paintEvent(self, _event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        track = lerp_color(QColor(theme.STROKE), QColor(theme.CYAN), self._pos)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(track)
        p.drawRoundedRect(QRectF(self.rect()), self.height() / 2, self.height() / 2)
        d = self.height() - 6
        x = 3 + self._pos * (self.width() - d - 6)
        p.setBrush(QColor("#FFFFFF") if self._pos > 0.5 else QColor(theme.MUTED))
        p.drawEllipse(QRectF(x, 3, d, d))
        p.end()


class Segmented(QWidget):
    """Row of exclusive buttons. Clicking emits `selected(key)`; the highlight only moves when the
    owner calls set_value(), so the UI always reflects what the phone confirmed."""

    selected = Signal(str)

    def __init__(self, options, parent=None):
        super().__init__(parent)
        lay = QHBoxLayout(self)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(6)
        self._buttons = {}
        for key, label in options:
            btn = AnimButton(label, "ghost")
            btn.clicked.connect(lambda _checked=False, k=key: self.selected.emit(k))
            lay.addWidget(btn, 1)
            self._buttons[key] = btn

    def set_value(self, key):
        for k, btn in self._buttons.items():
            btn.set_active(k == key)


class Pill(QLabel):
    """Crisp status pill: tinted background + coloured text."""

    def __init__(self, text="", color=theme.MUTED, parent=None):
        super().__init__(text, parent)
        self.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.set_state(text, color)

    def set_state(self, text: str, color: str):
        c = QColor(color)
        self.setText(text)
        self.setStyleSheet(
            f"background: rgba({c.red()},{c.green()},{c.blue()},0.16); color: {color};"
            "border-radius: 12px; padding: 4px 12px; font-weight: 700; font-size: 12px;"
        )


def make_card(parent=None) -> QFrame:
    card = QFrame(parent)
    card.setObjectName("card")
    return card


class VideoView(QWidget):
    """Rounded live-preview surface that letterboxes the incoming frame."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self._img = None
        self._placeholder = "Waiting for phone…"
        self.setMinimumSize(480, 270)

    def set_placeholder(self, text: str):
        self._placeholder = text
        if self._img is None:
            self.update()

    def set_frame(self, arr):
        arr = np.ascontiguousarray(arr)
        h, w, _ = arr.shape
        self._img = QImage(arr.data, w, h, 3 * w, QImage.Format.Format_RGB888).copy()
        self.update()

    def clear(self):
        self._img = None
        self.update()

    def paintEvent(self, _event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform)
        rect = QRectF(self.rect())
        clip = QPainterPath()
        clip.addRoundedRect(rect, 16, 16)
        p.setClipPath(clip)
        p.fillRect(rect, QColor("#020617"))
        if self._img is not None and self._img.width() > 0:
            scale = min(rect.width() / self._img.width(), rect.height() / self._img.height())
            w, h = self._img.width() * scale, self._img.height() * scale
            p.drawImage(QRectF((rect.width() - w) / 2, (rect.height() - h) / 2, w, h), self._img)
        else:
            p.setPen(QColor(theme.MUTED))
            p.drawText(self.rect(), Qt.AlignmentFlag.AlignCenter, self._placeholder)
        p.end()
