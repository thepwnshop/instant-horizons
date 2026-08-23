# Multi-version port evidence: MC 1.21.5

*2026-08-23. All compute on AI-MOTHERSHIP; same scaffold, tooling and
acceptance bar as the 1.21.1 port (see ../1.21.1/EVIDENCE.md); seed 8675309.*

## Port shape

Overlay family `mc1212x`: same 1.21.2+ family as 1.21.3 (no additional drift; compiled and verified unchanged). 1.21.5 is the 1.21.x line's representative capture version (see below).
**DH deltas: none.** DH 3.2.0-b-1.21.5 reports API 7.0.1, same sqlite schema and
DataFormatVersion 2 / CompressionMode 4 blobs; the release jar JiJ-bundles
Fabric API 0.119.5+1.21.5 (verified in META-INF/jars), so release users need only
DH + our jar.

## Verification battery

### 1. Build

`gradlew build` green for ALL 11 targets from one checkout; artifact
`versions/1.21.5/build/libs/instant-horizons-0.1.0+1.21.5.jar`.

### 2. Dedicated server + DH 3.2.0-b-1.21.5, r64 pregen

Registration (ih-log-lines-r64.txt): DH API 7.0.1, seaLevel [63], y [-64..319],
spawn [0,0]. `/dh pregen start minecraft:overworld 0 0 64`:
**15.0 s wall**, close stats `calls [1024]
sampledGridColumns [289072] densityEvals
[10398434] distinctBiomes [32]
treesPlaced [48137] callsByStride {4=991, 8=33}`.
**0 ERROR/FATAL/Exception lines** (error-scan.txt). Sqlite (palette-check.txt):
1449 FullData rows (1025 detail-0, mips 1-9), CompressionMode 4 /
DataFormatVersion 2, palettes ours, 0 marker rows.

### 3. Accuracy vs 1.21.5's OWN truth (r48)

Truth: vanilla 1.21.5 dedicated server (piston-data e6ec2f6...), seed 8675309,
all 9,409 chunks in r48 FULL via the RCON forceload driver (**408.8 s**),
0 unresolved columns.

Comparison (verify_terrain.py, step 2, spawn +-96 excluded; accuracy-1215-r48.txt):

| Scope | Columns | Median abs | p90 | p99 | Mean signed | within +-2 | Max |
|---|---|---|---|---|---|---|---|
| ALL | **556,855** | **1** | **2** | 8 | **-0.03** | 93.7% | 152 |
| Land only | 330,964 | 1 | 2 | 6 | -0.29 | 94.1% | 152 |

Bar: >=100k columns, median <=2, no bias regression - all met.

### 4. In-game capture (the 1.21.x line's representative)

`gradlew :1.21.5:runClient -Dinstanthorizons.autoScreenshot=50
-Dinstanthorizons.autoScreenshotVantage=0,280,0,-45,18
-Dinstanthorizons.quickPlayWorld=ihworld` - quick-play into a copy of the
seed-8675309 r64 world with all DistantHorizons.sqlite files deleted, DH RD
512. `vantage-y280-t50s/-t65s/-t80s.png`: the seed-derived far field (ocean,
sand shoals, forest canopy, distant landmasses and snow line) builds live and
fills the horizon by the t=+80 s frame. This proves the family in-game
alongside 1.21.1's existing capture; the other 1.21.x versions share the
render path and are covered by their headless batteries.

### 5. Terralith

The stand-down fingerprint is re-proven per family on 1.20.1 (plus 1.21.1's
and 26.2's existing passes).

## Files

- `accuracy-1215-r48.txt` - full per-ring accuracy JSON
- `palette-check.txt` - sqlite provenance dump
- `ih-log-lines-r64.txt` - all [IH] log lines from the r64 run
- `error-scan.txt` - ERROR/FATAL/Exception scan (0 hits)
- `vantage-y280-t50s/-t65s/-t80s.png` - in-game captures
