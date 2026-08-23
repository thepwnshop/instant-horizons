# Multi-version port evidence: MC 1.21.4

*2026-08-23. All compute on AI-MOTHERSHIP; same scaffold, tooling and
acceptance bar as the 1.21.1 port (see ../1.21.1/EVIDENCE.md); seed 8675309.*

## Port shape

Overlay family `mc1212x`: same 1.21.2+ family as 1.21.3 (no additional drift; compiled and verified unchanged).
**DH deltas: none.** DH 3.2.0-b-1.21.4 reports API 7.0.1, same sqlite schema and
DataFormatVersion 2 / CompressionMode 4 blobs; the release jar JiJ-bundles
Fabric API 0.110.5+1.21.4 (verified in META-INF/jars), so release users need only
DH + our jar.

## Verification battery

### 1. Build

`gradlew build` green for ALL 11 targets from one checkout; artifact
`versions/1.21.4/build/libs/instant-horizons-0.1.0+1.21.4.jar`.

### 2. Dedicated server + DH 3.2.0-b-1.21.4, r64 pregen

Registration (ih-log-lines-r64.txt): DH API 7.0.1, seaLevel [63], y [-64..319],
spawn [0,0]. `/dh pregen start minecraft:overworld 0 0 64`:
**15.0 s wall**, close stats `calls [1024]
sampledGridColumns [289072] densityEvals
[10398434] distinctBiomes [32]
treesPlaced [48137] callsByStride {4=991, 8=33}`.
**0 ERROR/FATAL/Exception lines** (error-scan.txt). Sqlite (palette-check.txt):
1448 FullData rows (1025 detail-0, mips 1-9), CompressionMode 4 /
DataFormatVersion 2, palettes ours, 0 marker rows.

### 3. Accuracy vs 1.21.4's OWN truth (r48)

Truth: vanilla 1.21.4 dedicated server (piston-data 4707d00...), seed 8675309,
all 9,409 chunks in r48 FULL via the RCON forceload driver (**402.8 s**),
0 unresolved columns.

Comparison (verify_terrain.py, step 2, spawn +-96 excluded; accuracy-1214-r48.txt):

| Scope | Columns | Median abs | p90 | p99 | Mean signed | within +-2 | Max |
|---|---|---|---|---|---|---|---|
| ALL | **556,855** | **1** | **2** | 8 | **+0.04** | 94.4% | 150 |
| Land only | 330,951 | 1 | 2 | 6 | -0.16 | 95.4% | 150 |

Bar: >=100k columns, median <=2, no bias regression - all met.

### 4/5. Capture and Terralith

Per the multi-version plan: the 1.21.x line's in-game capture lands on the
representative mid-version (../1.21.5/), the Terralith stand-down fingerprint
is re-proven per family on 1.20.1 (plus 1.21.1's and 26.2's existing passes).

## Files

- `accuracy-1214-r48.txt` - full per-ring accuracy JSON
- `palette-check.txt` - sqlite provenance dump
- `ih-log-lines-r64.txt` - all [IH] log lines from the r64 run
- `error-scan.txt` - ERROR/FATAL/Exception scan (0 hits)
