#!/usr/bin/env python3
"""Stage 4 video builder: compose the DH-alone vs DH+IH capture runs into the
side-by-side launch MP4s (plus a full-res hero still).

Inputs are two capture_once.py runs made with tools/video-vantages.txt (one
frame every ~1.2 s from world join out past t=300 s):
  <base>/control  + <base>/capture-control.log   (DH alone, instanthorizons.disable=true)
  <base>/ours     + <base>/capture-ours.log      (DH + Instant Horizons)

Per-frame times come from the [IH] auto-screenshot log lines ("world joined"
= t0, "Saved screenshot as vNNN.png" = frame time), so the counter reflects
real seconds since world join, not an assumed cadence.

Outputs (in <base>/out):
  side-by-side-1080p.mp4   full run t=0..130 at 5x + "5 minutes later" coda
  side-by-side-short.mp4   t=0..110 at 10x + coda, for embeds
  hero-still-hq.png        full-res composite at the peak-contrast moment
  composites/              the composited PNG frames (kept for re-edits)

Usage:
  python tools/make_video.py [--base stage4-video] [--ffmpeg path]
      [--hero-t 60] [--coda-t 300]
"""
import argparse
import re
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FFMPEG_DEFAULT = r"C:/Users/andre/tools/ffmpeg/ffmpeg-9.0.1-essentials_build/bin/ffmpeg.exe"

BG = (14, 14, 18)
ACCENT = (255, 215, 94)
WHITE = (240, 240, 244)
GREY = (168, 168, 178)

LABEL_LEFT = "Distant Horizons alone"
LABEL_RIGHT = "+ Instant Horizons"

LINE_RE = re.compile(r"\[(\d\d):(\d\d):(\d\d)\].*\[IH\] auto-screenshot: "
                     r"(world joined|Saved screenshot as (v\d+)\.png)")


def font(name, size):
    for candidate in (name, "segoeuib.ttf", "arialbd.ttf"):
        try:
            return ImageFont.truetype(candidate, size)
        except OSError:
            continue
    return ImageFont.load_default()


def parse_log(log_path):
    """-> {label: t_seconds_since_world_join}"""
    t0, frames = None, {}
    for line in Path(log_path).read_text(errors="replace").splitlines():
        m = LINE_RE.search(line)
        if not m:
            continue
        ts = int(m.group(1)) * 3600 + int(m.group(2)) * 60 + int(m.group(3))
        if m.group(4) == "world joined":
            t0 = ts
        elif t0 is not None:
            t = ts - t0
            if t < 0:
                t += 86400  # midnight wrap
            frames[m.group(5)] = t
    if t0 is None or not frames:
        raise SystemExit(f"no usable [IH] auto-screenshot lines in {log_path}")
    return frames


def load_condition(base, name):
    frames = parse_log(base / f"capture-{name}.log")
    out = []
    for label, t in sorted(frames.items()):
        p = base / name / f"{label}.png"
        if p.exists():
            out.append((t, p))
    if not out:
        raise SystemExit(f"no frames found for condition {name}")
    return out


def nearest(frames, t):
    return min(frames, key=lambda ft: abs(ft[0] - t))


