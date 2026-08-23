#!/usr/bin/env python3
"""Compare ground-truth structure starts against structures rendered into a
DistantHorizons.sqlite by the Instant Horizons mod (Stage 6).

Truth side: the JSON written by struct_extract.py.
Ours side:  detail-0 FullData rows; the mod's structure templates show up as
distinctive block-palette clusters (prismarine mass = monument, sandstone
pyramid = desert pyramid, big dark-oak box = mansion, small dark-oak cluster =
pillager outpost, mossy-cobblestone box = jungle temple, wood-plank clusters =
villages). Defaults below match what StructureLayer.buildTemplate emits.

Detection is palette-driven and fully configurable: each category names the
blockstates that count as a hit, a min/max cluster size in columns, a cluster
merge distance, and the truth structure types it stands for. Override any of
it with --config <json> (same shape as DEFAULT_CATEGORIES below) once the
feature's real emission palette is known.

Matched datapoints deeper than maxDepthBelowSurface under the column's top
solid block are ignored: spawn-imported REAL chunks contain vanilla mineshaft
planks at bedrock depth, which would otherwise cluster into phantom villages
(observed against the 1.21.1 dev sqlite).

For every category:
  detected  = palette clusters found in the sqlite (within size limits)
  truth     = truth starts of the mapped types whose bbox center lies inside
              the area the sqlite actually covers
  TP        = detected clusters whose padded bbox overlaps a truth bbox
  precision = TP clusters / detected clusters
  recall    = truth starts matched by >=1 cluster / truth starts in coverage

Usage:
  python struct_compare.py <truth.json> <DistantHorizons.sqlite>
      [--config cfg.json] [--out report.json]
      [--exclude-spawn REFX REFZ RADIUS]   (drop columns near the real spawn
                                            chunks the server imported)

Exit code 0 always (this is a measurement, not a gate); read the report.
"""
import argparse
import json
import sqlite3
import sys
from collections import defaultdict

try:
    import zstd_compat as zstd
except ImportError:
    sys.stderr.write("zstd_compat.py must sit next to this script\n")
    raise

WORLD_MIN_Y = -64  # vanilla overworld build minimum; datapoint Y are relative

DEFAULT_CATEGORIES = [
    {
        "name": "monument",
        "blocks": ["minecraft:prismarine", "minecraft:prismarine_bricks",
                   "minecraft:dark_prismarine", "minecraft:sea_lantern"],
        "minColumns": 100, "maxColumns": None, "mergeDist": 6, "pad": 16,
        "truthTypes": ["minecraft:monument"],
    },
    {
        # a solid 21x21 pyramid template is ~440 columns; natural sandstone
        # outcrops in deserts reach ~100 columns (measured on the 1.21.3 r64
        # DB), hence the high threshold
        "name": "desert_pyramid",
        "blocks": ["minecraft:sandstone", "minecraft:chiseled_sandstone",
                   "minecraft:cut_sandstone", "minecraft:smooth_sandstone"],
        "minColumns": 200, "maxColumns": None, "mergeDist": 4, "pad": 16,
        "truthTypes": ["minecraft:desert_pyramid"],
    },
    {
        # planks ONLY: dark_oak_log matches the mod's own statistical tree
        # trunks, turning every dark forest into a phantom mansion
        "name": "mansion",
        "blocks": ["minecraft:dark_oak_planks"],
        "minColumns": 300, "maxColumns": None, "mergeDist": 6, "pad": 16,
        "truthTypes": ["minecraft:mansion"],
    },
    {
        "name": "pillager_outpost",
        "blocks": ["minecraft:dark_oak_planks"],
        "minColumns": 12, "maxColumns": 299, "mergeDist": 6, "pad": 16,
        "truthTypes": ["minecraft:pillager_outpost"],
    },
    {
        # StructureLayer's jungle temple is mossy cobblestone; plain
        # cobblestone is shared with outpost bases and mansion platforms so
        # only the mossy block is distinctive
        "name": "jungle_temple",
        "blocks": ["minecraft:mossy_cobblestone"],
        "minColumns": 60, "maxColumns": None, "mergeDist": 4, "pad": 16,
        "truthTypes": ["minecraft:jungle_pyramid"],
    },
    {
        # village_desert is deliberately NOT here: StructureLayer renders
        # desert houses in plain sandstone, which is indistinguishable from
        # the desert pyramid template and natural sandstone by palette alone
        "name": "village",
        "blocks": ["minecraft:oak_planks", "minecraft:spruce_planks",
                   "minecraft:birch_planks", "minecraft:acacia_planks",
                   "minecraft:jungle_planks", "minecraft:mangrove_planks",
                   "minecraft:cherry_planks"],
        "minColumns": 20, "maxColumns": None, "mergeDist": 12, "pad": 24,
        "truthTypes": ["minecraft:village_plains",
                       "minecraft:village_savanna", "minecraft:village_snowy",
                       "minecraft:village_taiga"],
    },
]
# every category also honors "maxDepthBelowSurface" (default below): matched
# datapoints whose top is deeper than this under the column's highest solid
# block are ignored (kills vanilla mineshaft planks in spawn-imported chunks)
DEFAULT_MAX_DEPTH = 24


