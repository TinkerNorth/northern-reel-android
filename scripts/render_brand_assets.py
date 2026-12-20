#!/usr/bin/env python3
"""Render Northern Reel's launcher icon, TV banner, master SVG and Play graphics from one geometry.

Follows the TinkerNorth / Dish / Satellite master-mark specification:
  - Canonical 200x200 master coordinate frame with the exact eight-tooth flared rounded
    gear outline (stroke-width 10, stroke-linejoin round) and matching inner ring
    (r=58, stroke-width 10) shared across Dish and Satellite.
  - All eight outer gear teeth remain solid and unbroken; a flowing wavy 35mm film strip
    sweeps gracefully across the interior (halo-cutting only the r=58 inner ring), with
    three curved cinema frames and a faceted TinkerNorth north-compass arrowhead centered
    in the hero middle window.
  - Family palette: #8FCFE3 primary (@color/tn_logo) + #CCE9F2 highlight
    (@color/tn_logo_highlight, exact #FFFFFF @ 55% over #8FCFE3) on #060818
    (@color/navy_900) deep-space navy.

Writes, relative to the repository root:
  art/trivia-master.svg                                      canonical 200x200 master SVG
  app/src/main/res/drawable/ic_launcher_background.xml       adaptive icon background
  app/src/main/res/drawable/ic_launcher_foreground.xml       adaptive icon foreground, 108dp
  app/src/main/res/drawable/ic_launcher_monochrome.xml       themed icon layer, Android 13+
  app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml         the adaptive icon
  app/src/main/res/mipmap-*dpi/ic_launcher.png               Android 7 icons, 48 to 192 px
  app/src/main/res/drawable-*dpi/banner.png                  TV launcher banner, 160x90dp
  play/metadata/android/<locale>/images/icon/trivia-icon-512.png                  512x512
  play/metadata/android/<locale>/images/featureGraphic/trivia-feature-graphic.png 1024x500
  play/metadata/android/<locale>/images/tvBanner/trivia-tv-banner.png             1280x720

Usage:
  python3 scripts/render_brand_assets.py                 rewrite every file above
  python3 scripts/render_brand_assets.py --out DIR       write the same tree under DIR
  python3 scripts/render_brand_assets.py --preview DIR   also write adaptive & vector previews to DIR

Requires rsvg-convert (librsvg) and magick (ImageMagick 7) on PATH. Colours are read from
app/src/main/res/values/colors_primitives.xml and banner text uses the bundled Roboto Mono
Bold TTF in app/src/main/res/font/roboto_mono_bold.ttf.
"""

import argparse
import math
import shutil
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
RES = Path("app/src/main/res")
PLAY_ANDROID = Path("play/metadata/android")
COLOURS_FILE = REPO_ROOT / RES / "values" / "colors_primitives.xml"
DEFAULT_TEXT_FONT = REPO_ROOT / RES / "font" / "roboto_mono_bold.ttf"
NOTE = "Written by scripts/render_brand_assets.py: change the script and run it again."

# ---- Canonical 200x200 TinkerNorth / Dish / Satellite master-mark geometry ----------------

MASTER_VIEWBOX = 200.0
MASTER_CENTRE = 100.0
# Outer stroked extent of GEAR_PATH (tip y=7.73 minus half stroke 5 = 2.73 to 197.27).
GEAR_VISUAL_SPAN = 194.54

# Byte-for-byte canonical TinkerNorth / Dish / Satellite 8-tooth flared gear outline.
GEAR_PATH = (
    "M85.5,25.4L82.06,7.73L117.94,7.73L114.5,25.4"
    "A76,76 0 0,1 142.5,36.99L152.56,22.07L177.93,47.44L163.01,57.5"
    "A76,76 0 0,1 174.6,85.5L192.27,82.06L192.27,117.94L174.6,114.5"
    "A76,76 0 0,1 163.01,142.5L177.93,152.56L152.56,177.93L142.5,163.01"
    "A76,76 0 0,1 114.5,174.6L117.94,192.27L82.06,192.27L85.5,174.6"
    "A76,76 0 0,1 57.5,163.01L47.44,177.93L22.07,152.56L36.99,142.5"
    "A76,76 0 0,1 25.4,114.5L7.73,117.94L7.73,82.06L25.4,85.5"
    "A76,76 0 0,1 36.99,57.5L22.07,47.44L47.44,22.07L57.5,36.99"
    "A76,76 0 0,1 85.5,25.4Z"
)

RING_RADIUS = 58.0
RING_STROKE = 10.0

# Faceted TinkerNorth North Compass Arrowhead centered inside the hero cinema frame.
COMPASS_OUTLINE = "M100,78L113.5,116L100,109.5L86.5,116Z"
COMPASS_FACET = "M100,83L100,106.5L90.5,111.5Z"
COMPASS_HALO_STROKE = 6.5

# Adaptive icon canvas (108dp): mark gear spans 61.5dp tip-to-tip (matching Dish's 61.25dp
# inside Android's 66dp safe circle, leaving 2.25dp clearance to the safe boundary).
ADAPTIVE_CANVAS = 108.0
ADAPTIVE_MARK_SPAN = 61.5
ADAPTIVE_SAFE_DIAMETER = 66.0

# Legacy Android 7 launcher icons (rounded obsidian square, mark at 72% of icon size).
LEGACY_ICONS = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
LEGACY_CORNER = 0.18
LEGACY_MARK = 0.72

# TV launcher banners (160x90dp baseline at xhdpi = 320x180px).
BANNER_SIZE = (320, 180)
BANNER_SCALES = {"mdpi": 0.5, "hdpi": 0.75, "xhdpi": 1.0, "xxhdpi": 1.5}
BANNER_MARK = 114.0  # gear tip-to-tip at xhdpi
BANNER_GAP = 16.0  # between mark and wordmark column
BANNER_TITLE = (("Northern", "Reel"), 30.0, "paper_50")
BANNER_TITLE_GAP = 6.0  # tight leading between stacked title lines
BANNER_WORDMARK = ("TinkerNorth", 15.0, "tn_logo")
BANNER_LINE_GAP = 12.0  # separation between title stack and TinkerNorth wordmark
BANNER_GLOW_RADIUS = 96.0
BANNER_MARGIN = 16.0

# Google Play listing graphics (written to every locale under play/metadata/android/).
PLAY_ICON = (512, 360.0)  # full-bleed obsidian square, mark at ~70% (matching Dish)
TV_BANNER = ((1280, 720), 4.0)
FEATURE_GRAPHIC = ((1024, 500), 500.0 / 180.0)

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
ALPHA_COLOUR_TYPES = (4, 6)


# ---- Palette & PNG verification -----------------------------------------------------------


def read_palette(path: Path) -> dict[str, str]:
    """Read opaque primitive hex strings ('#RRGGBB') by resource name, skipping translucent tones."""
    palette: dict[str, str] = {}
    for colour in ET.parse(path).getroot().iter("color"):
        value = colour.text.strip().lstrip("#")
        if len(value) == 8:
            if value[:2].upper() != "FF":
                continue
            value = value[2:]
        palette[colour.get("name")] = f"#{value.upper()}"
    return palette


