#!/usr/bin/env python3
"""Stage 2 visual eval harness (task 2.1): one command per seed produces
labeled truth-vs-ours comparison sheets.

For a seed this script:
  1. TRUTH pregen  - fresh world, our generator disabled (-Dinstanthorizons.disable),
     DH's own generator in FEATURES mode, `/dh pregen` radius over RCON (slow,
     ~10 min at r256). The resulting DistantHorizons.sqlite is cached in
     stage2-evidence/db/ and reused by every later iteration.
  2. OURS pregen   - same world/seed/radius with the current Instant Horizons
     build (fast). Regenerated every iteration.
  3. Captures      - the auto-screenshot client automation (script mode) joins
     a copy of the world with ONLY the side's sqlite installed and DH distant
     generation disabled (pure database rendering), teleports through the
     seed's vantage list (top-down + obliques at ~500/1000/2000 blocks + one
     night shot), captures one named png per vantage, and quits. Truth
     captures are cached; ours captures are redone per iteration.
  4. Sheet         - labeled side-by-side comparison sheet (make_sheets.py)
     under stage2-evidence/sheets/.

Usage:
  python tools/ab_eval.py <seed> --iter N [--radius 256]
      [--redo-truth] [--redo-truth-capture] [--skip-ours-pregen]
      [--only truth-pregen|ours-pregen|truth-capture|ours-capture|sheet]
      [--pack <resourcepack.zip>]   (captures ours with the pack enabled,
                                     side dir 'ours-iterNN-pack')

Client sessions open a real game window on this PC: the harness batches all
vantages of a side into ONE session, and if a session comes back without its
captures (e.g. interrupted from the desktop) it backs off several minutes and
retries once before failing.
"""
import argparse
import os
import json
import re
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parent
sys.path.insert(0, str(TOOLS))
from pregen_bench import Rcon  # noqa: E402

# Post-multi-version-scaffold: root `gradlew runServer` would fan out to every
# subproject, so the harness targets ONE version subproject via IH_PROJECT
# (e.g. IH_PROJECT=26.2). Unset = legacy root run dirs (pre-scaffold layouts).
PROJECT = os.environ.get("IH_PROJECT")
RUN = (ROOT / "versions" / PROJECT / "run") if PROJECT else (ROOT / "run")
RUNCLIENT = (ROOT / "versions" / PROJECT / "runClient") if PROJECT else (ROOT / "runClient")
SERVER_TASK = f":{PROJECT}:runServer" if PROJECT else "runServer"
CLIENT_TASK = f":{PROJECT}:runClient" if PROJECT else "runClient"
EV = ROOT / "stage2-evidence"
GRADLEW = str(ROOT / "gradlew.bat")
DH_SQLITE_REL = Path("dimensions/minecraft/overworld/data/DistantHorizons.sqlite")
# default 25890 (moved off 25898: a foreign server.jar on AI-MOTHERSHIP binds 25898)
RCON_HOST, RCON_PORT = "127.0.0.1", int(os.environ.get("IH_RCON_PORT", "25890"))

# Per-seed config: pregen center (chunk coords, from the Stage 0 sweep regions)
# and the vantage list (label x y z yaw pitch [night]).
SEEDS = {
    8675309: {
        "center": (0, 0),
        "vantages": [
            "topdown   0 1400 0   0  90",
            "ob500     0  170 0 -45  16",
            "ob1000    0  260 0 -45  14",
            "ob2000    0  430 0 -45  12",
            "night1000 0  260 0 -45  14 night",
            # Stage 6 statistical structures: village chunk(-17,22) at block
            # (-264,360) and ocean monument chunk(34,11) at block (552,184),
            # both confirmed present in this seed's vanilla truth
            "village900  -264 240 -540 0 12",
            "monument700  552 250 -516 0 15",
        ],
    },
    # jagged-peaks region c(0,96) from the Stage 0 seed sweep
    121212121: {
        "center": (0, 96),
        "vantages": [
            "topdown   8 1600 1544   0 90",
            "ob500     8  340 1544 180 20",
            "ob1000    8  430 1544 180 16",
            "ob2000    8  570 1544 180 13",
            "night1000 8  430 1544 180 16 night",
        ],
    },
    # region c(96,0) from the Stage 0 seed sweep
    555444333: {
        "center": (96, 0),
        "vantages": [
            "topdown   1544 1600 8   0 90",
            "ob500     1544  330 8 -90 18",
            "ob1000    1544  420 8 -90 15",
            "ob2000    1544  560 8 -90 13",
            "night1000 1544  420 8 -90 15 night",
        ],
    },
}


def log(msg):
    print(f"[ab_eval {time.strftime('%H:%M:%S')}] {msg}", flush=True)


def vantage_labels(seed):
    return [line.split()[0] for line in SEEDS[seed]["vantages"]]


def write_vantage_file(seed):
    vdir = EV / "vantages"
    vdir.mkdir(parents=True, exist_ok=True)
    vfile = vdir / f"s{seed}.txt"
    vfile.write_text(
        f"# vantages for seed {seed} (label x y z yaw pitch [night])\n"
        + "\n".join(SEEDS[seed]["vantages"]) + "\n")
    return vfile


