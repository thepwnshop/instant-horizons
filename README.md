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

**Status: Stage 1 vertical slice (pre-release, local only).** See `VISION.md` and `PLAN.md`.

- MC 26.2 · Fabric loader 0.19.3 · Distant Horizons 3.2.0-b-26.2
- Vanilla overworld only (v0.1 target: singleplayer)
- License: LGPL-3.0 (`LICENSE`; the GPL text it supplements is in `COPYING.GPL`)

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
