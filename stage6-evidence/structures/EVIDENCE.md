# Stage 6 - Statistical structures evidence

*2026-08-23. All compute on AI-MOTHERSHIP (workspace
C:/Users/andre/instant-horizons); HIVEMIND edits/git only. Seed 8675309
throughout. Feature: distant-visible structures at seed-exact positions,
rendered as statistical LOD templates (see README "How it works" and
KNOWN-ISSUES 9-11).*

## Design summary

- **Positions**: queried from the level's own `ChunkGeneratorStructureState`
  through the real `StructurePlacement.isStructureChunk` path (spacing, salt,
  triangular/linear spread, frequency reduction, exclusion zones all vanilla's
  own math; pure functions of the seed, no chunk generation involved).
  Placement candidates are enumerated per structure-set region overlapping a
  section's window (margin per kind: village/mansion 5 chunks, monument 3,
  pyramid/temple/outpost 2).
- **Biome gate**: real generation checks the biome at the actual structure
  start; we check OUR climate-sampled biome at the placement chunk center at
  our estimated surface height (a placement that fails the gate is not
  rendered; monuments additionally require our sampled floor to be at least
  12 blocks below sea level). This is the feature's only approximation of the
  placement decision, measured below.
- **Templates**: deterministic position-hashed boxes in the section-independent
  world frame, height-snapped per element via `estimateSurface` (village =
  6-12 biome-wood houses + path speckle in a ~52-block radius; monument =
  5-tier stepped prismarine mass on the ocean floor, top capped at
  seaLevel-2; desert pyramid = 5-tier sandstone pyramid + 4 corner towers;
  jungle temple = mossy-cobble box + cobble upper floor; outpost = cobble
  base + dark-oak shaft + overhanging platform; mansion = cobble platform +
  dark-oak mass with hash-picked orientation). Skipped by design: igloos,
  shipwrecks, and everything buried (invisible at LOD distances).
- **Scope gates followed**: `structures` config field (default true, separate
  from `vegetation`); structure columns replace vegetation locally; thread
  safety by construction-time confinement + pure-math queries (verified
  against the mapped sources of all supported version families).

## API drift across the 7 version families (javap over the loom-mapped jars)

`ServerChunkCache.getGeneratorState()`, `ChunkGeneratorStructureState`
(`possibleStructureSets`, `getPlacementsForStructure`,
`hasStructureChunkInRange`), `StructurePlacement.isStructureChunk`,
`RandomSpreadStructurePlacement` (`spacing/separation/spreadType/
getPotentialStructureChunk`), `StructureSet.structures()`,
`StructureSelectionEntry.structure()/weight()`, `Structure.biomes()` and
`HolderSet.contains` are **byte-identical across 26.2, 1.20.1 and every
1.21.x target** - zero compat-overlay additions needed. The single drift
found: 26.2's `ChunkPos` became a record (`x()`/`z()` accessors) while
1.20.1-1.21.11 expose public fields `x`/`z`; avoided entirely by using
`getMinBlockX() >> 4` (present everywhere).

One placement-API landmine documented for posterity:
`getPotentialStructureChunk(seed, x, z)` takes CHUNK coordinates and derives
the region itself (`floorDiv` internally). Passing region indices silently
works for regions -1..0 and returns wrong candidates everywhere else - the
first verification run caught it as recall 0.4 with a telltale
"only the four regions around the origin" pattern.

## 1. Position accuracy vs vanilla truth (r96, seed 8675309)

Truth: per-version vanilla dedicated servers (no mods), all chunks in r96
generated to FULL via the forceload driver, structure STARTS extracted from
the owning chunks' NBT (`structures.starts`, INVALID entries dropped) with
`tools/extract_structures_mca.py`. Ours: fresh dev-server pregen r112 with
`-Dinstanthorizons.structureCsv`, scored with `tools/verify_structures.py`
at exact-chunk granularity over |chunk| <= 96.

Two independent measurements per version:

- **Decision level** (`verify_structures.py`): the generator's placement CSV
  (`-Dinstanthorizons.structureCsv`) against truth starts at exact-chunk
  granularity, |chunk| <= 86 (both sides fully covered).
- **Rendered level** (`struct_compare.py`, the Stage 6 tooling battery):
  palette clusters actually present in the produced sqlite vs truth bboxes,
  with `compare-config.json` (adds the pyramid top-of-column-sandstone rule
  so the mod's own desert sandstone body band cannot cluster as a phantom
  pyramid; otherwise the validated defaults).

### MC 1.21.1 (r88 pregen vs r96 truth)

| type | truth | decision P / R | rendered P / R | notes |
|---|---:|---|---|---|
| village (all styles) | 10 | **0.91 / 1.00** (styles 10/10) | **0.93 / 1.00** | 1 biome-gate FP: savanna village at chunk[0,68] where vanilla's start check declined |
| monument | 5 | 1.00 / 1.00 | 1.00 / 1.00 | |
| pillager_outpost | 2 | 1.00 / 1.00 | 1.00 / 1.00 | frequency reduction + village exclusion zone both exercised |
| desert_pyramid | 0 in radius | no FPs | no FPs | 1 truth pyramid sits at r89, outside the scored area |
| jungle_temple | 0 in radius | no FPs | no FPs | seed has no jungle temples within r96 |
| mansion | 0 in radius | no FPs | no FPs | seed has no mansions within r96 |