def verify_png(path: Path, expected_size: tuple[int, int], expect_alpha: bool) -> None:
    """Confirm written PNG dimensions and alpha presence directly from its header chunks."""
    data = path.read_bytes()
    assert len(data) >= 26 and data[:8] == PNG_SIGNATURE and data[12:16] == b"IHDR", f"{path}: invalid PNG"
    width, height, _depth, colour_type = struct.unpack(">IIBB", data[16:26])
    offset = len(PNG_SIGNATURE)
    has_trns = False
    while offset + 8 <= len(data):
        length = struct.unpack(">I", data[offset : offset + 4])[0]
        kind = data[offset + 4 : offset + 8]
        if kind == b"tRNS":
            has_trns = True
        if kind in (b"IDAT", b"IEND"):
            break
        offset += 12 + length
    has_alpha = colour_type in ALPHA_COLOUR_TYPES or has_trns
    assert (width, height) == expected_size, f"{path}: got {width}x{height}, expected {expected_size[0]}x{expected_size[1]}"
    assert has_alpha == expect_alpha, f"{path}: has_alpha={has_alpha}, expected {expect_alpha}"


def require_tools() -> tuple[str, str]:
    rsvg = shutil.which("rsvg-convert")
    magick = shutil.which("magick")
    if not rsvg or not magick:
        raise RuntimeError(
            "Both 'rsvg-convert' (librsvg) and 'magick' (ImageMagick 7) must be installed on PATH."
        )
    return rsvg, magick


# ---- Analytical wavy 35mm film-strip geometry & cubic Bezier fitting ----------------------


def fmt(value: float, digits: int = 2) -> str:
    text = f"{value:.{digits}f}".rstrip("0").rstrip(".")
    return "0" if text in ("", "-0") else text


def fit_cubic(pts: list[tuple[float, float]]) -> tuple[tuple[float, float], tuple[float, float]]:
    """Least-squares cubic Bezier control points (C1, C2) with exact endpoints P0, P3."""
    p0, p3 = pts[0], pts[-1]
    n = len(pts) - 1
    # Arc-length chord parameterization
    cum = [0.0]
    for i in range(1, len(pts)):
        cum.append(cum[-1] + math.hypot(pts[i][0] - pts[i - 1][0], pts[i][1] - pts[i - 1][1]))
    total = cum[-1] or 1.0
    ts = [c / total for c in cum]

    a11 = a12 = a22 = 0.0
    b1x = b1y = b2x = b2y = 0.0
    for t, (px, py) in zip(ts, pts):
        u = 1.0 - t
        b0 = u * u * u
        b1 = 3.0 * u * u * t
        b2 = 3.0 * u * t * t
        b3 = t * t * t
        rx = px - b0 * p0[0] - b3 * p3[0]
        ry = py - b0 * p0[1] - b3 * p3[1]
        a11 += b1 * b1
        a12 += b1 * b2
        a22 += b2 * b2
        b1x += b1 * rx
        b1y += b1 * ry
        b2x += b2 * rx
        b2y += b2 * ry

    det = a11 * a22 - a12 * a12
    if abs(det) < 1e-12:
        c1 = (p0[0] + (p3[0] - p0[0]) / 3.0, p0[1] + (p3[1] - p0[1]) / 3.0)
        c2 = (p0[0] + 2.0 * (p3[0] - p0[0]) / 3.0, p0[1] + 2.0 * (p3[1] - p0[1]) / 3.0)
        return c1, c2
    c1 = ((a22 * b1x - a12 * b2x) / det, (a22 * b1y - a12 * b2y) / det)
    c2 = ((-a12 * b1x + a11 * b2x) / det, (-a12 * b1y + a11 * b2y) / det)
    return c1, c2


