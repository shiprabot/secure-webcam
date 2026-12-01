"""Locates bundled assets (works from source and from the PyInstaller bundle)."""
import os
import sys

ICON_SIZES = (16, 32, 48, 64, 128, 256, 512)


def asset_dir() -> str:
    if hasattr(sys, "_MEIPASS"):
        return os.path.join(sys._MEIPASS, "assets")
    return os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "assets"))


def asset_path(*parts) -> str:
    return os.path.join(asset_dir(), *parts)


def missing_assets():
    """Names of required asset files that are not present (used by --selftest)."""
    need = [os.path.join("png", f"icon_{s}.png") for s in ICON_SIZES] + ["app.ico"]
    return [n for n in need if not os.path.isfile(asset_path(n))]


def load_icon():
    """Multi-size QIcon for the title bar, taskbar and system tray."""
    from PySide6.QtGui import QIcon

    icon = QIcon()
    for s in ICON_SIZES:
        path = asset_path("png", f"icon_{s}.png")
        if os.path.isfile(path):
            icon.addFile(path)
    return icon
