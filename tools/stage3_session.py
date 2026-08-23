#!/usr/bin/env python3
"""Stage 3 task 3.2: 2-hour mixed-session profiler.

Runs a dedicated dev server + a connected dev client on the same machine,
moves the player intermittently (RCON teleport bursts along an outward spiral),
lets Instant Horizons fill LODs as DH requests them, and records time series:

  out/mspt.csv    every 60 s: `tick query` average mspt (+ raw line)
  out/memory.csv  every 300 s: per game process (server/client java):
                  RSS (working set) + jcmd GC.heap_info used/committed
  out/progress.txt heartbeat for remote polling
  out/server.log, out/client.log, out/driver.log

If the server-side distant generation produces no Instant Horizons activity by
t=+3 min (no natural worldgen requests), the driver starts a modest `/dh
pregen` around a fresh center every ~25 min so the generator stays
intermittently busy for the whole session (documented in the evidence).

Usage: python tools/stage3_session.py --hours 2 --out stage3-evidence/session
"""
import argparse
import csv
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parent
sys.path.insert(0, str(TOOLS))
from ab_eval import wait_for_rcon  # noqa: E402

GRADLEW = str(ROOT / ("gradlew.bat" if sys.platform == "win32" else "gradlew"))
JCMD = r"C:\Users\andre\tools\jdk\bin\jcmd.exe"

MSPT_EVERY = 60
MEM_EVERY = 300
MOVE_EVERY = 300          # one burst per 5 minutes
BURST_STEPS = 8
BURST_STEP_BLOCKS = 48
BURST_STEP_SECS = 8


def log(out, msg):
    line = f"[stage3_session {time.strftime('%H:%M:%S')}] {msg}"
    print(line, flush=True)
    with open(out / "progress.txt", "a") as f:
        f.write(line + "\n")


def set_client_options():
    """vanilla RD 12, DH RD 512 on the client (helpers borrowed from capture_once)."""
    import capture_once
    capture_once.set_client_dh_config(True)
    capture_once.set_render_distance(12)


def find_game_processes():
    """[(tag, pid, rssMB)] for the two dev game JVMs (loom's DevLaunchInjector)."""
    ps = subprocess.run(
        ["powershell", "-NoProfile", "-Command",
         "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | "
         "ForEach-Object { \"$($_.ProcessId)`t$($_.WorkingSetSize)`t$($_.CommandLine)\" }"],
        capture_output=True, text=True, timeout=60).stdout
    procs = []
    for line in ps.splitlines():
        parts = line.split("\t", 2)
        if len(parts) < 3 or "devlaunchinjector" not in parts[2].lower():
            continue
        pid, rss, cmd = int(parts[0]), int(parts[1]), parts[2]
        tag = "client" if "quickplaymultiplayer" in cmd.lower() else "server"
        procs.append((tag, pid, rss / 1e6))
    return procs