class WaveCurve:
    """Smooth analytical S-wave centerline with arc-length sampling and exact offset curves."""

    def __init__(self, x0: float, x1: float, amp: float, freq: float = 0.78, y_mid: float = 100.0):
        self.x0 = x0
        self.x1 = x1
        self.span = x1 - x0
        self.amp = amp
        self.freq = freq
        self.y_mid = y_mid
        n = 500
        self.xs = [x0 + self.span * i / n for i in range(n + 1)]
        self.pts = [self._eval(x) for x in self.xs]
        self.s = [0.0]
        for i in range(1, n + 1):
            self.s.append(self.s[-1] + math.hypot(self.pts[i][0] - self.pts[i - 1][0], self.pts[i][1] - self.pts[i - 1][1]))
        self.total_len = self.s[-1]

    def _eval(self, x: float) -> tuple[float, float]:
        u = (x - (self.x0 + self.x1) / 2.0) / (self.span / 2.0)
        return (x, self.y_mid - self.amp * math.sin(self.freq * math.pi * u))

    def _deriv(self, x: float) -> tuple[float, float]:
        eps = 1e-3
        xa, ya = self._eval(x - eps)
        xb, yb = self._eval(x + eps)
        dx, dy = xb - xa, yb - ya
        mag = math.hypot(dx, dy)
        return (dx / mag, dy / mag)

    def x_at_s(self, s_target: float) -> float:
        lo, hi = 0, len(self.s) - 1
        while lo + 1 < hi:
            mid = (lo + hi) // 2
            if self.s[mid] <= s_target:
                lo = mid
            else:
                hi = mid
        t = 0.0 if self.s[hi] == self.s[lo] else (s_target - self.s[lo]) / (self.s[hi] - self.s[lo])
        return self.xs[lo] + t * (self.xs[hi] - self.xs[lo])

    def frame_at_s(self, s_val: float) -> tuple[float, float, float, float, float]:
        if s_val < 0.0:
            cx0, cy0 = self._eval(self.x0)
            tx, ty = self._deriv(self.x0)
            return cx0 + tx * s_val, cy0 + ty * s_val, tx, ty, math.degrees(math.atan2(ty, tx))
        if s_val > self.total_len:
            cx1, cy1 = self._eval(self.x1)
            tx, ty = self._deriv(self.x1)
            ds = s_val - self.total_len
            return cx1 + tx * ds, cy1 + ty * ds, tx, ty, math.degrees(math.atan2(ty, tx))
        x = self.x_at_s(s_val)
        cx, cy = self._eval(x)
        tx, ty = self._deriv(x)
        return cx, cy, tx, ty, math.degrees(math.atan2(ty, tx))

    def offset_pt(self, s_val: float, n_off: float) -> tuple[float, float]:
        cx, cy, tx, ty, _ = self.frame_at_s(s_val)
        return (cx - ty * n_off, cy + tx * n_off)

    def cubic_chain(self, s_start: float, s_end: float, n_off: float, pieces: int = 1, include_move: bool = True, digits: int = 1) -> str:
        """Emit compact cubic Bezier command(s) matching the offset curve to <0.08px."""
        cmds: list[str] = []
        for k in range(pieces):
            sa = s_start + (s_end - s_start) * k / pieces
            sb = s_start + (s_end - s_start) * (k + 1) / pieces
            samples = [self.offset_pt(sa + (sb - sa) * i / 16, n_off) for i in range(17)]
            c1, c2 = fit_cubic(samples)
            p0, p3 = samples[0], samples[-1]
            if k == 0 and include_move:
                cmds.append(f"M{fmt(p0[0], digits)},{fmt(p0[1], digits)}")
            cmds.append(
                f"C{fmt(c1[0], digits)},{fmt(c1[1], digits)} "
                f"{fmt(c2[0], digits)},{fmt(c2[1], digits)} "
                f"{fmt(p3[0], digits)},{fmt(p3[1], digits)}"
            )
        return "".join(cmds)

    def ribbon_cubic_path(self, s_start: float, s_end: float, half_w: float, pieces: int = 2, digits: int = 1) -> str:
        top = self.cubic_chain(s_start, s_end, -half_w, pieces=pieces, include_move=True, digits=digits)
        p_bot_start = self.offset_pt(s_end, half_w)
        bot = self.cubic_chain(s_end, s_start, half_w, pieces=pieces, include_move=False, digits=digits)
        return f"{top}L{fmt(p_bot_start[0], digits)},{fmt(p_bot_start[1], digits)}{bot}Z"

    def sprocket_rects_svg(
        self, s_start: float, s_end: float, count: int, rail_off: float, w: float, h: float, rx: float, skip: set[int]
    ) -> str:
        parts = []
        for i in range(count):
            if i in skip:
                continue
            s_val = s_start + (s_end - s_start) * (i + 0.5) / count
            _, _, _, _, ang = self.frame_at_s(s_val)
            for sign in (-1.0, 1.0):
                px, py = self.offset_pt(s_val, sign * rail_off)
                parts.append(
                    f'<rect x="{fmt(-w / 2)}" y="{fmt(-h / 2)}" width="{fmt(w)}" height="{fmt(h)}" rx="{fmt(rx)}" '
                    f'fill="black" transform="translate({fmt(px)},{fmt(py)}) rotate({fmt(ang)})" />'
                )
        return "\n      ".join(parts)

    def sprocket_subpaths(
        self, indices: list[int], s_start: float, s_end: float, count: int, rail_off: float, w: float, h: float, digits: int = 1
    ) -> str:
        """Compact oriented quad subpaths for Android VectorDrawable evenOdd sprocket cutouts."""
        hw, hh = w / 2.0, h / 2.0
        parts = []
        for i in indices:
            s_val = s_start + (s_end - s_start) * (i + 0.5) / count
            _, _, tx, ty, _ = self.frame_at_s(s_val)
            nx, ny = -ty, tx
            for sign in (-1.0, 1.0):
                cx, cy = self.offset_pt(s_val, sign * rail_off)
                corners = [
                    (cx - hw * tx - hh * nx, cy - hw * ty - hh * ny),
                    (cx + hw * tx - hh * nx, cy + hw * ty - hh * ny),
                    (cx + hw * tx + hh * nx, cy + hw * ty + hh * ny),
                    (cx - hw * tx + hh * nx, cy - hw * ty + hh * ny),
                ]
                parts.append(
                    f"M{fmt(corners[0][0], digits)},{fmt(corners[0][1], digits)}"
                    + "".join(f"L{fmt(px, digits)},{fmt(py, digits)}" for px, py in corners[1:])
                    + "Z"
                )
        return "".join(parts)

    def max_radius(self, s_start: float, s_end: float, half_w: float) -> float:
        pts = [self.offset_pt(s_start + (s_end - s_start) * i / 80, sign * half_w) for sign in (-1.0, 1.0) for i in range(81)]
        return max(math.hypot(px - MASTER_CENTRE, py - MASTER_CENTRE) for px, py in pts)

    def circle_crossing_angle(self, n_off: float, s_lo: float, s_hi: float, radius: float) -> float:
        """Bisect along offset curve to find screen-clockwise angle (deg) where it crosses r=radius."""
        def err(s_val: float) -> float:
            px, py = self.offset_pt(s_val, n_off)
            return math.hypot(px - MASTER_CENTRE, py - MASTER_CENTRE) - radius

        a, b = s_lo, s_hi
        ea, eb = err(a), err(b)
        assert ea * eb <= 0.0, f"Offset {n_off} does not cross r={radius} on [{s_lo}, {s_hi}] ({ea:.2f}, {eb:.2f})"
        for _ in range(40):
            m = 0.5 * (a + b)
            em = err(m)
            if ea * em <= 0.0:
                b, eb = m, em
            else:
                a, ea = m, em
        px, py = self.offset_pt(0.5 * (a + b), n_off)
        return math.degrees(math.atan2(py - MASTER_CENTRE, px - MASTER_CENTRE)) % 360.0


# Build canonical Option 3 wavy film-strip paths once (single source of truth for SVG + Android XML).
WAVE = WaveCurve(x0=46.0, x1=154.0, amp=7.5, freq=0.78, y_mid=100.0)
WAVE_LEN = WAVE.total_len
assert WAVE.max_radius(0.0, WAVE_LEN, 22.0 + 1.8) <= 66.2, "Film strip violates dark moat inside r=71 gear wall"

RIBBON_BODY_SVG = WAVE.ribbon_cubic_path(0.0, WAVE_LEN, half_w=22.0, pieces=2, digits=2)
RIBBON_HALO_SVG = WAVE.ribbon_cubic_path(-18.0, WAVE_LEN + 18.0, half_w=27.5, pieces=2, digits=2)
TOP_HL_SVG = WAVE.cubic_chain(4.0, WAVE_LEN - 4.0, -20.0, pieces=2, include_move=True, digits=2)
BOT_HL_SVG = WAVE.cubic_chain(4.0, WAVE_LEN - 4.0, 20.0, pieces=2, include_move=True, digits=2)
SPROCKETS_SVG = WAVE.sprocket_rects_svg(7.5, WAVE_LEN - 7.5, count=7, rail_off=16.0, w=6.6, h=4.2, rx=1.1, skip={3})

FRAME_1_SVG = WAVE.ribbon_cubic_path(6.5, WAVE_LEN * 0.275, half_w=10.8, pieces=1, digits=2)
FRAME_2_SVG = WAVE.ribbon_cubic_path(WAVE_LEN * 0.325, WAVE_LEN * 0.675, half_w=11.4, pieces=1, digits=2)
FRAME_3_SVG = WAVE.ribbon_cubic_path(WAVE_LEN * 0.725, WAVE_LEN - 6.5, half_w=10.8, pieces=1, digits=2)


def ring_arc_path(deg_start: float, deg_end: float) -> str:
    a0, a1 = math.radians(deg_start), math.radians(deg_end)
    x0 = MASTER_CENTRE + RING_RADIUS * math.cos(a0)
    y0 = MASTER_CENTRE + RING_RADIUS * math.sin(a0)
    x1 = MASTER_CENTRE + RING_RADIUS * math.cos(a1)
    y1 = MASTER_CENTRE + RING_RADIUS * math.sin(a1)
    large = 1 if (deg_end - deg_start) % 360 > 180 else 0
    return f"M{fmt(x0)},{fmt(y0)}A{fmt(RING_RADIUS)},{fmt(RING_RADIUS)} 0 {large},1 {fmt(x1)},{fmt(y1)}"


