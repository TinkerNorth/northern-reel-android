#!/usr/bin/env python3
"""Render Northern Reel's launcher icon, TV banner, master SVG and Play graphics from one geometry.

Follows the TinkerNorth / Dish / Satellite master-mark specification:
  - Canonical 200x200 master coordinate frame with the exact eight-tooth flared rounded
    gear outline (stroke-width 10, stroke-linejoin round) and matching inner ring
    (r=58, stroke-width 10) shared across Dish and Satellite.
  - Sculptural architectural question mark breaking across the inner ring with a crisp
    negative-space halo cutout, paired with a faceted TinkerNorth north-arrowhead dot.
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
  python3 scripts/render_brand_assets.py --preview DIR   also write adaptive icon previews to DIR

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

# Sculptural geometric question mark hook: uniform bold 21-unit mass, crisp r=3 industrial
# terminals, breaking cleanly across the top of the r=58 inner ring while leaving all 8 outer
# gear teeth solid and unbroken.
HOOK_PATH = (
    "M62,67C62,43 78,31 101,31C124,31 139,44 139,64C139,81 128,91.5 117.5,98.5"
    "C112,102.5 110.5,107 110.5,115.5L110.5,121.5Q110.5,124.5 107.5,124.5"
    "L92.5,124.5Q89.5,124.5 89.5,121.5L89.5,113.5C89.5,100 95.5,92 105.5,85"
    "C113.5,79.5 118,73.5 118,64.5C118,54.5 111,48.5 101,48.5"
    "C90,48.5 83,55.5 83,67Q83,70 80,70L65,70Q62,70 62,67Z"
)

# Architectural inner-core ice highlight (#FFFFFF @ 55% -> #CCE9F2 over #8FCFE3).
HOOK_HIGHLIGHT = (
    "M69,64C69,47.5 82,37.5 101,37.5C120,37.5 132,48 132,64C132,78 122.5,86.5 113.5,92.5"
    "C106,97.5 103.5,103 103.5,113.5L103.5,118.5L96.5,118.5L96.5,112.5"
    "C96.5,100 101.5,93 110,87C118.5,81 124.5,74.5 124.5,64"
    "C124.5,51 115,43.5 101,43.5C86.5,43.5 76,51.5 76,64Z"
)

# TinkerNorth faceted north-arrowhead dot: cleanly severs the bottom of the r=58 inner ring
# while leaving the bottom gear tooth unbroken (zero stray notches).
ARROW_OUTLINE = "M100,131.5L115.5,165.5L100,158L84.5,165.5Z"
ARROW_FACET = "M100,136L100,155.5L88.5,161Z"

# Mask knockout stroke width (in 200x200 units) for SVG <mask> rendering.
MASK_HALO_STROKE = 12.0

# Exact halo-matched inner ring arc angles (degrees, screen clockwise from +x) for native
# Android VectorDrawable rendering without <clip-path> quirks.
RIGHT_RING_ANGLES = (-38.0, 68.0)
LEFT_RING_ANGLES = (112.0, 218.0)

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


# ---- Geometry helpers ---------------------------------------------------------------------


def fmt(value: float) -> str:
    text = f"{value:.3f}".rstrip("0").rstrip(".")
    return "0" if text in ("", "-0") else text


def ring_arc_path(deg_start: float, deg_end: float) -> str:
    a0, a1 = math.radians(deg_start), math.radians(deg_end)
    x0 = MASTER_CENTRE + RING_RADIUS * math.cos(a0)
    y0 = MASTER_CENTRE + RING_RADIUS * math.sin(a0)
    x1 = MASTER_CENTRE + RING_RADIUS * math.cos(a1)
    y1 = MASTER_CENTRE + RING_RADIUS * math.sin(a1)
    large = 1 if (deg_end - deg_start) % 360 > 180 else 0
    return f"M{fmt(x0)},{fmt(y0)}A{fmt(RING_RADIUS)},{fmt(RING_RADIUS)} 0 {large},1 {fmt(x1)},{fmt(y1)}"


RIGHT_RING_ARC = ring_arc_path(*RIGHT_RING_ANGLES)
LEFT_RING_ARC = ring_arc_path(*LEFT_RING_ANGLES)


# ---- SVG & Android VectorDrawable generation ----------------------------------------------


def master_svg(palette: dict[str, str], monochrome: bool = False) -> str:
    primary = "#000000" if monochrome else palette["tn_logo"]
    highlights = (
        ""
        if monochrome
        else (
            f'  <path d="{HOOK_HIGHLIGHT}" fill="#FFFFFF" opacity="0.55" />\n'
            f'  <path d="{ARROW_FACET}" fill="#FFFFFF" opacity="0.55" />\n'
        )
    )
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f"<!-- {NOTE} -->\n"
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200" role="img" aria-label="Northern Reel — master mark">\n'
        "  <title>Northern Reel — master mark</title>\n"
        "  <desc>TinkerNorth gear-framed Northern Reel mark: canonical eight-tooth flared rounded gear and inner ring, "
        "halo-cut by a sculptural geometric question mark with a faceted north-arrowhead dot.</desc>\n"
        "  <defs>\n"
        '    <mask id="northern-reel-master" maskUnits="userSpaceOnUse" x="0" y="0" width="200" height="200">\n'
        '      <rect x="0" y="0" width="200" height="200" fill="white" />\n'
        f'      <path d="{HOOK_PATH}" fill="black" stroke="black" stroke-width="{fmt(MASK_HALO_STROKE)}" stroke-linejoin="round" />\n'
        f'      <path d="{ARROW_OUTLINE}" fill="black" stroke="black" stroke-width="{fmt(MASK_HALO_STROKE)}" stroke-linejoin="round" />\n'
        "    </mask>\n"
        "  </defs>\n"
        '  <g mask="url(#northern-reel-master)">\n'
        f'    <path d="{GEAR_PATH}" fill="none" stroke="{primary}" stroke-width="{fmt(RING_STROKE)}" stroke-linejoin="round" />\n'
        f'    <circle cx="100" cy="100" r="{fmt(RING_RADIUS)}" fill="none" stroke="{primary}" stroke-width="{fmt(RING_STROKE)}" />\n'
        "  </g>\n"
        f'  <path d="{HOOK_PATH}" fill="{primary}" />\n'
        f'  <path d="{ARROW_OUTLINE}" fill="{primary}" stroke="{primary}" stroke-width="2" stroke-linejoin="round" />\n'
        f"{highlights}"
        "</svg>\n"
    )


def launcher_xml() -> dict[str, str]:
    assert ADAPTIVE_MARK_SPAN <= ADAPTIVE_SAFE_DIAMETER, "mark exceeds Android adaptive icon safe circle"
    assert len(GEAR_PATH) < 800, f"GEAR_PATH length {len(GEAR_PATH)} would trigger Android Lint VectorPath"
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
                f'            android:fillColor="{highlight}"\n'
                f'            android:pathData="{HOOK_HIGHLIGHT}" />\n'
                "        <path\n"
                f'            android:fillColor="{highlight}"\n'
                f'            android:pathData="{ARROW_FACET}" />\n'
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
            f'            android:pathData="{RIGHT_RING_ARC}"\n'
            f'            android:strokeColor="{primary}"\n'
            '            android:strokeLineCap="butt"\n'
            f'            android:strokeWidth="{fmt(RING_STROKE)}" />\n'
            "        <path\n"
            f'            android:pathData="{LEFT_RING_ARC}"\n'
            f'            android:strokeColor="{primary}"\n'
            '            android:strokeLineCap="butt"\n'
            f'            android:strokeWidth="{fmt(RING_STROKE)}" />\n'
            "        <path\n"
            f'            android:fillColor="{primary}"\n'
            f'            android:pathData="{HOOK_PATH}" />\n'
            "        <path\n"
            f'            android:fillColor="{primary}"\n'
            f'            android:pathData="{ARROW_OUTLINE}"\n'
            f'            android:strokeColor="{primary}"\n'
            '            android:strokeLineJoin="round"\n'
            '            android:strokeWidth="2" />\n'
            f"{highlight_paths}"
            "    </group>\n"
            "</vector>\n"
        )

    foreground = vector_doc(
        "     The Northern Reel master mark on the adaptive icon's 108dp canvas: canonical TinkerNorth /\n"
        "     Dish / Satellite flared rounded gear and halo-split inner ring in @color/tn_logo\n"
        "     (#8FCFE3), sculptural geometric question mark with faceted north-arrowhead dot and\n"
        "     @color/tn_logo_highlight (#CCE9F2). The gear spans 61.5dp inside Android's 66dp safe\n"
        "     zone. Theme.App.Starting renders this layer directly on the splash screen.",
        "@color/tn_logo",
        "@color/tn_logo_highlight",
    )
    monochrome = vector_doc(
        "     The themed icon layer (Android 13+): the same canonical mark in opaque black only.\n"
        "     The system keeps its silhouette and tints it with the user's wallpaper accent.",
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
        '    <mask id="northern-reel-bmask" maskUnits="userSpaceOnUse" x="0" y="0" width="200" height="200">\n'
        '      <rect x="0" y="0" width="200" height="200" fill="white" />\n'
        f'      <path d="{HOOK_PATH}" fill="black" stroke="black" stroke-width="{fmt(MASK_HALO_STROKE)}" stroke-linejoin="round" />\n'
        f'      <path d="{ARROW_OUTLINE}" fill="black" stroke="black" stroke-width="{fmt(MASK_HALO_STROKE)}" stroke-linejoin="round" />\n'
        "    </mask>\n"
        "  </defs>\n"
        f'  <rect width="{width}" height="{height}" fill="url(#bg)" />\n'
        f'  <rect width="{width}" height="{height}" fill="url(#glow)" />\n'
        f'  <g transform="translate({mark_tx:.3f}, {mark_ty:.3f}) scale({mark_scale:.5f})">\n'
        '    <g mask="url(#northern-reel-bmask)">\n'
        f'      <path d="{GEAR_PATH}" fill="none" stroke="{palette["tn_logo"]}" stroke-width="{fmt(RING_STROKE)}" stroke-linejoin="round" />\n'
        f'      <circle cx="100" cy="100" r="{fmt(RING_RADIUS)}" fill="none" stroke="{palette["tn_logo"]}" stroke-width="{fmt(RING_STROKE)}" />\n'
        "    </g>\n"
        f'    <path d="{HOOK_PATH}" fill="{palette["tn_logo"]}" />\n'
        f'    <path d="{ARROW_OUTLINE}" fill="{palette["tn_logo"]}" stroke="{palette["tn_logo"]}" stroke-width="2" stroke-linejoin="round" />\n'
        f'    <path d="{HOOK_HIGHLIGHT}" fill="#FFFFFF" opacity="0.55" />\n'
        f'    <path d="{ARROW_FACET}" fill="#FFFFFF" opacity="0.55" />\n'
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
