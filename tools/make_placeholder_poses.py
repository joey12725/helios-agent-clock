# /// script
# requires-python = ">=3.10"
# dependencies = ["pillow>=10"]
# ///
"""Generate the placeholder avatar pose pack shipped in app/src/main/assets/poses.

The character is a plain rounded "orb" drawn from circles and lines. It exists so the app and its tests have a
complete, valid pack out of the box; replace it with your own art (see docs/pose-packs.md).

The output of this script is dedicated to the public domain (CC0 1.0).

    uv run tools/make_placeholder_poses.py              # writes app/src/main/assets/poses
    uv run tools/make_placeholder_poses.py --out /tmp/p # somewhere else
"""
from __future__ import annotations

import argparse
import json
import math
from pathlib import Path

from PIL import Image, ImageDraw

W, H = 320, 480
SS = 3  # supersampling factor for smooth edges

BODY = (122, 162, 247, 255)
BODY_DARK = (86, 120, 205, 255)
FACE = (238, 242, 255, 255)
INK = (34, 38, 58, 255)
ACCENT = (255, 184, 108, 255)
SOFT = (255, 255, 255, 170)


def s(v: float) -> int:
    return int(round(v * SS))


class Canvas:
    def __init__(self) -> None:
        self.img = Image.new("RGBA", (W * SS, H * SS), (0, 0, 0, 0))
        self.d = ImageDraw.Draw(self.img)

    def ellipse(self, cx, cy, rx, ry, fill=None, outline=None, width=0):
        self.d.ellipse([s(cx - rx), s(cy - ry), s(cx + rx), s(cy + ry)], fill=fill, outline=outline, width=s(width))

    def rrect(self, x0, y0, x1, y1, r, fill):
        self.d.rounded_rectangle([s(x0), s(y0), s(x1), s(y1)], radius=s(r), fill=fill)

    def line(self, pts, fill, width):
        self.d.line([(s(x), s(y)) for x, y in pts], fill=fill, width=s(width), joint="curve")
        for x, y in (pts[0], pts[-1]):
            self.ellipse(x, y, width / 2, width / 2, fill=fill)

    def arc(self, cx, cy, r, start, end, fill, width):
        self.d.arc([s(cx - r), s(cy - r), s(cx + r), s(cy + r)], start, end, fill=fill, width=s(width))

    def done(self) -> Image.Image:
        return self.img.resize((W, H), Image.LANCZOS)


def body(c: Canvas, arm: str = "down") -> None:
    # torso and base
    c.rrect(96, 330, 224, 452, 46, BODY_DARK)
    c.rrect(104, 322, 216, 440, 42, BODY)
    c.ellipse(160, 384, 20, 20, fill=FACE)
    c.ellipse(160, 384, 9, 9, fill=ACCENT)
    # arms
    left = [(106, 350), (78, 392), (84, 420)]
    if arm == "wave":
        right = [(214, 348), (252, 300), (262, 252)]
    elif arm == "phone":
        right = [(214, 348), (252, 326), (254, 296)]
    elif arm == "chin":
        right = [(214, 350), (226, 318), (196, 296)]
    else:
        right = [(214, 350), (242, 392), (236, 420)]
    c.line(left, BODY_DARK, 18)
    c.line(right, BODY_DARK, 18)
    if arm == "wave":
        c.ellipse(262, 246, 16, 16, fill=BODY)


def head(c: Canvas, tilt: float = 0.0) -> tuple[float, float]:
    cx, cy = 160 + tilt, 214
    c.ellipse(cx, cy - 104, 6, 6, fill=ACCENT)  # antenna tip
    c.line([(cx, cy - 98), (cx, cy - 84)], BODY_DARK, 5)
    c.ellipse(cx, cy, 98, 90, fill=BODY_DARK)
    c.ellipse(cx, cy - 4, 94, 86, fill=BODY)
    c.ellipse(cx, cy + 6, 74, 62, fill=FACE)
    c.ellipse(cx - 46, cy - 46, 14, 9, fill=SOFT)  # shine
    return cx, cy + 6


def eyes(c: Canvas, cx: float, cy: float, kind: str, blink: bool, look=(0, 0)) -> None:
    dx, dy = look
    for side in (-1, 1):
        ex, ey = cx + side * 28 + dx, cy - 10 + dy
        if kind == "x":
            c.line([(ex - 9, ey - 9), (ex + 9, ey + 9)], INK, 5)
            c.line([(ex - 9, ey + 9), (ex + 9, ey - 9)], INK, 5)
        elif kind == "sleep" or blink:
            c.arc(ex, ey - 4, 11, 20, 160, INK, 5)
        elif kind == "happy":
            c.arc(ex, ey + 6, 11, 200, 340, INK, 5)
        else:
            c.ellipse(ex, ey, 9, 12, fill=INK)
            c.ellipse(ex + 3, ey - 4, 3, 3, fill=FACE)


def mouth(c: Canvas, cx: float, cy: float, kind: str, talk: bool) -> None:
    my = cy + 28
    if kind == "wobble":
        pts = [(cx - 20 + i * 5, my + (4 if i % 2 else -4)) for i in range(9)]
        c.line(pts, INK, 4)
    elif kind == "o" or talk:
        c.ellipse(cx, my + 2, 13 if talk else 7, 11 if talk else 7, fill=INK)
        if talk:
            c.ellipse(cx, my + 8, 7, 4, fill=ACCENT)
    elif kind == "flat":
        c.line([(cx - 14, my), (cx + 14, my)], INK, 4)
    else:
        c.arc(cx, my - 12, 18, 30, 150, INK, 5)


