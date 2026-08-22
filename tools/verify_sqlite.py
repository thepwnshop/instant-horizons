#!/usr/bin/env python3
"""Inspect a DistantHorizons.sqlite FullData table and prove whose terrain is in it.

DH 3.2.0-b schema (coreSubProjects/core/src/main/resources/sqlScripts/0020-...sql):
  FullData(DetailLevel, PosX, PosZ, MinY, DataChecksum, Data, ColumnGenerationStep,
           ColumnWorldCompressionMode, Mapping, DataFormatVersion, CompressionMode, ...)

The Mapping blob is the FullDataPointIdMap serialization: java writeUTF strings of
"<biome serial>_DH-BSW_<blockstate serial>", compressed per the CompressionMode
column (default 4 = Z_STD_BLOCK, a plain zstd frame -> stdlib compression.zstd).

Usage: python verify_sqlite.py <path-to-DistantHorizons.sqlite> [label]
"""
import sqlite3
import sys
from collections import Counter
from compression import zstd

MARKERS = ["diamond_block", "gold_block", "minecraft:stone", "grass_block", "dirt", "water", "plains"]


def decompress(blob, compression_mode):
    if compression_mode == 0:  # UNCOMPRESSED
        return bytes(blob)
    if compression_mode == 4:  # Z_STD_BLOCK: single zstd frame
        return zstd.decompress(bytes(blob))
    raise NotImplementedError(f"CompressionMode {compression_mode} not handled by this script")


def parse_mapping(raw):
    """Parse the decompressed FullDataPointIdMap serialization.

    Format (FullDataPointIdMap.serializeToStream): java DataOutputStream --
    int entryCount, then entryCount * writeUTF(entryString).
    """
    entries = []
    count = int.from_bytes(raw[0:4], "big")
    off = 4
    for _ in range(count):
        if off + 2 > len(raw):
            break
        strlen = int.from_bytes(raw[off:off + 2], "big")
        off += 2
        entries.append(raw[off:off + strlen].decode("utf-8", errors="replace"))
        off += strlen
    return count, entries


def main():
    db_path = sys.argv[1]
    label = sys.argv[2] if len(sys.argv) > 2 else db_path

    con = sqlite3.connect(db_path)
    cur = con.cursor()

    print(f"=== {label} ===")
    total, = cur.execute("SELECT COUNT(*) FROM FullData").fetchone()
    print(f"FullData rows: {total}")
    for det, cnt, minx, maxx, minz, maxz in cur.execute(
            "SELECT DetailLevel, COUNT(*), MIN(PosX), MAX(PosX), MIN(PosZ), MAX(PosZ) "
            "FROM FullData GROUP BY DetailLevel ORDER BY DetailLevel"):
        print(f"  DetailLevel {det}: {cnt} rows, PosX [{minx}..{maxx}], PosZ [{minz}..{maxz}]")

    gen_steps = cur.execute(
        "SELECT DISTINCT CompressionMode, DataFormatVersion FROM FullData").fetchall()
    print(f"Distinct (CompressionMode, DataFormatVersion): {gen_steps}")

    marker_hits = Counter()
    entry_counter = Counter()
    rows_with_spike_blocks = 0
    rows_checked = 0
    for det, px, pz, mapping, cmode in cur.execute(
            "SELECT DetailLevel, PosX, PosZ, Mapping, CompressionMode FROM FullData "
            "WHERE Mapping IS NOT NULL"):
        raw = decompress(mapping, cmode)
        _, entries = parse_mapping(raw)
        rows_checked += 1
        text = "\n".join(entries)
        row_is_spike = False
        for m in MARKERS:
            if m in text:
                marker_hits[m] += 1
                if m in ("diamond_block", "gold_block"):
                    row_is_spike = True
        if row_is_spike:
            rows_with_spike_blocks += 1
        for e in entries:
            # keep only the blockstate half, trimmed, for the summary
            entry_counter[e.split("_DH-BSW_")[-1].split("{")[0][:60]] += 1

    print(f"Mapping blobs decoded: {rows_checked}")
    print(f"Rows whose mapping contains diamond_block or gold_block: {rows_with_spike_blocks}")
    print("Marker hit counts (rows containing marker):")
    for m in MARKERS:
        print(f"  {m}: {marker_hits[m]}")
    print("Top 12 blockstate mapping entries across all rows:")
    for entry, cnt in entry_counter.most_common(12):
        print(f"  {cnt:6d}  {entry}")

    con.close()


if __name__ == "__main__":
    main()
