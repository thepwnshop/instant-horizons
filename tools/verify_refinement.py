#!/usr/bin/env python3
"""Stage 3 task 3.1 verification: prove DH replaced our far-field data with
real-chunk data where the player traversed, and left the untraversed far field
untouched.

Method (extends the stage1 palette-check): decode every detail-0 FullData row's
Mapping blob and look for REAL-CHUNK MARKER blocks that Instant Horizons never
emits (bedrock, deepslate, tuff, granite, diorite, andesite) but every real
generated chunk contains. Rows inside the traversal corridor should contain
markers (DH imported the real chunks); rows in the far-field control band must
not. Additionally decodes the ColumnGenerationStep blob (one signed byte per
data column, same varint-less layout as a raw 64x64 grid, zstd-compressed) and
reports the distribution per class, so we can document which gen step DH
records for replaced vs. generator-written columns.

Usage:
  python tools/verify_refinement.py <sqlite> <x0> <x1> <zHalf> [controlMinDist]

Corridor: blocks x in [x0..x1], |z| <= zHalf (the traversal path).
Control:  rows whose Chebyshev distance from the corridor exceeds controlMinDist
          (default 512 blocks).
"""
import sys
import sqlite3
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from zstd_compat import decompress  # noqa: E402

REAL_CHUNK_MARKERS = ("minecraft:bedrock", "minecraft:deepslate", "minecraft:tuff",
                      "minecraft:granite", "minecraft:diorite", "minecraft:andesite")

STEP_NAMES = {-1: "DOWN_SAMPLED", 0: "EMPTY", 1: "STRUCTURE_START", 2: "STRUCTURE_REFERENCE",
              3: "BIOMES", 4: "NOISE", 5: "SURFACE", 6: "CARVERS", 7: "LIQUID_CARVERS",
              8: "FEATURES", 9: "LIGHT"}


def parse_mapping(raw):
    entries = []
    count = int.from_bytes(raw[0:4], "big")
    off = 4
    for _ in range(count):
        strlen = int.from_bytes(raw[off:off + 2], "big")
        off += 2
        entries.append(raw[off:off + strlen].decode("utf-8", errors="replace"))
        off += strlen
    return entries


def main():
    db_path = sys.argv[1]
    x0, x1, z_half = int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
    control_min = int(sys.argv[5]) if len(sys.argv) > 5 else 512

    con = sqlite3.connect(db_path)
    rows = con.execute(
        "SELECT PosX, PosZ, Mapping, ColumnGenerationStep, CompressionMode "
        "FROM FullData WHERE DetailLevel=0").fetchall()
    print(f"detail-0 rows: {len(rows)}")

    classes = {"corridor": {"rows": 0, "marker_rows": 0, "markers": Counter(), "steps": Counter()},
               "control": {"rows": 0, "marker_rows": 0, "markers": Counter(), "steps": Counter()},
               "other": {"rows": 0, "marker_rows": 0, "markers": Counter(), "steps": Counter()}}
    genstep_len_reported = False

    for px, pz, mapping, genstep, cmode in rows:
        # row covers blocks [64*px .. 64*px+63] x [64*pz .. 64*pz+63]
        bx0, bx1 = 64 * px, 64 * px + 63
        bz0, bz1 = 64 * pz, 64 * pz + 63
        # distance from the corridor rectangle
        dx = max(x0 - bx1, bx0 - x1, 0)
        dz = max(-z_half - bz1, bz0 - z_half, 0)
        if dx == 0 and dz == 0:
            cls = "corridor"
        elif max(dx, dz) > control_min:
            cls = "control"
        else:
            cls = "other"
        c = classes[cls]
        c["rows"] += 1

        entries = parse_mapping(decompress(bytes(mapping)))
        hit = False
        for e in entries:
            name = e.split("_DH-BSW_")[-1].split("_STATE_")[0].split("{")[0]
            if name in REAL_CHUNK_MARKERS:
                c["markers"][name] += 1
                hit = True
        if hit:
            c["marker_rows"] += 1

        if genstep is not None:
            raw = decompress(bytes(genstep)) if cmode == 4 else bytes(genstep)
            if not genstep_len_reported:
                print(f"ColumnGenerationStep blob decompressed length: {len(raw)}")
                genstep_len_reported = True
            for b in raw:
                v = b - 256 if b > 127 else b
                c["steps"][STEP_NAMES.get(v, f"?{v}")] += 1

    for cls, c in classes.items():
        print(f"\n=== {cls}: {c['rows']} rows, {c['marker_rows']} rows containing real-chunk markers ===")
        for m, n in c["markers"].most_common():
            print(f"  marker {m}: {n} rows")
        total = sum(c["steps"].values())
        for s, n in c["steps"].most_common():
            print(f"  genStep {s}: {n} columns ({100.0*n/total:.1f}%)")


if __name__ == "__main__":
    main()
