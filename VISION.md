# Instant Horizons — Vision

*Created 2026-08-06. Owner: Drew. Director: Claude. Update this document whenever scope or intent changes.*

## What this is

**Instant Horizons** is a Minecraft (Fabric) companion mod for Distant Horizons that fills the distant-terrain horizon in **seconds instead of hours**, by deriving far-field terrain directly from the world seed — sampling the vanilla density-function pipeline at LOD-appropriate resolution — instead of running the full chunk-generation pipeline and throwing 99% of the output away.

It registers as a Distant Horizons world generator (`IDhApiWorldGenerator`). DH remains the storage, rendering, and refinement engine; Instant Horizons is the cheap far-field data producer plugged into it. When real chunks are generated or visited, DH's own machinery replaces our approximate data — accuracy converges over time by design.

## Who it's for

- **Primary:** singleplayer/LAN players running Distant Horizons who want the "new world, huge horizon, shaders on" experience without waiting through hours of background generation. This is the demo audience and the v0.1 target.
- **Later (v0.2+):** server operators who want DH support without days of Chunky pregen, stale LOD-database downloads, or generation throttling — the far field generated on demand for pennies.
- **Not for:** anyone needing block-exact distant terrain (we are approximate by design until refined), or non-density-function worldgen mods (we auto-disable rather than lie).

## Why we believe it works (evidence)

Phase 0 benchmark (2026-08-05, `K:\!APPS\Brainstorm\phase0-stride-experiment`, full numbers in `K:\!APPS\Brainstorm\lod-research\2026-08-04-synthesis-and-superior-approach.md` §7):
- 8-block-stride density sampling reproduced a 4016×4016-block region's terrain shape with **median error 1.03 blocks** (93.8% of 16.1M columns within ±8); heightmaps visually structurally identical.
- **18.5× faster per unit area than FULL chunk generation**, single-threaded, reusing MC's own evaluator. (Caveat: honest baseline vs DH's SURFACE mode still to be measured — Stage 0.)
- Known error sources are enumerated and each has a repair: constant surface-rule offset (model it), carver ravines (p99 outliers — refined away by DH when real data arrives), trees/biome color (unbuilt — the main open risk, addressed in Stage 2).

## Domain model (shared language)

- **Far field** — terrain beyond DH's real-chunk generation, produced by us at coarse detail levels only. We never claim near/leaf detail; DH's normal generator keeps that.
- **Stride sampling** — evaluating `RandomState.router().finalDensity()` (and later climate/surface functions) on a coarse grid with vertical zero-crossing refinement.
- **Provenance** — real chunks (visited/loaded terrain) always overwrite our data via DH's normal update path. *Correction from the Stage 0 API spike:* the DH API marks generator-written columns as fully generated (`SURFACE` step) — the replaceable `DOWN_SAMPLED` marking is not reachable through the API, so DH's own background generator will not re-generate our areas. Acceptable: users run Instant Horizons *instead of* DH's distant generation; refinement comes from actual play.
- **The squint test** — our visual quality bar: at ≥1000 blocks, seed-generated terrain should be hard to distinguish from real terrain at a glance.

## What "shipped" means (v0.1)

Installable from Modrinth; works on MC 26.2 **plus the popular modded versions: 1.21.1, 1.20.1, and the 1.21.x line where DH ships builds** (Drew's requirement, 2026-08-23: launch coverage beats launch date; every supported version verified against its own generated truth, not just compiled); singleplayer; vanilla overworld only (auto-disables on modded/datapack worldgen and other dimensions); fills a 512-chunk DH radius in under a minute on mid hardware; passes the squint test on 3 seeds; public LGPL-3.0 GitHub repo; announced with the side-by-side video (DH alone vs DH + Instant Horizons) in the DH Discord and r/feedthebeast.

Explicitly **not** in v0.1: servers, Nether/End, Terralith/datapack support, structures, GPU acceleration, config UI beyond a toggle + distance cap.

## Standing constraints

- **Goal is shipping + notoriety, not revenue.** Every scope decision optimizes for the release GIF and the announcement, not completeness.
- **Scope discipline is the project's #1 risk control.** Anything not needed for the squint test and the GIF goes to the post-v0.1 backlog. (Context: Drew's stated pattern of building without releasing.)
- **License LGPL-3.0** (matches DH; upstream-friendly). Voxy is All-Rights-Reserved: its *code* must never be copied, only ideas.
- **Public at v0.1 release** — repo stays private/local until then. Internal substitute for public pressure: every stage ends with a visible demo artifact delivered to Drew.
- **Honesty in claims:** any public number must survive hostile scrutiny (benchmark vs DH's cheapest mode, caveats stated).
- Heavy compute runs on AI-MOTHERSHIP (Threadripper, 256 GB; SSH alias `mothership`), not Drew's main PC.
