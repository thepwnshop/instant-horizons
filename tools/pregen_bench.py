#!/usr/bin/env python3
"""Timed /dh pregen driver (Stage 1 verification).

Issues `dh pregen start <dim> <x> <z> <radius>` over RCON against the local
dev server, then polls `dh pregen status` until completion, printing wall
clock and any progress output.

Usage: python pregen_bench.py <chunkRadius> [label] [pollSecs]
"""
import sys
import time

sys.path.insert(0, __import__("os").path.dirname(__file__))
import os
import socket
import struct

# default 25890 (moved off 25898: a foreign server.jar on AI-MOTHERSHIP binds 25898)
HOST = "127.0.0.1"
PORT = int(os.environ.get("IH_RCON_PORT", "25890"))
PASSWORD = "dhspike"


class Rcon:
    def __init__(self):
        self.sock = socket.create_connection((HOST, PORT), timeout=15)
        self._send(1, 3, PASSWORD)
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
    label = sys.argv[2] if len(sys.argv) > 2 else f"r{radius}"
    poll = float(sys.argv[3]) if len(sys.argv) > 3 else 1.0

    rcon = Rcon()
    t0 = time.monotonic()
    print(f"[{label}] start: {rcon.cmd(f'dh pregen start minecraft:overworld 0 0 {radius}')}", flush=True)
    last = ""
    while True:
        time.sleep(poll)
        status = rcon.cmd("dh pregen status").strip()
        if status != last:
            print(f"[{label}] t={time.monotonic()-t0:7.1f}s  {status}", flush=True)
            last = status
        if "not running" in status.lower() or "complete" in status.lower():
            break
    t1 = time.monotonic()
    print(f"[{label}] WALL CLOCK: {t1 - t0:.1f} s (radius {radius} chunks, includes <= {poll}s poll quantization)", flush=True)


if __name__ == "__main__":
    main()
