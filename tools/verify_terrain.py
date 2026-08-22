#!/usr/bin/env python3
"""Stage 1 accuracy verification: compare surface heights stored by Instant
Horizons in a DistantHorizons.sqlite against phase0 ground truth.

Ground truth: raw dump produced by the phase0 harness with
-Dphase0.dumpRawTruth=true (truth_oceanfloor.i32 / truth_worldsurface.i32 /
truth_meta.json). OCEAN_FLOOR is the fair comparison target (highest
motion-blocking block, i.e. terrain without water cover), matching how phase0
reported its stride-accuracy numbers.

Our DB: detail-0 FullData rows; each covers 64x64 blocks at PosX*64..+63.
Data blob (CompressionMode 4 = zstd frame): for xz in 0..4095 (index =
relX*64+relZ): int16 column length, then that many int64 datapoints, stored
top-down. Datapoint format (FullDataPointUtil): id = bits 0..31,
height = bits 32..43, bottomY = bits 44..55 (relative to row MinY).
Surface = top of the first (= topmost) datapoint whose palette entry is
neither air nor water.

Usage:
  python verify_terrain.py <DistantHorizons.sqlite> <truthDir> <refX> <refZ> [sampleStep]

refX/refZ: the stride reference point the generator used (world spawn during a
headless pregen; printed in the server log registration line).
"""
import json
import math
import os
import sqlite3
import struct
import sys
from compression import zstd

RING_EDGES = [(1024, "stride4_ring(<=1024)"), (2048, "stride8_ring(1024..2048)"),
              (4096, "stride16_ring(2048..4096)"), (1 << 60, "stride32_ring(>4096)")]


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


def classify(entries):
    """entry index -> 'air' | 'water' | 'cover' | 'solid'

    'cover' = blocks that sit ON the terrain surface rather than being the
    terrain itself: our Stage 2 vegetation (leaves/logs), snow layers and ice
    caps. The ground truth (phase0 SURFACE-status heightmaps) predates
    features, so counting canopy tops as "surface" would corrupt the
    terrain-shape comparison. snow_block is deliberately 'solid': the truth
    surface rules place it as the actual surface in snowy peak biomes."""
    kinds = []
    for e in entries:
        serial = e.split("_DH-BSW_")[-1]
        name = serial.split("_STATE_")[0].split("{")[0]
        if serial.startswith("AIR"):
            kinds.append("air")
        elif name.startswith("minecraft:water"):
            kinds.append("water")
        elif (name.endswith("_leaves") or name.endswith("_log")
              or name == "minecraft:snow" or name == "minecraft:ice"):
            kinds.append("cover")
        else:
            kinds.append("solid")
    return kinds


class VarintReader:
    def __init__(self, raw):
        self.raw = raw
        self.off = 0

    def read(self):
        value, shift = 0, 0
        while True:
            b = self.raw[self.off]
            self.off += 1
            value |= (b & 127) << shift
            shift += 7
            if not (b & 128):
                return value


def zigzag_decode(n):
    return (n >> 1) ^ -(n & 1)


def decode_row_surfaces(data_blob, mapping_blob, cmode, row_min_y):
    """DataFormatVersion 2 decoder. The main Data blob stores only the interior
    62x62 columns (relX, relZ in 1..62; borders live in the adjacency blobs) as
    five varint/delta streams: column sizes, (id<<2|hasLight|hasDiscontinuity),
    heights, mis-predicted bottomYs (zigzag), packed light bytes.
    Returns a 64*64 list (index relX*64+relZ) of absolute surface block Y
    (top of highest non-air non-water datapoint); border/empty columns None."""
    kinds = classify(parse_mapping(zstd.decompress(bytes(mapping_blob))))
    r = VarintReader(zstd.decompress(bytes(data_blob)))

    cols = [(x, z) for x in range(1, 63) for z in range(1, 63)]
    sizes = [r.read() for _ in cols]
    total = sum(sizes)
    ids = [0] * total
    lit = [False] * total
    discont = [False] * total
    for i in range(total):
        v = r.read()
        ids[i] = v >> 2
        lit[i] = bool(v & 2)
        discont[i] = bool(v & 1)
    heights = [r.read() for _ in range(total)]
    bottoms = [0] * total
    prev_bottom = 0
    for i in range(total):
        expected = prev_bottom - heights[i]
        if discont[i]:
            expected += zigzag_decode(r.read())
        bottoms[i] = expected
        prev_bottom = expected
    # pass 5 (light bytes) not needed

    surfaces = [None] * 4096
    dp = 0
    for ci, (x, z) in enumerate(cols):
        best = None
        for _ in range(sizes[ci]):
            if best is None:
                dp_id = ids[dp]
                if dp_id < len(kinds) and kinds[dp_id] == "solid":
                    best = row_min_y + bottoms[dp] + heights[dp] - 1  # top block Y
            dp += 1
        surfaces[x * 64 + z] = best
    return surfaces


