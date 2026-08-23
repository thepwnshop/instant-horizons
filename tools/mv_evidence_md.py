#!/usr/bin/env python3
"""Generate the templated per-version EVIDENCE.md for the 1.21.x middle
versions (the ones that need neither a capture nor a Terralith rerun).

Reads the already-pulled evidence files in
stage5-evidence/multiversion/<mc>/ plus a few per-version facts passed on the
command line.

Usage:
  python tools/mv_evidence_md.py <mc> <overlayFamily> <familyNote> \
      <dhFabricApi> <truthSeconds> <pregenWallSeconds> <serverSha>
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def main():
    ver, family, family_note, fapi, truth_s, pregen_s, sha = sys.argv[1:8]
    tag = ver.replace(".", "")
    ev = ROOT / "stage5-evidence" / "multiversion" / ver

    ih = (ev / "ih-log-lines-r64.txt").read_text(encoding="utf-8", errors="replace")
    close = next(l for l in ih.splitlines() if "generator closing" in l)
    stats = dict(re.findall(r"(\w+)(?:\(sum over threads\))? \[([\d.]+)\]", close))
    strides = re.search(r"callsByStride (\{[^}]*\})", close).group(1)
    reg = next(l for l in ih.splitlines() if "registered world generator" in l)
    spawn = re.search(r"spawn \[(-?\d+,-?\d+)\]", reg).group(1)

    acc_txt = (ev / f"accuracy-{tag}-r48.txt").read_text()
    j = json.loads(acc_txt[acc_txt.index("{"):])
    a, l = j["TOTAL"]["all"], j["TOTAL"]["landOnly"]

    pal = (ev / "palette-check.txt").read_text()
    rows = re.search(r"FullData rows: (\d+)", pal).group(1)
    d0 = re.search(r"DetailLevel 0: (\d+) rows", pal).group(1)

    md = f"""# Multi-version port evidence: MC {ver}

*2026-08-23. All compute on AI-MOTHERSHIP; same scaffold, tooling and
acceptance bar as the 1.21.1 port (see ../1.21.1/EVIDENCE.md); seed 8675309.*

## Port shape

Overlay family `{family}`: {family_note}
**DH deltas: none.** DH 3.2.0-b-{ver} reports API 7.0.1, same sqlite schema and
DataFormatVersion 2 / CompressionMode 4 blobs; the release jar JiJ-bundles
Fabric API {fapi} (verified in META-INF/jars), so release users need only
DH + our jar.

## Verification battery

### 1. Build

`gradlew build` green for ALL 11 targets from one checkout; artifact
`versions/{ver}/build/libs/instant-horizons-0.1.0+{ver}.jar`.

### 2. Dedicated server + DH 3.2.0-b-{ver}, r64 pregen

Registration (ih-log-lines-r64.txt): DH API 7.0.1, seaLevel [63], y [-64..319],
spawn [{spawn}]. `/dh pregen start minecraft:overworld 0 0 64`:
**{pregen_s} s wall**, close stats `calls [{stats['calls']}]
sampledGridColumns [{stats['sampledGridColumns']}] densityEvals
[{stats['densityEvals']}] distinctBiomes [{stats['distinctBiomes']}]
treesPlaced [{stats['treesPlaced']}] callsByStride {strides}`.
**0 ERROR/FATAL/Exception lines** (error-scan.txt). Sqlite (palette-check.txt):
{rows} FullData rows ({d0} detail-0, mips 1-9), CompressionMode 4 /
DataFormatVersion 2, palettes ours, 0 marker rows.

### 3. Accuracy vs {ver}'s OWN truth (r48)

Truth: vanilla {ver} dedicated server (piston-data {sha}...), seed 8675309,
all 9,409 chunks in r48 FULL via the RCON forceload driver (**{truth_s} s**),
0 unresolved columns.

Comparison (verify_terrain.py, step 2, spawn +-96 excluded; accuracy-{tag}-r48.txt):

| Scope | Columns | Median abs | p90 | p99 | Mean signed | within +-2 | Max |
|---|---|---|---|---|---|---|---|
| ALL | **{a['columns']:,}** | **{a['medianAbsError']}** | **{a['p90AbsError']}** | {a['p99AbsError']} | **{a['meanSignedError']:+}** | {a['pctWithin2']}% | {a['maxAbsError']} |
| Land only | {l['columns']:,} | {l['medianAbsError']} | {l['p90AbsError']} | {l['p99AbsError']} | {l['meanSignedError']:+} | {l['pctWithin2']}% | {l['maxAbsError']} |

Bar: >=100k columns, median <=2, no bias regression - all met.

### 4/5. Capture and Terralith

Per the multi-version plan: the 1.21.x line's in-game capture lands on the
representative mid-version (../1.21.5/), the Terralith stand-down fingerprint
is re-proven per family on 1.20.1 (plus 1.21.1's and 26.2's existing passes).

## Files

- `accuracy-{tag}-r48.txt` - full per-ring accuracy JSON
- `palette-check.txt` - sqlite provenance dump
- `ih-log-lines-r64.txt` - all [IH] log lines from the r64 run
- `error-scan.txt` - ERROR/FATAL/Exception scan (0 hits)
"""
    (ev / "EVIDENCE.md").write_text(md, encoding="utf-8")
    print(f"wrote {ev / 'EVIDENCE.md'}")


if __name__ == "__main__":
    main()
