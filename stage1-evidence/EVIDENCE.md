# Stage 1 — Gate G1 evidence

*2026-08-22. Machine: HIVEMIND (Drew's main PC, RTX 4090). MC 26.2, Fabric loader 0.19.3,
Distant Horizons 3.2.0-b-26.2 (API 7.0.1), seed 8675309, spawn [0,0]. All server runs:
headless dedicated dev server driven over RCON (`tools/pregen_bench.py`); DH config all
defaults (world gen enabled, 16 `DH-World Gen Thread`s, generator mode FEATURES).*

## 1. Build + workspace (task 1.1)

- `gradlew build` passes (Loom 1.16-SNAPSHOT, Java 25 toolchain via foojay, no mappings).
- Local git repo, one meaningful commit per task, no remote (per plan: private until v0.1).

## 2. Headless pregen wall clock, radius 512 (task 1.4a)

`/dh pregen start minecraft:overworld 0 0 512` (1025x1025 chunks = 16,400 x 16,400 blocks,
65,537 detail-0 sections), fresh world each run, wall clock from RCON start command to
DH's "Pregen is complete":

| Run | Wall clock |
|---|---|
| Ours, first full run (pre lighting fix) | **624.4 s** |
| Ours, final build | **680.2 s** (server-log timestamps: 17:54:55 → 18:06:11 = 676 s; the desktop was in active use, so run-to-run variance is contention) |

**Target (<60 s): MISSED — and the miss is DH-side, not sampling-side.** Evidence:

- Generator `close()` stats, identical across both r512 runs: `calls [65537]
  sampledGridColumns [1294345] densityEvals [46898867]`, busySeconds(sum over threads)
  690.1 (first) / 677.9 (final).
- ~690 thread-seconds spread over 16 DH worldgen threads = **~43 s of wall clock if our
  work were the only cost**. Everything else in the 624-680 s wall is DH's own pipeline:
  task queueing, pooled-data-source lifecycle, zstd compression, sqlite persistence
  (220 MB written), and LOD parent (mip) propagation, sustaining ~2,300-2,600
  "chunks"/s regardless of how cheap the generator is. Our generator occupied ~7% of
  available worldgen-thread capacity.
- Density-eval throughput inside our calls: 46.9M evals / 690 busy-thread-s ≈ 68k
  evals/s/thread — consistent with the phase0 envelope (75-95k single-threaded; DH
  threads contend with DH's own compression/IO work on the same cores).
- Stride distribution matched the 1.3 table exactly: `{4=1024, 8=3072, 16=12288, 32=49153}`.

**Client-side experience (what the vision actually promises):** joining a fresh-LOD world
with DH render distance 512, the visible horizon was fully filled with our terrain within
**40 seconds** of world join (first screenshot below) — DH's client-driven requests fill
the near/visible field first.

## 3. Accuracy vs phase0 ground truth (task 1.4a)

Ground truth: phase0 harness rerun at radius 96 chunks (2576x2576 blocks, SURFACE status,
same seed/center as `results-fullscale`) with a new `-Dphase0.dumpRawTruth=true` flag,
because `results-fullscale/` only stores normalized PNGs + aggregate stats, not raw
per-column heights. Same harness, same seed → identical truth values, now persisted
(`tools/work/truth-r96/`). Cross-check: that run's own stride-8 estimate scored median
0.89 / p90 2.63 (all), matching BASELINE.md.

Comparison: decoded our sqlite detail-0 rows (DataFormatVersion 2 varint format) and
compared stored surface heights (topmost non-air/non-water datapoint) against truth
OCEAN_FLOOR, sampling every 4th interior column, spawn's real chunks excluded —
**593,680 columns** (>=1000 required):

| Ring | Columns | Median abs | p90 | p99 | Mean signed | ±2 |
|---|---|---|---|---|---|---|
| stride-4 (<=1024 blocks) | 259,840 | **1** | **2** | 6 | -0.62 | 93.0% |
| stride-8 (1024..2048) | 333,840 | **1** | **3** | 9 | -0.69 | 89.6% |
| TOTAL | 593,680 | 1 | 2 | 8 | -0.66 | 91.1% |

Matches the expected stride-8-quality envelope (phase0: median ~1, p90 ~2.6); the small
negative bias is the known constant surface-rule offset (phase0 measured -0.62). Full
report: `accuracy-vs-phase0-truth.txt`.

Terrain provenance: all 73,925 FullData rows' palettes are ours
(stone/sand/water/grass_block/AIR, biome plains only); the 3 rows containing dirt are
DH's import of the real spawn chunks (expected coexistence). DH auto-built detail 1-9
mips from our detail-0 sections.

## 4. Ours vs DH's own generator, radius 64 (task 1.4a)

Identical fresh world, seed, radius (129x129 chunks); DH's BatchGenerator ran in its
default FEATURES mode:

| Generator | Wall clock | Sustained rate |
|---|---|---|
| Instant Horizons (final build) | **16.0 s** | ~1,030 cps |
| Instant Horizons (first run) | 17.0 s | ~1,010 cps |
| DH BatchGenerator (control) | **36.7 s** | ~440 cps |

**Ratio: ~2.3x at radius 64.** Honest caveats: (a) at radius 64 nearly every section is
in the stride-4 ring — our most expensive setting; at radius 512 three quarters of
sections run stride 32 (~30x fewer density evals each), while DH's per-chunk cost does
not fall with distance, so the ratio grows with radius — but a full-radius-512 control
run (est. multi-hour) was not run, so no measured large-radius ratio is claimed.
(b) Both runs pay the same DH-side ingestion overhead, which dominates ours (see §2) —
the ratio understates the sampling-vs-chunk-gen gap (phase0 measured ~11x per-thread on
pure generation).

## 5. In-game screenshots (task 1.4b)

Client automation worked end-to-end (no manual fallback needed):
`gradlew runClient -Dinstanthorizons.autoScreenshot=40 -Dinstanthorizons.autoScreenshotVantage=0,280,0,-45,18
-Dinstanthorizons.quickPlayWorld=ihworld` — quick-plays into a copy of the seed-8675309
world with **no DH data**, waits for world join, puts the player in spectator at the
vantage, captures at t=+40/+60/+80 s, quits. DH RD 512, vanilla RD 6.

- `vantage-y280-t40s.png` / `-t60s.png` / `-t80s.png` — seed-generated far field
  (ocean, islands, sand shores, grass landmass, distant hills) filling the horizon,
  already complete at the **40 s** capture.
- `spawn-ground-view.png` — ground-level spawn view (vanilla near field, first run).

Found + fixed during 1.4b: surfaces rendered black until the cap/water datapoints
carried skyLight 15 (see §6).

## 6. Deviations from the Stage 0.4 integration notes

1. **DH does NOT adequately re-light API-submitted terrain.** The notes said "sky light
   is re-lit by DH after submission"; in-game the LODs rendered black until the surface
   cap / water datapoints themselves carried skyLight 15 (air alone was not enough).
   DH's own `TestGenericWorldGenerator` lights its solid column the same way. Fixed in
   the generator; keep for Stage 2.5.
2. **Sqlite `Data` blob is DataFormatVersion 2**, not the V1 layout described in the
   notes: five varint/delta streams (column sizes; id<<2|lit|discontinuity; heights;
   zigzag bottomY corrections; packed light bytes), and the main blob stores only the
   interior 62x62 columns (borders live in the adjacency blobs). Also, the row `MinY`
   column is 0 for our rows — datapoint Y values are relative to the level min (-64)
   regardless. `tools/verify_terrain.py` implements the working decoder.
3. `results-fullscale/` was not directly reusable as ground truth (no raw per-column
   heights stored) — regenerated with an additive `phase0.dumpRawTruth` flag in the
   phase0 harness (its `ExperimentRunner`/`build.gradle` were extended, nothing changed
   in existing behavior).
4. Confirmed as documented: resultConsumer no-op (populate the pooled source),
   registration timing via `DhApiLevelLoadEvent`, per-level binding with nether/end
   left to DH's BatchGenerator, wrapper height convention (maxHeight 384 treated as
   absolute top → relative air top 448), 16-thread concurrency, `/dh pregen` + RCON
   harness, `MC 26.2` spawn-chunk coexistence.
5. New for singleplayer: on an integrated server the level-load event also fires for
   the client-side level wrapper — registration filters to `ServerLevel` wrappers
   (and `dimension() == OVERWORLD`).

## 7. No-crash observation

Zero exceptions/crashes across all runs (smoke r32 with DH api validation ON, three
timed pregens, three client sessions); clean `close()` summaries on every shutdown.
