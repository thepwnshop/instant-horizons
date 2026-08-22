# Stage 2 — Gate G2 evidence (work in progress)

*2026-08-22. Machine: HIVEMIND. MC 26.2, DH 3.2.0-b-26.2 (API 7.0.1).
Harness: `tools/ab_eval.py` (task 2.1) — one command per seed: truth pregen
(DH's own generator, FEATURES, r256, cached), ours pregen (current build),
client capture sessions (script-driven vantages, database-only rendering),
labeled A/B sheets in `sheets/`.*

Iteration log and final numbers are filled in as tasks 2.2-2.5 land.

## Iteration log (seed 8675309, sheets in `sheets/`)

| Iter | Build | Findings -> action |
|---|---|---|
| iter01 | 2.2 biome sampling (stage1 surfaces) | Land biome boundaries + tints match truth. Ocean mis-tinted purple in patches: biome was sampled at ocean-floor height, hitting cave/wrong biomes -> clamp biome sample Y to sea level. Land all bare grass (expected, pre-2.3/2.4). |
| iter02 | 2.3 per-biome surfaces + bias +0.66 | Beaches/badlands/snow match; accuracy signed error -0.66 -> +0.02 (median 1, p90 2 unchanged, within-2 91.1% -> 94.0%). Two defects: STEEP_SLOPE 1.6 painted ordinary hills with gray cap-stone terraces (LOD cliff faces already read stone from body datapoints) -> 3.0; bright fully-lit floors blended through DH's transparent water -> deep ocean purple -> depth-based floor sky light (15 - depth). Ocean gravel threshold 12 -> 24 (temperate floors stay sandy). |
| iter03 | 2.4 statistical vegetation + above fixes | Tree speckle/texture reads like truth at 500/1000/2000 in all vantages (dark-forest patches, birch tones, cherry pink all legible in the topdown). Ocean color fixed. One defect: uniform ice caps painted whole frozen-ocean biomes solid pale blue where truth stays mostly liquid -> per-position vanilla freeze test (Biome#coldEnoughToSnow, includes the frozen temperature-modifier noise). |
| iter04 | 2.5 partial ice + light polish | (pending) |
