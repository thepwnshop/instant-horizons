# Multi-version port evidence: MC 1.21.1

*2026-08-23. All compute on AI-MOTHERSHIP (Threadripper; workspace
C:/Users/andre/instant-horizons). Gradle 9.6 host JVM = JDK 25 at
C:/Users/andre/tools/jdk; per-target toolchains (Java 25 for 26.2, Java 21 for
1.21.1) auto-provisioned via foojay. Loom 1.16-SNAPSHOT for both targets.
Seed 8675309 throughout.*

## Build scaffold (why plain Gradle multi-project, not Stonecutter)

One subproject per `versionProperties/<mc>.properties` (naming mirrors DH's own
versionProperties convention); every subproject compiles the shared sources in
`/src` plus one per-family compat overlay from `/versions/overlays/<family>/`
(`mc26x` for 26.x, `mc121x` for 1.21.x). The mod is ~10 small classes and every
MC-version difference turned out to be a leaf API call, so two static-method
shim classes per family (`McCompat`, `McClientCompat`) cover the whole drift
with zero third-party build plugins, no comment preprocessor dialect in the
sources, and no Stonecutter/Loom/Gradle version-compatibility risk (Loom
1.16-SNAPSHOT + Gradle 9.6 is already an unusual pairing). Adding an MC version
costs one properties file, plus one overlay folder only when a new API family
appears; that marginal cost is the same as Stonecutter's, minus the plugin.

Loom 1.16 detail that cost one build iteration: the plugin id split. Plain
`net.fabricmc.fabric-loom` is now the NO-REMAP variant (26.x unobfuscated MC);
obfuscated targets must apply `net.fabricmc.fabric-loom-remap` and then
`mappings loom.officialMojangMappings()` works as documented.

## MC/DH API deltas found for 1.21.1

**DH API deltas: none.** DH ships 3.2.0-b for 1.21.1 (the 2.3.x-era concern is
moot); the jar reports DH API 7.0.1, `IDhApiWorldGenerator`/`API_DATA_SOURCES`
signatures are identical, sqlite schema identical, `Data` blob is the same
DataFormatVersion 2 + CompressionMode 4 (zstd) the verify tooling already
decodes. The DH 1.21.1 release jar carries intermediary MC refs ->
`modImplementation` so Loom remaps it into the mojmap dev namespace; it also
JiJ-bundles Fabric API 0.116.11 (verified in META-INF/jars), so release users
still need only DH + our jar. Dev runs need `modRuntimeOnly fabric-api` because
fabric-loader ignores nested JiJ jars in a dev env, and fabric-loader itself
must be `modImplementation` on the remap pipeline (plain `implementation`
launches without ASM).

**MC deltas, all captured in the mc121x overlay (mojmap 1.21.1 vs 26.2):**

| Shared-code call | 26.2 (mc26x) | 1.21.1 (mc121x) |
|---|---|---|
| min build Y | `getMinY()` | `getMinBuildHeight()` |
| max build Y (inclusive) | `getMaxY()` (319) | `getMaxBuildHeight() - 1` (EXCLUSIVE 320) |
| world spawn | `getRespawnData().pos()` | `getSharedSpawnPos()` |
| registry key id | `ResourceKey.identifier()` | `ResourceKey.location()` |
| snow/ice test | `Biome.coldEnoughToSnow(pos, seaLevel)` | `Biome.coldEnoughToSnow(pos)` |
| gamerule ids (dev capture) | `advance_time` etc. | `doDaylightCycle` etc. |
| teleport (dev capture) | 8-arg with `Set<Relative>` | 6-arg |
| screenshot grab (dev capture) | extra downscale int arg | classic 3/4-arg |
| window handle (dev capture) | `Window.handle()` | `Window.getWindow()` |
| hide HUD (dev capture) | reflective `Hud.isHidden` | public `options.hideGui` |

`getSeaLevel()`, `randomState()`, `router().finalDensity()`, `QuartPos`,
`BiomeSource.getNoiseBiome(x,y,z,sampler)`, `VanillaRegistries.createLookup()`,
`RandomState.create(...)` and `NoiseGeneratorSettings.OVERWORLD/...` are
identical on both versions - the whole sampling core is version-independent.

## Verification battery (the acceptance bar)

### 1. Both targets build from one checkout; 26.2 regression smoke

`gradlew build` -> BUILD SUCCESSFUL, artifacts
`versions/26.2/build/libs/instant-horizons-0.1.0+26.2.jar` and
`versions/1.21.1/build/libs/instant-horizons-0.1.0+1.21.1.jar`.

26.2 r32 pregen smoke (fresh world, `/dh pregen start minecraft:overworld 0 0 32`):
**4.0 s wall**, close stats `calls [257] densityEvals [2713627] treesPlaced
[12249] callsByStride {4=257}`, 0 ERROR/Exception lines, sqlite palettes ours
(stone/water/sand/grass/oak_leaves...), CompressionMode 4 / DataFormatVersion 2,
mips 1-9 built. The 26.2 behavior is byte-plausibly unchanged: the compat
refactor only moved existing calls behind `McCompat`, and the smoke run's
per-call stats match the historical envelope.

### 2. Dedicated server 1.21.1 + DH 3.2.0-b-1.21.1, r64 pregen

