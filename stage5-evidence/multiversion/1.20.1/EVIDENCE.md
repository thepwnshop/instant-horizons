# Multi-version port evidence: MC 1.20.1

*2026-08-23. All compute on AI-MOTHERSHIP (workspace C:/Users/andre/instant-horizons).
Same scaffold, tooling and acceptance bar as the 1.21.1 port (see
../1.21.1/EVIDENCE.md); seed 8675309 throughout. 1.20.1 is the oldest
supported target (the classic modpack version) and fronts the pre-1.21.2
family.*

## Port shape

**No new overlay.** The mc121x overlay compiles unchanged against 1.20.1:
`getMinBuildHeight`/`getMaxBuildHeight`, `getSharedSpawnPos`,
`ResourceKey.location()`, `Biome.coldEnoughToSnow(pos)`, the classic
3/4-arg `Screenshot.grab`, `Window.getWindow()` and public `options.hideGui`
all predate the 1.21.2 renames and are identical between 1.20.1 and 1.21.1.
The subproject is one properties file (Java 17 toolchain, auto-provisioned
via foojay) plus the standard per-version build.gradle.

**MC worldgen deltas that matter for verification:** 1.20.1 predates trial
chambers and the 1.21.2 terrain/height API churn, so accuracy is measured
against 1.20.1's OWN vanilla truth (below), not any shared dataset. The truth
tooling's cover-block list already carries the pre-1.20.3 `minecraft:grass`
id.

**DH deltas: none.** DH 3.2.0-b-1.20.1 reports API 7.0.1, same sqlite schema
and DataFormatVersion 2 / CompressionMode 4 blobs; the release jar
JiJ-bundles Fabric API 0.92.6+1.20.1 (verified in META-INF/jars), so release
users need only DH + our jar. Dev runs add `modRuntimeOnly fabric-api`
(0.92.11+1.20.1).

## Verification battery

### 1. Build

`gradlew build` green for ALL 11 targets from one checkout (26.2 and 1.21.1
regression-checked, up-to-date); artifact
`versions/1.20.1/build/libs/instant-horizons-0.1.0+1.20.1.jar`.

### 2. Dedicated server + DH 3.2.0-b-1.20.1, r64 pregen

Registration (ih-log-lines-r64.txt):

    [IH] initializing (DH API 7.0.1, DH mod 3.2.0-b)
    [IH] registered world generator override for level [minecraft:overworld]
      (seed [8675309], seaLevel [63], y [-64..319], spawn [0,0], ...)

`/dh pregen start minecraft:overworld 0 0 64`: **15.0 s wall**, close stats
`calls [1000] sampledGridColumns [282136] densityEvals [10153773]
biomeSamples [282136] distinctBiomes [32] treesPlaced [45738]
busySeconds [247.9] callsByStride {4=967, 8=33}`. **0 ERROR/FATAL/Exception
lines** (error-scan.txt). Sqlite (palette-check.txt): 1,449 FullData rows
(1,025 detail-0, mips 1-9), CompressionMode 4 / DataFormatVersion 2, palettes
ours (stone/water/sand/grass_block/oak leaves...), 0 marker rows.

### 3. Accuracy vs 1.20.1's OWN truth (r48)

Truth: vanilla 1.20.1 dedicated server (piston-data 84194a2...), seed 8675309,
all 9,409 chunks in r48 FULL via the RCON forceload driver (**376.6 s**),
extracted 9,409/9,409 chunks, 0 unresolved columns.

Comparison (verify_terrain.py, step 2, spawn +-96 excluded; accuracy-1201-r48.txt):

| Scope | Columns | Median abs | p90 | p99 | Mean signed | within +-2 | Max |
|---|---|---|---|---|---|---|---|
| ALL | **556,855** | **1** | **2** | 9 | **+0.01** | 94.5% | 182 |
| Land only | 330,863 | 1 | 2 | 6 | -0.21 | 95.5% | 182 |

Bar: >=100k columns (5.5x over), median <=2 (met at 1), no bias regression
(26.2 was +0.02, 1.21.1 +0.04, here +0.01). 1.20.1's different terrain-noise
tuning shows up only in the truth itself; the sampler reproduces it to the
same tolerances as the newer versions.

### 4. In-game capture (the pre-1.21.2 family's representative)

`gradlew :1.20.1:runClient -Dinstanthorizons.autoScreenshot=50
-Dinstanthorizons.autoScreenshotVantage=0,280,0,-45,18
-Dinstanthorizons.quickPlayWorld=ihworld` - quick-play into a copy of the
seed-8675309 r64 world with all DistantHorizons.sqlite files deleted, DH RD
512 (tutorial toast disabled via options.txt for a clean frame).
`vantage-y280-t50s/-t65s/-t80s.png`: seed-derived far field (ocean, sand
shoals, forests, distant hills) filling the horizon.

### 5. Terralith stand-down on 1.20.1

Terralith 2.5.4 (fabric, standalone on 1.20.x - no Lithostitched) on a fresh
world via `gradlew :1.20.1:runServer -Pih_terralith=true`. The runtime density
fingerprint (VanillaRegistries reference router) tripped exactly as designed
(ih-log-lines-terralith.txt):

    [IH] standing down on level [minecraft:overworld]: the level's density
    functions differ from vanilla [minecraft:overworld] (finalDensity at
    [-7907,-60,-7907] is [0.0388563558104265], vanilla would be
    [0.03884590828684335]) - a worldgen datapack or mod is active. ...

Vanilla control: check 2's registration on the same MC version.

## Files

- `accuracy-1201-r48.txt` - full per-ring accuracy JSON
- `palette-check.txt` - sqlite provenance dump
- `ih-log-lines-r64.txt` - all [IH] log lines from the r64 run
- `error-scan.txt` - ERROR/FATAL/Exception scan (0 hits)
- `vantage-y280-t50s/-t65s/-t80s.png` - in-game captures
- `ih-log-lines-terralith.txt` - stand-down run [IH] lines
