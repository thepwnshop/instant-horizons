#!/usr/bin/env python3
"""Stage 5 multi-version orchestrator (runs ON AI-MOTHERSHIP, detached).

Drives the remaining truth rigs (two port pairs) and the battery queue
sequentially (the dev harness owns ports 25890/25891, so one battery at a
time). Assumes wave 0/1 truths (1.20.1, 1.21.11, 1.21.3, 1.21.4) and the
1.21.5/1.21.6 truth chains are already running/armed externally.

  truth pair A (25892/25893): 1.21.8 after 1.21.5, then 1.21.10 after 1.21.8
  truth pair B (25894/25895): 1.21.9 after 1.21.6
  batteries: 1.21.3 .. 1.21.10 in order, each after its truth and the
             previous battery; waits for the 1.21.11 battery first.
"""
import os
import subprocess
import threading
import time
from pathlib import Path

PY = r"C:\Program Files\Python312\python.exe"
HOME = Path(r"C:\Users\andre")
ROOT = HOME / "instant-horizons"
TOOLS = ROOT / "tools"
os.environ["JAVA_HOME"] = r"C:\Users\andre\tools\jdk"

LOG = open(ROOT / "orchestrator.log", "a", buffering=1)


def log(msg):
    LOG.write(f"[orch {time.strftime('%H:%M:%S')}] {msg}\n")


def tag(ver):
    return ver.replace(".", "")


def truth_done(ver):
    p = HOME / f"ih-truth-{tag(ver)}" / "driver.log"
    return p.exists() and "DONE: truth" in p.read_text(errors="replace")


def truth_failed(ver):
    p = HOME / f"ih-truth-{tag(ver)}" / "driver.log"
    return p.exists() and any(k in p.read_text(errors="replace")
                              for k in ("Traceback", "RuntimeError", "TimeoutError"))


def battery_done(ver):
    p = ROOT / f"battery-{tag(ver)}.log"
    return p.exists() and "DONE battery" in p.read_text(errors="replace")


def wait_for(pred, what, timeout_s=3600):
    t0 = time.monotonic()
    while not pred():
        if time.monotonic() - t0 > timeout_s:
            raise TimeoutError(f"timed out waiting for {what}")
        time.sleep(20)
    log(f"ready: {what}")


def run_truth(ver, rcon_port, server_port):
    log(f"starting truth {ver} on {rcon_port}/{server_port}")
    with open(HOME / f"ih-truth-{tag(ver)}" / "driver.log", "w") as f:
        rc = subprocess.call([PY, str(TOOLS / "mv_truth.py"), ver, "x", "48",
                              str(rcon_port), str(server_port)],
                             stdout=f, stderr=subprocess.STDOUT)
    log(f"truth {ver} exited rc={rc}")


def run_battery(ver):
    log(f"starting battery {ver}")
    with open(ROOT / f"battery-{tag(ver)}.log", "w") as f:
        rc = subprocess.call([PY, str(TOOLS / "mv_battery.py"), ver,
                              str(HOME / f"ih-truth-{tag(ver)}" / "truth-r48")],
                             stdout=f, stderr=subprocess.STDOUT)
    log(f"battery {ver} exited rc={rc}")
    return rc


def truth_worker_a():
    try:
        wait_for(lambda: truth_done("1.21.5") or truth_failed("1.21.5"), "truth 1.21.5 terminal")
        run_truth("1.21.8", 25892, 25893)
        run_truth("1.21.10", 25892, 25893)
    except Exception as e:
        log(f"truth worker A FAILED: {e}")


def truth_worker_b():
    try:
        wait_for(lambda: truth_done("1.21.6") or truth_failed("1.21.6"), "truth 1.21.6 terminal")
        run_truth("1.21.9", 25894, 25895)
    except Exception as e:
        log(f"truth worker B FAILED: {e}")


def main():
    log("orchestrator started")
    ta = threading.Thread(target=truth_worker_a, daemon=True)
    tb = threading.Thread(target=truth_worker_b, daemon=True)
    ta.start()
    tb.start()

    wait_for(lambda: battery_done("1.21.11"), "battery 1.21.11 (external)")
    for ver in ["1.21.3", "1.21.4", "1.21.5", "1.21.6", "1.21.8", "1.21.9", "1.21.10"]:
        if truth_failed(ver) and not truth_done(ver):
            log(f"SKIP battery {ver}: its truth failed")
            continue
        wait_for(lambda v=ver: truth_done(v) or truth_failed(v), f"truth {ver} terminal")
        if not truth_done(ver):
            log(f"SKIP battery {ver}: its truth failed")
            continue
        run_battery(ver)
    ta.join(timeout=1)
    tb.join(timeout=1)
    log("orchestrator DONE (batteries queue drained)")


if __name__ == "__main__":
    main()
