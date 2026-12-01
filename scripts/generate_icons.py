#!/usr/bin/env python3
"""Generates every SecureCam icon asset from one set of geometry constants.

Needs only Pillow + numpy (pure drawing, no SVG renderer):

    python scripts/generate_icons.py

Outputs (all committed to the repo, so CI does not need to run this):
  assets/icon.svg                      master vector icon
  assets/app.ico                       Windows icon, 16/32/48/64/128/256
  assets/png/icon_<n>.png              PNGs used for the Qt window / tray icon
  android/app/src/main/res/...         adaptive icon (vector fg/bg/monochrome),
                                       legacy mipmap PNGs, notification icon,
                                       in-app logo (drawable-nodpi/brand_logo.png)

Design: a minimal camera lens (gradient ring + glass + pupil) with two wireless
signal arcs, cyan/indigo gradient on a deep dark rounded square.
"""
from __future__ import annotations

import math
import sys
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "assets"
RES = ROOT / "android" / "app" / "src" / "main" / "res"

# ------------------------------------------------------------------ palette
INDIGO = (99, 102, 241)   # #6366F1
CYAN = (56, 189, 248)     # #38BDF8
BG_TOP = (17, 27, 51)     # #111B33
BG_BOT = (10, 16, 32)     # #0A1020
PUPIL = (11, 18, 34)      # #0B1222


def hexc(c):
    return "#%02X%02X%02X" % c


# ------------------------------------------------------------------ geometry
# All numbers are in "design units" relative to the lens centre; the whole
# composition is centred inside a 108-unit adaptive-icon canvas by `Layout`.
RING_R, RING_W = 17.0, 4.6          # lens barrel
GLASS_R = 10.2                      # lens glass disc
PUPIL_R = 4.6
GLINT_R, GLINT_OFF = 1.8, (-6.0, -6.0)
ARC_RADII = (25.5, 33.5)            # wireless signal arcs
ARC_W = 4.2
ARC_A1, ARC_A2 = 16.0, 74.0        # degrees, maths convention (y up)
GRAD_FROM = (-19.6, 19.6)           # lens-relative gradient axis: indigo ...
GRAD_TO = (34.3, -34.3)             # ... to cyan (top-right, where the signal goes)

_XMIN = -(RING_R + RING_W / 2)
_XMAX = max(RING_R + RING_W / 2, ARC_RADII[-1] * math.cos(math.radians(ARC_A1)) + ARC_W / 2)
_YMIN = -(ARC_RADII[-1] * math.sin(math.radians(ARC_A2)) + ARC_W / 2)
_YMAX = RING_R + RING_W / 2
BBOX_CX, BBOX_CY = (_XMIN + _XMAX) / 2, (_YMIN + _YMAX) / 2


class Layout:
    """Maps lens-relative design units to a target canvas.

    canvas: size of the target in its own units (108 for adaptive vectors,
            24 for the notification icon, pixel size for rasters, 512 for SVG)
    k:      extra scale of the composition (1.0 == the 108-unit design)
    """

    def __init__(self, canvas: float, k: float = 1.0):
        self.s = canvas / 108.0 * k
        self.cx = canvas / 2 - BBOX_CX * self.s
        self.cy = canvas / 2 - BBOX_CY * self.s

    def p(self, x: float, y: float):
        return (self.cx + x * self.s, self.cy + y * self.s)

    def l(self, v: float) -> float:
        return v * self.s


# ------------------------------------------------------------------ raster
def _grid(size):
    ys, xs = np.mgrid[0:size, 0:size].astype(np.float32)
    return xs + 0.5, ys + 0.5


def _cov(sd):
    return np.clip(0.5 - sd, 0.0, 1.0)


def _sd_circle(X, Y, c, r):
    return np.hypot(X - c[0], Y - c[1]) - r


def _sd_ring(X, Y, c, r, w):
    return np.abs(np.hypot(X - c[0], Y - c[1]) - r) - w / 2


def _sd_arc(X, Y, c, r, w, a1, a2):
    dx, dy = X - c[0], -(Y - c[1])
    ang = np.degrees(np.arctan2(dy, dx))
    body = np.abs(np.hypot(dx, dy) - r) - w / 2
    ends = []
    for a in (a1, a2):
        ex = c[0] + r * math.cos(math.radians(a))
        ey = c[1] - r * math.sin(math.radians(a))
        ends.append(np.hypot(X - ex, Y - ey) - w / 2)
    cap = np.minimum(ends[0], ends[1])
    return np.where((ang >= a1) & (ang <= a2), body, cap)


