# Instant Horizons

**Your Distant Horizons horizon, in seconds instead of hours.**

Instant Horizons is a Minecraft (Fabric) companion mod for
[Distant Horizons](https://modrinth.com/mod/distanthorizons). On a new world, DH normally spends
hours of background chunk generation filling in the distant terrain. Instant Horizons fills the
same horizon in seconds by deriving far-field terrain directly from the world seed - sampling the
vanilla density-function pipeline at LOD-appropriate resolution - instead of running the full
chunk-generation pipeline and throwing 99% of the output away. Joining a fresh world with a
512-chunk DH render distance, the visible horizon is completely filled about 40 seconds after
world join.

![Same seed, same 75 seconds after world join - Distant Horizons alone vs. + Instant Horizons](docs/img/side-by-side-75s.gif)

![Seed-generated horizon 40 seconds after joining a fresh world](docs/img/horizon-40s.png)

## Links

Source: https://github.com/thepwnshop/instant-horizons · Issues: https://github.com/thepwnshop/instant-horizons/issues

## Install

**Modrinth (recommended):** install *Instant Horizons* alongside *Distant Horizons* with your
launcher of choice (Modrinth App, Prism, etc.).

**Manual:**

1. Install the [Fabric loader](https://fabricmc.net/use/) for your Minecraft version (see the
   compatibility table below).
2. Drop these two jars into your `mods/` folder - both matching your MC version:
   - `DistantHorizons-3.2.0-b-<mc>.jar` ([Modrinth](https://modrinth.com/mod/distanthorizons))
   - `instant-horizons-0.1.0+<mc>.jar`
3. Start the game, create or open a (vanilla-worldgen) singleplayer world, and give it a minute.

Instant Horizons itself has no other dependencies (the DH jar bundles the pieces of Fabric API it
needs). It is save-compatible and remove-safe: uninstalling just means DH generates distant
terrain by itself again, and anything already stored keeps working.

## How it works

Minecraft's terrain *shape* is defined by a deterministic function of the seed: the density
function graph (`finalDensity`) that vanilla chunk generation itself evaluates. Chunk generation
evaluates it (plus carvers, features, structures, lighting…) for every block and then, at LOD
distances, Distant Horizons compresses that detail away. Instant Horizons skips the middle step:
it builds the vanilla noise router from your seed and samples `finalDensity` directly on a coarse
grid - 1 column in 64 instead of all of them at an 8-block stride - with a vertical
zero-crossing refinement to pin down the surface, plus the vanilla climate noise for the biome,
per-biome surface rules (sand/snow/stone lines, badlands banding, sea ice), and statistically
placed tree canopies so distant forests read as forests. The result is approximate terrain - a
column of stone/water/surface blocks with the right height, biome tint and texture - which is all
an LOD needs at 1,000+ blocks.

Major structures get the same treatment: villages, ocean monuments, desert pyramids, jungle
temples, pillager outposts and woodland mansions appear on the horizon at their **seed-exact
positions**. Vanilla decides where a structure goes with pure placement math (seed +
structure-set salt), long before any chunk generates, so Instant Horizons queries the level's own
structure placement calculators and renders each hit as a statistical template - a cluster of
biome-appropriate boxes sized and colored like the real thing (plank houses and path speckle for
a village, a stepped prismarine mass on the ocean floor for a monument, a sandstone pyramid, a
lone watchtower, a dark-oak mansion). The position is real; the buildings are impressionistic
stand-ins until you actually travel there and DH swaps in the real structure.

The stride adapts to distance. Distant Horizons requests full-resolution sections everywhere, so
Instant Horizons samples each section at a stride chosen from its distance to the nearest player
 -  4 blocks up close, out to 32 blocks in the far field - and upsamples to fill the section.
Nearby terrain looks smooth; far terrain costs almost nothing (a stride-32 section needs ~30×
fewer density evaluations than a stride-4 one). Over a full 512-chunk-radius fill, three quarters
of all sections run at stride 32.

Distant Horizons remains the storage, rendering and refinement engine. Instant Horizons data is
just DH data: when you actually travel somewhere, DH replaces the approximation with real chunk
data through its normal update path, unobtrusively - villages, caves and real trees appear in
place (verified across a 17-minute traversal: 100% of the traveled corridor was replaced, 0 of
64,065 untouched far-field sections were disturbed). And because the approximation is only valid
for vanilla worldgen, the mod fingerprints the world's density functions at load and **stands
down automatically on non-vanilla worlds** (Terralith and other worldgen datapacks, modded chunk
generators, superflat, non-overworld dimensions) - DH's own generator handles those, exactly as
if Instant Horizons were not installed. One log line tells you why.

## Honest benchmarks

Numbers you can check: the benchmark harness, raw outputs and method notes are all in this repo
(see [Evidence](#evidence)). Headline, measured on identical hardware, seed and area
(1552×1552 blocks, single-threaded):

| Method | Rate |
|---|---|
| Vanilla chunk generation to FULL status | 28.5 chunks/s (7,300 blocks²/s) |
| Chunk generation to SURFACE status - the same stage set as DH's cheapest distant-generation mode | 45.3 chunks/s (11,600 blocks²/s) |
| **Instant Horizons stride sampling (8-block grid)** | **~132,000 blocks²/s** |

That is **~11× faster than SURFACE-mode chunk generation and ~17× faster than FULL generation**,
while reproducing the terrain shape with a land-only **median error of 1 block** (p90 ≤ 3;
93.9% of columns within ±2, mean signed error +0.02 - no systematic bias).

In-game, what you actually feel: on a fresh world at DH render distance 512, the **visible
horizon is filled ~40 s after world join** (measured on a desktop with a 16-thread DH worldgen
pool; vs. hours of background generation for the same radius otherwise).

Method caveats, stated up front because they matter:

- The SURFACE baseline slightly *under-states* DH's true generation rate (our measurement pays
  vanilla chunk-save overhead that DH's in-memory batch generator does not), so the honest
  multiplier is "~11×", not more.
- Both sides measured single-threaded; both parallelize. The per-thread comparison is the fair one.
- Stride output is approximate coarse LOD data, not chunks - that is the entire point (DH only
  needs coarse data at distance), but it is not equivalent output.
- Full *pregen-to-disk* of a 512-chunk radius is bounded by DH-side ingestion (compression,
  database writes, mip-building), not by generation: our sampling accounts for ~7% of that wall
  clock. Instant Horizons makes the horizon *appear* fast; it cannot make DH's batch pregen
  command finish 11× sooner.

## What it looks like

Same seed, same vantages - **left: real terrain** (DH's own generator, hours of work),
**right: Instant Horizons** (seed-derived, seconds). Top-down at 1,400 blocks, obliques at
500/1,000/2,000 blocks, plus a night row:

| Seed | A/B sheet |
|---|---|
| 8675309 (ocean, forests, mixed coast) | [docs/img/ab-s8675309.png](docs/img/ab-s8675309.png) |
| 121212121 (jagged peaks, badlands, cherry groves) | [docs/img/ab-s121212121.png](docs/img/ab-s121212121.png) |
| 555444333 (snowy taiga, river networks) | [docs/img/ab-s555444333.png](docs/img/ab-s555444333.png) |

The remaining visual tells (visible when pixel-peeping at ~500 blocks) are listed honestly in
[KNOWN-ISSUES.md](KNOWN-ISSUES.md).

## Configuration

`config/instant-horizons.json` - plain JSON, created with defaults on first run, re-read at every
world load (edit it, rejoin the world, done - no game restart needed). **File-only for v0.1:
there is intentionally no config screen.**

```json
{
  "enabled": true,
  "maxGenerationDistanceChunks": 512,
  "vegetation": true,
  "structures": true
}
```

| Field | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Master kill-switch. `false` = Instant Horizons never registers its generator; Distant Horizons behaves exactly as if the mod were not installed. |
| `maxGenerationDistanceChunks` | `512` | How far out (chunks, Chebyshev distance from the nearest player - or world spawn when nobody is online) seed-derived terrain is claimed. Sections beyond the cap are submitted as empty air, so the horizon simply ends there. Note: DH marks those sections complete, so raising the cap later only affects areas DH has not already stored - delete the world's `DistantHorizons.sqlite` to fully regenerate. |
| `vegetation` | `true` | Statistical distant-forest canopies. `false` = bare terrain (slightly cheaper to generate and a noticeably smaller LOD database; forests lose their texture at distance). |
| `structures` | `true` | Distant structures (villages, ocean monuments, desert pyramids, jungle temples, pillager outposts, woodland mansions) at their seed-exact positions, rendered as statistical templates. `false` = terrain only. Honest caveat: the *position* is exact but the *appearance* is a template (right size, palette and height, not the real building layout) - the real structure appears when you visit and DH refines the area. |

## Compatibility

- **Supported Minecraft versions** (one Instant Horizons jar per MC version, always paired with
  the matching Distant Horizons build - DH API 7.x on both):

  | Minecraft | Instant Horizons file | Distant Horizons | Fabric loader |
  |---|---|---|---|
  | 26.2 | `instant-horizons-0.1.0+26.2.jar` | 3.2.0-b-26.2 | ≥ 0.19.0 |
  | 1.21.11 | `instant-horizons-0.1.0+1.21.11.jar` | 3.2.0-b-1.21.11 | ≥ 0.16.0 |
  | 1.21.10 | `instant-horizons-0.1.0+1.21.10.jar` | 3.2.0-b-1.21.10 | ≥ 0.16.0 |
  | 1.21.9 | `instant-horizons-0.1.0+1.21.9.jar` | 3.2.0-b-1.21.9 | ≥ 0.16.0 |
  | 1.21.8 | `instant-horizons-0.1.0+1.21.8.jar` | 3.2.0-b-1.21.8 | ≥ 0.16.0 |
  | 1.21.6 | `instant-horizons-0.1.0+1.21.6.jar` | 3.2.0-b-1.21.6 | ≥ 0.16.0 |
  | 1.21.5 | `instant-horizons-0.1.0+1.21.5.jar` | 3.2.0-b-1.21.5 | ≥ 0.16.0 |
  | 1.21.4 | `instant-horizons-0.1.0+1.21.4.jar` | 3.2.0-b-1.21.4 | ≥ 0.16.0 |
  | 1.21.3 | `instant-horizons-0.1.0+1.21.3.jar` | 3.2.0-b-1.21.3 | ≥ 0.16.0 |
  | 1.21.1 | `instant-horizons-0.1.0+1.21.1.jar` | 3.2.0-b-1.21.1 | ≥ 0.16.0 |
  | 1.20.1 | `instant-horizons-0.1.0+1.20.1.jar` | 3.2.0-b-1.20.1 | ≥ 0.15.0 |

  A version is only listed here after passing the full per-version battery: build, headless
  pregen, accuracy against that version's own generated terrain, and the family-representative
  in-game capture and Terralith stand-down checks (evidence in `stage5-evidence/multiversion/`).
  1.20.2/1.20.4/1.20.6 have no Instant Horizons builds yet; 1.21.2 and 1.21.7 have no Distant
  Horizons build at all (DH ships 1.21.3 and 1.21.8 for those).
- **Singleplayer** (v0.1 target). The generator is server-side code, but dedicated-server use is
  unsupported until v0.2.
- **Vanilla overworld worldgen only - by design.** On worlds with non-vanilla worldgen (Terralith
  or any worldgen datapack, modded chunk generators, superflat, amplified-datapack hybrids) and in
  the Nether/End, Instant Horizons detects the situation at world load and stands down; Distant
  Horizons' own generator takes over seamlessly. We would rather generate nothing than terrain
  that doesn't match your world. Broader worldgen support is on the roadmap.
- **Resource packs:** LOD colors flow from the blocks/biomes we emit, so packs re-tint our
  terrain consistently (verified with BareBones).
- **Shaders:** spot-checked working with Iris 1.11.2 + Sodium 0.9.1 + Complementary Reimagined
  r5.8.1 ([screenshot](docs/img/shaders-complementary.png)) - with the caveats in
  [KNOWN-ISSUES.md](KNOWN-ISSUES.md) #8 (DH drops to its deprecated OpenGL renderer whenever
  Iris is active, and long shader sessions are untested).
- Stability, measured (2-hour mixed session): server tick impact ≈ 0 (median MSPT 1.1 ms), flat
  memory, all generation on DH's worker threads, zero exceptions.

## Known issues

See [KNOWN-ISSUES.md](KNOWN-ISSUES.md) - the honest list, from minor visual tells at 500 blocks
to the raise-the-cap-later caveat.

## Evidence

This repo carries its receipts in-tree; every public number above is reproducible from them:

- `stage1-evidence/` - first in-game fill: timings, accuracy vs. ground truth, screenshots.
- `stage2-evidence/` - the visual A/B harness: three-seed comparison sheets, accuracy regression.
- `stage3-evidence/` - coexistence: refinement proof, 2-h performance profile, Terralith
  stand-down, config verification.
- `stage5-evidence/multiversion/` - per-MC-version verification: each supported version's
  build, pregen, own-truth accuracy numbers, Terralith stand-down and capture.
- Method + baseline definition (why SURFACE mode is the fair comparison): `stage2-evidence/EVIDENCE.md`
  and the quotable numbers in the benchmark section above.

## Building

```
./gradlew build                # every supported MC version
./gradlew :1.21.1:build        # one version
```

One subproject per MC version (`versionProperties/*.properties`, mirroring Distant Horizons'
own convention); shared sources plus a tiny per-family compat overlay under `versions/overlays/`.
The per-version JDKs (Java 25 for 26.x, Java 21 for 1.21.x, Java 17 for 1.20.x) are fetched
automatically via the Gradle toolchain. Jars land in `versions/<mc>/build/libs/`.

Dev runs:

```
./gradlew :26.2:runServer                                   # dedicated dev server, RCON on 25890 (password dhspike)
./gradlew :26.2:runServer -Dinstanthorizons.disable=true    # control: DH's own generator
python tools/rcon.py "dh pregen start minecraft:overworld 0 0 512"
```

## License & credits

- **LGPL-3.0** (`LICENSE`; the GPL text it supplements is in `COPYING.GPL`) - the same license as
  Distant Horizons, deliberately: if any of this is useful upstream, it can move upstream.
- **Credits:** the [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons)
  team - DH's clean world-generator API (`IDhApiWorldGenerator`) is what makes a mod like this
  possible at all, and DH does all the heavy lifting of storing, rendering and refining the data
  we hand it. [Voxy](https://github.com/MCRcortex/voxy)'s approach to distant terrain was studied
  as *ideas only* (it is All-Rights-Reserved; no code was used).
- **Not affiliated:** Instant Horizons is an independent, unofficial companion mod. It is not made,
  endorsed, or supported by the Distant Horizons team. Please report Instant Horizons issues on
  *this* project's issue tracker, never to the DH team; misdirected bug reports waste their time.