# Exact inner-ring arc endpoints matching the SVG halo mask (half_w=27.5 + stroke/2=1.5 = 29.0).
_RING_HALO_W = 29.0
_TOP_START = WAVE.circle_crossing_angle(-_RING_HALO_W, -18.0, WAVE_LEN * 0.35, RING_RADIUS)
_TOP_END = WAVE.circle_crossing_angle(-_RING_HALO_W, WAVE_LEN * 0.65, WAVE_LEN + 18.0, RING_RADIUS)
_BOT_START = WAVE.circle_crossing_angle(_RING_HALO_W, WAVE_LEN * 0.65, WAVE_LEN + 18.0, RING_RADIUS)
_BOT_END = WAVE.circle_crossing_angle(_RING_HALO_W, -18.0, WAVE_LEN * 0.35, RING_RADIUS)
TOP_RING_ARC = ring_arc_path(_TOP_START, _TOP_END)
BOT_RING_ARC = ring_arc_path(_BOT_START, _BOT_END)


def _build_vector_film_paths() -> tuple[str, str, str, str, str]:
    """Build ultra-compact (<650 char) true-transparency evenOdd VectorDrawable film strip paths.

    Splits cleanly into left & right halves along the exact parallel halo contour of the centered
    compass arrowhead so:
      - Every <path android:pathData> stays well under Android Lint's 800-char VectorPath limit.
      - Both full-colour foreground AND Android 13+ monochrome themed icon keep true transparent
        cutouts for all 12 sprockets, all 3 cinema windows, and a uniform dark halo around the compass.
    """
    hw_out = 23.8  # matches SVG body half_w=22.0 + stroke-width 3.6/2
    hw_f13 = 11.6  # matches SVG frame half_w=10.8 + stroke-width 1.6/2
    hw_f2 = 12.2   # matches SVG hero center frame half_w=11.4 + stroke-width 1.6/2
    halo_r = COMPASS_HALO_STROKE / 2.0 + 0.5  # ~3.75px clean visual halo around compass blades

    # Solve exact s where an offset rail intersects a line parallel to the left/right compass blade.
    # Left blade: (100, 78) -> (86.5, 116); outward normal (-0.942, -0.335).
    # Right blade: (100, 78) -> (113.5, 116); outward normal (+0.942, -0.335).
    def s_at_blade(n_off: float, side: float) -> float:
        # side = -1 for left blade halo, +1 for right blade halo
        bx, by = 13.5 * side, 38.0
        blen = math.hypot(bx, by)
        nx, ny = (by / blen) * side, -(bx / blen) * side  # wait: outward normal of blade
        # Verify outward: left blade (side=-1): dx=-13.5, dy=38 -> outward left is (-38, -13.5)/blen
        nx, ny = (side * 38.0 / blen), (-13.5 / blen)
        # Line passes through (100, 78) + halo_r * (nx, ny) with direction (bx, by)
        lx0, ly0 = 100.0 + halo_r * nx, 78.0 + halo_r * ny

        def signed_dist(s_val: float) -> float:
            px, py = WAVE.offset_pt(s_val, n_off)
            return (px - lx0) * nx + (py - ly0) * ny

        lo, hi = WAVE_LEN * 0.25, WAVE_LEN * 0.75
        elo, ehi = signed_dist(lo), signed_dist(hi)
        for _ in range(36):
            mid = 0.5 * (lo + hi)
            emid = signed_dist(mid)
            if elo * emid <= 0.0:
                hi, ehi = mid, emid
            else:
                lo, elo = mid, emid
        return 0.5 * (lo + hi)

    s_top_out_l = s_at_blade(-hw_out, -1.0)
    s_top_in_l = s_at_blade(-hw_f2, -1.0)
    s_top_out_r = s_at_blade(-hw_out, +1.0)
    s_top_in_r = s_at_blade(-hw_f2, +1.0)

    # Left wing sits over the trough (y_bot_outer ~ 128 at x=86.5), so the bottom rail flows unbroken
    # under the left wing & chevron notch, then terminates cleanly at the inner right-wing halo (~x=109.5)
    # where the rising wave meets (113.5, 116). The right half starts cleanly on the far side (~x=117.5)!
    s_f2_l = WAVE_LEN * 0.325
    s_f2_r = WAVE_LEN * 0.675
    s_bot_l_end = WAVE_LEN * 0.555   # cleanly stops right before the compass right-wing halo
    s_bot_r_start = WAVE_LEN * 0.658  # cleanly resumes right after the compass right-wing halo

    p_f2_tl_r = WAVE.offset_pt(s_top_in_l, -hw_f2)
    p_f2_tl_l = WAVE.offset_pt(s_f2_l, -hw_f2)
    p_f2_bl_l = WAVE.offset_pt(s_f2_l, hw_f2)
    p_bot_l_out = WAVE.offset_pt(s_bot_l_end, hw_out)
    left_outer = (
        WAVE.cubic_chain(0.0, s_top_out_l, -hw_out, pieces=1, include_move=True, digits=1)
        + f"L{fmt(p_f2_tl_r[0], 1)},{fmt(p_f2_tl_r[1], 1)}"
        + WAVE.cubic_chain(s_top_in_l, s_f2_l, -hw_f2, pieces=1, include_move=False, digits=1)
        + f"L{fmt(p_f2_bl_l[0], 1)},{fmt(p_f2_bl_l[1], 1)}"
        + "L83.4,118.4Q86.2,121.0 89.2,119.4L100.0,113.8L109.2,118.5"
        + f"L{fmt(p_bot_l_out[0], 1)},{fmt(p_bot_l_out[1], 1)}"
        + WAVE.cubic_chain(s_bot_l_end, 0.0, hw_out, pieces=1, include_move=False, digits=1)
        + "Z"
    )
    left_f1 = WAVE.ribbon_cubic_path(6.5, WAVE_LEN * 0.275, half_w=hw_f13, pieces=1, digits=1)
    left_sprockets = WAVE.sprocket_subpaths([0, 1, 2], 7.5, WAVE_LEN - 7.5, count=7, rail_off=16.0, w=6.6, h=4.2, digits=1)
    left_film = left_outer + left_f1 + left_sprockets

    p_bot_r_end = WAVE.offset_pt(WAVE_LEN, hw_out)
    p_f2_br_r = WAVE.offset_pt(s_f2_r, hw_f2)
    p_f2_tr_r = WAVE.offset_pt(s_f2_r, -hw_f2)
    right_outer = (
        WAVE.cubic_chain(s_top_out_r, WAVE_LEN, -hw_out, pieces=1, include_move=True, digits=1)
        + f"L{fmt(p_bot_r_end[0], 1)},{fmt(p_bot_r_end[1], 1)}"
        + WAVE.cubic_chain(WAVE_LEN, s_bot_r_start, hw_out, pieces=1, include_move=False, digits=1)
        + f"L{fmt(p_f2_br_r[0], 1)},{fmt(p_f2_br_r[1], 1)}"
        + f"L{fmt(p_f2_tr_r[0], 1)},{fmt(p_f2_tr_r[1], 1)}"
        + WAVE.cubic_chain(s_f2_r, s_top_in_r, -hw_f2, pieces=1, include_move=False, digits=1)
        + "Z"
    )
    right_f3 = WAVE.ribbon_cubic_path(WAVE_LEN * 0.725, WAVE_LEN - 6.5, half_w=hw_f13, pieces=1, digits=1)
    right_sprockets = WAVE.sprocket_subpaths([4, 5, 6], 7.5, WAVE_LEN - 7.5, count=7, rail_off=16.0, w=6.6, h=4.2, digits=1)
    right_film = right_outer + right_f3 + right_sprockets

    # Crisp edge highlight strokes (skipping top tip & right-wing bottom break cleanly)
    hl_top_l = WAVE.cubic_chain(4.0, s_top_out_l - 1.5, -20.0, pieces=1, include_move=True, digits=1)
    hl_top_r = WAVE.cubic_chain(s_top_out_r + 1.5, WAVE_LEN - 4.0, -20.0, pieces=1, include_move=True, digits=1)
    hl_bot = (
        WAVE.cubic_chain(4.0, s_bot_l_end - 1.5, 20.0, pieces=1, include_move=True, digits=1)
        + WAVE.cubic_chain(s_bot_r_start + 1.5, WAVE_LEN - 4.0, 20.0, pieces=1, include_move=True, digits=1)
    )

    for label, path in (
        ("LEFT_FILM_VECTOR", left_film),
        ("RIGHT_FILM_VECTOR", right_film),
        ("HL_TOP_L_VECTOR", hl_top_l),
        ("HL_TOP_R_VECTOR", hl_top_r),
        ("HL_BOT_VECTOR", hl_bot),
    ):
        assert len(path) < 750, f"{label} length {len(path)} approaches Android Lint 800-char VectorPath cap"

    return left_film, right_film, hl_top_l, hl_top_r, hl_bot


