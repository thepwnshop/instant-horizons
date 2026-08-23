# Instant Horizons

A Minecraft (Fabric) companion mod for [Distant Horizons](https://modrinth.com/mod/distanthorizons)
that fills the distant-terrain horizon in **seconds instead of hours**, by deriving far-field
terrain directly from the world seed — sampling the vanilla density-function pipeline at
LOD-appropriate resolution — instead of running the full chunk-generation pipeline and throwing
99% of the output away.

It registers as a Distant Horizons world generator (`IDhApiWorldGenerator`). DH remains the
storage, rendering, and refinement engine; Instant Horizons is the cheap far-field data producer
plugged into it. When real chunks are generated or visited, DH's own machinery replaces our
approximate data.

**Status: Stage 3 (coexistence & correctness; pre-release, local only).** See `VISION.md` and `PLAN.md`.

- MC 26.2 · Fabric loader 0.19.3 · Distant Horizons 3.2.0-b-26.2
- Vanilla overworld only (v0.1 target: singleplayer). Other dimensions and
  non-vanilla worldgen (datapacks like Terralith, modded chunk generators,
  superflat) are detected at world load and the mod automatically stands down —
  Distant Horizons' own generator handles those worlds, exactly as if Instant
  Horizons were not installed. One info line in the log names the reason.
- License: LGPL-3.0 (`LICENSE`; the GPL text it supplements is in `COPYING.GPL`)

## Config

`config/instant-horizons.json` — plain JSON, created with defaults on first
run, re-read at every world load (edit it, rejoin the world, done — no game
restart needed). **File-only for v0.1: there is intentionally no config
screen.**

```json
{
  "enabled": true,
  "maxGenerationDistanceChunks": 512,
  "vegetation": true
}
```

| Field | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Master kill-switch. `false` = Instant Horizons never registers its generator; Distant Horizons behaves exactly as if the mod were not installed. |
| `maxGenerationDistanceChunks` | `512` | How far out (chunks, Chebyshev distance from the nearest player — or world spawn when nobody is online) seed-derived terrain is claimed. Sections beyond the cap are submitted as empty air, so the horizon simply ends there. Note: DH marks those sections complete, so raising the cap later only affects areas DH has not already stored — delete the world's `DistantHorizons.sqlite` to fully regenerate. |
| `vegetation` | `true` | Statistical distant-forest canopies. `false` = bare terrain (slightly cheaper to generate and a noticeably smaller LOD database; forests lose their texture at distance). |

## Build

```
./gradlew build
```

## Dev runs

```
./gradlew runServer                                   # dedicated server, RCON on 25898 (password dhspike)
./gradlew runServer -Dinstanthorizons.disable=true    # control: DH's own generator
python tools/rcon.py "dh pregen start minecraft:overworld 0 0 512"
```
