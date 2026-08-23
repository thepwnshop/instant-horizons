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

RESULTS_PLACEHOLDER

## 2. Visual A/B (ab_eval, 26.2, seed 8675309)

New vantages `village900` (village chunk -17,22 at block -264,360, ~900
blocks) and `monument700` (monument chunk 34,11 at block 552,184, ~700
blocks), truth side = DH's own FEATURES-mode generator (real structures).
Sheets in `sheets/`.

VISUAL_PLACEHOLDER

## 3. Throughput (r512 pregen, 26.2, idle mothership)

Same box, same fresh-world procedure as the Stage 2 regression
(`/dh pregen 0 0 512`, 16 DH worldgen threads).

THROUGHPUT_PLACEHOLDER

## 4. All-version build + family drift smoke

- `gradlew build`: all 11 targets green with the structures code.
- r32 pregen smoke on 1.20.1 and 1.21.11 (oldest and newest families):

SMOKE_PLACEHOLDER

## Files

- `truth-structures-262-r96.csv` / `truth-structures-1211-r96.csv` - truth starts
- `ours-structures-262.csv` / `ours-structures-1211.csv` - our placement decisions
- `precision-recall-262.txt` / `precision-recall-1211.txt` - verifier output
- `sheets/` - A/B iteration sheets