LEFT_FILM_VECTOR, RIGHT_FILM_VECTOR, HL_TOP_L_VECTOR, HL_TOP_R_VECTOR, HL_BOT_VECTOR = _build_vector_film_paths()


# ---- SVG & Android VectorDrawable generation ----------------------------------------------


def _mark_svg_defs(prefix: str) -> str:
    return (
        f'    <mask id="{prefix}-ring" maskUnits="userSpaceOnUse" x="0" y="0" width="200" height="200">\n'
        '      <rect x="0" y="0" width="200" height="200" fill="white" />\n'
        f'      <path d="{RIBBON_HALO_SVG}" fill="black" stroke="black" stroke-width="3" stroke-linejoin="round" />\n'
        "    </mask>\n"
        f'    <mask id="{prefix}-strip" maskUnits="userSpaceOnUse" x="0" y="0" width="200" height="200">\n'
        '      <rect x="0" y="0" width="200" height="200" fill="white" />\n'
        f"      {SPROCKETS_SVG}\n"
        f'      <path d="{FRAME_1_SVG}" fill="black" stroke="black" stroke-width="1.6" stroke-linejoin="round" />\n'
        f'      <path d="{FRAME_2_SVG}" fill="black" stroke="black" stroke-width="1.6" stroke-linejoin="round" />\n'
        f'      <path d="{FRAME_3_SVG}" fill="black" stroke="black" stroke-width="1.6" stroke-linejoin="round" />\n'
        f'      <path d="{COMPASS_OUTLINE}" fill="black" stroke="black" stroke-width="{fmt(COMPASS_HALO_STROKE)}" stroke-linejoin="round" />\n'
        "    </mask>\n"
    )


def _mark_svg_body(prefix: str, primary: str, monochrome: bool = False, indent: str = "  ") -> str:
    strip_highlights = (
        ""
        if monochrome
        else (
            f'{indent}  <path d="{TOP_HL_SVG}" fill="none" stroke="#FFFFFF" stroke-width="1.9" stroke-linecap="round" opacity="0.55" />\n'
            f'{indent}  <path d="{BOT_HL_SVG}" fill="none" stroke="#FFFFFF" stroke-width="1.9" stroke-linecap="round" opacity="0.55" />\n'
        )
    )
    compass_highlight = (
        ""
        if monochrome
        else f'{indent}<path d="{COMPASS_FACET}" fill="#FFFFFF" opacity="0.55" />\n'
    )
    return (
        f'{indent}<path d="{GEAR_PATH}" fill="none" stroke="{primary}" stroke-width="{fmt(RING_STROKE)}" stroke-linejoin="round" />\n'
        f'{indent}<circle cx="100" cy="100" r="{fmt(RING_RADIUS)}" fill="none" stroke="{primary}" stroke-width="{fmt(RING_STROKE)}" mask="url(#{prefix}-ring)" />\n'
        f'{indent}<g mask="url(#{prefix}-strip)">\n'
        f'{indent}  <path d="{RIBBON_BODY_SVG}" fill="{primary}" stroke="{primary}" stroke-width="3.6" stroke-linejoin="round" />\n'
        f"{strip_highlights}"
        f"{indent}</g>\n"
        f'{indent}<path d="{COMPASS_OUTLINE}" fill="{primary}" stroke="{primary}" stroke-width="1.8" stroke-linejoin="round" />\n'
        f"{compass_highlight}"
    )


def master_svg(palette: dict[str, str], monochrome: bool = False) -> str:
    primary = "#000000" if monochrome else palette["tn_logo"]
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f"<!-- {NOTE} -->\n"
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200" role="img" aria-label="Northern Reel — master mark">\n'
        "  <title>Northern Reel — master mark</title>\n"
        "  <desc>TinkerNorth gear-framed Northern Reel mark: canonical eight-tooth flared rounded gear and inner ring, "
        "with a flowing wavy 35mm film strip framing a faceted TinkerNorth north-compass arrowhead in its center window.</desc>\n"
        "  <defs>\n"
        f"{_mark_svg_defs('northern-reel-master')}"
        "  </defs>\n"
        f"{_mark_svg_body('northern-reel-master', primary, monochrome=monochrome)}"
        "</svg>\n"
    )


def vector_mirror_svg(palette: dict[str, str], monochrome: bool = False) -> str:
    """Render the exact Android VectorDrawable paths as SVG for visual pixel verification."""
    primary = "#000000" if monochrome else palette["tn_logo"]
    highlight = palette["tn_logo_highlight"]
    hl_elems = (
        ""
        if monochrome
        else (
            f'  <path d="{HL_TOP_L_VECTOR}" fill="none" stroke="{highlight}" stroke-width="1.9" stroke-linecap="round" />\n'
            f'  <path d="{HL_TOP_R_VECTOR}" fill="none" stroke="{highlight}" stroke-width="1.9" stroke-linecap="round" />\n'
            f'  <path d="{HL_BOT_VECTOR}" fill="none" stroke="{highlight}" stroke-width="1.9" stroke-linecap="round" />\n'
            f'  <path d="{COMPASS_FACET}" fill="{highlight}" />\n'
        )
    )
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200">\n'
        f'  <path d="{GEAR_PATH}" fill="none" stroke="{primary}" stroke-width="{fmt(RING_STROKE)}" stroke-linejoin="round" />\n'
        f'  <path d="{TOP_RING_ARC}" fill="none" stroke="{primary}" stroke-width="{fmt(RING_STROKE)}" stroke-linecap="butt" />\n'
        f'  <path d="{BOT_RING_ARC}" fill="none" stroke="{primary}" stroke-width="{fmt(RING_STROKE)}" stroke-linecap="butt" />\n'
        f'  <path d="{LEFT_FILM_VECTOR}" fill="{primary}" fill-rule="evenodd" />\n'
        f'  <path d="{RIGHT_FILM_VECTOR}" fill="{primary}" fill-rule="evenodd" />\n'
        f'  <path d="{COMPASS_OUTLINE}" fill="{primary}" stroke="{primary}" stroke-width="1.8" stroke-linejoin="round" />\n'
        f"{hl_elems}"
        "</svg>\n"
    )


