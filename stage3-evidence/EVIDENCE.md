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

TODO

## 3.3 Safety rails

TODO

## 3.4 Minimal config

TODO