# ---------------------------------------------------------------- pregen


def wait_for_rcon(timeout_s=900):
    t0 = time.monotonic()
    while time.monotonic() - t0 < timeout_s:
        try:
            s = socket.create_connection((RCON_HOST, RCON_PORT), timeout=3)
            s.close()
            return Rcon()
        except OSError:
            time.sleep(3)
    raise TimeoutError("RCON never came up")


def pregen(seed, side, radius):
    """Run a fresh headless pregen; returns wall clock seconds. Caches the
    sqlite to stage2-evidence/db/ and a clean world template per seed."""
    cx, cz = SEEDS[seed]["center"]
    db_dir = EV / "db"
    db_dir.mkdir(parents=True, exist_ok=True)
    db_dest = db_dir / f"s{seed}-{side}.sqlite"

    if RUN.joinpath("world").exists():
        shutil.rmtree(RUN / "world")

    props = [f"-Dinstanthorizons.seed={seed}"]
    if side == "truth":
        props.append("-Dinstanthorizons.disable=true")
    logfile = EV / "logs" / f"pregen-s{seed}-{side}-{time.strftime('%Y%m%d-%H%M%S')}.log"
    logfile.parent.mkdir(parents=True, exist_ok=True)
    log(f"starting server for {side} pregen (seed {seed}, r{radius}, center c({cx},{cz})); log: {logfile}")
    with open(logfile, "w") as lf:
        proc = subprocess.Popen([GRADLEW, SERVER_TASK, *props], cwd=ROOT,
                                stdout=lf, stderr=subprocess.STDOUT)
        try:
            rcon = wait_for_rcon()
            log("RCON up; starting pregen")
            t0 = time.monotonic()
            out = rcon.cmd(f"dh pregen start minecraft:overworld {cx} {cz} {radius}")
            log(f"pregen start: {out.strip()}")
            last = ""
            while True:
                time.sleep(5)
                if proc.poll() is not None:
                    raise RuntimeError("server died mid-pregen; see log")
                status = rcon.cmd("dh pregen status").strip()
                if status != last:
                    log(f"  t={time.monotonic()-t0:7.1f}s  {status}")
                    last = status
                if "not running" in status.lower() or "complete" in status.lower():
                    break
            wall = time.monotonic() - t0
            log(f"pregen WALL CLOCK: {wall:.1f}s")
            rcon.cmd("stop")
        except BaseException:
            proc.terminate()
            raise
        try:
            proc.wait(timeout=180)
        except subprocess.TimeoutExpired:
            proc.terminate()

    src = RUN / "world" / DH_SQLITE_REL
    if not src.exists():
        raise FileNotFoundError(f"pregen produced no sqlite at {src}")
    shutil.copy2(src, db_dest)
    log(f"cached DB: {db_dest} ({db_dest.stat().st_size/1e6:.1f} MB)")

    stash_world_template(seed)
    return wall


def stash_world_template(seed):
    """Keep a clean (no DH data, no player data) copy of the world so client
    captures can be built for either side later without re-running a server."""
    dest = EV / "worlds" / f"s{seed}"
    if dest.exists():
        return  # template only depends on the seed
    def ignore(dirpath, names):
        skip = set()
        for n in names:
            if n in ("session.lock", "DistantHorizons.sqlite", "playerdata",
                     "advancements", "stats", "level.dat_old"):
                skip.add(n)
        return skip
    shutil.copytree(RUN / "world", dest, ignore=ignore)
    log(f"stashed world template: {dest}")


# ---------------------------------------------------------------- capture


def ensure_client_dh_config():
    """Captures must render the database only: disable DH distant generation
    (the integrated server reads this same config) and pin RD 512."""
    cfg = RUNCLIENT / "config" / "DistantHorizons.toml"
    text = cfg.read_text()
    text, n1 = re.subn(r"enableDistantGeneration = true", "enableDistantGeneration = false", text)
    text, n2 = re.subn(r"lodChunkRenderDistanceRadius = \d+", "lodChunkRenderDistanceRadius = 512", text)
    cfg.write_text(text)
    if n1:
        log("client DH config: distant generation disabled (database-only rendering)")


def set_resource_pack(pack_zip_name):
    """Enable (or disable, with None) a resource pack in runClient/options.txt."""
    opts = RUNCLIENT / "options.txt"
    lines = opts.read_text().splitlines()
    packs = ["vanilla", "fabric"] + ([f"file/{pack_zip_name}"] if pack_zip_name else [])
    value = json.dumps(packs)
    out, found = [], False
    for line in lines:
        if line.startswith("resourcePacks:"):
            out.append(f"resourcePacks:{value}")
            found = True
        else:
            out.append(line)
    if not found:
        out.append(f"resourcePacks:{value}")
    opts.write_text("\n".join(out) + "\n")
    log(f"options.txt resourcePacks -> {value}")