def extras(c: Canvas, kind: str) -> None:
    if kind == "listen":
        for r in (24, 38, 52):
            c.arc(52, 214, r, 120, 240, ACCENT, 5)
    elif kind == "think":
        c.ellipse(244, 104, 7, 7, fill=SOFT)
        c.ellipse(262, 80, 10, 10, fill=SOFT)
        for i, x in enumerate((262, 284, 306)):
            c.ellipse(x - 14, 44, 6, 6, fill=ACCENT if i == 1 else FACE)
    elif kind == "zzz":
        for x, y, r in ((236, 92, 10), (262, 64, 13), (292, 32, 16)):
            c.line([(x - r, y - r), (x + r, y - r), (x - r, y + r), (x + r, y + r)], FACE, 4)
    elif kind == "ring":
        for r in (20, 34):
            c.arc(282, 200, r, 300, 60, ACCENT, 5)
    elif kind == "spark":
        for a in range(0, 360, 60):
            x, y = 160 + 128 * math.cos(math.radians(a)), 120 + 40 * math.sin(math.radians(a))
            c.line([(x - 6, y), (x + 6, y)], ACCENT, 4)
            c.line([(x, y - 6), (x, y + 6)], ACCENT, 4)


POSES = {
    # id: (category, description, use_when, arm, head tilt, eyes, look, mouth, extras, frames)
    "neutral": ("core", "standing still, friendly smile", "idle and default speaking", "down", 0, "open", (0, 0), "smile", None, "atbtb"),
    "listening": ("core", "head tilted, sound arcs at the left", "the assistant is listening", "down", -6, "open", (-4, -2), "o", "listen", "atbtb"),
    "thinking": ("core", "hand at chin, thought dots", "the assistant is working on a reply", "chin", 4, "open", (5, -7), "flat", "think", "atbtb"),
    "sleeping": ("core", "eyes closed, floating z's", "night or idle sleep", "down", 0, "sleep", (0, 0), "flat", "zzz", "a"),
    "error": ("core", "crossed eyes, wobbly mouth", "something went wrong", "down", 0, "x", (0, 0), "wobble", None, "a"),
    "calling": ("call", "holding a handset, ringing arcs", "a call is connecting", "phone", 0, "open", (3, 0), "smile", "ring", "atbtb"),
    "wave": ("call", "one arm raised in a wave, happy eyes", "greeting or goodbye", "wave", 0, "happy", (0, 0), "smile", None, "at"),
    "cheer": ("gesture", "sparkles around the head", "good news", "wave", 0, "happy", (0, 0), "o", "spark", "at"),
}

DEFAULTS = {
    "idle": "neutral",
    "listening": "listening",
    "thinking": "thinking",
    "speaking": "neutral",
    "sleeping": "sleeping",
    "error": "error",
    "call_connecting": "calling",
    "ended": "wave",
}


def render(spec, talk: bool, blink: bool) -> Image.Image:
    _, _, _, arm, tilt, eye, look, mouth_kind, extra, _ = spec
    c = Canvas()
    if extra:
        extras(c, extra)
    body(c, arm)
    cx, cy = head(c, tilt)
    eyes(c, cx, cy, eye, blink, look)
    mouth(c, cx, cy, mouth_kind, talk)
    if arm == "phone":
        c.rrect(240, 226, 272, 300, 10, INK)
        c.rrect(245, 234, 267, 292, 6, ACCENT)
    return c.done()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(Path(__file__).resolve().parents[1] / "app/src/main/assets/poses"))
    out = Path(ap.parse_args().out)
    out.mkdir(parents=True, exist_ok=True)
    manifest = {
        "version": 1,
        "name": "Placeholder orb",
        "license": "CC0-1.0",
        "frame": {"w": W, "h": H},
        "defaults": DEFAULTS,
        "poses": {},
    }
    for pid, spec in POSES.items():
        category, desc, use_when, *_rest, frames = spec
        keys = {"a": (False, False)}
        if "t" in frames:
            keys["t"] = (True, False)
        if "b" in frames:
            keys["b"] = (False, True)
        if "tb" in frames:
            keys["tb"] = (True, True)
        (out / pid).mkdir(exist_ok=True)
        paths = {}
        for key, (talk, blink) in keys.items():
            rel = f"{pid}/{key}.webp"
            render(spec, talk, blink).save(out / rel, "WEBP", lossless=True, quality=100, method=6)
            paths[key] = rel
        manifest["poses"][pid] = {"category": category, "desc": desc, "use_when": use_when, "frames": paths}
    (out / "manifest.json").write_text(json.dumps(manifest, indent=1) + "\n", encoding="utf-8")
    (out / "LICENSE.txt").write_text(
        "Placeholder pose pack generated by tools/make_placeholder_poses.py.\n"
        "Dedicated to the public domain: CC0 1.0 Universal, https://creativecommons.org/publicdomain/zero/1.0/\n",
        encoding="utf-8",
    )
    print(f"wrote {len(POSES)} poses to {out}")


if __name__ == "__main__":
    main()
