#!/usr/bin/env python3
"""Multi-version vanilla ground truth builder (Stage 5).

For one MC version: set up C:/Users/andre/ih-truth-<tag> with the vanilla
server jar (already downloaded), boot it headless, generate all chunks in a
radius via the forceload driver, stop the server, and extract per-column
heightmaps with extract_truth_mca.py.

Usage:
  python tools/mv_truth.py <mcVersion> <serverJarUrl> [radius=48] [rconPort=25892] [serverPort=25893]

Ports default to 25892/25893 (the 1.21.1 truth rig's pair; 25898 belongs to a
foreign agent's server and 25890/25891 to our dev harness).
"""
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))

# override for versions needing another runtime (26.x needs Java 25: IH_TRUTH_JAVA=C:\Users\andre\tools\jdk\bin\java.exe)
JAVA = os.environ.get("IH_TRUTH_JAVA",
                      r"C:\Users\andre\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2\bin\java.exe")


def log(msg):
    print(f"[mv_truth {time.strftime('%H:%M:%S')}] {msg}", flush=True)


def main():
    ver = sys.argv[1]
    jar_url = sys.argv[2]
    radius = int(sys.argv[3]) if len(sys.argv) > 3 else 48
    rcon_port = int(sys.argv[4]) if len(sys.argv) > 4 else 25892
    server_port = int(sys.argv[5]) if len(sys.argv) > 5 else 25893

    rig = Path(rf"C:\Users\andre\ih-truth-{ver.replace('.', '')}")
    rig.mkdir(exist_ok=True)
    jar = rig / f"server-{ver}.jar"
    if not jar.exists():
        log(f"downloading {jar_url}")
        urllib.request.urlretrieve(jar_url, jar)
        log(f"downloaded {jar.stat().st_size} bytes")

    (rig / "eula.txt").write_text("eula=true\n")
    (rig / "server.properties").write_text(
        f"""level-seed=8675309
level-name=world
online-mode=false
spawn-protection=0
max-tick-time=-1
sync-chunk-writes=false
view-distance=4
simulation-distance=4
server-port={server_port}
enable-rcon=true
rcon.port={rcon_port}
rcon.password=dhspike
motd=ih truth {ver}
""")

    log(f"booting vanilla {ver} server (ports {server_port}/{rcon_port})")
    server_log = open(rig / "server.log", "w")
    proc = subprocess.Popen([JAVA, "-Xmx8G", "-jar", str(jar), "nogui"],
                            cwd=rig, stdout=server_log, stderr=subprocess.STDOUT)
    try:
        # wait for RCON
        import socket
        t0 = time.monotonic()
        while True:
            if proc.poll() is not None:
                raise RuntimeError("server died during boot; see server.log")
            try:
                s = socket.create_connection(("127.0.0.1", rcon_port), timeout=3)
                s.close()
                break
            except OSError:
                if time.monotonic() - t0 > 900:
                    raise TimeoutError("RCON never came up")
                time.sleep(3)
        log("RCON up; starting forceload truth pregen")
        # 26.x moved the vanilla server's overworld region files under
        # world/dimensions/minecraft/overworld/; <=1.21.x keeps world/region
        region = rig / "world" / "region"
        region_v26 = rig / "world" / "dimensions" / "minecraft" / "overworld" / "region"
        if region_v26.exists() and not region.exists():
            region = region_v26
        log(f"region dir: {region}")
        with open(rig / "pregen.log", "w") as pl:
            rc = subprocess.call([sys.executable, str(TOOLS / "vanilla_truth_pregen.py"),
                                  str(radius), str(region),
                                  str(rcon_port), "dhspike"],
                                 stdout=pl, stderr=subprocess.STDOUT)
        if rc != 0:
            raise RuntimeError("vanilla_truth_pregen failed; see pregen.log")
        # stop cleanly
        from vanilla_truth_pregen import Rcon
        Rcon(rcon_port, "dhspike").cmd("stop")
    except BaseException:
        proc.terminate()
        raise
    try:
        proc.wait(timeout=180)
    except subprocess.TimeoutExpired:
        proc.terminate()
    server_log.close()
    log("server stopped; extracting truth heightmaps")

    out = rig / f"truth-r{radius}"
    with open(rig / "extract.log", "w") as el:
        rc = subprocess.call([sys.executable, str(TOOLS / "extract_truth_mca.py"),
                              str(region), str(radius), str(out)],
                             stdout=el, stderr=subprocess.STDOUT)
    if rc != 0:
        raise RuntimeError("extract_truth_mca failed; see extract.log")
    log(f"DONE: truth at {out}")


if __name__ == "__main__":
    main()