def stats(errs):
    if not errs:
        return None
    s = sorted(abs(e) for e in errs)
    n = len(s)

    def pct(p):
        return s[min(n - 1, max(0, math.ceil(p * n) - 1))]

    return {
        "columns": n,
        "meanAbsError": round(sum(s) / n, 2),
        "meanSignedError": round(sum(errs) / n, 2),
        "medianAbsError": round(pct(0.50), 2),
        "p90AbsError": round(pct(0.90), 2),
        "p99AbsError": round(pct(0.99), 2),
        "maxAbsError": s[-1],
        "pctWithin1": round(100 * sum(1 for v in s if v <= 1) / n, 1),
        "pctWithin2": round(100 * sum(1 for v in s if v <= 2) / n, 1),
        "pctWithin4": round(100 * sum(1 for v in s if v <= 4) / n, 1),
        "pctWithin8": round(100 * sum(1 for v in s if v <= 8) / n, 1),
    }


def main():
    db_path, truth_dir, ref_x, ref_z = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
    sample_step = int(sys.argv[5]) if len(sys.argv) > 5 else 4

    meta = json.load(open(os.path.join(truth_dir, "truth_meta.json")))
    size = meta["sizeBlocks"]
    min_bx, min_bz = meta["minBlockX"], meta["minBlockZ"]
    ocean = open(os.path.join(truth_dir, "truth_oceanfloor.i32"), "rb").read()
    wsurf = open(os.path.join(truth_dir, "truth_worldsurface.i32"), "rb").read()
    assert len(ocean) == 4 * size * size, "truth size mismatch"

    def truth_at(buf, wx, wz):
        idx = (wz - min_bz) * size + (wx - min_bx)
        return struct.unpack_from(">i", buf, 4 * idx)[0]

    con = sqlite3.connect(db_path)
    cur = con.cursor()

    # detail-0 rows overlapping the truth square
    lo_px, hi_px = min_bx // 64, (min_bx + size - 1) // 64
    lo_pz, hi_pz = min_bz // 64, (min_bz + size - 1) // 64
    rows = cur.execute(
        "SELECT PosX, PosZ, MinY, Data, Mapping, CompressionMode FROM FullData "
        "WHERE DetailLevel=0 AND PosX BETWEEN ? AND ? AND PosZ BETWEEN ? AND ?",
        (lo_px, hi_px, lo_pz, hi_pz)).fetchall()
    print(f"detail-0 rows overlapping truth square: {len(rows)}")

    by_ring = {}          # ring label -> {"all": [...], "land": [...]}
    spawn_excluded = 0
    missing = 0
    for (px, pz, row_min_y, data, mapping, cmode) in rows:
        if cmode != 4:
            raise NotImplementedError(f"CompressionMode {cmode}")
        # datapoint Y values are relative to the level's min build height
        # (-64 for a vanilla overworld); the row's MinY column is 0 for
        # generator-written detail-0 rows (verified empirically).
        surfaces = decode_row_surfaces(data, mapping, cmode, -64 + row_min_y)
        base_x, base_z = px * 64, pz * 64
        for rx in range(1, 63, sample_step):  # interior columns only (borders live in adjacency blobs)
            wx = base_x + rx
            if wx < min_bx or wx >= min_bx + size:
                continue
            for rz in range(1, 63, sample_step):
                wz = base_z + rz
                if wz < min_bz or wz >= min_bz + size:
                    continue
                # exclude the real spawn chunks DH imported from the server
                # (view-distance 4 start region): that data is real terrain,
                # not ours, and would flatter the accuracy numbers.
                if max(abs(wx - ref_x), abs(wz - ref_z)) <= 96:
                    spawn_excluded += 1
                    continue
                ours = surfaces[rx * 64 + rz]
                if ours is None:
                    missing += 1
                    continue
                t_ocean = truth_at(ocean, wx, wz)
                t_wsurf = truth_at(wsurf, wx, wz)
                err = ours - t_ocean
                dist = max(abs(wx - ref_x), abs(wz - ref_z))
                for edge, label in RING_EDGES:
                    if dist <= edge:
                        ring = by_ring.setdefault(label, {"all": [], "land": []})
                        ring["all"].append(err)
                        if t_wsurf <= t_ocean:  # no water/leaf cover -> land column
                            ring["land"].append(err)
                        break

    print(f"sampled step={sample_step}; spawn-region columns excluded: {spawn_excluded}; empty columns: {missing}")
    out = {}
    total_all, total_land = [], []
    for _, label in RING_EDGES:
        if label not in by_ring:
            continue
        ring = by_ring[label]
        out[label] = {"all": stats(ring["all"]), "landOnly": stats(ring["land"])}
        total_all += ring["all"]
        total_land += ring["land"]
    out["TOTAL"] = {"all": stats(total_all), "landOnly": stats(total_land)}
    print(json.dumps(out, indent=2))


if __name__ == "__main__":
    main()
