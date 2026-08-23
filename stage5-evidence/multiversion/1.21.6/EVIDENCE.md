# Multi-version port evidence: MC 1.21.6

*2026-08-23. All compute on AI-MOTHERSHIP; same scaffold, tooling and
acceptance bar as the 1.21.1 port (see ../1.21.1/EVIDENCE.md); seed 8675309.*

## Port shape

Overlay family `mc1216x`: on top of the 1.21.2+ family, 1.21.6 added the downscale int to the named Screenshot.grab (client-only drift; server-side shims identical to mc1212x).
**DH deltas: none.** DH 3.2.0-b-1.21.6 reports API 7.0.1, same sqlite schema and
DataFormatVersion 2 / CompressionMode 4 blobs; the release jar JiJ-bundles
Fabric API 0.127.0+1.21.6 (verified in META-INF/jars), so release users need only
DH + our jar.

## Verification battery

### 1. Build

`gradlew build` green for ALL 11 targets from one checkout; artifact
`versions/1.21.6/build/libs/instant-horizons-0.1.0+1.21.6.jar`.

### 2. Dedicated server + DH 3.2.0-b-1.21.6, r64 pregen

Registration (ih-log-lines-r64.txt): DH API 7.0.1, seaLevel [63], y [-64..319],
spawn [0,0]. `/dh pregen start minecraft:overworld 0 0 64`:
**20.0 s wall** (a concurrent truth rig was pregenerating on the same box), close stats `calls [1024]
sampledGridColumns [289072] densityEvals
[10398434] distinctBiomes [32]
treesPlaced [48137] callsByStride {4=991, 8=33}`.
**0 ERROR/FATAL/Exception lines** (error-scan.txt). Sqlite (palette-check.txt):
1449 FullData rows (1025 detail-0, mips 1-9), CompressionMode 4 /
DataFormatVersion 2, palettes ours, 0 marker rows.

### 3. Accuracy vs 1.21.6's OWN truth (r48)

Truth: vanilla 1.21.6 dedicated server (piston-data 6e64dca...), seed 8675309,
all 9,409 chunks in r48 FULL via the RCON forceload driver (**412.8 s**),
0 unresolved columns.

Comparison (verify_terrain.py, step 2, spawn +-96 excluded; accuracy-1216-r48.txt):

| Scope | Columns | Median abs | p90 | p99 | Mean signed | within +-2 | Max |
|---|---|---|---|---|---|---|---|
| ALL | **556,855** | **1** | **2** | 8 | **-0.03** | 93.7% | 152 |
| Land only | 330,962 | 1 | 2 | 6 | -0.28 | 94.2% | 152 |

Bar: >=100k columns, median <=2, no bias regression - all met.

### 4/5. Capture and Terralith

Per the multi-version plan: the 1.21.x line's in-game capture lands on the
representative mid-version (../1.21.5/), the Terralith stand-down fingerprint
is re-proven per family on 1.20.1 (plus 1.21.1's and 26.2's existing passes).

## Files

- `accuracy-1216-r48.txt` - full per-ring accuracy JSON
- `palette-check.txt` - sqlite provenance dump
- `ih-log-lines-r64.txt` - all [IH] log lines from the r64 run
- `error-scan.txt` - ERROR/FATAL/Exception scan (0 hits)