The verification run itself caught and fixed two real defects on the way to
these numbers: (1) `getPotentialStructureChunk` takes chunk coords, not
region indices (first pass: recall 0.4 with only the four origin regions
correct); (2) a river-floodplain savanna village rendered zero houses
because every sampled house spot was 1-2 blocks under sea level (now stilt
houses, like vanilla river villages).

### MC 26.2 (r88 pregen vs r96 truth)

Identical to 1.21.1 in every cell:

| type | truth | decision P / R | rendered P / R |
|---|---:|---|---|
| village (all styles) | 10 | **0.91 / 1.00** (styles 10/10) | **0.93 / 1.00** |
| monument | 5 | 1.00 / 1.00 | 1.00 / 1.00 |
| pillager_outpost | 2 | 1.00 / 1.00 | 1.00 / 1.00 |
| desert_pyramid / jungle_temple / mansion | 0 in radius | no FPs | no FPs |

Same single divergence (the chunk[0,68] biome-gate savanna village),
confirming the Stage 6 tooling finding that these placements are seed-stable
across the whole supported version range: the structure-set salts, spacings
and placement math did not change between 1.21.1 and 26.2, so the two
versions' scores agreeing cell-for-cell is the expected (and now measured)
outcome. Bar check: villages >= 90% precision AND recall on both versions -
**met** (0.91-0.93 / 1.00).

## 2. Visual A/B (ab_eval, 26.2, seed 8675309)

New vantages `village900` (village chunk -17,22 at block -264,360, ~900
blocks) and `monument700` (monument chunk 34,11 at block 552,184, ~700
blocks), truth side = DH's own FEATURES-mode generator (real structures).
Sheets in `sheets/`.

Iteration trail (sheets in `sheets/`, close-ups in `closeups-iter06/`):

- **iter06** (`s8675309-iter06.png`): first structures build, 68-block house
  scatter. The village at 900 blocks reads unmistakably as "there's a village
  there" but sprawls wider than truth's compact village; house-cluster
  analysis vs truth bboxes confirmed fringe houses landing outside the real
  piece footprint.
- **iter07** (`s8675309-iter07.png`): 52-block scatter. The village is a
  tight cluster of biome-wood boxes matching truth's footprint scale; the
  squint verdict at 900 blocks is "village", exactly like the truth column.
- **Monument at 700 blocks**: parity with truth in the honest sense - BOTH
  sides show open water (a real monument 23 blocks under the surface is
  invisible at oblique LOD distances too). Straight overhead
  (`closeups-iter06/monabove.png`) ours shows a faint position-exact teal
  prismarine mass under the surface where truth shows nothing at all. The
  marketing line stays honest: the position is real; approach and DH swaps
  in the real monument.
- Close-up `vilclose.png` (260 blocks): individual houses read as plank
  boxes on a path-speckled green; template, not layout - as documented.

## 3. Throughput (r512 pregen, 26.2, idle mothership)

Same box, same fresh-world procedure as the Stage 2 regression
(`/dh pregen 0 0 512`, 16 DH worldgen threads).

Back-to-back runs on the final build, same fresh-world procedure, only the
`structures` config field differing:

| Run | Wall clock | Busy thread-seconds | Density evals | Structures rendered |
|---|---:|---:|---:|---|
| structures: false | **245.1 s** | 998.7 | 46,814,184 | 0 |
| structures: true | **250.1 s** | 1031.0 | 48,735,098 | 433 (239 villages, 95 monuments, 33 pyramids, 38 temples, 26 outposts, 2 mansions) |

**Delta: +5.0 s wall = +2.0%** (busy +3.2%, density evals +4.1% - the extra
evals are the per-candidate surface probes for placement centers and house
snapping). Within the "no measurable regression" bar (<5%); the Stage 2-era
reference on this box was 265.1 s, so both runs also land under the
historical baseline. Terrain output is otherwise identical
(sampledGridColumns/biomeSamples/treesPlaced match exactly across the pair).

## 4. All-version build + family drift smoke

- `gradlew build`: all 11 targets green with the structures code.
- r32 pregen smoke on 1.20.1 and 1.21.11 (oldest and newest families):

  1.20.1 (oldest family, Java 17) and 1.21.11 (newest family): structure
  layer resolves all 6 tracked sets, r32 pregen 5 s wall, 0
  ERROR/FATAL/Exception lines, both render 2 villages + 1 monument in the
  probed area with byte-identical placement CSVs
  (`Compare-Object`: IDENTICAL) - and those decisions also match the
  1.21.1/26.2 r88 CSVs over the shared area. Placement is seed-stable across
  every supported family, end to end, in our own output.

## Files

- `truth-structs-<mc>-s8675309.json` - r48 truth starts (Stage 6 tooling battery)
- `truth-structs-<mc>-s8675309-r96.json` - r96 truth starts (this verification)
- `ours-structures-<mc>-r88.csv` - our placement decisions (bit-identical
  across 1.21.1 and 26.2, `diff`-verified: same placements, same biome-gate
  outcomes, same styles)
- `precision-recall-<mc>.json` - struct_compare reports (config:
  `compare-config.json`)
- `sheets/` - A/B iteration sheets; `closeups-iter06/` - close-range captures
- `TOOLING.md` - the ground-truth/comparer tooling reference
