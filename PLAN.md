# Instant Horizons — Staged Plan to v0.1

*Created 2026-08-06. Companion to VISION.md. Stages are sequential; tasks within a stage can parallelize. Every stage ends with a **gate**: a demo artifact + evidence reviewed against the vision. No stage starts before the previous gate passes. Estimates assume part-time effort with agent delegation.*

---

## Stage 0 — Close the remaining unknowns (~3-5 days)

*Purpose: retire every open question that could invalidate the design before building the real thing. All work extends the existing Phase 0 harness (`K:\!APPS\Brainstorm\phase0-stride-experiment`).*

| # | Task | Deliverable | Done when |
|---|------|-------------|-----------|
| 0.1 | **Honest baseline benchmark** — measure DH's own distant generation in SURFACE mode (its cheapest real mode) on identical hardware/seed/area; compute defensible speedup of stride sampling vs it | Updated summary.json + one paragraph of quotable numbers | Speedup number exists that we'd be comfortable defending to the DH devs |
| 0.2 | **Color-path spike** — extend harness to sample climate noise → biome per stride column + approximate surface top-block (grass/sand/snow/stone by biome+height); render top-down color maps, real vs estimated; measure added eval cost | Side-by-side color PNGs + cost delta | Color maps are recognizably "the same world"; cost stays ≥5× faster than baseline |
| 0.3 | **Seed robustness sweep** — rerun height benchmark on 3 additional seeds/regions chosen to be land-heavy and mountainous (jagged peaks, windswept hills, no-ocean regions) | Error tables per seed | Land-only median error ≤3 blocks and p90 ≤12 on all seeds, or a documented decision that observed error is acceptable at target view distances |
| 0.4 | **DH plugin hook spike** — minimal `IDhApiWorldGenerator` registered via `WorldGeneratorInjector` that returns hardcoded flat terrain; confirm: registration on 26.2 works in singleplayer, which return type fits (`API_DATA_SOURCES` vs `API_CHUNKS`), threading contract, and how to decline detail levels / dimensions so DH's own gen handles them | Throwaway spike mod + 1-page integration notes | Flat fake terrain visibly renders as DH LODs in-game |

**Gate G0:** all four artifacts reviewed. Kill criteria: honest speedup < 3×, or color spike shows biome sampling is impractical at stride, or DH's API can't accept coarse-only generators. Any kill triggers a redesign conversation, not silent scope creep.

---

## Stage 1 — Vertical slice: seed terrain in-game (~1-2 weeks)

*Purpose: the riskiest integration, minimally. Ugly is fine; real is mandatory.*

| # | Task | Deliverable | Done when |
|---|------|-------------|-----------|
| 1.1 | **Workspace** — create `instant-horizons` Fabric mod (MC 26.2, Loom pins from the harness), local git repo, LGPL-3.0 headers, README stub | Building repo | `gradlew build` passes |
| 1.2 | **Generator core v0** — stride density sampling → height + water surface → emit DH data sources (stone below surface, water to sea level, one hardcoded grass top block); provenance marked replaceable | The plugin, installable beside DH | Seed-generated far terrain renders in a new world |
| 1.3 | **Distance-adaptive stride** — *revised per Stage 0.4 findings:* DH requests detail-0 (full-res 64×64) sections everywhere and auto-builds coarser mips itself; coarse-only generators cannot decline (queue throws). So: advertise smallest detail 0, sample internally at a stride chosen from the section's distance to the nearest player (near = fine stride, far = coarse), and upsample to fill the 64×64 grid. The speed win lives in the stride, not the detail level | Stride-by-distance table in code + notes | Near-ish sections look smooth, far sections cheap; no queue exceptions over a full pregen |
| 1.4 | **In-game verification** — fresh world, DH radius 512, capture timings + screenshots; A/B against DH-only on same seed | Timed screen recordings, both conditions | Horizon filled < 60 s vs DH-only baseline documented |

**Gate G1:** screenshots + timing delivered. Landmasses recognizable vs the known seed map; no crashes over a 30-minute session.

**G1 RESULT (2026-08-21): PASS.** Visible horizon at DH RD 512 filled **40 s** after world join (screenshots in stage1-evidence/); accuracy vs truth median 1 block, p90 2-3; 2.3× vs DH's generator at r64 (caveats in EVIDENCE.md). Nuance: full pregen-to-disk was 624 s — our sampling accounts for only ~43 s of that on 16 threads (~7%); the rest is DH-side ingestion (zstd + sqlite + mips at ~2,400 cps). The player-experienced target is met; batch-pregen throughput is DH-bound and out of our control. Key integration discoveries in EVIDENCE.md §6 (DH does NOT re-light API terrain — carry skyLight 15; DataFormatVersion 2 blob layout; client-wrapper level-load filtering).

