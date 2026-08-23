#!/usr/bin/env python3
"""Stage 3 headless server driver: boot the dev server, optionally run a timed
`/dh pregen`, then stop cleanly. One self-contained run per invocation.

Usage:
  python tools/run_server_once.py --log out.log [--fresh] [--linger 25]
      [--prop instanthorizons.seed=999 --prop instanthorizons.disable=true ...]
      [--pregen "0 0 32"] [--dim minecraft:overworld] [--keep-world-to DIR]

--fresh          delete run/world before boot
--linger N       seconds to stay up after RCON responds (lets all levels load)
--pregen "X Z R" run a timed pregen and poll to completion
--keep-world-to  copy run/world somewhere after the server stops
"""
import argparse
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


def log(msg):
    print(f"[run_server_once {time.strftime('%H:%M:%S')}] {msg}", flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--log", required=True)
    ap.add_argument("--project", default=None,
                    help="MC version subproject, e.g. 1.21.3 (multi-version scaffold); "
                         "runs :<project>:runServer with run dir versions/<project>/run")
    ap.add_argument("--fresh", action="store_true")
    ap.add_argument("--linger", type=int, default=25)
    ap.add_argument("--prop", action="append", default=[])
    ap.add_argument("--pregen")
    ap.add_argument("--dim", default="minecraft:overworld")
    ap.add_argument("--keep-world-to")
    args = ap.parse_args()

    run_dir = (ROOT / "versions" / args.project / "run") if args.project else (ROOT / "run")
    task = f":{args.project}:runServer" if args.project else "runServer"

    if args.fresh and (run_dir / "world").exists():
        shutil.rmtree(run_dir / "world")
        log(f"deleted {run_dir / 'world'} (fresh)")

    props = [f"-D{p}" for p in args.prop]
    logfile = Path(args.log)
    logfile.parent.mkdir(parents=True, exist_ok=True)
    log(f"starting server {task} {props}; log: {logfile}")
    with open(logfile, "w") as lf:
        proc = subprocess.Popen([GRADLEW, task, *props], cwd=ROOT,
                                stdout=lf, stderr=subprocess.STDOUT)
        try:
            rcon = wait_for_rcon()
            log("RCON up")
            time.sleep(args.linger)
            if args.pregen:
                t0 = time.monotonic()
                out = rcon.cmd(f"dh pregen start {args.dim} {args.pregen}")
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
                log(f"pregen WALL CLOCK: {time.monotonic()-t0:.1f}s")
            rcon.cmd("stop")
        except BaseException:
            proc.terminate()
            raise
        try:
            proc.wait(timeout=180)
        except subprocess.TimeoutExpired:
            proc.terminate()
    log("server stopped")

    if args.keep_world_to:
        dest = Path(args.keep_world_to)
        if dest.exists():
            shutil.rmtree(dest)
        shutil.copytree(run_dir / "world", dest,
                        ignore=lambda d, n: {x for x in n if x == "session.lock"})
        log(f"world copied to {dest}")


if __name__ == "__main__":
    main()
