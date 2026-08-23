# Stage 3 — Gate G3 evidence

*2026-08-22/23. All builds, servers, pregens and client sessions ran on
AI-MOTHERSHIP over SSH (workspace C:/Users/andre/instant-horizons; Threadripper
3960X 24C, 256 GB, RTX 3070 rendering the client in the SSH session — captures
at 1028x749, the session's virtual display cap). HIVEMIND did file edits, git
and evidence review only. MC 26.2, DH 3.2.0-b-26.2 (API 7.0.1).*

(Filled in per task below; placeholders replaced as runs complete.)

## 3.1 Refinement behavior

**Setup:** seed 8675309, world built from the Stage 2 template + our r512 LOD
database (`stage2-evidence/db/s8675309-ours.sqlite`, final Stage 2 build). One
singleplayer session flew slowly east from spawn — 95 spectator waypoints,
x=200 → 3200 at z=0 (32-block steps, 10 s apart, ~3 blocks/s effective), y=150,
**vanilla render distance 12**, DH distant generation ON (normal play) — 17 min
in-world (client log `logs/capture-refine-s8675309-20260822-215058.log`:
95/95 vantages, no crash; only the usual offline-dev auth noise).

**Database proof (`refinement-verify.txt`, `tools/verify_refinement.py`):**
marker blocks that real chunks always contain and we never emit (bedrock,
deepslate, tuff, granite, diorite, andesite), across all 65,537 detail-0 rows:

| Region | Rows | Rows w/ real-chunk markers |
|---|---|---|
| Traversal corridor (x 200..3200, z ±192) | 336 | **336 (100%)** |
| Untraversed far field (>512 blocks away) | 64,065 | **0** |
| In-between band (spawn region, RD edge) | 1,136 | 104 (expected partial loads) |

DH replaced our data with real-chunk data everywhere the player went, and
touched nothing in the far field.

**Gen step DH records:** our API-submitted columns are stored as
`SURFACE` (5) — 100% of far-field columns; replaced (real-chunk-imported)
columns are re-recorded as **`LIGHT` (9)** — 96.4% of corridor columns (the
remaining 3.6% are corridor-row columns outside the actually-loaded chunks).
So "was this column refined?" is directly visible in `ColumnGenerationStep`
(4096 bytes/row, one per column).

**Visual morph (`captures/refinement/`):** `morph2-before/after.png` (vantage
x=2400 y=220, looking east along the corridor) is the clearest pair: after
refinement a **village appears** right-of-center, flower/pumpkin speckle dots
the meadows, cave entrances open in the hillsides, and real tree canopies
replace the statistical ones near the path — while the dark forest (top-left),
distant peaks and ocean (top) are pixel-identical (untraversed). No holes, no
flicker, no stuck stale terrain; the morph is additive detail, unobtrusive at
LOD scale. `morph-before/after.png` (ocean vantage x=1400: iceberg field +
coastline) shows the subtler water-area morph — a small island gains real
features; shoals/icebergs keep shape. Traversal frames `captures/traverse/`
(t000/t040/t094 samples; full 95-frame set on AI-MOTHERSHIP).

Note: the "before" captures themselves load real chunks in a ~96-block bubble
around the camera (RD 6), so their extreme foreground is already real — the
viewed mid/far field is pure LOD data. KNOWN-ISSUES #6/#7 record the corridor
seam + spawn-region observations.

## 3.2 Performance & threading (2-hour mixed session)

**Setup (`tools/stage3_session.py`, data in `session/`):** dedicated dev
server (view-distance 12) + connected dev client (vanilla RD 12, DH RD 512) on
AI-MOTHERSHIP, fresh seed-8675309 world, default config. Player (spectator)
teleport-burst-moved every 5 min (8 x 48-block steps, ~380-block square
circuit, 25 legs). DH's natural server-side distant generation drove our
generator the whole session — no synthetic pregen needed (fallback logic
armed but never triggered; `progress.txt` line "natural IH worldgen active").

**Scale of the mixed load:** 82,942 `generateLod` calls, 47.4M density evals,
5.6M biome samples, 3.06M trees, 1,007 busy-thread-seconds (~8.4 avg-parallel
minutes of our work spread across the 2 h), stride mix
{4=1022, 8=3072, 16=12889, 32=48951} + 17,008 beyond-cap air sections (the
fringe at the DH-RD-512 = cap-512 boundary, expected). Session end was clean
(`generator closing` on server stop).

**(a) Tick times — `session/mspt.csv`, 120 one-minute `tick query` samples:**

| | min | median | mean | p95 | max | budget |
|---|---|---|---|---|---|---|
| server MSPT (ms) | 0.6 | **1.1** | 0.99 | 1.4 | **1.9** | 50 |

Mean first hour 1.03 ms vs second hour 0.95 ms — no degradation. Zero
"Can't keep up!" warnings in the server log.

**Main-thread verification:** every `[IH] generateLod` log line in the 2-h
server log runs on a `DH-World Gen Thread[0..15]`; **0 lines** on `Server
thread` (or any other thread). Our only Server-thread work is the level-load
registration + config read. Zero exceptions attributable to us (log grep
excludes the usual offline-dev authlib noise).

**(b) Memory — `session/memory.csv`, RSS + jcmd heap every 5 min, 25 samples:**

| Process | t=0.5 min | t=10 min (warmed) | t=120 min | verdict |
|---|---|---|---|---|
| server JVM RSS | 1,700 MB | 1,942 MB | 2,018 MB | +76 MB over the final 110 min, plateaued (last 40 min: 2,010→2,018); heap committed pinned at 1,444 MB — **flat, no leak** |
| client JVM RSS | 2,712 MB | ~2,900 MB | 3,139 MB | GC sawtooth 2,712–3,261, no monotonic trend — flat |

**(c) Fixes made:** none required by the run itself. (Pre-run, one latent bug
was fixed in the driver, not the mod: a float-vs-None comparison in
`stage3_session.py`'s movement scheduler.)

## 3.3 Safety rails

**(a) Overworld-only** (`logs/stage3-smoke-vanilla.log`): fresh vanilla server
boot registers exactly one generator — the overworld — and logs
`skipping non-overworld level [minecraft:the_nether]` / `[minecraft:the_end]`;
zero nether/end registrations (their `close()` summaries don't exist because
no generator was ever created for them).

**(b) Non-vanilla detection** (`VanillaWorldgenCheck`): three checks at level
load — generator class must be vanilla `NoiseBasedChunkGenerator`;
noise-settings registry key must be a vanilla overworld preset
(`overworld`/`large_biomes`/`amplified`); and a **density fingerprint**: a
reference `RandomState` is built from the game's code-side
`VanillaRegistries` (datapack-independent) with the level's seed, and
`finalDensity` is compared at 175 fixed probe points against the level's
actual router. Key equality alone proves nothing (datapacks override the json
behind `minecraft:overworld`), but any modified density function, noise
parameter or noise setting changes `finalDensity` somewhere and fails the
fingerprint. Fail-closed: if the check itself errors, we stand down.

**(c) Real Terralith world** (`logs/stage3-terralith.log`): Terralith
**v2.6.4 for MC 26.2** (`Terralith_26.2_v2.6.4.zip`, datapack zip from
Modrinth, 3,001,471 bytes, sha512 `f5283548...c63c2ea3`, license
**LicenseRef-Stardust-Labs-License** as stated on Modrinth), installed by
placing the zip in `world/datapacks` before first boot and listing
`file/Terralith_26.2_v2.6.4.zip` in `initial-enabled-packs`. The log proves
the pack took effect: `Found new data pack file/Terralith_26.2_v2.6.4.zip,
loading it automatically` and **161 biomes** registered at boot (vanilla
control: 66). On boot, seed 8675309:

```
[IH] standing down on level [minecraft:overworld]: the level's density functions differ
from vanilla [minecraft:overworld] (finalDensity at [-7907,-60,-7907] is
[0.0388563558104265], vanilla would be [0.03884590828684335]) - a worldgen datapack or
mod is active. Distant Horizons' own generator will handle this world; ...
```

and the log contains **zero** `[IH] registered world generator override`
lines. DH's own generator then ran a clean r32 pregen (20.0 s, ~230 cps -
BatchGen FEATURES speed, vs our ~1,000+ cps; the vanilla control below
finishes the same r32 in under 5 s): the resulting sqlite
(`terralith-biomes.txt`, `terralith-sqlite.txt`, via `tools/verify_biomes.py`
/ `verify_sqlite.py`) has 257 detail-0 rows, **247/257 (96.1%) carrying
`terralith:*` biomes** (cave/deep_caves, brushland, highlands,
forested_highlands...), 386/393 rows with dirt, plus leaf_litter/glow_lichen/
pointed_dripstone - unambiguously DH-generated real-chunk data, zero rows
from us.

**Vanilla control** (same build, same seed,
`logs/stage3-vanilla-control-rerun.log`): the fingerprint passes and we DO
register:
`[IH] registered world generator override for level [minecraft:overworld]
(seed [8675309], seaLevel [63], y [-64..319], spawn [0,0], config enabled
[true] maxGenerationDistanceChunks [512] vegetation [true])`, and our
generator produces the data - r32 pregen completes in <5 s, close summary
`calls [257] ... treesPlaced [12249] ... callsByStride {4=257}`, and all
257/257 detail-0 rows carry only `minecraft:*` biomes
(`vanilla-control-biomes.txt`). (The original control,
`logs/stage3-smoke-vanilla.log`, shows the same registration line.)

**Evidence correction (2026-08-23):** the file originally checked in as
`logs/stage3-terralith.log` was the raw `gradlew runServer` console capture -
it opens with Gradle build output, which made a later audit read it as a
misfiled build log - and none of the run's primary artifacts (world, datapack
zip, sqlite) had been kept, so the claim was unverifiable from the filed
evidence alone. The full E2E test was therefore rerun from scratch on
AI-MOTHERSHIP on 2026-08-23 (fresh Terralith download from Modrinth, fresh
world, same build/seed): every original claim reproduced exactly — same
stand-down line with bit-identical finalDensity values, same 247/257
terralith-biome row count, r32 in 20.0 s. The original log is preserved as
`logs/stage3-terralith.log.MISFILED-gradle-build`; the current
`logs/stage3-terralith.log` is the rerun's server log, and this time the
sqlite analyses are filed alongside (`terralith-biomes.txt`,
`terralith-sqlite.txt`, `vanilla-control-biomes.txt`) and the rerun worlds are
kept on AI-MOTHERSHIP under
`C:/Users/andre/instant-horizons/tools/work/world-terralith-rerun` and
`world-vanilla-control-rerun` (datapack zip:
`tools/work/Terralith_26.2_v2.6.4.zip`).