Registration line (run-mv-1211.log):

    [IH] initializing (DH API 7.0.1, DH mod 3.2.0-b)
    [IH] registered world generator override for level [minecraft:overworld]
      (seed [8675309], seaLevel [63], y [-64..319], spawn [0,0], config enabled
      [true] maxGenerationDistanceChunks [512] vegetation [true])

`/dh pregen start minecraft:overworld 0 0 64`: **12.0 s wall** (~1,400 cps),
close stats `calls [1024] sampledGridColumns [289072] densityEvals [10398434]
biomeSamples [289072] distinctBiomes [32] treesPlaced [48137]
busySeconds [216.0] callsByStride {4=991, 8=33}`. **0 ERROR/FATAL/Exception
lines** in the whole server log. Sqlite (world/data/DistantHorizons.sqlite,
see palette-check.txt): 1,449 FullData rows (1,025 detail-0, mips 1-9),
CompressionMode 4 / DataFormatVersion 2, palettes ours (stone/water/sand/
grass_block/oak+birch+acacia leaves and logs/gravel...); the only dirt rows are
DH's import of the real spawn chunks (expected coexistence).

### 3. Accuracy vs 1.21.1's OWN truth (r48, >=100k columns)

Truth: **vanilla 1.21.1 dedicated server, no mods** (piston-data server.jar
59353fb...), seed 8675309, all 9,409 chunks in r48 generated to FULL via the
new RCON forceload driver (tools/vanilla_truth_pregen.py, **399.8 s**), then
per-column heightmaps extracted from the region files with
tools/extract_truth_mca.py (9,409/9,409 FULL chunks, 0 unresolved columns;
terrain = topmost block that is not air/water/vegetation-cover, matching the
verify_terrain.py classification of our own datapoints).

Comparison (tools/verify_terrain.py, sample step 2, spawn +-96 blocks excluded
= 8,649 columns; full JSON in accuracy-1211-r48.txt):

| Scope | Columns | Median abs | p90 | p99 | Mean signed | within +-2 | Max |
|---|---|---|---|---|---|---|---|
| ALL | **556,855** | **1** | **2** | 8 | **+0.04** | 94.4% | 153 |
| Land only | 330,867 | 1 | 2 | 6 | -0.16 | 95.4% | 153 |

Bar: >=100k columns (5.5x over), median <=2 (met at 1), no systematic bias
regression (26.2 Stage-2 bias was +0.02; +0.04 here). p99/max are slightly
above the phase0-era numbers because this truth includes carvers and structures
(FULL chunks), which the 26.2 SURFACE-status truth did not - a truth-side
difference, not a generator regression.

### 4. In-game capture

`gradlew :1.21.1:runClient -Dinstanthorizons.autoScreenshot=50
-Dinstanthorizons.autoScreenshotVantage=0,280,0,-45,18
-Dinstanthorizons.quickPlayWorld=ihworld` - quick-play into a copy of the
seed-8675309 world with all DistantHorizons.sqlite files deleted, DH RD 512.
`vantage-y280-t50s/-t65s/-t80s.png`: seed-derived far field (ocean, sand
shoals, forests with canopy speckle, distant snow line) filling the horizon,
already complete at the t=+50 s capture. The 1.21.1-appropriate quick-play args
worked unchanged (`--quickPlaySingleplayer` exists since 1.20).

### 5. Terralith stand-down on 1.21.1

Terralith 2.6.2 (fabric) + Lithostitched 1.7.13 on a fresh world via the new
dev rig (`gradlew :1.21.1:runServer -Pih_terralith=true`; modRuntimeOnly so
Loom remaps Lithostitched's mixins into the dev namespace). The runtime
density fingerprint (built from `VanillaRegistries` - verified working under
1.21.1) tripped exactly as designed:

    [IH] standing down on level [minecraft:overworld]: the level's density
    functions differ from vanilla [minecraft:overworld] (finalDensity at
    [-7907,-60,-7907] is [0.0388563558104265], vanilla would be
    [0.03884590828684335]) - a worldgen datapack or mod is active. ...

Vanilla control: check 2's registration on the same MC version.

## Files

- `accuracy-1211-r48.txt` - full per-ring accuracy JSON
- `palette-check.txt` - sqlite provenance dump
- `ih-log-lines-r64.txt` / `ih-log-lines-terralith.txt` - all [IH] log lines
- `truth-pregen-tail.txt` - truth generation completion
- `vantage-y280-t50s/-t65s/-t80s.png` - in-game captures

## Notes for the next ports (1.20.1, rest of 1.21.x)

- DH 3.2.0-b ships for every target on the list (1.20.1, 1.20.2, 1.20.4,
  1.20.6, 1.21.3, 1.21.4, 1.21.5, 1.21.6, 1.21.8, 1.21.9, 1.21.10, 1.21.11) -
  same API 7.0.1 expected everywhere, so per-version work is properties file +
  overlay reuse + the verification battery.
- 1.21.3-1.21.11 will likely need a third overlay family (1.21.2 renamed the
  height accessors back to `getMinY`/`getMaxY` and touched sea-level access);
  1.20.1 needs a `mc120x` family (Java 17 toolchain, pre-1.20.3
  `minecraft:grass` block id in the truth tooling's cover list is already
  handled since the list matches by exact name).
- The truth pipeline is fully reusable: vanilla server jar per version +
  forceload driver + mca extractor; ~7 min of compute per version at r48.
- Watch out: NBT TAG_Byte is signed (section Y = -4); the first extraction
  pass read it unsigned and produced a 4,026-block systematic "error" until
  fixed in tools/mca.py.
