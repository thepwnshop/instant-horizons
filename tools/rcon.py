#!/usr/bin/env python3
"""Tiny RCON client for issuing commands to the headless dev server.

Usage: python rcon.py "<command>" ["<command>" ...]
"""
import os
import socket
import struct
import sys

# default 25890 (moved off 25898: a foreign server.jar on AI-MOTHERSHIP binds 25898)
HOST = "127.0.0.1"
PORT = int(os.environ.get("IH_RCON_PORT", "25890"))
PASSWORD = "dhspike"


def send_packet(sock, req_id, ptype, payload):
    data = struct.pack("<ii", req_id, ptype) + payload.encode("utf-8") + b"\x00\x00"
    sock.sendall(struct.pack("<i", len(data)) + data)


def recv_packet(sock):
    raw_len = b""
    while len(raw_len) < 4:
        chunk = sock.recv(4 - len(raw_len))
        if not chunk:
            raise ConnectionError("socket closed")
        raw_len += chunk
    (length,) = struct.unpack("<i", raw_len)
    data = b""
    while len(data) < length:
        chunk = sock.recv(length - len(data))
        if not chunk:
            raise ConnectionError("socket closed")
        data += chunk
    req_id, ptype = struct.unpack("<ii", data[:8])
    payload = data[8:-2].decode("utf-8", errors="replace")
    return req_id, ptype, payload


def main():
    commands = sys.argv[1:]
    if not commands:
        print("usage: rcon.py <command> [<command> ...]")
        sys.exit(2)

    with socket.create_connection((HOST, PORT), timeout=15) as sock:
        send_packet(sock, 1, 3, PASSWORD)  # auth
        req_id, _, _ = recv_packet(sock)
        if req_id == -1:
            print("RCON auth failed")
            sys.exit(1)
        for i, cmd in enumerate(commands, start=10):
            send_packet(sock, i, 2, cmd)
            _, _, payload = recv_packet(sock)
            print(f"> {cmd}\n{payload}")


if __name__ == "__main__":
    main()