---

## Stage 2 — Make it look like Minecraft (~2-3 weeks)

*Purpose: the GIF depends on color and vegetation, not height. This is the real open risk (Phase 0 never touched it) — hence the eval harness comes first.*

| # | Task | Deliverable | Done when |
|---|------|-------------|-----------|
| 2.1 | **Visual eval harness** — automated same-seed A/B captures (top-down + oblique at 500/1000/2000 blocks) real vs generated; used by every task below | Repeatable capture script | One command produces comparison sheets |
| 2.2 | **Biome sampling** — climate noise → biome per column at stride; map to DH biome wrappers for tinting | Biome-correct coloring | Forest/desert/snow/ocean boundaries match the real map in A/B sheets |
| 2.3 | **Surface approximation** — per-biome top-block rules (grass/sand/snow lines, stone above altitude, gravel shores); model the constant surface offset found in Phase 0 | Corrected surfaces | Signed error bias ≈ 0; color sheets pass review |
| 2.4 | **Statistical vegetation** — per-biome canopy coverage as deterministic seeded leaf-run injection at LOD scale; tuned per biome family | Distant forests read as forests | The tree speckle in A/B sheets matches at every capture distance |
| 2.5 | **Light + water polish** — plausible sky light on emitted columns (per DH's expectations for API generators); ice/frozen-ocean handling | No black/glowing terrain artifacts | Night + shader spot-checks clean |

**Gate G2 — the squint test:** at ≥1000 blocks, A/B sheets on 3 diverse seeds (mountain, forest, desert/mesa) are hard to tell apart at a glance. Drew judges. Fail → iterate 2.3/2.4 before any Stage 3 work.

**G2 RESULT (2026-08-22): PASS** (judged by director per Drew's run-the-gamut instruction; flagged for Drew's final testing). All three seeds pass at ≥1000 blocks; night clean; BareBones resource-pack sheet proves pack color flow-through. Known 500-block tells → polish backlog: bright sand shoals/riverbanks, slightly saturated mesa banding, missing taiga berry/podzol speckle. Regressions: throughput +12.8% vs Stage 1 (same machine), accuracy median 1 / p90 2 / bias +0.02. Sheets: stage2-evidence/sheets/{s8675309-iter05, s121212121-iter03, s555444333-iter02}.png. Note: all Stage 2+ compute runs on MOTHERSHIP only (RTX 3070 handles client captures over SSH session) — HIVEMIND is off-limits per Drew.

---

## Stage 3 — Coexistence & correctness (~1-2 weeks)

*Purpose: it must be a good citizen before it's public.*

| # | Task | Deliverable | Done when |
|---|------|-------------|-----------|
| 3.1 | **Refinement behavior** — verify DH overwrites our data as real chunks generate/visit; tune claimed detail levels; observe and document the morph | Session recording + notes | No stuck stale terrain; morphs are unobtrusive |
| 3.2 | **Performance & threading** — respect DH's thread pools and pause predicates; no main-thread stalls; bounded memory; profile a 2-hour session | Profile numbers | Frame-time impact ≈ 0 while filling; memory flat |
| 3.3 | **Safety rails** — overworld-only gating; detect non-vanilla noise settings/chunk generators → auto-disable with a polite log line; kill-switch config | Terralith world test: mod silently stands down | Zero wrong-terrain reports possible from modded worlds |
| 3.4 | **Config (minimal)** — enable toggle, max-distance cap, vegetation on/off. Nothing else | Config screen or file | Options work; defaults are correct for the demo |

**Gate G3:** 2-hour fresh-world session with shaders: no crash, no seams beyond documented known-issues, auto-disable proven on a Terralith world.

**G3 RESULT (2026-08-23): PASS** (evidence in stage3-evidence/EVIDENCE.md). Refinement: 17-min RD-12 traversal — 336/336 corridor rows replaced with real-chunk data (gen step LIGHT), 0/64,065 far-field rows touched (ours stay SURFACE); before/after captures show an unobtrusive additive morph (village/features/real canopies appear). 2-hour mixed session (server + client, intermittent movement, 82,942 natural worldgen requests): MSPT median 1.1 / max 1.9 ms, memory flat, all generator calls on DH worldgen threads, zero warnings/exceptions, no fixes needed. Safety rails: Terralith 2.6.4 world → density-fingerprint stand-down line + DH's own generator produced the data (terralith:* biomes in sqlite); vanilla control registers; nether/end never register. Config (JSON, file-only): enabled=false → no registration; cap 64 → sqlite terrain extent exactly 1,024 blocks from spawn; vegetation=false → treesPlaced 0 + bare-terrain capture. KNOWN-ISSUES.md started. **Caveat: the 2-h session ran without shaders** (dev client has no shader mod; the plan's shader spot-checks were Stage 2.5's night captures) — flag a shaders pass for Drew's manual testing or Stage 4 capture work.

---

## Stage 4 — Ship v0.1 (~1 week)

| # | Task | Deliverable | Done when |
|---|------|-------------|-----------|
| 4.1 | **Repo public** — GitHub, LGPL, README with method + honest benchmark (Stage 0.1 numbers, caveats included), CI build | Public repo | Green CI badge |
| 4.2 | **The GIF** — scripted capture: same seed, first 60 seconds, DH-only vs DH+IH side by side; 15 s cut + 60 s cut | The marketing asset | Drew approves it |
| 4.3 | **Modrinth listing** — description, screenshots, DH version pin, install steps | Live (unlisted until announce) | Installable by a stranger |
| 4.4 | **Announcements** — DH Discord post (benchmark + GIF + upstream-friendly framing + credits), r/feedthebeast post. **Drew reviews and personally posts both** | Post drafts | Posted |
| 4.5 | **Tag v0.1** | Release | Done = SHIPPED |

**Gate G4 = shipped.** Definition per VISION.md.

**STAGE 4 PACKAGING RESULT (2026-08-23): complete — awaiting Drew's personal publish (G4 stays
open until posted).** Everything prepared locally, NOTHING published (no git remotes, no uploads,
no posts). Deliverables: public-facing README + CI workflow + curated `docs/img/` (3 final A/B
sheets, Stage-1 vantage, launch GIF, shaders screenshot); side-by-side launch GIF captured on
AI-MOTHERSHIP (fresh seed-8675309 worlds, DH-only vs DH+IH, identical vantage/timing, 26 frames
t=3–82 s, 1244×522, 7.9 MB + 15-frame cut + full-res hero still); shader spot-check PASSED
(Iris 1.11.2 + Sodium 0.9.1 + Complementary Reimagined r5.8.1 → KNOWN-ISSUES #8); Modrinth
listing draft, DH-Discord + r/feedthebeast drafts, and Drew's install/test/publish runbook in
`launch-package/` (gitignored, local-only); release jar `instant-horizons-0.1.0.jar` from the
final mothership build; `v0.1.0` tagged locally on a clean tree. Evidence folders ship in-repo
(decision + rationale in FINAL-TESTING.md appendix).

---

## Stage 5 — Multi-version + post-release backlog

**MULTI-VERSION PROGRESS (2026-08-23, per Drew's launch-coverage requirement in VISION):**
scaffold shipped (per-version Gradle subprojects + compat overlays, rationale in
build.gradle) and the **first port, MC 1.21.1, is fully verified**: both targets build
from one checkout; 26.2 r32 smoke unchanged; 1.21.1 r64 pregen 12 s / 0 errors /
our palettes; accuracy vs 1.21.1's own vanilla-server truth over 556,855 columns =
median 1, p90 2, bias +0.04; filled-horizon capture at t+50 s; Terralith 2.6.2
stand-down fingerprint trips. Evidence: stage5-evidence/multiversion/1.21.1/.

**MULTI-VERSION COMPLETE (2026-08-23, second wave):** all remaining targets DH
ships 3.2.0-b for in the 1.20.1/1.21.x range are ported and verified - 1.20.1,
1.21.3, 1.21.4, 1.21.5, 1.21.6, 1.21.8, 1.21.9, 1.21.10, 1.21.11 (11 targets
total from one checkout; 1.21.2 and 1.21.7 have no DH build at all). Four
overlay families cover the whole line (mc121x also serves 1.20.1; mc1212x for
.3-.5; mc1216x for .6/.8; mc1219x for .9/.10; mc12111x for .11). Every version
passed the full battery against its OWN vanilla-server truth (556,855 columns
each, median 1, p90 2, |bias| <= 0.04, r64 pregen 15-20 s, 0 error lines, our
palettes); family-representative captures on 1.20.1 and 1.21.5; Terralith
stand-down re-proven on 1.20.1 (Terralith 2.5.4, standalone). Per-version
evidence: stage5-evidence/multiversion/<mc>/. Remaining coverage question for
later: 1.20.2/1.20.4/1.20.6 (DH ships them; not yet ported).

**STATISTICAL STRUCTURES COMPLETE (2026-08-23, backlog item 5 delivered):**
distant villages, ocean monuments, desert pyramids, jungle temples, pillager
outposts and woodland mansions render at their seed-exact positions on all 11
supported versions. Positions come from the level's own
ChunkGeneratorStructureState placement calculators (vanilla's real
isStructureChunk path: spacing/salt/frequency/exclusion zones, pure seed
math, no chunk generation); the biome gate is approximated with our sampled
biome and measured; appearance is deterministic position-hashed template
boxes in our column format, height-snapped per element (village = 6-12
biome-wood houses + path speckle, monument = stepped prismarine mass on the
ocean floor, pyramid + corner towers, mossy temple, outpost tower, dark-oak
mansion). Igloos, shipwrecks and buried structures skipped by design. New
`structures` config field (default true). The structure-placement API surface
is byte-identical across all 7 version families (javap-verified); the only
drift, ChunkPos record accessors on 26.x, is avoided via getMinBlockX().
Verification (stage6-evidence/structures/): vs r96 vanilla truth on BOTH
26.2 and 1.21.1 (identical results): villages precision 0.91-0.93 / recall
1.00 with 10/10 style matches, monuments 5/5 and outposts 2/2 perfect, zero
false pyramids/temples/mansions; placement decisions bit-identical across
26.2/1.21.1 and across the 1.20.1/1.21.11 smokes. A/B sheets at the
village/monument vantages (village reads at 900 blocks); r512 throughput
+2.0% with structures on (245.1 -> 250.1 s, same box back-to-back);
all-version build + 1.20.1/1.21.11 smokes green, 0 errors.

Ordered by expected value, revisited against community reaction:
1. **Server-side mode (v0.2)** — run as the DH server generator: kills pregen ceremony for operators; the ops-cost story from the research docs.
2. **Datapack/density-JSON generality** — evaluate arbitrary density-function DAGs (Terralith support) instead of auto-disabling.
3. **Parallel evaluator** — multi-thread the sampling (measured 18.5× is single-threaded; cores are free speedup), then consider GPU.
4. **Nether/End** — ceiling terrain needs 3D treatment; End islands are a different function.
5. ~~**Statistical structures** — village/monument hints at distance.~~ DONE (above).
6. **Upstream conversation with the DH team** — offer the generator as a contribution path if they want it native.

---

## Cross-cutting rules

- **Verification-before-completion on every task**: numbers, screenshots, or recordings — never "should work." Delegated agents must return evidence; the director (Claude) reviews against this plan before acceptance.
- **Every gate produces something Drew can look at.** This is the internal substitute for public accountability until v0.1 (announce-at-release was chosen deliberately).
- **Scope changes get written here first.** If it's not in the stage table, it's Stage 5.
- Heavy runs on AI-MOTHERSHIP; artifacts synced back to this folder.
- Timeline honestly stated: **~6-9 weeks part-time to v0.1**; Stage 2 is the most likely to slip (visual tuning is open-ended — the squint test gate exists to force convergence).

## Risk register (top 5)

| Risk | Mitigation |
|------|------------|
| Stage 2 visual quality never satisfies (trees/color look wrong) | Eval harness first (2.1); squint-test gate with Drew as judge; fallback = ship with "impressionistic" framing at greater min distance |
| DH API can't cleanly host a coarse-only generator | Stage 0.4 spike answers this before any real code; fallback = generate at leaf level coarsely upsampled (uglier but supported) |
| DH releases a version that breaks the API mid-build | Pin DH + MC versions for v0.1; compat matrix is Stage 5 work |
| Honest baseline (0.1) shrinks the headline number | Better now than post-announcement; the GIF carries the launch regardless — speed claim becomes secondary |
| Motivation stall (the known pattern) | Small stages, visible gate artifacts, director tracks state in memory across sessions and re-engages; if a stage stalls > 2 weeks, director proposes cutting scope, not pausing |
