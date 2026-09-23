"""The Jarvis face for the Oraimo Watch 5 Max (2026-09-23).

The watch's custom face is a 240×296 background the watch draws its own clock
over (read live from the watch: layout reply 0x39 carries 240 and 296). This
paints that background in Jarvis's instrument look — warm graphite, the coral
used only for the frame and the live dot, hairlines, a monospace kicker — and
leaves the middle clear for the watch's digits.

Load it once in the oraimo health app: Watch faces → Custom → pick this image,
time position "Middle", colour white. Jarvis's own words reach the wrist on the
music screen and as notifications; this is the face they live on.

    uv run --no-project --with pillow python scripts/watch/make_jarvis_face.py
"""

from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

W, H = 240, 296
GRAPHITE = (11, 10, 9)
CORAL = (255, 122, 77)
HAIRLINE = (58, 44, 36)
TEXT = (232, 225, 218)
MUTED = (140, 128, 118)
OUT = Path(__file__).resolve().parent / "jarvis_face_240x296.png"


def font(size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    for name in ("consola.ttf", "DejaVuSansMono.ttf", "cour.ttf"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            continue
    return ImageFont.load_default()


def spaced(draw: ImageDraw.ImageDraw, xy: tuple[float, float], text: str, f: object, fill: tuple[int, int, int], spacing: float) -> None:
    x, y = xy
    for ch in text:
        draw.text((x, y), ch, font=f, fill=fill)
        x += draw.textlength(ch, font=f) + spacing


def main() -> None:
    img = Image.new("RGB", (W, H), GRAPHITE)
    d = ImageDraw.Draw(img)

    # The frame: a hairline box and coral corner brackets, as on the phone's NOW card.
    inset, arm, t = 10, 18, 2
    d.rounded_rectangle((inset, inset, W - inset, H - inset), radius=10, outline=HAIRLINE, width=1)
    for (x, y, dx, dy) in ((inset, inset, 1, 1), (W - inset, inset, -1, 1), (inset, H - inset, 1, -1), (W - inset, H - inset, -1, -1)):
        d.line((x, y, x + dx * arm, y), fill=CORAL, width=t)
        d.line((x, y, x, y + dy * arm), fill=CORAL, width=t)

    # The kicker: a live dot and the name, letter-spaced monospace.
    k = font(13)
    d.ellipse((30, 33, 38, 41), fill=CORAL)
    spaced(d, (46, 29), "JARVIS", k, TEXT, 3.2)
    spaced(d, (W - 78, 31), "SYS·OK", font(10), MUTED, 1.2)

    # The day as an arc around the clock, ticks every hour; the clock sits inside it.
    cx, cy, r = W / 2, H / 2 + 4, 86
    d.arc((cx - r, cy - r, cx + r, cy + r), start=135, end=405, fill=HAIRLINE, width=2)
    for i in range(0, 19):
        a = math.radians(135 + i * 15)
        r1, r2 = (r - 7, r + 1) if i % 3 == 0 else (r - 3, r + 1)
        d.line((cx + r1 * math.cos(a), cy + r1 * math.sin(a), cx + r2 * math.cos(a), cy + r2 * math.sin(a)), fill=MUTED if i % 3 == 0 else HAIRLINE, width=1)
    # A short coral segment: the one warm mark on the dial.
    d.arc((cx - r, cy - r, cx + r, cy + r), start=135, end=162, fill=CORAL, width=3)

    # Readout rows under the clock, faint, like the home's telemetry strip.
    small = font(10)
    # A face cannot show live values; the music screen does — so the face says where.
    rows = ("MUSIC SCREEN = WHAT'S NEXT",)
    for i, row in enumerate(rows):
        w = d.textlength(row, font=small)
        d.text(((W - w) / 2, H - 58 + i * 15), row, font=small, fill=MUTED)

    img.save(OUT, "PNG", optimize=True)
    print(OUT)


if __name__ == "__main__":
    main()