def draw_labels(draw, width, bar_h, label_size, counter_text, counter_size):
    f_label = font("segoeuib.ttf", label_size)
    f_counter = font("consolab.ttf", counter_size)
    half = width // 2
    for text, cx in ((LABEL_LEFT, half // 2), (LABEL_RIGHT, half + half // 2)):
        w = draw.textlength(text, font=f_label)
        draw.text((cx - w / 2, (bar_h - label_size * 1.35) / 2), text,
                  font=f_label, fill=WHITE)
    if counter_text:
        w = draw.textlength(counter_text, font=f_counter)
        draw.text((width / 2 - w / 2, (bar_h - counter_size * 1.35) / 2),
                  counter_text, font=f_counter, fill=ACCENT)


def composite(left_path, right_path, t_label, pane_w=956, divider=8, bar_h=66):
    left = Image.open(left_path).convert("RGB")
    right = Image.open(right_path).convert("RGB")
    pane_h = round(pane_w * left.height / left.width / 2) * 2
    canvas = Image.new("RGB", (pane_w * 2 + divider, bar_h + pane_h), BG)
    canvas.paste(left.resize((pane_w, pane_h), Image.LANCZOS), (0, bar_h))
    canvas.paste(right.resize((pane_w, pane_h), Image.LANCZOS), (pane_w + divider, bar_h))
    draw_labels(ImageDraw.Draw(canvas), canvas.width, bar_h, 30, t_label, 32)
    return canvas


def hero(left_path, right_path, t_label, out_path):
    left = Image.open(left_path).convert("RGB")
    right = Image.open(right_path).convert("RGB")
    divider, bar_h = 12, 108
    canvas = Image.new("RGB", (left.width + right.width + divider,
                               bar_h + max(left.height, right.height)), BG)
    canvas.paste(left, (0, bar_h))
    canvas.paste(right, (left.width + divider, bar_h))
    draw_labels(ImageDraw.Draw(canvas), canvas.width, bar_h, 52, t_label, 54)
    canvas.save(out_path)
    return canvas.size


def card(size, main_text, sub_text=None):
    canvas = Image.new("RGB", size, BG)
    draw = ImageDraw.Draw(canvas)
    f_main = font("segoeuib.ttf", 78)
    w = draw.textlength(main_text, font=f_main)
    cy = size[1] // 2 - (66 if sub_text else 44)
    draw.text(((size[0] - w) / 2, cy), main_text, font=f_main, fill=WHITE)
    if sub_text:
        f_sub = font("segoeui.ttf", 36)
        w = draw.textlength(sub_text, font=f_sub)
        draw.text(((size[0] - w) / 2, cy + 116), sub_text, font=f_sub, fill=GREY)
    return canvas


def encode(ffmpeg, entries, out_path, work):
    """entries: [(png_path, duration_secs)] -> H.264 yuv420p 30 fps"""
    lst = work / (out_path.stem + "-concat.txt")
    lines = []
    for p, dur in entries:
        lines.append(f"file '{Path(p).resolve().as_posix()}'")
        lines.append(f"duration {dur:.4f}")
    lines.append(f"file '{Path(entries[-1][0]).resolve().as_posix()}'")
    lst.write_text("\n".join(lines) + "\n")
    subprocess.run([ffmpeg, "-y", "-f", "concat", "-safe", "0", "-i", str(lst),
                    "-vf", "fps=30,format=yuv420p", "-c:v", "libx264",
                    "-preset", "slow", "-crf", "17", "-movflags", "+faststart",
                    str(out_path)], check=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="stage4-video")
    ap.add_argument("--ffmpeg", default=FFMPEG_DEFAULT)
    ap.add_argument("--main-end", type=int, default=130)
    ap.add_argument("--hero-t", type=int, default=60)
    ap.add_argument("--coda-t", type=int, default=300)
    args = ap.parse_args()

    base = Path(args.base)
    out = base / "out"
    comp_dir = out / "composites"
    comp_dir.mkdir(parents=True, exist_ok=True)

    control = load_condition(base, "control")
    ours = load_condition(base, "ours")
    max_t = min(control[-1][0], ours[-1][0])
    main_end = min(args.main_end, max_t)
    coda_t = min(args.coda_t, max_t)
    print(f"control: {len(control)} frames to t={control[-1][0]}s; "
          f"ours: {len(ours)} frames to t={ours[-1][0]}s; "
          f"body 0..{main_end}s, coda t={coda_t}s")

    # one composite per 1 s timeline step, cached by source-frame pair
    steps, cache = [], {}
    for t in range(0, main_end + 1):
        lt, lp = nearest(control, t)
        rt, rp = nearest(ours, t)
        key = (lp.name, rp.name)
        if key not in cache:
            img = composite(lp, rp, f"t = {t} s")
            path = comp_dir / f"t{t:03d}.png"
            img.save(path)
            cache[key] = path
        steps.append((t, cache[key]))
    size = Image.open(steps[0][1]).size

    lt, lp = nearest(control, coda_t)
    rt, rp = nearest(ours, coda_t)
    coda_img = composite(lp, rp, f"t = {coda_t} s (5 minutes in)")
    coda_path = comp_dir / "coda.png"
    coda_img.save(coda_path)
    card_img = card(size, "5 minutes later",
                    "the Instant Horizons side has been finished since about t = 40 s")
    card_path = comp_dir / "card.png"
    card_img.save(card_path)
    print(f"coda pair: control t={lt}s, ours t={rt}s")

    # full cut: body at 5x (0.2 s per real second), card, held coda
    full = [(p, 0.2) for _, p in steps]
    full += [(card_path, 2.0), (coda_path, 4.0)]
    encode(args.ffmpeg, full, out / "side-by-side-1080p.mp4", out)

    # short cut: body to 110 s at 10x, card, coda
    short = [(p, 0.1) for t, p in steps if t <= min(110, main_end)]
    short += [(card_path, 1.5), (coda_path, 3.0)]
    encode(args.ffmpeg, short, out / "side-by-side-short.mp4", out)

    ht, hlp = nearest(control, args.hero_t)
    _, hrp = nearest(ours, args.hero_t)
    hero_size = hero(hlp, hrp, f"t = {ht} s", out / "hero-still-hq.png")
    print(f"hero still at t={ht}s, {hero_size[0]}x{hero_size[1]}")
    print("done:", out)


if __name__ == "__main__":
    main()