def _sd_rrect(X, Y, c, hw, hh, r):
    qx = np.abs(X - c[0]) - (hw - r)
    qy = np.abs(Y - c[1]) - (hh - r)
    return np.hypot(np.maximum(qx, 0), np.maximum(qy, 0)) + np.minimum(np.maximum(qx, qy), 0) - r


def _lerp_colors(c0, c1, t):
    c0, c1 = np.array(c0, np.float32), np.array(c1, np.float32)
    return c0 + (c1 - c0) * t[..., None]


class _Canvas:
    """Premultiplied float RGBA compositor."""

    def __init__(self, size):
        self.size = size
        self.rgb = np.zeros((size, size, 3), np.float32)
        self.a = np.zeros((size, size), np.float32)

    def over(self, color, alpha):
        color = np.asarray(color, np.float32)
        if color.ndim == 1:
            color = np.broadcast_to(color, self.rgb.shape)
        self.rgb = color * alpha[..., None] + self.rgb * (1 - alpha[..., None])
        self.a = alpha + self.a * (1 - alpha)

    def image(self):
        a = np.maximum(self.a, 1e-6)[..., None]
        rgb = np.clip(self.rgb / a, 0, 255)
        out = np.concatenate([rgb, (self.a * 255)[..., None]], axis=2)
        return Image.fromarray(np.rint(out).astype(np.uint8), "RGBA")


def render_png(size: int, shape: str = "square", k: float = 1.2) -> Image.Image:
    """shape: 'square' (rounded square), 'round', or 'full' (no mask, full bleed)."""
    X, Y = _grid(size)
    half = size / 2
    cv = _Canvas(size)

    if shape == "round":
        mask = _cov(_sd_circle(X, Y, (half, half), half))
    elif shape == "square":
        mask = _cov(_sd_rrect(X, Y, (half, half), half, half, size * 0.2237))
    else:
        mask = np.ones((size, size), np.float32)
    cv.over(_lerp_colors(BG_TOP, BG_BOT, np.clip(Y / size, 0, 1)), mask)

    small = size <= 32
    lay = Layout(size, k * (1.08 if small else 1.0))
    wb = 1.45 if small else 1.0            # fatter strokes so 16/32 px stay legible
    c = lay.p(0, 0)
    p1, p2 = lay.p(*GRAD_FROM), lay.p(*GRAD_TO)
    ax, ay = p2[0] - p1[0], p2[1] - p1[1]
    t = np.clip(((X - p1[0]) * ax + (Y - p1[1]) * ay) / (ax * ax + ay * ay), 0, 1)
    grad = _lerp_colors(INDIGO, CYAN, t)

    cv.over(grad, _cov(_sd_ring(X, Y, c, lay.l(RING_R), lay.l(RING_W * wb))) * mask)
    cv.over(grad, _cov(_sd_circle(X, Y, c, lay.l(GLASS_R))) * mask)
    cv.over(PUPIL, _cov(_sd_circle(X, Y, c, lay.l(PUPIL_R))) * mask)
    if not small:
        g = lay.p(*GLINT_OFF)
        cv.over((255, 255, 255), _cov(_sd_circle(X, Y, g, lay.l(GLINT_R))) * 0.9 * mask)
    for r in ARC_RADII:
        cv.over(grad, _cov(_sd_arc(X, Y, c, lay.l(r), lay.l(ARC_W * wb), ARC_A1, ARC_A2)) * mask)
    return cv.image()


# ------------------------------------------------------------------ vector helpers
def _f(v: float) -> str:
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def _circle_path(cx, cy, r) -> str:
    return (f"M{_f(cx - r)},{_f(cy)}a{_f(r)},{_f(r)} 0,1 0,{_f(2 * r)},0"
            f"a{_f(r)},{_f(r)} 0,1 0,{_f(-2 * r)},0")


def _arc_path(lay: Layout, r: float) -> str:
    a1, a2 = math.radians(ARC_A1), math.radians(ARC_A2)
    x1, y1 = lay.p(r * math.cos(a1), -r * math.sin(a1))
    x2, y2 = lay.p(r * math.cos(a2), -r * math.sin(a2))
    rr = lay.l(r)
    # counter-clockwise on screen -> sweep flag 0
    return f"M{_f(x1)},{_f(y1)}A{_f(rr)},{_f(rr)} 0 0 0 {_f(x2)},{_f(y2)}"


