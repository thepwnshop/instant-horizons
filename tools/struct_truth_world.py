#!/usr/bin/env python3
"""Vanilla truth-world builder for the Stage 6 structure work.

Same recipe as mv_truth.py (boot a vanilla server headless, forceload-pregen a
chunk radius via vanilla_truth_pregen.py, stop, leaving world/region on disk)
but fully parameterized so it can rebuild a deleted truth rig anywhere without
touching the stage5 rig directories, and with a selectable JDK (MC 26.2 needs
Java 25; 1.21.x needs 21).

Usage:
  python struct_truth_world.py <rigDir> <serverJarUrl> [--seed 8675309]
      [--radius 48] [--server-port 25896] [--rcon-port 25897]
      [--java <path-to-java.exe>]

Skips the pregen when the rig already reports ALL chunks generated in
pregen.log (idempotent restart).
"""
import argparse
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))

DEFAULT_JAVA = r"C:\Users\andre\tools\jdk\bin\java.exe"


def log(msg):
    print(f"[struct_truth {time.strftime('%H:%M:%S')}] {msg}", flush=True)


def find_region_dir(rig, timeout_s=180):
    """Overworld region dir. Classic servers use world/region; MC 26.x moved
    every dimension under world/dimensions/<ns>/<dim>/region."""
    candidates = [
        rig / "world" / "region",
        rig / "world" / "dimensions" / "minecraft" / "overworld" / "region",
    ]
    t0 = time.monotonic()
    while time.monotonic() - t0 < timeout_s:
        for c in candidates:
            if c.is_dir():
                return c
        time.sleep(3)
    raise TimeoutError(f"no overworld region dir appeared under {rig / 'world'}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("rig_dir")
    ap.add_argument("jar_url")
    ap.add_argument("--seed", default="8675309")
    ap.add_argument("--radius", type=int, default=48)
    ap.add_argument("--server-port", type=int, default=25896)
    ap.add_argument("--rcon-port", type=int, default=25897)
    ap.add_argument("--java", default=DEFAULT_JAVA)
    args = ap.parse_args()

    rig = Path(args.rig_dir)
    rig.mkdir(parents=True, exist_ok=True)
    jar = rig / "server.jar"
    if not jar.exists():
        log(f"downloading {args.jar_url}")
        urllib.request.urlretrieve(args.jar_url, jar)
        log(f"downloaded {jar.stat().st_size} bytes")

    pregen_log = rig / "pregen.log"
    if pregen_log.exists() and "ALL" in pregen_log.read_text(errors="replace"):
        log("pregen.log already reports completion; nothing to do")
        return

    (rig / "eula.txt").write_text("eula=true\n")
    (rig / "server.properties").write_text(
        f"""level-seed={args.seed}
level-name=world
online-mode=false
spawn-protection=0
max-tick-time=-1
sync-chunk-writes=false
view-distance=4
simulation-distance=4
server-port={args.server_port}
enable-rcon=true
rcon.port={args.rcon_port}
rcon.password=dhspike
motd=ih struct truth
""")

    log(f"booting vanilla server from {jar} (ports {args.server_port}/{args.rcon_port})")
    server_log = open(rig / "server.log", "w")
    proc = subprocess.Popen([args.java, "-Xmx8G", "-jar", str(jar), "nogui"],
                            cwd=rig, stdout=server_log, stderr=subprocess.STDOUT)
    try:
        import socket
        t0 = time.monotonic()
        while True:
            if proc.poll() is not None:
                raise RuntimeError("server died during boot; see server.log")
            try:
                s = socket.create_connection(("127.0.0.1", args.rcon_port), timeout=3)
                s.close()
                break
            except OSError:
                if time.monotonic() - t0 > 900:
                    raise TimeoutError("RCON never came up")
                time.sleep(3)
        region_dir = find_region_dir(rig)
        log(f"RCON up; region dir {region_dir}; starting forceload truth pregen")
        with open(pregen_log, "w") as pl:
            rc = subprocess.call([sys.executable, str(TOOLS / "vanilla_truth_pregen.py"),
                                  str(args.radius), str(region_dir),
                                  str(args.rcon_port), "dhspike"],
                                 stdout=pl, stderr=subprocess.STDOUT)
        if rc != 0:
            raise RuntimeError("vanilla_truth_pregen failed; see pregen.log")
        from vanilla_truth_pregen import Rcon
        Rcon(args.rcon_port, "dhspike").cmd("stop")
    except BaseException:
        proc.terminate()
        raise
    try:
        proc.wait(timeout=180)
    except subprocess.TimeoutExpired:
        proc.terminate()
    server_log.close()
    log(f"DONE: world at {region_dir}")


if __name__ == "__main__":
    main()
