#!/usr/bin/env python3
"""Multi-version ground truth: extract per-column surface heightmaps from a
vanilla server's region files into the phase0 truth format that
verify_terrain.py consumes (truth_meta.json + truth_oceanfloor.i32 +
truth_worldsurface.i32, big-endian int32, row-major wz-major).

Semantics (kept aligned with the Stage 1 comparison):
- oceanfloor  = highest block that is TERRAIN (not air, not water, not
  vegetation/cover per the same classification verify_terrain.py applies to
  our own datapoints: leaves/logs/snow layers/ice, plus plants/coral).
- worldsurface = highest block that is terrain OR water (cover ignored), so
  `worldsurface <= oceanfloor` still classifies a column as land.

Unlike the phase0 SURFACE-status truth this comes from FULL chunks, so carver
caves that breach the surface and structure blocks (village planks etc.) are
part of the truth; those are known p99 outliers, the median/bias comparison is
robust to them.

Usage:
  python extract_truth_mca.py <regionDir> <chunkRadius> <outDir> [centerChunkX centerChunkZ]
"""
import json
import os
import struct
import sys

import mca

# Blocks that sit ON the terrain rather than being terrain: ignored entirely.
COVER_SUFFIXES = (
    "_leaves", "_log", "_wood", "_sapling", "_propagule", "_roots", "_bush",
    "_tulip", "_orchid", "_daisy", "_flower", "_petals", "_lichen", "_vines",
    "_fungus", "_coral", "_coral_fan", "_coral_wall_fan", "_coral_block",
    "_mushroom", "_mushroom_block", "_carpet", "_azalea", "_dripleaf",
    "_pumpkin", "_stem",
)
COVER_NAMES = {
    "minecraft:snow", "minecraft:ice", "minecraft:vine", "minecraft:bamboo",
    "minecraft:cactus", "minecraft:sugar_cane", "minecraft:pumpkin",
    "minecraft:melon", "minecraft:cocoa", "minecraft:short_grass",
    "minecraft:grass", "minecraft:tall_grass", "minecraft:fern",
    "minecraft:large_fern", "minecraft:dead_bush", "minecraft:dandelion",
    "minecraft:poppy", "minecraft:allium", "minecraft:azure_bluet",
    "minecraft:cornflower", "minecraft:lily_of_the_valley",
    "minecraft:wither_rose", "minecraft:sunflower", "minecraft:lilac",
    "minecraft:rose_bush", "minecraft:peony", "minecraft:torchflower",
    "minecraft:pitcher_plant", "minecraft:pitcher_crop", "minecraft:kelp",
    "minecraft:kelp_plant", "minecraft:seagrass", "minecraft:tall_seagrass",
    "minecraft:sea_pickle", "minecraft:lily_pad", "minecraft:spore_blossom",
    "minecraft:hanging_roots", "minecraft:moss_carpet", "minecraft:mushroom_stem",
    "minecraft:sweet_berry_bush", "minecraft:bee_nest", "minecraft:cobweb",
    "minecraft:pointed_dripstone", "minecraft:sculk_vein",
}
AIR_NAMES = {"minecraft:air", "minecraft:cave_air", "minecraft:void_air"}
WATER_NAMES = {"minecraft:water", "minecraft:bubble_column"}


def classify_palette(names):
    """palette entry -> 'air' | 'water' | 'cover' | 'solid'"""
    kinds = []
    for name in names:
        if name in AIR_NAMES:
            kinds.append("air")
        elif name in WATER_NAMES:
            kinds.append("water")
        elif name in COVER_NAMES or name.endswith(COVER_SUFFIXES):
            kinds.append("cover")
        else:
            kinds.append("solid")
    return kinds