def _grad_xml(attr: str, lay: Layout, indent: str) -> str:
    x1, y1 = lay.p(*GRAD_FROM)
    x2, y2 = lay.p(*GRAD_TO)
    return (
        f'{indent}<aapt:attr name="android:{attr}">\n'
        f'{indent}    <gradient android:type="linear" android:startX="{_f(x1)}" android:startY="{_f(y1)}" '
        f'android:endX="{_f(x2)}" android:endY="{_f(y2)}">\n'
        f'{indent}        <item android:offset="0" android:color="{hexc(INDIGO)}" />\n'
        f'{indent}        <item android:offset="1" android:color="{hexc(CYAN)}" />\n'
        f'{indent}    </gradient>\n'
        f'{indent}</aapt:attr>\n'
    )


VEC_HEAD = ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="{w}dp" android:height="{w}dp"\n'
            '    android:viewportWidth="{w}" android:viewportHeight="{w}">\n')


def android_foreground_xml() -> str:
    lay = Layout(108, 1.15)  # content stays inside the 66dp adaptive safe zone
    cx, cy = lay.p(0, 0)
    out = VEC_HEAD.format(w=108)
    out += (f'    <path android:pathData="{_circle_path(cx, cy, lay.l(RING_R))}"\n'
            f'        android:strokeWidth="{_f(lay.l(RING_W))}">\n'
            + _grad_xml("strokeColor", lay, "        ") + "    </path>\n")
    out += (f'    <path android:pathData="{_circle_path(cx, cy, lay.l(GLASS_R))}">\n'
            + _grad_xml("fillColor", lay, "        ") + "    </path>\n")
    out += (f'    <path android:fillColor="{hexc(PUPIL)}"\n'
            f'        android:pathData="{_circle_path(cx, cy, lay.l(PUPIL_R))}" />\n')
    gx, gy = lay.p(*GLINT_OFF)
    out += (f'    <path android:fillColor="#E6FFFFFF"\n'
            f'        android:pathData="{_circle_path(gx, gy, lay.l(GLINT_R))}" />\n')
    for r in ARC_RADII:
        out += (f'    <path android:pathData="{_arc_path(lay, r)}"\n'
                f'        android:strokeWidth="{_f(lay.l(ARC_W))}" android:strokeLineCap="round">\n'
                + _grad_xml("strokeColor", lay, "        ") + "    </path>\n")
    return out + "</vector>\n"


def android_background_xml() -> str:
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    xmlns:aapt="http://schemas.android.com/aapt"\n'
        '    android:width="108dp" android:height="108dp"\n'
        '    android:viewportWidth="108" android:viewportHeight="108">\n'
        '    <path android:pathData="M0,0h108v108h-108z">\n'
        '        <aapt:attr name="android:fillColor">\n'
        '            <gradient android:type="linear" android:startX="54" android:startY="0" '
        'android:endX="54" android:endY="108">\n'
        f'                <item android:offset="0" android:color="{hexc(BG_TOP)}" />\n'
        f'                <item android:offset="1" android:color="{hexc(BG_BOT)}" />\n'
        '            </gradient>\n'
        '        </aapt:attr>\n'
        '    </path>\n'
        '</vector>\n'
    )


def _mono_xml(viewport: int, k: float, color: str, dot_r: float) -> str:
    lay = Layout(viewport, k)
    cx, cy = lay.p(0, 0)
    out = VEC_HEAD.format(w=viewport)
    out += (f'    <path android:strokeColor="{color}" android:strokeWidth="{_f(lay.l(RING_W))}"\n'
            f'        android:pathData="{_circle_path(cx, cy, lay.l(RING_R))}" />\n')
    out += (f'    <path android:fillColor="{color}"\n'
            f'        android:pathData="{_circle_path(cx, cy, lay.l(dot_r))}" />\n')
    for r in ARC_RADII:
        out += (f'    <path android:strokeColor="{color}" android:strokeWidth="{_f(lay.l(ARC_W))}" '
                f'android:strokeLineCap="round"\n'
                f'        android:pathData="{_arc_path(lay, r)}" />\n')
    return out + "</vector>\n"


def android_monochrome_xml() -> str:
    return _mono_xml(108, 1.15, "#FFFFFFFF", 6.2)


def android_stat_xml() -> str:
    # Status-bar glyph: flat white, slightly heavier proportions so it survives at 24dp.
    return _mono_xml(24, 1.6, "#FFFFFFFF", 7.0)


def adaptive_xml() -> str:
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@drawable/ic_launcher_background" />\n'
        '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
        '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
        '</adaptive-icon>\n'
    )


