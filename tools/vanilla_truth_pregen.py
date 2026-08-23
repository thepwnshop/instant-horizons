#!/usr/bin/env python3
"""Drive a VANILLA dedicated server (no mods) to generate all real chunks in a
radius, for multi-version ground truth. Vanilla has no pregen command, so the
driver walks the area in 16x16-chunk tiles (256 chunks = the /forceload area
limit): forceload the tile, poll the region files until every chunk in it is
saved with Status=full (issuing `save-all flush` between polls), then release
the tickets and move on.

Usage:
  python vanilla_truth_pregen.py <chunkRadius> <regionDir> [rconPort] [rconPassword]
"""
import os
import socket
import struct
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mca


class Rcon:
    def __init__(self, port, password):
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=30)
        self._send(1, 3, password)
        req_id, _, _ = self._recv()
        if req_id == -1:
            raise RuntimeError("RCON auth failed")
        self.i = 10

    def _send(self, req_id, ptype, payload):
        data = struct.pack("<ii", req_id, ptype) + payload.encode() + b"\x00\x00"
        self.sock.sendall(struct.pack("<i", len(data)) + data)

    def _recv(self):
        raw = b""
        while len(raw) < 4:
            raw += self.sock.recv(4 - len(raw))
        (length,) = struct.unpack("<i", raw)
        data = b""
        while len(data) < length:
            data += self.sock.recv(length - len(data))
        req_id, ptype = struct.unpack("<ii", data[:8])
        return req_id, ptype, data[8:-2].decode("utf-8", errors="replace")

    def cmd(self, command):
        self.i += 1
        self._send(self.i, 2, command)
        _, _, payload = self._recv()
        return payload


def main():
    radius = int(sys.argv[1])
    region_dir = sys.argv[2]
    port = int(sys.argv[3]) if len(sys.argv) > 3 else 25897
    password = sys.argv[4] if len(sys.argv) > 4 else "dhspike"

    rcon = Rcon(port, password)
    t0 = time.monotonic()
    tile = 16  # chunks per tile edge; 16x16 = 256 = the forceload area limit

    tiles = []
    c = -radius
    while c <= radius:
        tiles.append((c, min(c + tile - 1, radius)))
        c += tile
    total_chunks = (2 * radius + 1) ** 2
    done_chunks = 0

    for (tz0, tz1) in tiles:
        for (tx0, tx1) in tiles:
            n_tile = (tx1 - tx0 + 1) * (tz1 - tz0 + 1)
            rcon.cmd(f"forceload add {tx0 * 16} {tz0 * 16} {tx1 * 16 + 15} {tz1 * 16 + 15}")
            # poll until every chunk of the tile is saved as full
            while True:
                time.sleep(4)
                rcon.cmd("save-all flush")
                time.sleep(1)
                full = mca.count_full_chunks(region_dir, tx0, tz0, tx1, tz1)
                if full >= n_tile:
                    break
                print(f"  tile x[{tx0}..{tx1}] z[{tz0}..{tz1}]: {full}/{n_tile} full "
                      f"(t={time.monotonic() - t0:.0f}s)", flush=True)
            rcon.cmd("forceload remove all")
            done_chunks += n_tile
            print(f"tile x[{tx0}..{tx1}] z[{tz0}..{tz1}] DONE "
                  f"({done_chunks}/{total_chunks} chunks, t={time.monotonic() - t0:.0f}s)", flush=True)

    rcon.cmd("save-all flush")
    print(f"ALL {done_chunks} chunks generated+saved in {time.monotonic() - t0:.1f}s", flush=True)


if __name__ == "__main__":
    main()
