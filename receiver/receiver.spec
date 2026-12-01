# PyInstaller spec -> single-file windowed SecureCamReceiver.exe (with the SecureCam icon embedded)
import os

from PyInstaller.utils.hooks import collect_all

ASSETS = os.path.normpath(os.path.join(SPECPATH, "..", "assets"))
ICON = os.path.join(ASSETS, "app.ico")
if not os.path.isfile(ICON):
    raise SystemExit(f"[spec] {ICON} is missing - run: python scripts/generate_icons.py")

# assets/ is bundled so the title bar, taskbar and tray icons work at runtime (see resources.py)
datas = [
    ("default_server.txt", "."),
    (os.path.join(ASSETS, "png"), "assets/png"),
    (ICON, "assets"),
    (os.path.join(ASSETS, "icon.svg"), "assets"),
]
binaries = []
hiddenimports = ["sounddevice", "pyvirtualcam"]

for pkg in ("aiortc", "aioice", "av", "pylibsrtp", "pyvirtualcam", "sounddevice",
            "_sounddevice_data", "google_crc32c", "websockets"):
    try:
        d, b, h = collect_all(pkg)
        datas += d
        binaries += b
        hiddenimports += h
    except Exception as exc:  # optional package not present
        print(f"[spec] skipping {pkg}: {exc}")

a = Analysis(
    ["main.py"],
    pathex=["."],
    binaries=binaries,
    datas=datas,
    hiddenimports=hiddenimports,
    excludes=["tkinter", "matplotlib", "PyQt5", "PyQt6"],
)
pyz = PYZ(a.pure)
exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name="SecureCamReceiver",
    icon=ICON,
    console=False,
    upx=False,
    runtime_tmpdir=None,
)