# ------------------------------------------------------------------ SVG
def svg_icon() -> str:
    lay = Layout(512, 1.2)
    cx, cy = lay.p(0, 0)
    x1, y1 = lay.p(*GRAD_FROM)
    x2, y2 = lay.p(*GRAD_TO)
    gx, gy = lay.p(*GLINT_OFF)
    arcs = "\n".join(
        f'  <path d="{_arc_path(lay, r)}" fill="none" stroke="url(#g)" '
        f'stroke-width="{_f(lay.l(ARC_W))}" stroke-linecap="round"/>' for r in ARC_RADII)
    return f'''<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">
  <title>SecureCam</title>
  <defs>
    <linearGradient id="bg" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="{hexc(BG_TOP)}"/>
      <stop offset="1" stop-color="{hexc(BG_BOT)}"/>
    </linearGradient>
    <linearGradient id="g" gradientUnits="userSpaceOnUse" x1="{_f(x1)}" y1="{_f(y1)}" x2="{_f(x2)}" y2="{_f(y2)}">
      <stop offset="0" stop-color="{hexc(INDIGO)}"/>
      <stop offset="1" stop-color="{hexc(CYAN)}"/>
    </linearGradient>
  </defs>
  <rect width="512" height="512" rx="114" fill="url(#bg)"/>
  <circle cx="{_f(cx)}" cy="{_f(cy)}" r="{_f(lay.l(RING_R))}" fill="none" stroke="url(#g)" stroke-width="{_f(lay.l(RING_W))}"/>
  <circle cx="{_f(cx)}" cy="{_f(cy)}" r="{_f(lay.l(GLASS_R))}" fill="url(#g)"/>
  <circle cx="{_f(cx)}" cy="{_f(cy)}" r="{_f(lay.l(PUPIL_R))}" fill="{hexc(PUPIL)}"/>
  <circle cx="{_f(gx)}" cy="{_f(gy)}" r="{_f(lay.l(GLINT_R))}" fill="#FFFFFF" fill-opacity="0.9"/>
{arcs}
</svg>
'''


# ------------------------------------------------------------------ writers
def write(path: Path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    if isinstance(data, str):
        path.write_text(data, encoding="utf-8", newline="\n")
    else:
        path.write_bytes(data)
    print("wrote", path.relative_to(ROOT))


def main() -> int:
    # --- master vector
    write(ASSETS / "icon.svg", svg_icon())

    # --- Windows .ico (each size rendered natively, not down-scaled) + Qt PNGs
    sizes = (16, 32, 48, 64, 128, 256)
    imgs = {s: render_png(s) for s in sizes}
    ico = ASSETS / "app.ico"
    ico.parent.mkdir(parents=True, exist_ok=True)
    imgs[256].save(
        ico, format="ICO", sizes=[(s, s) for s in sizes],
        append_images=[imgs[s] for s in sizes if s != 256],
    )
    print("wrote", ico.relative_to(ROOT))
    for s in (*sizes, 512):
        im = imgs.get(s) or render_png(s)
        out = ASSETS / "png" / f"icon_{s}.png"
        out.parent.mkdir(parents=True, exist_ok=True)
        im.save(out, optimize=True)
        print("wrote", out.relative_to(ROOT))

    # --- Android
    dens = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for name, px in dens.items():
        d = RES / f"mipmap-{name}"
        d.mkdir(parents=True, exist_ok=True)
        render_png(px, "square").save(d / "ic_launcher.png", optimize=True)
        render_png(px, "round").save(d / "ic_launcher_round.png", optimize=True)
        print("wrote", (d / "ic_launcher.png").relative_to(ROOT), "+ round")
    write(RES / "mipmap-anydpi-v26" / "ic_launcher.xml", adaptive_xml())
    write(RES / "mipmap-anydpi-v26" / "ic_launcher_round.xml", adaptive_xml())
    write(RES / "drawable" / "ic_launcher_background.xml", android_background_xml())
    write(RES / "drawable" / "ic_launcher_foreground.xml", android_foreground_xml())
    write(RES / "drawable" / "ic_launcher_monochrome.xml", android_monochrome_xml())
    write(RES / "drawable" / "ic_stat.xml", android_stat_xml())
    # In-app logo (Compose painterResource cannot load adaptive-icon XML, so use a plain PNG)
    logo = RES / "drawable-nodpi" / "brand_logo.png"
    logo.parent.mkdir(parents=True, exist_ok=True)
    render_png(384, "square").save(logo, optimize=True)
    print("wrote", logo.relative_to(ROOT))
    return 0


if __name__ == "__main__":
    sys.exit(main())
