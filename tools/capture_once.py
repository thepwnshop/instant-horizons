#!/usr/bin/env python3
"""Stage 3 client-session driver: run ONE scripted client session (screenshot
vantages and/or a slow traversal) against a given world save.

Unlike ab_eval.py (Stage 2's cached truth-vs-ours pipeline) this is a direct
tool: point it at a world, give it vantage lines, choose whether DH's distant
generation runs, get labeled pngs out.

Usage:
  python tools/capture_once.py --save-name refine-s8675309 \
      [--world stage2-evidence/worlds/s8675309] [--db path/to.sqlite] \
      --vantage "before 1350 150 0 -90 25" [--vantage ...] \
      [--vantage-file path.txt] \
      [--first-settle 35] [--settle 12] [--render-distance 12] \
      [--distant-gen on|off] [--out-dir stage3-evidence/captures/x] [--timeout 1500]

--world + --db build a fresh save from a template + sqlite; without --world the
existing runClient/saves/<save-name> is reused in place (so a traversal session
can refine a save and a later capture session can render its result).
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parent
PROJECT = os.environ.get("IH_PROJECT")
RUNCLIENT = (ROOT / "versions" / PROJECT / "runClient") if PROJECT else (ROOT / "runClient")
CLIENT_TASK = f":{PROJECT}:runClient" if PROJECT else "runClient"
DH_SQLITE_REL = Path("dimensions/minecraft/overworld/data/DistantHorizons.sqlite")
GRADLEW = str(ROOT / ("gradlew.bat" if sys.platform == "win32" else "gradlew"))


def log(msg):
    print(f"[capture_once {time.strftime('%H:%M:%S')}] {msg}", flush=True)


def set_client_dh_config(distant_gen_on):
    cfg = RUNCLIENT / "config" / "DistantHorizons.toml"
    text = cfg.read_text()
    text, n = re.subn(r"enableDistantGeneration = (?:true|false)",
                      f"enableDistantGeneration = {'true' if distant_gen_on else 'false'}", text)
    text, n2 = re.subn(r"lodChunkRenderDistanceRadius = \d+", "lodChunkRenderDistanceRadius = 512", text)
    cfg.write_text(text)
    log(f"client DH config: enableDistantGeneration={distant_gen_on} (patched {n} entries), RD 512")


def set_render_distance(chunks):
    opts = RUNCLIENT / "options.txt"
    lines = opts.read_text().splitlines()
    out, found = [], False
    for line in lines:
        if line.startswith("renderDistance:"):
            out.append(f"renderDistance:{chunks}")
            found = True
        else:
            out.append(line)
    if not found:
        out.append(f"renderDistance:{chunks}")
    opts.write_text("\n".join(out) + "\n")
    log(f"options.txt renderDistance -> {chunks}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--save-name", required=True)
    ap.add_argument("--world", help="world template dir; omit to reuse the existing save in place")
    ap.add_argument("--db", help="DistantHorizons.sqlite to install into the save (with --world)")
    ap.add_argument("--vantage", action="append", default=[], help='"label x y z yaw pitch [night]"')
    ap.add_argument("--vantage-file")
    ap.add_argument("--first-settle", type=int, default=35)
    ap.add_argument("--settle", type=int, default=12)
    ap.add_argument("--render-distance", type=int, default=12)
    ap.add_argument("--distant-gen", choices=["on", "off"], default="off")
    ap.add_argument("--out-dir")
    ap.add_argument("--timeout", type=int, default=1500)
    ap.add_argument("--log-file")
    ap.add_argument("--prop", action="append", default=[],
                    help='extra system property "key=value" forwarded to the client JVM '
                         '(e.g. instanthorizons.disable=true for a DH-only control session)')
    args = ap.parse_args()

    save = RUNCLIENT / "saves" / args.save_name
    if args.world:
        if save.exists():
            shutil.rmtree(save)
        shutil.copytree(args.world, save,
                        ignore=lambda d, n: {x for x in n if x == "session.lock"})
        log(f"save built from template {args.world}")
        if args.db:
            (save / DH_SQLITE_REL).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(args.db, save / DH_SQLITE_REL)
            log(f"installed DB {args.db}")
    elif not save.exists():
        raise FileNotFoundError(f"no existing save {save} and no --world given")

    # vantage script
    lines = list(args.vantage)
    if args.vantage_file:
        lines += [l for l in Path(args.vantage_file).read_text().splitlines()
                  if l.strip() and not l.strip().startswith("#")]
    if not lines:
        raise SystemExit("no vantages given")
    labels = [l.split()[0] for l in lines]
    vfile = ROOT / "stage3-evidence" / "work" / f"vantages-{args.save_name}.txt"
    vfile.parent.mkdir(parents=True, exist_ok=True)
    vfile.write_text("\n".join(lines) + "\n")

    set_client_dh_config(args.distant_gen == "on")
    set_render_distance(args.render_distance)

    shots = RUNCLIENT / "screenshots"
    shots.mkdir(exist_ok=True)
    for lbl in labels:
        (shots / f"{lbl}.png").unlink(missing_ok=True)

    logfile = Path(args.log_file) if args.log_file else \
        ROOT / "stage3-evidence" / "logs" / f"capture-{args.save_name}-{time.strftime('%Y%m%d-%H%M%S')}.log"
    logfile.parent.mkdir(parents=True, exist_ok=True)
    log(f"client session: {len(lines)} vantages, save {args.save_name}, "
        f"distantGen {args.distant_gen}, RD {args.render_distance}; log: {logfile}")
    with open(logfile, "w") as lf:
        proc = subprocess.Popen(
            [GRADLEW, CLIENT_TASK,
             "-Dinstanthorizons.autoScreenshot=" + str(args.first_settle),
             "-Dinstanthorizons.autoScreenshotScript=" + str(vfile),
             "-Dinstanthorizons.autoScreenshotSettleSecs=" + str(args.settle),
             "-Dinstanthorizons.quickPlayWorld=" + args.save_name]
            + [f"-D{p}" for p in args.prop],
            cwd=ROOT, stdout=lf, stderr=subprocess.STDOUT)
        try:
            proc.wait(timeout=args.timeout)
        except subprocess.TimeoutExpired:
            proc.terminate()
            log("client session timed out and was terminated")

    missing = [l for l in labels if not (shots / f"{l}.png").exists()]
    if missing:
        raise RuntimeError(f"missing captures: {missing}")
    if args.out_dir:
        out = Path(args.out_dir)
        out.mkdir(parents=True, exist_ok=True)
        for lbl in labels:
            shutil.move(str(shots / f"{lbl}.png"), str(out / f"{lbl}.png"))
        log(f"captures -> {out}")
    log("session complete")


if __name__ == "__main__":
    main()