# ---- DH detail-0 row decoding (DataFormatVersion 2, CompressionMode 4) ----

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


def entry_block_name(entry):
    """mapping entry -> plain blockstate name (minecraft:foo), or 'AIR'."""
    serial = entry.split("_DH-BSW_")[-1]
    if serial.startswith("AIR"):
        return "AIR"
    return serial.split("_STATE_")[0].split("{")[0]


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


def decode_row_columns(data_blob, mapping_blob, row_min_y):
    """Decode one detail-0 row (interior 62x62 columns; borders live in the
    adjacency blobs). Returns (block_names, columns) where columns maps
    (relX, relZ) -> list of (id, bottomAbsY, height)."""
    names = [entry_block_name(e) for e in parse_mapping(zstd.decompress(bytes(mapping_blob)))]
    r = VarintReader(zstd.decompress(bytes(data_blob)))

    cols = [(x, z) for x in range(1, 63) for z in range(1, 63)]
    sizes = [r.read() for _ in cols]
    total = sum(sizes)
    ids = [0] * total
    discont = [False] * total
    for i in range(total):
        v = r.read()
        ids[i] = v >> 2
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

    columns = {}
    dp = 0
    base_y = WORLD_MIN_Y + row_min_y
    for ci, (x, z) in enumerate(cols):
        lst = []
        for _ in range(sizes[ci]):
            lst.append((ids[dp], base_y + bottoms[dp], heights[dp]))
            dp += 1
        if lst:
            columns[(x, z)] = lst
    return names, columns


# ---- clustering ----

class UnionFind:
    def __init__(self, n):
        self.p = list(range(n))

    def find(self, i):
        while self.p[i] != i:
            self.p[i] = self.p[self.p[i]]
            i = self.p[i]
        return i

    def union(self, a, b):
        ra, rb = self.find(a), self.find(b)
        if ra != rb:
            self.p[ra] = rb


