# Multi-version port evidence: MC 1.21.11

*2026-08-23. All compute on AI-MOTHERSHIP (workspace C:/Users/andre/instant-horizons).
Same scaffold, tooling and acceptance bar as the 1.21.1 port (see
../1.21.1/EVIDENCE.md); seed 8675309 throughout. 1.21.11 is the newest MC
version Distant Horizons ships 3.2.0-b for, so it fronts the 1.21.x line.*

## Port shape

New overlay family `mc12111x` (this version only): on top of the 1.21.9 family,
1.21.11 renamed `ResourceKey.location()` to `identifier()` (the 26.x name).
Full inherited drift vs 1.21.1: `getMinY`/`getMaxY` (inclusive) heights,
`coldEnoughToSnow(pos, seaLevel)`, 8-arg `teleportTo` with `Set<Relative>`,
downscale int on the named `Screenshot.grab`, `Window.handle()`,
`getRespawnData().pos()` spawn. All signatures verified against the mojmap
1.21.11 jar with javap before committing, then proven by compilation.

**DH deltas: none.** DH 3.2.0-b-1.21.11 reports API 7.0.1, same sqlite schema,
same DataFormatVersion 2 / CompressionMode 4 blobs; the release jar JiJ-bundles
Fabric API 0.139.4+1.21.11 (verified in META-INF/jars), so release users need
only DH + our jar. Dev runs add `modRuntimeOnly fabric-api` as usual.

## Verification battery

### 1. Build

`gradlew build` green for ALL 11 targets from one checkout (26.2 and 1.21.1
regression-checked, up-to-date); artifact
`versions/1.21.11/build/libs/instant-horizons-0.1.0+1.21.11.jar`.

### 2. Dedicated server + DH 3.2.0-b-1.21.11, r64 pregen

Registration (ih-log-lines-r64.txt):

    [IH] initializing (DH API 7.0.1, DH mod 3.2.0-b)
    [IH] registered world generator override for level [minecraft:overworld]
      (seed [8675309], seaLevel [63], y [-64..319], spawn [0,0], ...)

`/dh pregen start minecraft:overworld 0 0 64`: **15.0 s wall**, close stats
`calls [1025] sampledGridColumns [289361] densityEvals [10408776]
biomeSamples [289361] distinctBiomes [32] treesPlaced [48303]
busySeconds [250.5] callsByStride {4=992, 8=33}`. **0 ERROR/FATAL/Exception
lines** (error-scan.txt). Sqlite (palette-check.txt): 1,449 FullData rows
(1,025 detail-0, mips 1-9), CompressionMode 4 / DataFormatVersion 2, palettes
ours, 0 marker rows.

### 3. Accuracy vs 1.21.11's OWN truth (r48)

Truth: vanilla 1.21.11 dedicated server (piston-data 64bb6d7...), seed 8675309,
all 9,409 chunks in r48 FULL via the RCON forceload driver (**395.9 s**),
extracted 9,409/9,409 chunks, 0 unresolved columns.

Comparison (verify_terrain.py, step 2, spawn +-96 excluded; accuracy-12111-r48.txt):

| Scope | Columns | Median abs | p90 | p99 | Mean signed | within +-2 | Max |
|---|---|---|---|---|---|---|---|
| ALL | **556,855** | **1** | **2** | 8 | **-0.03** | 93.7% | 75 |
| Land only | 330,975 | 1 | 2 | 6 | -0.28 | 94.1% | 75 |

Bar: >=100k columns (5.5x over), median <=2 (met at 1), no bias regression
(26.2 was +0.02, 1.21.1 +0.04, here -0.03).

### 4/5. Capture and Terralith

Per the multi-version plan, the in-game capture for the 1.21.x line lands on
one representative mid-version (1.21.5, see ../1.21.5/) - 1.21.1 already
proved the family in-game - and the Terralith stand-down fingerprint check is
re-proven per FAMILY on the oldest target (1.20.1), on top of 1.21.1's and
26.2's existing passes.

## Files

- `accuracy-12111-r48.txt` - full per-ring accuracy JSON
- `palette-check.txt` - sqlite provenance dump
- `ih-log-lines-r64.txt` - all [IH] log lines from the r64 run
- `error-scan.txt` - ERROR/FATAL/Exception scan (0 hits)
