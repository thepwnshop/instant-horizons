"""Minimal Anvil region (.mca) reader for the multi-version truth pipeline.

Parses region files written by a vanilla 1.18+ server (tested against 1.21.1,
DataVersion 3955): chunk NBT with a root `Status` string and `sections` list
whose `block_states` hold a palette + packed long array (no value spans a long
boundary, the 1.16+ layout).

Only what the truth extraction needs is implemented: full-status detection and
per-column surface scans over the block palette.
"""
import gzip
import os
import struct
import zlib


# ---- tiny NBT parser (returns plain dicts/lists) ----

def _read_nbt(buf, off, tag_type):
    if tag_type == 1:  # signed byte (section Y can be negative!)
        return struct.unpack_from(">b", buf, off)[0], off + 1
    if tag_type == 2:
        return struct.unpack_from(">h", buf, off)[0], off + 2
    if tag_type == 3:
        return struct.unpack_from(">i", buf, off)[0], off + 4
    if tag_type == 4:
        return struct.unpack_from(">q", buf, off)[0], off + 8
    if tag_type == 5:
        return struct.unpack_from(">f", buf, off)[0], off + 4
    if tag_type == 6:
        return struct.unpack_from(">d", buf, off)[0], off + 8
    if tag_type == 7:  # byte array
        n = struct.unpack_from(">i", buf, off)[0]
        return buf[off + 4:off + 4 + n], off + 4 + n
    if tag_type == 8:  # string
        n = struct.unpack_from(">H", buf, off)[0]
        return buf[off + 2:off + 2 + n].decode("utf-8", errors="replace"), off + 2 + n
    if tag_type == 9:  # list
        item_type = buf[off]
        n = struct.unpack_from(">i", buf, off + 1)[0]
        off += 5
        items = []
        for _ in range(n):
            value, off = _read_nbt(buf, off, item_type)
            items.append(value)
        return items, off
    if tag_type == 10:  # compound
        out = {}
        while True:
            child_type = buf[off]
            off += 1
            if child_type == 0:
                return out, off
            name_len = struct.unpack_from(">H", buf, off)[0]
            name = buf[off + 2:off + 2 + name_len].decode("utf-8", errors="replace")
            off += 2 + name_len
            value, off = _read_nbt(buf, off, child_type)
            out[name] = value
    if tag_type == 11:  # int array
        n = struct.unpack_from(">i", buf, off)[0]
        return list(struct.unpack_from(f">{n}i", buf, off + 4)), off + 4 + 4 * n
    if tag_type == 12:  # long array
        n = struct.unpack_from(">i", buf, off)[0]
        return list(struct.unpack_from(f">{n}q", buf, off + 4)), off + 4 + 8 * n
    raise ValueError(f"unknown NBT tag {tag_type}")


def parse_nbt(raw):
    """raw = uncompressed NBT bytes; returns the root compound as a dict."""
    assert raw[0] == 10, "root must be a compound"
    name_len = struct.unpack_from(">H", raw, 1)[0]
    value, _ = _read_nbt(raw, 3 + name_len, 10)
    return value


# ---- region file access ----

def read_chunk(region_path, local_x, local_z):
    """Chunk NBT dict at local coords (0..31), or None if absent."""
    with open(region_path, "rb") as f:
        header = f.read(4096)
        idx = 4 * (local_x + 32 * local_z)
        entry = int.from_bytes(header[idx:idx + 3], "big")
        sector_count = header[idx + 3]
        if entry == 0 or sector_count == 0:
            return None
        f.seek(entry * 4096)
        length = struct.unpack(">i", f.read(4))[0]
        compression = f.read(1)[0]
        payload = f.read(length - 1)
    if compression == 2:
        raw = zlib.decompress(payload)
    elif compression == 1:
        raw = gzip.decompress(payload)
    elif compression == 3:
        raw = payload
    else:
        raise NotImplementedError(f"chunk compression {compression}")
    return parse_nbt(raw)


def iter_region_files(region_dir):
    for name in sorted(os.listdir(region_dir)):
        if not name.startswith("r.") or not name.endswith(".mca"):
            continue
        parts = name.split(".")
        yield os.path.join(region_dir, name), int(parts[1]), int(parts[2])


def count_full_chunks(region_dir, chunk_min_x, chunk_min_z, chunk_max_x, chunk_max_z):
    """How many chunks in the inclusive chunk rectangle have Status=full on disk.
    Cheap-ish: reads only the chunks inside the rectangle."""
    full = 0
    for rx in range(chunk_min_x >> 5, (chunk_max_x >> 5) + 1):
        for rz in range(chunk_min_z >> 5, (chunk_max_z >> 5) + 1):
            path = os.path.join(region_dir, f"r.{rx}.{rz}.mca")
            if not os.path.exists(path):
                continue
            for lx in range(32):
                cx = rx * 32 + lx
                if cx < chunk_min_x or cx > chunk_max_x:
                    continue
                for lz in range(32):
                    cz = rz * 32 + lz
                    if cz < chunk_min_z or cz > chunk_max_z:
                        continue
                    try:
                        nbt = read_chunk(path, lx, lz)
                    except Exception:
                        continue  # partially-written chunk during a live save
                    if nbt is not None and nbt.get("Status", "").endswith("full"):
                        full += 1
    return full


# ---- section block access ----

def section_block_indices(section):
    """(palette_names, index_fn) for a chunk section; index_fn(x, y, z) with
    section-local coords -> palette index. Handles the single-value case."""
    block_states = section.get("block_states")
    if block_states is None:
        return ["minecraft:air"], None
    palette = [entry["Name"] for entry in block_states["palette"]]
    data = block_states.get("data")
    if data is None or len(palette) == 1:
        return palette, None
    bits = max(4, (len(palette) - 1).bit_length())
    per_long = 64 // bits
    mask = (1 << bits) - 1
    # pre-mask longs to unsigned
    longs = [v & 0xFFFFFFFFFFFFFFFF for v in data]

    def index(x, y, z):
        i = (y * 256) + (z * 16) + x
        return (longs[i // per_long] >> ((i % per_long) * bits)) & mask

    return palette, index
