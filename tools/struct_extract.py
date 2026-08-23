#!/usr/bin/env python3
"""Ground-truth structure extraction (Stage 6 support).

Reads a vanilla world's region files and extracts every structure START from
the chunk NBT: `structures` -> `starts` -> {<structure id>: start compound}
(1.18+ layout; the tool also accepts the legacy capitalized `Structures` /
`Starts` spellings). A start is recorded once, in the chunk that owns it;
`references` entries in neighboring chunks are ignored.

Per start we emit:
  type    the structure id (the key under `starts`, e.g. minecraft:monument;
          falls back to the start's own `id` field when the key is generic)
  chunkX  start chunk X (start compound ChunkX, else the chunk's xPos)
  chunkZ  start chunk Z
  bbox    [minX, minY, minZ, maxX, maxY, maxZ] in block coords: the start's
          top-level BB when present, otherwise the union of the Children BBs

Starts whose id resolves to "INVALID" (structure attempt aborted) and starts
with no bounding box at all are skipped (the latter are counted in meta).

Output JSON:
  {
    "meta":   {regionDir, chunksScanned, chunksWithStarts, skippedInvalid,
               skippedNoBbox, dataVersions, bounds},
    "counts": {type: n, ...},
    "structures": [ {type, chunkX, chunkZ, bbox}, ... ]   (sorted)
  }

Usage:
  python struct_extract.py <regionDir> <outJson> [--radius N [--center CX CZ]]

--radius limits the scan to chunks |cx-CX|<=N and |cz-CZ|<=N (default: every
chunk present in every region file). Center defaults to 0 0.
"""
import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mca


def _get_ci(d, *names):
    """dict lookup trying several key spellings."""
    for n in names:
        if n in d:
            return d[n]
    return None


def start_bbox(start):
    """[minX,minY,minZ,maxX,maxY,maxZ] or None. Top-level BB wins; otherwise
    union of the Children piece BBs."""
    bb = _get_ci(start, "BB", "bb", "BoundingBox", "bounding_box")
    if bb is not None and len(bb) == 6:
        return list(bb)
    children = _get_ci(start, "Children", "children") or []
    boxes = []
    for child in children:
        if not isinstance(child, dict):
            continue
        cbb = _get_ci(child, "BB", "bb")
        if cbb is not None and len(cbb) == 6:
            boxes.append(cbb)
    if not boxes:
        return None
    return [
        min(b[0] for b in boxes), min(b[1] for b in boxes), min(b[2] for b in boxes),
        max(b[3] for b in boxes), max(b[4] for b in boxes), max(b[5] for b in boxes),
    ]


def extract_chunk_starts(nbt, cx, cz):
    """Yield (type, chunkX, chunkZ, bbox, skip_reason). skip_reason is None on
    success, else 'invalid' or 'no_bbox'."""
    container = _get_ci(nbt, "structures", "Structures")
    if container is None:
        # pre-1.18 chunks nest everything under Level
        level = nbt.get("Level")
        if isinstance(level, dict):
            container = _get_ci(level, "structures", "Structures")
    if not isinstance(container, dict):
        return
    starts = _get_ci(container, "starts", "Starts")
    if not isinstance(starts, dict):
        return
    for key, start in starts.items():
        if not isinstance(start, dict):
            continue
        sid = _get_ci(start, "id", "Id") or key
        if sid == "INVALID" or key == "INVALID":
            yield (None, None, None, None, "invalid")
            continue
        # the key is the structure id on 1.18.2+; older data keys by feature
        # name and stores the real id in the `id` field
        stype = key if ":" in key or key.islower() else sid
        scx = _get_ci(start, "ChunkX", "chunk_x")
        scz = _get_ci(start, "ChunkZ", "chunk_z")
        bbox = start_bbox(start)
        if bbox is None:
            yield (stype, scx if scx is not None else cx,
                   scz if scz is not None else cz, None, "no_bbox")
            continue
        yield (stype, scx if scx is not None else cx,
               scz if scz is not None else cz, bbox, None)