def launcher_xml() -> dict[str, str]:
    assert ADAPTIVE_MARK_SPAN <= ADAPTIVE_SAFE_DIAMETER, "mark exceeds Android adaptive icon safe circle"
    for name, path in (
        ("GEAR_PATH", GEAR_PATH),
        ("TOP_RING_ARC", TOP_RING_ARC),
        ("BOT_RING_ARC", BOT_RING_ARC),
        ("LEFT_FILM_VECTOR", LEFT_FILM_VECTOR),
        ("RIGHT_FILM_VECTOR", RIGHT_FILM_VECTOR),
        ("COMPASS_OUTLINE", COMPASS_OUTLINE),
        ("COMPASS_FACET", COMPASS_FACET),
    ):
        assert len(path) < 800, f"{name} length {len(path)} would trigger Android Lint VectorPath"

    scale = ADAPTIVE_MARK_SPAN / GEAR_VISUAL_SPAN
    offset = (ADAPTIVE_CANVAS / 2.0) - MASTER_CENTRE * scale

    background = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- {NOTE}\n"
        "     The adaptive icon's background: pinned to navy_900 (#060818), matching Dish\n"
        "     and Satellite's deep-space backdrop across day and night launchers. -->\n"
        '<shape xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <solid android:color="@color/navy_900" />\n'
        "</shape>\n"
    )

    def vector_doc(comment: str, primary: str, highlight: str | None) -> str:
        highlight_paths = (
            ""
            if highlight is None
            else (
                "        <path\n"
                f'            android:pathData="{HL_TOP_L_VECTOR}"\n'
                f'            android:strokeColor="{highlight}"\n'
                '            android:strokeLineCap="round"\n'
                '            android:strokeWidth="1.9" />\n'
                "        <path\n"
                f'            android:pathData="{HL_TOP_R_VECTOR}"\n'
                f'            android:strokeColor="{highlight}"\n'
                '            android:strokeLineCap="round"\n'
                '            android:strokeWidth="1.9" />\n'
                "        <path\n"
                f'            android:pathData="{HL_BOT_VECTOR}"\n'
                f'            android:strokeColor="{highlight}"\n'
                '            android:strokeLineCap="round"\n'
                '            android:strokeWidth="1.9" />\n'
                "        <path\n"
                f'            android:fillColor="{highlight}"\n'
                f'            android:pathData="{COMPASS_FACET}" />\n'
            )
        )
        return (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            f"<!-- {NOTE}\n{comment} -->\n"
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp"\n'
            '    android:height="108dp"\n'
            '    android:viewportWidth="108"\n'
            '    android:viewportHeight="108">\n'
            "    <group\n"
            f'        android:scaleX="{scale:.5f}"\n'
            f'        android:scaleY="{scale:.5f}"\n'
            f'        android:translateX="{offset:.3f}"\n'
            f'        android:translateY="{offset:.3f}">\n'
            "        <path\n"
            f'            android:pathData="{GEAR_PATH}"\n'
            f'            android:strokeColor="{primary}"\n'
            '            android:strokeLineJoin="round"\n'
            f'            android:strokeWidth="{fmt(RING_STROKE)}" />\n'
            "        <path\n"
            f'            android:pathData="{TOP_RING_ARC}"\n'
            f'            android:strokeColor="{primary}"\n'
            '            android:strokeLineCap="butt"\n'
            f'            android:strokeWidth="{fmt(RING_STROKE)}" />\n'
            "        <path\n"
            f'            android:pathData="{BOT_RING_ARC}"\n'
            f'            android:strokeColor="{primary}"\n'
            '            android:strokeLineCap="butt"\n'
            f'            android:strokeWidth="{fmt(RING_STROKE)}" />\n'
            "        <path\n"
            f'            android:fillColor="{primary}"\n'
            '            android:fillType="evenOdd"\n'
            f'            android:pathData="{LEFT_FILM_VECTOR}" />\n'
            "        <path\n"
            f'            android:fillColor="{primary}"\n'
            '            android:fillType="evenOdd"\n'
            f'            android:pathData="{RIGHT_FILM_VECTOR}" />\n'
            "        <path\n"
            f'            android:fillColor="{primary}"\n'
            f'            android:pathData="{COMPASS_OUTLINE}"\n'
            f'            android:strokeColor="{primary}"\n'
            '            android:strokeLineJoin="round"\n'
            '            android:strokeWidth="1.8" />\n'
            f"{highlight_paths}"
            "    </group>\n"
            "</vector>\n"
        )

    foreground = vector_doc(
        "     The Northern Reel master mark on the adaptive icon's 108dp canvas: intact TinkerNorth /\n"
        "     Dish / Satellite flared rounded gear and halo-split inner ring in @color/tn_logo\n"
        "     (#8FCFE3), flowing wavy 35mm film strip with centered faceted north-compass arrowhead and\n"
        "     @color/tn_logo_highlight (#CCE9F2). The gear spans 61.5dp inside Android's 66dp safe\n"
        "     zone. Theme.App.Starting renders this layer directly on the splash screen.",
        "@color/tn_logo",
        "@color/tn_logo_highlight",
    )
    monochrome = vector_doc(
        "     The themed icon layer (Android 13+): the same canonical mark in opaque black only with\n"
        "     true transparent sprocket and frame cutouts so wallpaper accent tinting stays crisp.",
        "#FF000000",
        None,
    )
    adaptive = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- {NOTE} -->\n"
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@drawable/ic_launcher_background" />\n'
        '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
        '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
        "</adaptive-icon>\n"
    )
    return {
        "drawable/ic_launcher_background.xml": background,
        "drawable/ic_launcher_foreground.xml": foreground,
        "drawable/ic_launcher_monochrome.xml": monochrome,
        "mipmap-anydpi-v26/ic_launcher.xml": adaptive,
    }


# ---- Raster rendering (rsvg-convert + ImageMagick 7) --------------------------------------


def run(cmd: list[str]) -> str:
    result = subprocess.run(cmd, check=True, capture_output=True, text=True)
    return result.stdout.strip()


def render_svg_mark(rsvg: str, svg_path: Path, gear_px: float, out_png: Path) -> None:
    """Render the 200x200 master SVG so the gear outer extent equals `gear_px`."""
    canvas_px = max(1, round(gear_px * (MASTER_VIEWBOX / GEAR_VISUAL_SPAN)))
    run([rsvg, "-w", str(canvas_px), "-h", str(canvas_px), str(svg_path), "-o", str(out_png)])


def render_text_bitmap(magick: str, text: str, font: Path, pointsize: float, colour: str, out_png: Path) -> tuple[int, int]:
    """Render tight-trimmed RGBA text bitmap using the repo TTF font and return (w, h)."""
    run(
        [
            magick,
            "-background",
            "none",
            "-fill",
            colour,
            "-font",
            str(font),
            "-pointsize",
            f"{pointsize:.2f}",
            f"label:{text}",
            "-trim",
            "+repage",
            f"PNG32:{out_png}",
        ]
    )
    dims = run([magick, "identify", "-format", "%w %h", str(out_png)]).split()
    return int(dims[0]), int(dims[1])