def scan_chunk(nbt, ocean, wsurf, base_ix, base_iz, size):
    """Fill the two int arrays for this chunk's 16x16 columns."""
    sections = sorted(nbt["sections"], key=lambda s: s["Y"], reverse=True)
    remaining_floor = 256
    remaining_surf = 256
    done_floor = [[False] * 16 for _ in range(16)]
    done_surf = [[False] * 16 for _ in range(16)]
    for section in sections:
        if remaining_floor == 0 and remaining_surf == 0:
            break
        palette, index_fn = mca.section_block_indices(section)
        kinds = classify_palette(palette)
        section_base_y = section["Y"] * 16
        if index_fn is None:
            kind = kinds[0]
            if kind in ("air", "cover"):
                continue  # nothing to record in a uniform air/cover section
            for z in range(16):
                for x in range(16):
                    if not done_surf[z][x]:
                        wsurf[(base_iz + z) * size + base_ix + x] = section_base_y + 15
                        done_surf[z][x] = True
                        remaining_surf -= 1
                    if kind == "solid" and not done_floor[z][x]:
                        ocean[(base_iz + z) * size + base_ix + x] = section_base_y + 15
                        done_floor[z][x] = True
                        remaining_floor -= 1
            continue
        for z in range(16):
            for x in range(16):
                need_floor = not done_floor[z][x]
                need_surf = not done_surf[z][x]
                if not need_floor and not need_surf:
                    continue
                for y in range(15, -1, -1):
                    kind = kinds[index_fn(x, y, z)]
                    if kind in ("air", "cover"):
                        continue
                    if need_surf:
                        wsurf[(base_iz + z) * size + base_ix + x] = section_base_y + y
                        done_surf[z][x] = True
                        remaining_surf -= 1
                        need_surf = False
                    if kind == "solid" and need_floor:
                        ocean[(base_iz + z) * size + base_ix + x] = section_base_y + y
                        done_floor[z][x] = True
                        remaining_floor -= 1
                        need_floor = False
                    if not need_floor and not need_surf:
                        break


def main():
    region_dir, radius, out_dir = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    center_x = int(sys.argv[4]) if len(sys.argv) > 4 else 0
    center_z = int(sys.argv[5]) if len(sys.argv) > 5 else 0

    chunk_min_x, chunk_max_x = center_x - radius, center_x + radius
    chunk_min_z, chunk_max_z = center_z - radius, center_z + radius
    size = (2 * radius + 1) * 16
    min_bx, min_bz = chunk_min_x * 16, chunk_min_z * 16

    SENTINEL = -10000
    ocean = [SENTINEL] * (size * size)
    wsurf = [SENTINEL] * (size * size)

    chunks_read = 0
    chunks_missing = 0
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
                if nbt is None or not nbt.get("Status", "").endswith("full"):
                    chunks_missing += 1
                    continue
                scan_chunk(nbt, ocean, wsurf, (cx - chunk_min_x) * 16, (cz - chunk_min_z) * 16, size)
                chunks_read += 1
                if chunks_read % 500 == 0:
                    print(f"  {chunks_read} chunks scanned...", flush=True)

    unresolved = sum(1 for v in ocean if v == SENTINEL)
    print(f"chunks scanned: {chunks_read}, missing/not-full: {chunks_missing}, unresolved columns: {unresolved}")

    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "truth_meta.json"), "w") as f:
        json.dump({
            "sizeBlocks": size, "minBlockX": min_bx, "minBlockZ": min_bz,
            "source": f"vanilla server region files ({region_dir}), FULL chunks, radius {radius} around chunk [{center_x},{center_z}]",
            "chunksScanned": chunks_read, "chunksMissing": chunks_missing,
            "unresolvedColumns": unresolved,
        }, f, indent=2)
    with open(os.path.join(out_dir, "truth_oceanfloor.i32"), "wb") as f:
        f.write(struct.pack(f">{size * size}i", *ocean))
    with open(os.path.join(out_dir, "truth_worldsurface.i32"), "wb") as f:
        f.write(struct.pack(f">{size * size}i", *wsurf))
    print(f"truth written to {out_dir} ({size}x{size} blocks from [{min_bx},{min_bz}])")


if __name__ == "__main__":
    main()