def main():
    ap = argparse.ArgumentParser(description="Extract structure starts from vanilla region files")
    ap.add_argument("region_dir")
    ap.add_argument("out_json")
    ap.add_argument("--radius", type=int, default=None,
                    help="only chunks within this chessboard radius of --center")
    ap.add_argument("--center", type=int, nargs=2, default=(0, 0), metavar=("CX", "CZ"))
    args = ap.parse_args()

    cx0, cz0 = args.center
    in_bounds = (lambda cx, cz: True) if args.radius is None else (
        lambda cx, cz: abs(cx - cx0) <= args.radius and abs(cz - cz0) <= args.radius)

    structures = []
    data_versions = {}
    chunks_scanned = 0
    chunks_with_starts = 0
    skipped_invalid = 0
    skipped_no_bbox = 0
    min_cx = min_cz = 1 << 30
    max_cx = max_cz = -(1 << 30)

    for path, rx, rz in mca.iter_region_files(args.region_dir):
        if args.radius is not None:
            if rx * 32 + 31 < cx0 - args.radius or rx * 32 > cx0 + args.radius:
                continue
            if rz * 32 + 31 < cz0 - args.radius or rz * 32 > cz0 + args.radius:
                continue
        for lx in range(32):
            for lz in range(32):
                cx, cz = rx * 32 + lx, rz * 32 + lz
                if not in_bounds(cx, cz):
                    continue
                try:
                    nbt = mca.read_chunk(path, lx, lz)
                except Exception as e:
                    print(f"  WARN unreadable chunk [{cx},{cz}] in {os.path.basename(path)}: {e}",
                          file=sys.stderr)
                    continue
                if nbt is None:
                    continue
                chunks_scanned += 1
                dv = nbt.get("DataVersion")
                data_versions[str(dv)] = data_versions.get(str(dv), 0) + 1
                min_cx, max_cx = min(min_cx, cx), max(max_cx, cx)
                min_cz, max_cz = min(min_cz, cz), max(max_cz, cz)
                found_here = False
                for stype, scx, scz, bbox, skip in extract_chunk_starts(nbt, cx, cz):
                    if skip == "invalid":
                        skipped_invalid += 1
                        continue
                    if skip == "no_bbox":
                        skipped_no_bbox += 1
                        print(f"  WARN start {stype} at chunk [{scx},{scz}] has no bbox",
                              file=sys.stderr)
                        continue
                    structures.append({"type": stype, "chunkX": scx, "chunkZ": scz,
                                       "bbox": bbox})
                    found_here = True
                if found_here:
                    chunks_with_starts += 1
                if chunks_scanned % 2000 == 0:
                    print(f"  {chunks_scanned} chunks scanned, "
                          f"{len(structures)} starts so far...", flush=True)

    structures.sort(key=lambda s: (s["type"], s["chunkX"], s["chunkZ"]))
    counts = {}
    for s in structures:
        counts[s["type"]] = counts.get(s["type"], 0) + 1

    out = {
        "meta": {
            "regionDir": os.path.abspath(args.region_dir),
            "chunksScanned": chunks_scanned,
            "chunksWithStarts": chunks_with_starts,
            "skippedInvalid": skipped_invalid,
            "skippedNoBbox": skipped_no_bbox,
            "dataVersions": data_versions,
            "bounds": None if chunks_scanned == 0 else
                      {"minChunkX": min_cx, "minChunkZ": min_cz,
                       "maxChunkX": max_cx, "maxChunkZ": max_cz},
        },
        "counts": dict(sorted(counts.items())),
        "structures": structures,
    }
    os.makedirs(os.path.dirname(os.path.abspath(args.out_json)), exist_ok=True)
    with open(args.out_json, "w") as f:
        json.dump(out, f, indent=1)

    print(f"chunks scanned: {chunks_scanned}; starts: {len(structures)} "
          f"(invalid skipped: {skipped_invalid}, no-bbox skipped: {skipped_no_bbox})")
    print(f"{'type':40s} count")
    for t, n in sorted(counts.items()):
        print(f"{t:40s} {n}")
    print(f"written: {args.out_json}")


if __name__ == "__main__":
    main()