def render_legacy_icon(
    rsvg: str, magick: str, mark_svg: Path, size: int, palette: dict[str, str], out_png: Path, tmp: Path
) -> None:
    mark_png = tmp / f"legacy_mark_{size}.png"
    render_svg_mark(rsvg, mark_svg, size * LEGACY_MARK, mark_png)
    radius = size * LEGACY_CORNER
    out_png.parent.mkdir(parents=True, exist_ok=True)
    run(
        [
            magick,
            "-size",
            f"{size}x{size}",
            f"xc:{palette['navy_900']}",
            str(mark_png),
            "-gravity",
            "center",
            "-composite",
            "(",
            "-size",
            f"{size}x{size}",
            "xc:black",
            "-fill",
            "white",
            "-draw",
            f"roundrectangle 0,0 {size - 1},{size - 1} {radius:.2f},{radius:.2f}",
            ")",
            "-alpha",
            "off",
            "-compose",
            "CopyOpacity",
            "-composite",
            "-strip",
            f"PNG32:{out_png}",
        ]
    )
    verify_png(out_png, (size, size), expect_alpha=True)


def render_play_icon(
    rsvg: str, magick: str, mark_svg: Path, palette: dict[str, str], out_png: Path, tmp: Path
) -> None:
    size, gear_px = PLAY_ICON
    mark_png = tmp / "play_icon_mark.png"
    render_svg_mark(rsvg, mark_svg, gear_px, mark_png)
    out_png.parent.mkdir(parents=True, exist_ok=True)
    run(
        [
            magick,
            "-size",
            f"{size}x{size}",
            f"xc:{palette['navy_900']}",
            str(mark_png),
            "-gravity",
            "center",
            "-composite",
            "-strip",
            f"PNG32:{out_png}",
        ]
    )
    verify_png(out_png, (size, size), expect_alpha=True)


def render_banner(
    rsvg: str,
    magick: str,
    size: tuple[int, int],
    scale: float,
    palette: dict[str, str],
    text_font: Path,
    out_png: Path,
    tmp: Path,
) -> None:
    """Render the Midnight Obsidian gradient + frost glow + master mark + centred lockup."""
    width, height = size
    title_lines, title_pt, title_key = BANNER_TITLE
    word_text, word_pt, word_key = BANNER_WORDMARK

    title_bitmaps: list[tuple[Path, int, int]] = []
    for idx, line in enumerate(title_lines):
        line_png = tmp / f"title_{idx}_{width}x{height}.png"
        lw, lh = render_text_bitmap(magick, line, text_font, title_pt * scale, palette[title_key], line_png)
        title_bitmaps.append((line_png, lw, lh))

    word_png = tmp / f"word_{width}x{height}.png"
    ww, wh = render_text_bitmap(magick, word_text, text_font, word_pt * scale, palette[word_key], word_png)

    mark_gear = BANNER_MARK * scale
    gap = BANNER_GAP * scale
    text_w = max([lw for _, lw, _ in title_bitmaps] + [ww])
    group_w = mark_gear + gap + text_w
    left = (width - group_w) / 2.0
    mark_cx = left + mark_gear / 2.0
    mark_cy = height / 2.0
    text_x = round(left + mark_gear + gap)

    title_gap = BANNER_TITLE_GAP * scale
    line_gap = BANNER_LINE_GAP * scale
    block_h = sum(lh for _, _, lh in title_bitmaps) + title_gap * (len(title_bitmaps) - 1) + line_gap + wh
    text_top = (height - block_h) / 2.0

    placements: list[tuple[Path, int]] = []
    cur_y = text_top
    for idx, (line_png, _lw, lh) in enumerate(title_bitmaps):
        placements.append((line_png, round(cur_y)))
        cur_y += lh + (title_gap if idx < len(title_bitmaps) - 1 else line_gap)
    placements.append((word_png, round(cur_y)))

    margin = BANNER_MARGIN * scale
    assert left >= margin and (left + group_w) <= (width - margin), (
        f"{size}: horizontal ink [{left:.1f}, {left + group_w:.1f}] violates {margin:.1f}px margin"
    )
    assert (mark_cy - mark_gear / 2.0) >= margin and (mark_cy + mark_gear / 2.0) <= (height - margin), (
        f"{size}: vertical mark violates {margin:.1f}px margin"
    )
    assert text_top >= margin and (text_top + block_h) <= (height - margin), (
        f"{size}: vertical text [{text_top:.1f}, {text_top + block_h:.1f}] violates {margin:.1f}px margin"
    )

    mark_scale = mark_gear / GEAR_VISUAL_SPAN
    mark_tx = mark_cx - MASTER_CENTRE * mark_scale
    mark_ty = mark_cy - MASTER_CENTRE * mark_scale
    glow_r = BANNER_GLOW_RADIUS * scale

    bg_svg = tmp / f"banner_bg_{width}x{height}.svg"
    bg_svg.write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}">\n'
        "  <defs>\n"
        '    <linearGradient id="bg" x1="0" y1="0" x2="1" y2="1">\n'
        f'      <stop offset="0%" stop-color="{palette["navy_900"]}" />\n'
        f'      <stop offset="100%" stop-color="{palette["navy_800"]}" />\n'
        "    </linearGradient>\n"
        f'    <radialGradient id="glow" cx="{mark_cx:.2f}" cy="{mark_cy:.2f}" r="{glow_r:.2f}" gradientUnits="userSpaceOnUse">\n'
        f'      <stop offset="0%" stop-color="{palette["tn_logo"]}" stop-opacity="0.22" />\n'
        f'      <stop offset="58%" stop-color="{palette["signal_cyan_500"]}" stop-opacity="0.06" />\n'
        f'      <stop offset="100%" stop-color="{palette["navy_900"]}" stop-opacity="0" />\n'
        "    </radialGradient>\n"
        f"{_mark_svg_defs('northern-reel-banner')}"
        "  </defs>\n"
        f'  <rect width="{width}" height="{height}" fill="url(#bg)" />\n'
        f'  <rect width="{width}" height="{height}" fill="url(#glow)" />\n'
        f'  <g transform="translate({mark_tx:.3f}, {mark_ty:.3f}) scale({mark_scale:.5f})">\n'
        f"{_mark_svg_body('northern-reel-banner', palette['tn_logo'], monochrome=False, indent='    ')}"
        "  </g>\n"
        "</svg>\n",
        encoding="utf-8",
    )
    base_png = tmp / f"banner_base_{width}x{height}.png"
    run([rsvg, "-w", str(width), "-h", str(height), str(bg_svg), "-o", str(base_png)])

    out_png.parent.mkdir(parents=True, exist_ok=True)
    cmd = [magick, str(base_png)]
    for png, y in placements:
        cmd.extend([str(png), "-geometry", f"+{text_x}+{y}", "-composite"])
    cmd.extend(["-alpha", "off", "-strip", f"PNG24:{out_png}"])
    run(cmd)
    verify_png(out_png, size, expect_alpha=False)