def heap_info(pid):
    """(usedMB, committedMB) from jcmd GC.heap_info, or (None, None)."""
    try:
        txt = subprocess.run([JCMD, str(pid), "GC.heap_info"],
                             capture_output=True, text=True, timeout=30).stdout
        used = re.search(r"used\s+(\d+)K", txt)
        comm = re.search(r"(?:committed|total)\s+(\d+)K", txt)
        return (int(used.group(1)) / 1024 if used else None,
                int(comm.group(1)) / 1024 if comm else None)
    except Exception:
        return (None, None)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--hours", type=float, default=2.0)
    ap.add_argument("--out", default="stage3-evidence/session")
    args = ap.parse_args()
    out = ROOT / args.out
    out.mkdir(parents=True, exist_ok=True)

    if (ROOT / "run" / "world").exists():
        shutil.rmtree(ROOT / "run" / "world")
    cfg = ROOT / "run" / "config" / "instant-horizons.json"
    if cfg.exists():
        cfg.unlink()  # defaults for the profiling session
    log(out, "fresh world, default IH config")
    set_client_options()

    mspt_csv = open(out / "mspt.csv", "w", newline="")
    mspt_w = csv.writer(mspt_csv)
    mspt_w.writerow(["t_min", "mspt_ms", "raw"])
    mem_csv = open(out / "memory.csv", "w", newline="")
    mem_w = csv.writer(mem_csv)
    mem_w.writerow(["t_min", "tag", "pid", "rss_mb", "heap_used_mb", "heap_committed_mb"])

    server_log = open(out / "server.log", "w")
    server = subprocess.Popen([GRADLEW, "runServer", "-Dinstanthorizons.viewDistance=12"],
                              cwd=ROOT, stdout=server_log, stderr=subprocess.STDOUT)
    client = None
    try:
        rcon = wait_for_rcon()
        log(out, "RCON up; starting client")
        client_log = open(out / "client.log", "w")
        client = subprocess.Popen([GRADLEW, "runClient",
                                   "-Dinstanthorizons.quickPlayServer=127.0.0.1:25899"],
                                  cwd=ROOT, stdout=client_log, stderr=subprocess.STDOUT)

        player = None
        for _ in range(120):
            m = re.search(r"players online:\s*(\S+)", rcon.cmd("list"))
            if m:
                player = m.group(1).strip()
                break
            time.sleep(5)
        if not player:
            raise RuntimeError("client never joined")
        log(out, f"player [{player}] joined; spectator + start position")
        rcon.cmd(f"gamemode spectator {player}")
        rcon.cmd(f"tp {player} 0 150 80")

        t0 = time.monotonic()
        end = t0 + args.hours * 3600
        next_mspt = t0 + MSPT_EVERY
        next_mem = t0 + 30          # first memory sample early
        next_move = t0 + 120
        gen_checked = False
        pregen_centers = [(96, 0), (0, 96), (-96, 0), (0, -96)]
        next_pregen = None
        px, pz, leg, direction = 0, 80, 1, 0
        DIRS = [(1, 0), (0, 1), (-1, 0), (0, -1)]
        burst_next_step = None
        burst_left = 0

        while time.monotonic() < end:
            now = time.monotonic()
            tmin = (now - t0) / 60

            if server.poll() is not None:
                raise RuntimeError("server died mid-session")
            if client.poll() is not None:
                log(out, "CLIENT DIED - restarting it once")
                client_log = open(out / "client2.log", "w")
                client = subprocess.Popen([GRADLEW, "runClient",
                                           "-Dinstanthorizons.quickPlayServer=127.0.0.1:25899"],
                                          cwd=ROOT, stdout=client_log, stderr=subprocess.STDOUT)

            if now >= next_mspt:
                raw = rcon.cmd("tick query").replace("\n", " ").strip()
                m = re.search(r"([\d.]+)\s*ms", raw)
                mspt_w.writerow([f"{tmin:.1f}", m.group(1) if m else "", raw])
                mspt_csv.flush()
                next_mspt += MSPT_EVERY

            if now >= next_mem:
                for tag, pid, rss in find_game_processes():
                    used, comm = heap_info(pid)
                    mem_w.writerow([f"{tmin:.1f}", tag, pid, f"{rss:.0f}",
                                    f"{used:.0f}" if used else "", f"{comm:.0f}" if comm else ""])
                mem_csv.flush()
                log(out, f"t={tmin:.1f}min memory sampled")
                next_mem = now + MEM_EVERY

            # natural-generation check at t=+3 min
            if not gen_checked and now - t0 > 180:
                gen_checked = True
                text = (out / "server.log").read_text(errors="replace")
                n = text.count("[IH] generateLod #")
                if n == 0:
                    log(out, "no natural IH worldgen requests after 3 min -> falling back to periodic pregens")
                    next_pregen = now
                else:
                    log(out, f"natural IH worldgen active ({n} progress lines)")

            if next_pregen is not None and now >= next_pregen and pregen_centers:
                cx, cz = pregen_centers.pop(0)
                log(out, f"starting background pregen c({cx},{cz}) r128")
                rcon.cmd(f"dh pregen start minecraft:overworld {cx} {cz} 128")
                next_pregen = now + 1500  # ~every 25 min

            # movement: an intermittent burst every MOVE_EVERY seconds
            if burst_left == 0 and now >= next_move:
                burst_left = BURST_STEPS
                burst_next_step = now
                next_move = now + MOVE_EVERY
            if burst_left > 0 and burst_next_step is not None and now >= burst_next_step:
                dx, dz = DIRS[direction]
                px += dx * BURST_STEP_BLOCKS
                pz += dz * BURST_STEP_BLOCKS
                rcon.cmd(f"tp {player} {px} 150 {pz}")
                burst_left -= 1
                burst_next_step = now + BURST_STEP_SECS
                if burst_left == 0:
                    leg += 1
                    direction = (direction + 1) % 4
                    log(out, f"t={tmin:.1f}min moved player to [{px},{pz}] (leg {leg})")

            time.sleep(2)

        log(out, "session time reached; final samples + shutdown")
        raw = rcon.cmd("tick query").replace("\n", " ").strip()
        m = re.search(r"([\d.]+)\s*ms", raw)
        mspt_w.writerow([f"{(time.monotonic()-t0)/60:.1f}", m.group(1) if m else "", raw])
        for tag, pid, rss in find_game_processes():
            used, comm = heap_info(pid)
            mem_w.writerow([f"{(time.monotonic()-t0)/60:.1f}", tag, pid, f"{rss:.0f}",
                            f"{used:.0f}" if used else "", f"{comm:.0f}" if comm else ""])
        rcon.cmd("stop")
    except BaseException as e:
        log(out, f"FAILED: {e!r}")
        server.terminate()
        if client:
            client.terminate()
        raise
    finally:
        mspt_csv.close()
        mem_csv.close()

    try:
        server.wait(timeout=240)
    except subprocess.TimeoutExpired:
        server.terminate()
    if client:
        client.terminate()  # back at the title screen once the server stops
    log(out, "DONE")


if __name__ == "__main__":
    main()