def capture(seed, side_db, out_dir_name, pack=None, first_settle=35, settle=12):
    """One client session: install the side's sqlite into a fresh copy of the
    world template, quick-play in, run the vantage script, collect pngs."""
    labels = vantage_labels(seed)
    vfile = write_vantage_file(seed)
    template = EV / "worlds" / f"s{seed}"
    if not template.exists():
        raise FileNotFoundError(f"no world template for seed {seed}; run a pregen first")
    db = EV / "db" / f"s{seed}-{side_db}.sqlite"
    if not db.exists():
        raise FileNotFoundError(f"no cached DB {db}; run the {side_db} pregen first")

    save = RUNCLIENT / "saves" / f"ab-s{seed}"
    if save.exists():
        shutil.rmtree(save)
    shutil.copytree(template, save)
    (save / DH_SQLITE_REL).parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(db, save / DH_SQLITE_REL)

    ensure_client_dh_config()
    set_resource_pack(pack)

    shots = RUNCLIENT / "screenshots"
    shots.mkdir(exist_ok=True)
    for lbl in labels:
        (shots / f"{lbl}.png").unlink(missing_ok=True)

    out_dir = EV / "captures" / f"s{seed}" / out_dir_name
    logfile = EV / "logs" / f"capture-s{seed}-{out_dir_name}-{time.strftime('%Y%m%d-%H%M%S')}.log"
    logfile.parent.mkdir(parents=True, exist_ok=True)

    for attempt in (1, 2):
        log(f"client capture session (seed {seed}, db side {side_db} -> {out_dir_name}, attempt {attempt}); log: {logfile}")
        with open(logfile, "a") as lf:
            proc = subprocess.Popen(
                [GRADLEW, CLIENT_TASK,
                 "-Dinstanthorizons.disable=true",  # irrelevant with distant gen off, but keeps sessions inert
                 "-Dinstanthorizons.autoScreenshot=" + str(first_settle),
                 "-Dinstanthorizons.autoScreenshotScript=" + str(vfile),
                 "-Dinstanthorizons.autoScreenshotSettleSecs=" + str(settle),
                 "-Dinstanthorizons.quickPlayWorld=" + save.name],
                cwd=ROOT, stdout=lf, stderr=subprocess.STDOUT)
            try:
                proc.wait(timeout=1500)
            except subprocess.TimeoutExpired:
                proc.terminate()
                log("client session timed out and was terminated")

        missing = [l for l in labels if not (shots / f"{l}.png").exists()]
        if not missing:
            break
        if attempt == 1:
            log(f"captures missing {missing} (session interrupted?); backing off 4 minutes before ONE retry")
            time.sleep(240)
        else:
            raise RuntimeError(f"capture failed twice; missing {missing}")

    out_dir.mkdir(parents=True, exist_ok=True)
    for lbl in labels:
        shutil.move(str(shots / f"{lbl}.png"), str(out_dir / f"{lbl}.png"))
    log(f"captures -> {out_dir}")
    return out_dir


# ---------------------------------------------------------------- main


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("seed", type=int, choices=sorted(SEEDS))
    ap.add_argument("--iter", type=int, required=True, help="iteration number for ours captures + sheet")
    ap.add_argument("--radius", type=int, default=256)
    ap.add_argument("--redo-truth", action="store_true")
    ap.add_argument("--redo-truth-capture", action="store_true")
    ap.add_argument("--skip-ours-pregen", action="store_true",
                    help="reuse the cached ours DB (e.g. only vantages changed)")
    ap.add_argument("--only", choices=["truth-pregen", "ours-pregen", "truth-capture", "ours-capture", "sheet"])
    ap.add_argument("--pack", help="resource pack zip in runClient/resourcepacks; ours captures only")
    args = ap.parse_args()
    seed = args.seed
    it = f"iter{args.iter:02d}"

    steps = ([args.only] if args.only else
             ["truth-pregen", "ours-pregen", "truth-capture", "ours-capture", "sheet"])

    truth_db = EV / "db" / f"s{seed}-truth.sqlite"
    truth_caps = EV / "captures" / f"s{seed}" / "truth"

    if "truth-pregen" in steps:
        if truth_db.exists() and not args.redo_truth:
            log(f"truth DB cached ({truth_db}); skipping truth pregen")
        else:
            pregen(seed, "truth", args.radius)
    if "ours-pregen" in steps:
        if args.skip_ours_pregen and (EV / "db" / f"s{seed}-ours.sqlite").exists():
            log("reusing cached ours DB")
        else:
            pregen(seed, "ours", args.radius)
    if "truth-capture" in steps:
        have_all = truth_caps.exists() and all(
            (truth_caps / f"{l}.png").exists() for l in vantage_labels(seed))
        if have_all and not args.redo_truth_capture:
            log(f"truth captures cached ({truth_caps}); skipping")
        else:
            capture(seed, "truth", "truth")
    if "ours-capture" in steps:
        out_name = f"ours-{it}" + ("-pack" if args.pack else "")
        capture(seed, "ours", out_name, pack=args.pack)
    if "sheet" in steps:
        from make_sheets import make_sheet
        ours_name = f"ours-{it}" + ("-pack" if args.pack else "")
        sheet = make_sheet(seed, it, left="truth", right=ours_name)
        log(f"sheet -> {sheet}")


if __name__ == "__main__":
    main()