def cluster_points(points, merge_dist):
    """points: {(wx, wz): (minY, maxY)}. Returns list of clusters, each a dict
    with columns count and bbox. Chebyshev-distance <= merge_dist joins."""
    keys = list(points.keys())
    if not keys:
        return []
    uf = UnionFind(len(keys))
    # bucket grid for neighbor search
    cell = max(1, merge_dist)
    grid = defaultdict(list)
    for i, (wx, wz) in enumerate(keys):
        grid[(wx // cell, wz // cell)].append(i)
    for i, (wx, wz) in enumerate(keys):
        gx, gz = wx // cell, wz // cell
        for dx in (-1, 0, 1):
            for dz in (-1, 0, 1):
                for j in grid.get((gx + dx, gz + dz), ()):
                    if j <= i:
                        continue
                    ox, oz = keys[j]
                    if max(abs(ox - wx), abs(oz - wz)) <= merge_dist:
                        uf.union(i, j)
    groups = defaultdict(list)
    for i in range(len(keys)):
        groups[uf.find(i)].append(i)
    clusters = []
    for members in groups.values():
        xs = [keys[i][0] for i in members]
        zs = [keys[i][1] for i in members]
        y_lo = min(points[keys[i]][0] for i in members)
        y_hi = max(points[keys[i]][1] for i in members)
        clusters.append({
            "columns": len(members),
            "bbox": [min(xs), y_lo, min(zs), max(xs), y_hi, max(zs)],
        })
    return clusters


def boxes_overlap_xz(a, b, pad):
    return (a[0] - pad <= b[3] and a[3] + pad >= b[0]
            and a[2] - pad <= b[5] and a[5] + pad >= b[2])


def main():
    ap = argparse.ArgumentParser(description="truth structures vs DH sqlite palette clusters")
    ap.add_argument("truth_json")
    ap.add_argument("sqlite_db")
    ap.add_argument("--config", help="JSON file: list of category dicts (see DEFAULT_CATEGORIES)")
    ap.add_argument("--out", help="write the full report JSON here")
    ap.add_argument("--exclude-spawn", type=int, nargs=3, metavar=("REFX", "REFZ", "RADIUS"),
                    help="ignore matched columns within RADIUS blocks (chebyshev) of REFX REFZ")
    args = ap.parse_args()

    categories = DEFAULT_CATEGORIES
    if args.config:
        categories = json.load(open(args.config))
    truth = json.load(open(args.truth_json))

    con = sqlite3.connect(args.sqlite_db)
    cur = con.cursor()
    rows = cur.execute(
        "SELECT PosX, PosZ, MinY, Data, Mapping, CompressionMode FROM FullData "
        "WHERE DetailLevel=0 AND Data IS NOT NULL AND Mapping IS NOT NULL").fetchall()
    if not rows:
        print("no detail-0 rows in the sqlite; nothing to compare")
        return

    block_to_cats = defaultdict(list)
    for ci, cat in enumerate(categories):
        for b in cat["blocks"]:
            block_to_cats[b].append(ci)

    # per category: {(wx, wz): (minY, maxY)}
    matched = [dict() for _ in categories]
    cov_min_x = cov_min_z = 1 << 60
    cov_max_x = cov_max_z = -(1 << 60)
    decoded = 0
    for (px, pz, row_min_y, data, mapping, cmode) in rows:
        if cmode != 4:
            raise NotImplementedError(f"CompressionMode {cmode} (expected 4 = Z_STD_BLOCK)")
        names, columns = decode_row_columns(data, mapping, row_min_y)
        decoded += 1
        base_x, base_z = px * 64, pz * 64
        cov_min_x, cov_max_x = min(cov_min_x, base_x), max(cov_max_x, base_x + 63)
        cov_min_z, cov_max_z = min(cov_min_z, base_z), max(cov_max_z, base_z + 63)
        # which palette ids matter for which categories in this row?
        interesting = {}
        for pid, name in enumerate(names):
            cats = block_to_cats.get(name)
            if cats:
                interesting[pid] = cats
        if not interesting:
            continue
        for (rx, rz), dps in columns.items():
            wx, wz = base_x + rx, base_z + rz
            if args.exclude_spawn:
                ex, ez, er = args.exclude_spawn
                if max(abs(wx - ex), abs(wz - ez)) <= er:
                    continue
            # column surface = top of the highest non-air, non-water datapoint
            surf = None
            for (pid, bottom_y, height) in dps:
                name = names[pid] if pid < len(names) else "AIR"
                if name == "AIR" or name.startswith("minecraft:water"):
                    continue
                top = bottom_y + height - 1
                if surf is None or top > surf:
                    surf = top
            for (pid, bottom_y, height) in dps:
                cats = interesting.get(pid)
                if not cats:
                    continue
                top_y = bottom_y + height - 1
                for ci in cats:
                    max_depth = categories[ci].get("maxDepthBelowSurface", DEFAULT_MAX_DEPTH)
                    if surf is not None and top_y < surf - max_depth:
                        continue
                    cur_range = matched[ci].get((wx, wz))
                    if cur_range is None:
                        matched[ci][(wx, wz)] = (bottom_y, top_y)
                    else:
                        matched[ci][(wx, wz)] = (min(cur_range[0], bottom_y),
                                                 max(cur_range[1], top_y))

    print(f"decoded detail-0 rows: {decoded}; coverage blocks "
          f"x[{cov_min_x}..{cov_max_x}] z[{cov_min_z}..{cov_max_z}]")

    report = {"db": args.sqlite_db, "truth": args.truth_json,
              "coverage": [cov_min_x, cov_min_z, cov_max_x, cov_max_z],
              "categories": {}}
    margin = 8  # truth structure must sit this far inside coverage to count
    for ci, cat in enumerate(categories):
        clusters = cluster_points(matched[ci], cat.get("mergeDist", 6))
        lo = cat.get("minColumns", 1)
        hi = cat.get("maxColumns") or (1 << 60)
        clusters = [c for c in clusters if lo <= c["columns"] <= hi]
        pad = cat.get("pad", 16)

        truths = []
        for s in truth["structures"]:
            if s["type"] not in cat["truthTypes"]:
                continue
            bb = s["bbox"]
            cx_blk = (bb[0] + bb[3]) / 2
            cz_blk = (bb[2] + bb[5]) / 2
            if (cov_min_x + margin <= cx_blk <= cov_max_x - margin
                    and cov_min_z + margin <= cz_blk <= cov_max_z - margin):
                truths.append(s)

        matched_truth = set()
        tp_clusters = 0
        fp_list = []
        for c in clusters:
            hit = False
            for ti, s in enumerate(truths):
                if boxes_overlap_xz(c["bbox"], s["bbox"], pad):
                    matched_truth.add(ti)
                    hit = True
            if hit:
                tp_clusters += 1
            else:
                fp_list.append(c)

        n_det, n_truth = len(clusters), len(truths)
        precision = tp_clusters / n_det if n_det else None
        recall = len(matched_truth) / n_truth if n_truth else None
        misses = [truths[ti] for ti in range(n_truth) if ti not in matched_truth]
        report["categories"][cat["name"]] = {
            "truthInCoverage": n_truth,
            "detectedClusters": n_det,
            "tpClusters": tp_clusters,
            "truthMatched": len(matched_truth),
            "precision": None if precision is None else round(precision, 3),
            "recall": None if recall is None else round(recall, 3),
            "clusters": clusters,
            "falsePositives": fp_list,
            "missedTruth": misses,
        }
        pr = "n/a" if precision is None else f"{precision:.2f}"
        rc = "n/a" if recall is None else f"{recall:.2f}"
        print(f"{cat['name']:18s} truth={n_truth:3d} detected={n_det:3d} "
              f"TP={tp_clusters:3d} precision={pr} recall={rc}")
        for m in misses:
            print(f"    MISS {m['type']} chunk[{m['chunkX']},{m['chunkZ']}] bbox={m['bbox']}")
        for f in fp_list[:10]:
            print(f"    FP   {f['columns']} cols bbox={f['bbox']}")

    if args.out:
        with open(args.out, "w") as f:
            json.dump(report, f, indent=1)
        print(f"report written: {args.out}")


if __name__ == "__main__":
    main()
