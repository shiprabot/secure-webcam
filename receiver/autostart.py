"""Start-with-Windows via HKCU\\...\\Run (no administrator rights needed)."""
import os
import sys

try:
    import winreg
except ImportError:  # not on Windows (unit tests, development on Linux/macOS)
    winreg = None

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
VALUE_NAME = "SecureCamReceiver"
MINIMIZED_ARG = "--minimized"


def launch_command(frozen=None, executable=None, script=None) -> str:
    """Command line stored in the Run key. Always starts hidden in the tray."""
    frozen = getattr(sys, "frozen", False) if frozen is None else frozen
    executable = executable or sys.executable
    if frozen:
        return f'"{executable}" {MINIMIZED_ARG}'
    # Running from source: prefer pythonw.exe so no console window appears at login.
    folder, name = os.path.split(executable)
    if name.lower() == "python.exe" and os.path.exists(os.path.join(folder, "pythonw.exe")):
        executable = os.path.join(folder, "pythonw.exe")
    script = script or os.path.abspath(sys.argv[0])
    return f'"{executable}" "{script}" {MINIMIZED_ARG}'


def is_supported() -> bool:
    return winreg is not None


def is_enabled() -> bool:
    if winreg is None:
        return False
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_READ) as key:
            winreg.QueryValueEx(key, VALUE_NAME)
            return True
    except OSError:
        return False


def set_enabled(on: bool) -> bool:
    """Returns True on success."""
    if winreg is None:
        return False
    try:
        with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as key:
            if on:
                winreg.SetValueEx(key, VALUE_NAME, 0, winreg.REG_SZ, launch_command())
            else:
                try:
                    winreg.DeleteValue(key, VALUE_NAME)
                except FileNotFoundError:
                    pass
        return True
    except OSError:
        return False


def refresh() -> None:
    """If enabled, rewrite the entry so it follows the .exe when it has been moved or updated."""
    if is_enabled():
        set_enabled(True)
