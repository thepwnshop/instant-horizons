# Stage 2 — Gate G2 evidence

*2026-08-22. Machines: iteration sheets for seed 8675309 and the s121212121
iter01 sheet were produced on HIVEMIND (before the no-compute-on-HIVEMIND
rule); all later builds, pregens, captures and regressions ran on
AI-MOTHERSHIP over SSH (workspace C:/Users/andre/instant-horizons; captures
render at 1028x749 there — the SSH session's virtual display cap — so every
sheet keeps both of its columns from the same machine). MC 26.2,
DH 3.2.0-b-26.2 (API 7.0.1).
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
| iter04 | 2.5 partial ice + light polish | Solid ice ovals replaced by iceberg-like speckle matching truth's distribution; ocean uniform deep blue; night row clean (no glowing/black terrain). Judged the final build for seed 8675309. |

## Final three-seed runs

| Seed | Region | Truth pregen | Ours pregen | Sheet |
|---|---|---|---|---|
| 8675309 | spawn c(0,0), ocean/forest/mixed | 767.9 s | 230.1 s (iter04 build) | s8675309-iter04.png |
| 121212121 | jagged-peaks sweep region c(0,96) | 692.3 s | 210.1 s (iter01 build) | s121212121-iter01.png; iter02 (badlands stripes) PENDING |
| 555444333 | sweep region c(96,0) | 641 s (log 19:56:48->20:07:29) | 161 s (log 20:07:56->20:10:37) | PENDING (session interrupted before captures) |

s121212121 iter01 finding: badlands emitted as flat orange (single-color band
+ red_sand cap) vs truth's banded multi-color terracotta mesas -> added
deterministic per-Y terracotta striping (orange-dominant weighted layers 1-3
blocks thick, aligned across columns, seeded per world); NOT yet verified in
a sheet — the session was interrupted before an iter02 run.

## Throughput regression (task check: r512 within ~15% of stage1)

First measured on HIVEMIND (Drew's active desktop, contended — the same
caveat as stage1's 624/680 s spread), then re-measured cleanly on
AI-MOTHERSHIP (Threadripper 3960X 24C, 256 GB, idle) with BOTH builds so the
delta compares like against like. Fresh-world `/dh pregen 0 0 512`, seed
8675309, 16 DH worldgen threads, identical DH config:

| Machine | Build | Wall clock | Our busy (sum threads) | DB size |
|---|---|---|---|---|
| HIVEMIND (contended) | Stage 1 | 624.4 s / 680.2 s (2 runs) | 690.1 s / 677.9 s | 220 MB |
| HIVEMIND (contended) | Stage 2 final | 765.2 s | 737.3 s | 443 MB |
| **AI-MOTHERSHIP (clean)** | Stage 1 (commit 1f41a9c) | **235.1 s** | 898.1 s | 228 MB |
| **AI-MOTHERSHIP (clean)** | Stage 2 final | **270.1 s** | 1009.2 s | 468 MB |

**Clean regression: +14.9% — WITHIN the ~15% target.** (The HIVEMIND
+22.5% was desktop contention, not the mod.) Density evals are bit-identical
across machines/builds (46,898,867), stride mix identical
{4=1024, 8=3072, 16=12288, 32=49153}; stage2 adds 5.52M biome samples and
3.07M hashed tree placements for +111 busy thread-seconds (+12%). The
remaining wall-clock cost is DH-side ingestion of a database twice as rich
(zstd + sqlite + mips over treed 5-datapoint columns). The
player-experienced fill (VISION: horizon < 60 s) is client-request-driven
and unaffected; a vegetation on/off toggle (planned Stage 3.4 config) can
recover the difference for batch pregen users if it ever matters.

## Accuracy regression (stage1 spot-check rerun, r512 DB, final build)

`tools/verify_terrain.py` vs phase0 truth-r96 (OCEAN_FLOOR, 593,680 columns,
leaves/logs/snow-layers/ice classified as cover so canopy does not distort
terrain shape). Run twice: on HIVEMIND against its r512 DB
(`accuracy-final-r512.txt`) and independently on AI-MOTHERSHIP against a
freshly generated r512 DB from the committed final build
(`accuracy-final-r512-mothership.txt`) — results agree:

| Ring | Median | p90 | p99 | Mean signed | ±2 |
|---|---|---|---|---|---|
| stride-4 (<=1024) | 1 | 2 | 6 | **+0.02..+0.04** | 95.7% |
| stride-8 (1024..2048) | 1 | 2 | 9 | +0.01 | 92.5% |
| TOTAL | **1** | **2** | 7-8 | **+0.01..+0.02** | **93.9%** |

vs stage1: median 1 / p90 2 / signed −0.66 / ±2 91.1%. Nothing worsened;
the systematic bias is gone (task 2.3 requirement met).