def render_previews(
    rsvg: str,
    magick: str,
    mark_svg: Path,
    mono_svg: Path,
    palette: dict[str, str],
    directory: Path,
    tmp: Path,
) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    scale = 4  # 432 px for 108dp xxxhdpi
    side = round(ADAPTIVE_CANVAS * scale)
    gear_px = ADAPTIVE_MARK_SPAN * scale

    fg_png = tmp / "preview_fg.png"
    render_svg_mark(rsvg, mark_svg, gear_px, fg_png)
    full_path = directory / "adaptive_icon_432.png"
    run(
        [
            magick,
            "-size",
            f"{side}x{side}",
            f"xc:{palette['navy_900']}",
            str(fg_png),
            "-gravity",
            "center",
            "-composite",
            "-alpha",
            "off",
            "-strip",
            f"PNG24:{full_path}",
        ]
    )
    verify_png(full_path, (side, side), expect_alpha=False)

    # Also render direct Android VectorDrawable mirrors (foreground & monochrome) so visual drift is impossible.
    vec_fg_svg = tmp / "vector_fg_mirror.svg"
    vec_fg_svg.write_text(vector_mirror_svg(palette, monochrome=False), encoding="utf-8")
    vec_fg_png = tmp / "preview_vec_fg.png"
    render_svg_mark(rsvg, vec_fg_svg, gear_px, vec_fg_png)
    vec_full_path = directory / "vector_drawable_fg_432.png"
    run(
        [
            magick,
            "-size",
            f"{side}x{side}",
            f"xc:{palette['navy_900']}",
            str(vec_fg_png),
            "-gravity",
            "center",
            "-composite",
            "-alpha",
            "off",
            "-strip",
            f"PNG24:{vec_full_path}",
        ]
    )
    verify_png(vec_full_path, (side, side), expect_alpha=False)

    vec_mono_svg = tmp / "vector_mono_mirror.svg"
    vec_mono_svg.write_text(vector_mirror_svg(palette, monochrome=True), encoding="utf-8")
    vec_mono_png = tmp / "preview_vec_mono.png"
    render_svg_mark(rsvg, vec_mono_svg, gear_px, vec_mono_png)
    vec_mono_path = directory / "vector_drawable_mono_432.png"
    run(
        [
            magick,
            "-size",
            f"{side}x{side}",
            "xc:#FFFFFF",
            str(vec_mono_png),
            "-gravity",
            "center",
            "-composite",
            "-alpha",
            "off",
            "-strip",
            f"PNG24:{vec_mono_path}",
        ]
    )
    verify_png(vec_mono_path, (side, side), expect_alpha=False)

    shown = round(72 * scale)
    round_path = directory / "adaptive_icon_round_mask.png"
    run(
        [
            magick,
            str(full_path),
            "-gravity",
            "center",
            "-crop",
            f"{shown}x{shown}+0+0",
            "+repage",
            "(",
            "-size",
            f"{shown}x{shown}",
            "xc:black",
            "-fill",
            "white",
            "-draw",
            f"circle {shown / 2.0:.1f},{shown / 2.0:.1f} {shown / 2.0:.1f},0",
            ")",
            "-alpha",
            "off",
            "-compose",
            "CopyOpacity",
            "-composite",
            "-strip",
            f"PNG32:{round_path}",
        ]
    )
    verify_png(round_path, (shown, shown), expect_alpha=True)

    mono_png = tmp / "preview_mono.png"
    render_svg_mark(rsvg, mono_svg, gear_px, mono_png)
    mono_path = directory / "adaptive_icon_monochrome_432.png"
    run(
        [
            magick,
            "-size",
            f"{side}x{side}",
            "xc:#FFFFFF",
            str(mono_png),
            "-gravity",
            "center",
            "-composite",
            "-alpha",
            "off",
            "-strip",
            f"PNG24:{mono_path}",
        ]
    )
    verify_png(mono_path, (side, side), expect_alpha=False)


def play_locales(root: Path) -> list[str]:
    base = root / PLAY_ANDROID
    if base.is_dir():
        found = sorted(d.name for d in base.iterdir() if d.is_dir())
        if found:
            return found
    return ["en-US"]


def main() -> None:
    parser = argparse.ArgumentParser(description="Render Northern Reel's launcher icon, TV banner, SVG and Play graphics.")
    parser.add_argument("--out", type=Path, default=REPO_ROOT, help="root to write under (default: this repository)")
    parser.add_argument("--preview", type=Path, metavar="DIR", help="also write adaptive icon previews to DIR")
    parser.add_argument("--text-font", type=Path, default=DEFAULT_TEXT_FONT, help="Roboto Mono Bold (TrueType)")
    args = parser.parse_args()

    rsvg, magick = require_tools()
    palette = read_palette(COLOURS_FILE)
    res = args.out / RES
    written: list[Path] = []

    art_svg = args.out / "art" / "trivia-master.svg"
    art_svg.parent.mkdir(parents=True, exist_ok=True)
    art_svg.write_text(master_svg(palette, monochrome=False), encoding="utf-8", newline="\n")
    written.append(art_svg)

    for name, text in launcher_xml().items():
        path = res / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")
        written.append(path)

    locales = play_locales(REPO_ROOT)

    with tempfile.TemporaryDirectory(prefix="trivia_brand_") as tmp_name:
        tmp = Path(tmp_name)
        mono_svg = tmp / "trivia-master-mono.svg"
        mono_svg.write_text(master_svg(palette, monochrome=True), encoding="utf-8", newline="\n")

        for density, size in LEGACY_ICONS.items():
            out_path = res / f"mipmap-{density}" / "ic_launcher.png"
            render_legacy_icon(rsvg, magick, art_svg, size, palette, out_path, tmp)
            written.append(out_path)

        for density, scale in BANNER_SCALES.items():
            size = (round(BANNER_SIZE[0] * scale), round(BANNER_SIZE[1] * scale))
            out_path = res / f"drawable-{density}" / "banner.png"
            render_banner(rsvg, magick, size, scale, palette, args.text_font, out_path, tmp)
            written.append(out_path)

        # Render Play assets once into temp, then write byte-identical copies to every locale.
        play_icon_tmp = tmp / "trivia-icon-512.png"
        play_tv_tmp = tmp / "trivia-tv-banner.png"
        play_feat_tmp = tmp / "trivia-feature-graphic.png"
        render_play_icon(rsvg, magick, art_svg, palette, play_icon_tmp, tmp)
        render_banner(rsvg, magick, TV_BANNER[0], TV_BANNER[1], palette, args.text_font, play_tv_tmp, tmp)
        render_banner(rsvg, magick, FEATURE_GRAPHIC[0], FEATURE_GRAPHIC[1], palette, args.text_font, play_feat_tmp, tmp)

        for locale in locales:
            images = args.out / PLAY_ANDROID / locale / "images"
            targets = [
                (play_icon_tmp, images / "icon" / "trivia-icon-512.png", PLAY_ICON[0:1] * 2, True),
                (play_tv_tmp, images / "tvBanner" / "trivia-tv-banner.png", TV_BANNER[0], False),
                (play_feat_tmp, images / "featureGraphic" / "trivia-feature-graphic.png", FEATURE_GRAPHIC[0], False),
            ]
            for src, dst, dims, alpha in targets:
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(src, dst)
                verify_png(dst, dims, expect_alpha=alpha)
                written.append(dst)

        if args.preview:
            render_previews(rsvg, magick, art_svg, mono_svg, palette, args.preview, tmp)

    for path in written:
        print(path.relative_to(args.out))


if __name__ == "__main__":
    main()
