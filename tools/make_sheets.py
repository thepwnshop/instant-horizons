#!/usr/bin/env python3
"""Assemble labeled side-by-side A/B comparison sheets from ab_eval captures.

Layout: one row per vantage, truth on the left, ours on the right, labels on
every image; header names the seed, iteration and capture conditions. Output:
stage2-evidence/sheets/s<seed>-<iter>.png

Usage: python tools/make_sheets.py <seed> <iterLabel> [leftDir] [rightDir]
  (dirs are subdirectories of stage2-evidence/captures/s<seed>/,
   default 'truth' and 'ours-<iterLabel>')
"""
import sys
import time
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

EV = Path(__file__).resolve().parent.parent / "stage2-evidence"

CELL_W = 920          # capture scaled to this width (1920x1080 -> 920x517)
GAP = 8
HEADER_H = 64
ROW_LABEL_H = 34

VANTAGE_ORDER = ["topdown", "ob500", "ob1000", "ob2000", "night1000"]
VANTAGE_DESC = {
    "topdown": "top-down (y~1400-1600)",
    "ob500": "oblique, ~500-block look distance",
    "ob1000": "oblique, ~1000-block look distance",
    "ob2000": "oblique, ~2000-block look distance",
    "night1000": "NIGHT, oblique ~1000 blocks (light check)",
}


def font(size):
    for name in ("arialbd.ttf", "arial.ttf"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            continue
    return ImageFont.load_default()


def make_sheet(seed, iter_label, left="truth", right=None, out_name=None,
               left_title="A: TRUTH — DH's own generator (FEATURES)",
               right_title="B: OURS — Instant Horizons"):
    right = right or f"ours-{iter_label}"
    cap_root = EV / "captures" / f"s{seed}"
    left_dir, right_dir = cap_root / left, cap_root / right

    rows = []
    for label in VANTAGE_ORDER:
        lp, rp = left_dir / f"{label}.png", right_dir / f"{label}.png"
        if lp.exists() and rp.exists():
            rows.append((label, lp, rp))
    extra = sorted(p.stem for p in right_dir.glob("*.png")
                   if p.stem not in VANTAGE_ORDER and (left_dir / p.name).exists())
    rows += [(s, left_dir / f"{s}.png", right_dir / f"{s}.png") for s in extra]
    if not rows:
        raise FileNotFoundError(f"no matching capture pairs under {left_dir} / {right_dir}")

    sample = Image.open(rows[0][1])
    cell_h = round(sample.height * CELL_W / sample.width)

    w = CELL_W * 2 + GAP * 3
    h = HEADER_H + len(rows) * (ROW_LABEL_H + cell_h + GAP) + GAP
    sheet = Image.new("RGB", (w, h), (18, 18, 22))
    draw = ImageDraw.Draw(sheet)
    f_big, f_mid, f_small = font(26), font(20), font(17)

    title = f"seed {seed}  |  {iter_label}  |  {time.strftime('%Y-%m-%d')}  |  pregen r256, DH RD 512, database-only rendering, noon, spectator"
    draw.text((GAP + 4, 8), title, fill=(235, 235, 235), font=f_big)
    draw.text((GAP + 4, 40), left_title, fill=(140, 200, 255), font=f_mid)
    draw.text((GAP * 2 + CELL_W + 4, 40), right_title, fill=(255, 190, 120), font=f_mid)

    y = HEADER_H
    for label, lp, rp in rows:
        desc = VANTAGE_DESC.get(label, label)
        draw.text((GAP + 4, y + 7), f"{label} — {desc}", fill=(210, 210, 210), font=f_small)
        y += ROW_LABEL_H
        for col, path in enumerate((lp, rp)):
            img = Image.open(path).convert("RGB").resize((CELL_W, cell_h), Image.Resampling.LANCZOS)
            d2 = ImageDraw.Draw(img)
            tag = "TRUTH" if col == 0 else "OURS"
            d2.rectangle([0, 0, 86, 26], fill=(0, 0, 0))
            d2.text((6, 4), tag, fill=(140, 200, 255) if col == 0 else (255, 190, 120), font=f_small)
            sheet.paste(img, (GAP + col * (CELL_W + GAP), y))
        y += cell_h + GAP

    out_dir = EV / "sheets"
    out_dir.mkdir(parents=True, exist_ok=True)
    out = out_dir / (out_name or f"s{seed}-{iter_label}.png")
    sheet.save(out)
    return out


if __name__ == "__main__":
    seed, iter_label = int(sys.argv[1]), sys.argv[2]
    left = sys.argv[3] if len(sys.argv) > 3 else "truth"
    right = sys.argv[4] if len(sys.argv) > 4 else None
    print(make_sheet(seed, iter_label, left=left, right=right))
