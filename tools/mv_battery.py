#!/usr/bin/env python3
"""Multi-version verification battery, server half (Stage 5).

For one MC version subproject, after the vanilla truth for that version exists:
  1. fresh dedicated dev server r64 pregen (run_server_once.py --project)
  2. error scan + [IH] line extraction from the server log
  3. sqlite palette/provenance check (verify_sqlite.py)
  4. accuracy vs that version's own truth (verify_terrain.py, sample step 2)

Writes everything into stage5-evidence/multiversion/<mc>/ in the workspace.

Usage:
  python tools/mv_battery.py <mcVersion> <truthDir> [pregenRadius=64] [accuracyRadius=48]
"""
import json
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parent
PY = sys.executable


def log(msg):
    print(f"[mv_battery {time.strftime('%H:%M:%S')}] {msg}", flush=True)


def main():
    ver = sys.argv[1]
    truth_dir = Path(sys.argv[2])
    radius = sys.argv[3] if len(sys.argv) > 3 else "64"

    ev = ROOT / "stage5-evidence" / "multiversion" / ver
    ev.mkdir(parents=True, exist_ok=True)
    run_log = ev / f"run-mv-{ver.replace('.', '')}.log"

    # 1. fresh server + r64 pregen
    log(f"running dev server pregen r{radius} for {ver}")
    rc = subprocess.call([PY, str(TOOLS / "run_server_once.py"),
                          "--project", ver, "--fresh", "--linger", "20",
                          "--pregen", f"0 0 {radius}", "--log", str(run_log)])
    if rc != 0:
        raise RuntimeError("run_server_once failed; see " + str(run_log))

    text = run_log.read_text(encoding="utf-8", errors="replace")

    # 2. error scan + IH lines
    ih_lines = [l for l in text.splitlines() if "[IH]" in l]
    (ev / f"ih-log-lines-r{radius}.txt").write_text("\n".join(ih_lines) + "\n", encoding="utf-8")
    err_lines = [l for l in text.splitlines()
                 if re.search(r"ERROR|FATAL|Exception", l)
                 and "SLF4J" not in l]
    (ev / "error-scan.txt").write_text(
        f"lines matching ERROR|FATAL|Exception: {len(err_lines)}\n" +
        "\n".join(err_lines[:100]) + "\n", encoding="utf-8")
    log(f"[IH] lines: {len(ih_lines)}; error-ish lines: {len(err_lines)}")

    reg = [l for l in ih_lines if "registered world generator override" in l]
    if not reg:
        raise RuntimeError("no registration line found")
    m = re.search(r"spawn \[(-?\d+),(-?\d+)\]", reg[0])
    ref_x, ref_z = (m.group(1), m.group(2)) if m else ("0", "0")
    log(f"registration OK, spawn [{ref_x},{ref_z}]")

    # pregen wall clock + close stats
    for l in text.splitlines():
        if "pregen WALL CLOCK" in l or "close stats" in l or "[IH] closing" in l:
            log(l.strip())

    db = ROOT / "versions" / ver / "run" / "world" / "data" / "DistantHorizons.sqlite"
    db_copy = ev / f"ih-{ver.replace('.', '')}-r{radius}.sqlite"
    shutil.copy2(db, db_copy)

    # 3. sqlite palette check
    with open(ev / "palette-check.txt", "w", encoding="utf-8") as f:
        subprocess.call([PY, str(TOOLS / "verify_sqlite.py"), str(db_copy), f"{ver} r{radius}"],
                        stdout=f, stderr=subprocess.STDOUT)
    log("palette check written")

    # 4. accuracy vs own truth
    log("running accuracy comparison (sample step 2)")
    with open(ev / f"accuracy-{ver.replace('.', '')}-r48.txt", "w", encoding="utf-8") as f:
        rc = subprocess.call([PY, str(TOOLS / "verify_terrain.py"),
                              str(db_copy), str(truth_dir), ref_x, ref_z, "2"],
                             stdout=f, stderr=subprocess.STDOUT)
    out = (ev / f"accuracy-{ver.replace('.', '')}-r48.txt").read_text(encoding="utf-8")
    print(out[-2400:])
    if rc != 0:
        raise RuntimeError("verify_terrain failed")
    log(f"DONE battery for {ver}; evidence in {ev}")


if __name__ == "__main__":
    main()