**(d) Kill-switch:** see 3.4 `enabled`.

## 3.4 Minimal config

`config/instant-horizons.json` — plain JSON via Minecraft's bundled Gson (no
new dependencies), created with defaults on first run
(`logs/stage3-smoke-vanilla.log`: `[IH] wrote default config ...`), re-read at
every level load. README documents all three fields; **file-only for v0.1 (no
GUI), noted in README**. Each option exercised once on AI-MOTHERSHIP:

- **`enabled: false`** (`logs/stage3-config-disabled.log`): boot logs
  `[IH] disabled in config/instant-horizons.json (enabled: false); NOT
  registering ...` — no registration, no generator close summary; DH alone.
- **`maxGenerationDistanceChunks: 64`** (`logs/stage3-config-cap64.log`):
  r128 pregen → generator summary `sectionsBeyondDistanceCap [3073]`,
  `callsByStride {4=1024}`. Sqlite extent check: exactly **1,024 terrain rows,
  all within 1,024 blocks (=64 chunks) Chebyshev of the reference point**, and
  3,073 air-only rows starting right at the cap edge. (The reference is the
  actual world spawn (0,64) — the section grid shifts one row in Z vs a naive
  (0,0) assumption, confirming the distance really is measured from
  spawn/player.)
- **`vegetation: false`** (`logs/stage3-config-vegoff.log`): r64 pregen →
  `treesPlaced [0]`; sqlite contains **zero leaves/log entries from us** (the
  only vegetation in the DB is 1 detail-0 row + mips at spawn — DH's import of
  the real spawn chunks, which also carries dirt/leaf_litter; KNOWN-ISSUES
  #7). Capture `captures/vegoff/vegoff-ob1000.png`: the same ob1000 vantage
  that shows canopy texture in the Stage 2 sheets renders bare smooth
  grassland — trees gone, terrain/biomes intact.
