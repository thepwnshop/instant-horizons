#!/usr/bin/env python3
"""Stage 6 ground truth: extract structure STARTS from a vanilla server's
region files into a CSV (type,chunkX,chunkZ).

Vanilla records a structure start in the NBT of the chunk that OWNS the start
(`structures.starts.<id>`), written at the STRUCTURE_STARTS stage, i.e. it is
present for every generated chunk and reflects the real placement + biome
decision. An entry with id "INVALID" means the placement was probed and
rejected; everything else is a real start.

Usage:
  python extract_structures_mca.py <regionDir> <chunkRadius> <outCsv> [centerChunkX centerChunkZ]
"""
import sys

import mca


def main():
    region_dir, radius, out_csv = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    center_x = int(sys.argv[4]) if len(sys.argv) > 4 else 0
    center_z = int(sys.argv[5]) if len(sys.argv) > 5 else 0

    chunk_min_x, chunk_max_x = center_x - radius, center_x + radius
    chunk_min_z, chunk_max_z = center_z - radius, center_z + radius

    rows = []
    chunks_read = 0
    for path, rx, rz in mca.iter_region_files(region_dir):
        if rx * 32 + 31 < chunk_min_x or rx * 32 > chunk_max_x:
            continue
        if rz * 32 + 31 < chunk_min_z or rz * 32 > chunk_max_z:
            continue
        for lx in range(32):
            cx = rx * 32 + lx
            if cx < chunk_min_x or cx > chunk_max_x:
                continue
            for lz in range(32):
                cz = rz * 32 + lz
                if cz < chunk_min_z or cz > chunk_max_z:
                    continue
                nbt = mca.read_chunk(path, lx, lz)
                if nbt is None:
                    continue
                chunks_read += 1
                starts = (nbt.get("structures") or {}).get("starts") or {}
                for sid, start in starts.items():
                    if not isinstance(start, dict):
                        continue
                    if start.get("id", sid) == "INVALID":
                        continue
                    scx = start.get("ChunkX", cx)
                    scz = start.get("ChunkZ", cz)
                    if scx != cx or scz != cz:
                        continue  # reference, not the owning chunk
                    rows.append((sid.split(":", 1)[-1], cx, cz))

    rows.sort()
    with open(out_csv, "w") as f:
        f.write("type,chunkX,chunkZ\n")
        for sid, cx, cz in rows:
            f.write(f"{sid},{cx},{cz}\n")
    print(f"chunks scanned: {chunks_read}; structure starts: {len(rows)} -> {out_csv}")
    by_type = {}
    for sid, _, _ in rows:
        by_type[sid] = by_type.get(sid, 0) + 1
    for sid in sorted(by_type):
        print(f"  {sid}: {by_type[sid]}")


if __name__ == "__main__":
    main()
