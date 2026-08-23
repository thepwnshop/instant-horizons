# Stage 6 structure ground-truth tooling

Three standalone tools under `tools/` (prefix `struct_`), plus the truth JSONs
in this directory. Everything runs with stock Python 3.12+; the compare tool
additionally needs zstd (stdlib `compression.zstd` on 3.14+, pip `zstandard`
otherwise, resolved by `tools/zstd_compat.py`).

## tools/struct_extract.py: truth extraction

Reads a vanilla world's region files and emits every structure START with
type, start chunk, and block-space bounding box.

```
python tools/struct_extract.py <regionDir> <outJson> [--radius N [--center CX CZ]]
```

- Source of truth: chunk NBT `structures` -> `starts` -> {structure id: start}.
  Legacy `Structures`/`Starts` spellings and pre-1.18 `Level` nesting are
  handled too. `references` in neighboring chunks are ignored, so each start
  is counted exactly once.
- bbox: the start's top-level `BB` when present, else the union of the
  `Children` piece BBs. `INVALID` starts are skipped and counted in `meta`.
- Output JSON: `{"meta": {...}, "counts": {type: n}, "structures":
  [{"type", "chunkX", "chunkZ", "bbox": [minX,minY,minZ,maxX,maxY,maxZ]}]}`.

Region dir locations (the 26.x surprise): classic servers keep the overworld
at `world/region`; MC 26.x moved it to
`world/dimensions/minecraft/overworld/region` (with `DIM-1`/`DIM1` replaced by
`the_nether`/`the_end` siblings). Point the tool at whichever exists.

## tools/struct_truth_world.py: vanilla truth world builder

Rebuilds a deleted truth world anywhere without touching the stage5
`ih-truth-*` rigs: boots a vanilla server headless, forceload-pregens a chunk
radius (via `vanilla_truth_pregen.py`), stops the server, leaves the region
files on disk. Auto-detects the classic vs 26.x region dir layout.

```
python tools/struct_truth_world.py <rigDir> <serverJarUrl> [--seed 8675309]
    [--radius 48] [--server-port 25896] [--rcon-port 25897] [--java <java.exe>]
```

Default JDK is `C:\Users\andre\tools\jdk` (Temurin 25): MC 26.x requires
Java 25, 1.21.x runs on it fine. Idempotent: skips work when the rig's
`pregen.log` already reports completion. r48 takes roughly 15-30 min.

## tools/struct_compare.py: detection + precision/recall

Given a truth JSON and a `DistantHorizons.sqlite` produced by the mod,
detects our rendered structure templates as distinctive block-palette
clusters in the detail-0 FullData rows and scores them per category.

```
python tools/struct_compare.py <truth.json> <DistantHorizons.sqlite>
    [--config cfg.json] [--out report.json] [--exclude-spawn REFX REFZ RADIUS]
```

- Decodes DataFormatVersion 2 rows (five varint streams, interior 62x62
  columns; CompressionMode 4 = zstd) with FULL column data, not just surfaces.
- Per category (see `DEFAULT_CATEGORIES` in the script): the blockstates that
  count as a hit, min/max cluster size in columns, cluster merge distance
  (chebyshev union-find), truth-bbox match padding, and the truth types the
  category stands for. Override everything with `--config` (a JSON list in
  the same shape) once the feature's real emission palette lands.
- Precision = TP clusters / detected clusters; recall = truth starts matched
  by at least one cluster / truth starts whose bbox center lies inside the
  area the sqlite covers. Misses and false positives are listed with coords.

Detector defaults (aligned with what `StructureLayer.buildTemplate` actually
emits, and tuned on the pre-feature 1.21.3 r64 battery DB for a clean zero-FP
baseline):

| category         | blocks                                        | min cols |
|------------------|-----------------------------------------------|----------|
| monument         | prismarine, prismarine_bricks (+ dark_prismarine, sea_lantern for spawn-imported real chunks) | 100 |
| desert_pyramid   | sandstone, chiseled/cut/smooth_sandstone      | 200      |
| mansion          | dark_oak_planks ONLY                          | 300      |
| pillager_outpost | dark_oak_planks ONLY                          | 12-299   |
| jungle_temple    | mossy_cobblestone                             | 60       |
| village          | oak/spruce/birch/acacia/jungle/mangrove/cherry_planks | 20 |

`village_desert` is not scored by default: StructureLayer renders desert
houses in plain sandstone, indistinguishable by palette from the pyramid
template and natural sandstone. Score it via `--config` with geometry-aware
thresholds if a desert-village seed ever needs it.

Two traps the defaults already dodge (keep them in mind when reconfiguring):

1. `dark_oak_log` (or any `*_log`) in a palette matches the mod's own
   statistical tree trunks: every dark forest becomes a phantom mansion
   (2868-column FP observed). Use planks/manufactured blocks only.
2. Spawn-imported REAL chunks contain vanilla mineshaft planks at bedrock
   depth (1056-column phantom village observed). Matched datapoints deeper
   than `maxDepthBelowSurface` (default 24) below the column's top solid
   block are ignored, which kills these without touching surface templates.

## Truth results: seed 8675309, r48 (97x97 chunks around 0,0)

| structure type                    | 1.21.1 | 26.2 |
|-----------------------------------|-------:|-----:|
| minecraft:buried_treasure         |      1 |    1 |
| minecraft:mineshaft               |     49 |   49 |
| minecraft:monument                |      2 |    2 |
| minecraft:ocean_ruin_cold         |      7 |    7 |
| minecraft:ocean_ruin_warm         |      2 |    2 |
| minecraft:ruined_portal           |      1 |    1 |
| minecraft:ruined_portal_mountain  |      2 |    2 |
| minecraft:ruined_portal_ocean     |      3 |    3 |
| minecraft:shipwreck               |      6 |    6 |
| minecraft:trail_ruins             |      1 |    1 |
| minecraft:trial_chambers          |      7 |    7 |
| minecraft:village_plains          |      4 |    4 |
| minecraft:village_savanna         |      1 |    1 |
| **total**                         | **86** | **86** |

All 86 (type, chunkX, chunkZ) placements are IDENTICAL across the two
versions (DataVersion 3955 vs 4903); 76/86 bboxes are byte-identical too, the
10 deltas being trial-chambers piece-layout RNG and small village height
changes. A third extraction from the 1.21.3 rig (`ih-truth-1213`) matches the
same counts. Structure placement for these types is seed-stable from 1.21.1
through 26.2, so one truth JSON per seed would honestly serve every target
version; both files are kept anyway as independent ground truth.

## Truth files in this directory

- `truth-structs-1.21.1-s8675309.json`: extracted from the stage5 rig
  `C:\Users\andre\ih-truth-1211\world\region` (r48, seed 8675309).
- `truth-structs-26.2-s8675309.json`: extracted from
  `C:\Users\andre\ih-struct-truth\rig-262\world\dimensions\minecraft\overworld\region`,
  regenerated with `struct_truth_world.py` (the stage5 battery never kept a
  26.2 vanilla world) on ports 25896/25897.
- `SUMMARY.md`: per-type counts for both versions.

Working copies of the tools plus validation artifacts live on AI-MOTHERSHIP in
`C:\Users\andre\ih-struct-truth\` (`out/validate-*` = the 1.21.3 baseline run).
