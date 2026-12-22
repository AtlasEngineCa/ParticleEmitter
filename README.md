<div align="center">
  <img src=".github/icon.png" alt="" width="180" height="180">
  <h1>ParticleEmitter</h1>
  <img src=".github/demo.gif" alt="Demo" width="720" height="404">
</div>

Plays [Snowstorm](https://snowstorm.app/) (Bedrock) particle effects on a
[Minestom](https://github.com/Minestom/Minestom) server, for unmodified clients.

Requires Java 25 and Minestom `2026.12.08a-26.4` (Minecraft 26.4).

```kotlin
repositories {
    maven("https://reposilite.atlasengine.ca/public")
}

dependencies {
    implementation("net.worldseed.particleemitter:ParticleEmitter:<version>")
}
```

To try it, run `./gradlew runDemo`, join `localhost` (offline mode) and use `/fx`: `/fx flame` plays
one of the [bundled examples](src/test/resources/particles). `-Pfx=/dir/with/effects` adds your own.

## Playing effects

```java
ParticleEffects fx = new ParticleEffects();            // ticks on MinecraftServer's scheduler
fx.loadDirectory(Path.of("particles"));                // id = file name without .particle.json

// At a point, with Molang variables, yaw and a colour override
EffectHandle ring = fx.play("telegraph_ring", instance, center, PlayOptions.create()
        .variable("radius", 4).variable("progress", 0).color(0xFF4422));
ring.setVariable("progress", 0.5);                     // live updates, thread-safe
ring.stop();                                           // nothing more is sent

// Attached to a moving point or an entity
EffectHandle trail = fx.play("projectile_trail",
        EffectAnchor.following(instance, () -> projectile.position()),   // return null to end
        PlayOptions.create().variable("radius", 0.4));
fx.playOn("charge", mob, new Vec(-0.35, 1.45, 0.45), PlayOptions.create().variable("duration", 1.2));
trail.stopEmitting();                                  // let live particles finish
```

Packets go only to players within the effect's view distance (default 64 blocks). An effect that
throws 5 ticks in a row is stopped and logged; the others keep running.

`PlayOptions` also sets the backend, scale, yaw, viewers, view distance and limits.

Yaw follows Minecraft (0 faces +Z, 90 faces -X). In local space +Z is forward. The library rotates
an effect by its yaw only when `emitter_local_space.rotation` is true; otherwise the file can use
`variable.yaw` itself.

## Backends

Effects are simulated on the server at 20 Hz and drawn by one of these, chosen in the file
(`description.minestom.particle`) or per play (`PlayOptions.backend`):

| backend | colour | sprite | size and spin | motion |
|---|---|---|---|---|
| `trail` (default) | exact RGB | no | fixed dot | exact, in straight segments of `segment_ticks`; still particles are redrawn every `refresh_ticks` |
| `dust`, `dust_color_transition` | RGB, darkened randomly by the client | no | uniform size | resampled every `segment_ticks`; client-random lifetime |
| `text_display` (or `custom`) | exact RGBA | from a `ParticleFontAtlas`, else a solid quad | width, height, spin, all facing modes | smooth; removed at once on `stop()` |
| `auto` | | | | `text_display` if the atlas has the effect's sprite, else `trail` |
| any other particle key | `entity_effect` only | vanilla | vanilla | sent once with its velocity |

```json
"description": {
  "identifier": "mygame:telegraph_ring",
  "minestom": {"particle": "trail", "alt_particle": "dust", "alt_when": "v.part == 1",
               "segment_ticks": 3, "refresh_ticks": 20, "max_packets_per_tick": 64, "view_distance": 64}
}
```

Snowstorm ignores the `minestom` object, so files still open in the editor. `alt_particle` and
`alt_when` (Molang, evaluated for each particle) mix two backends in one effect. Every emitter has a packet budget
(`max_packets_per_tick`, default 96; particles over it are dropped, with one warning per effect)
and a cap on live particles (`max_alive`, default 512).

### Custom sprites and flipbooks

```java
ParticleFontAtlas atlas = ParticleFontAtlas.builder()
        .namespace("mygame")
        .fontName("particles")
        .addEffect(sparkEffect, Files.readAllBytes(Path.of("textures/spark_strip.png")))
        .build();
atlas.writeResourcePack(Path.of("build/resourcepack")); // font JSON and cropped sprite PNGs
atlas.saveManifest(Path.of("build/particle_atlas.json"));

// At runtime:
fx.setFontAtlas(ParticleFontAtlas.loadManifest(Path.of("build/particle_atlas.json")));
fx.play("spark", instance, center, PlayOptions.create().textDisplay());
```

### What a particle costs

A `text_display` particle is one entity, and a packet for each straight step its place or its look
takes. The library simulates up to two seconds ahead and makes each step as long as it can while the
client's picture stays within `max_error` blocks of the simulation (default 0.03, or a twentieth of
the particle's size if that is more; up to four times `max_error` when the nearest viewer is far off).
`segment_ticks` is the shortest step. `"max_error": 0` makes every step `segment_ticks` long.

Steps also stay at `segment_ticks` where the future is not known: in effects with a
`per_update_expression`, an expiration expression, timeline events, block expiration or a local-space
position, and in those that read a `query.*` or an emitter variable while a particle is alive. Use
particle variables, set at creation, where you can.

- `ParticleFontAtlas.builder().centered(true)` places sprites exactly, so that a spinning one stays in
  place. Without it they sit an eighth of their height too high at the default glyph height. The font
  differs, so write the resource pack and the manifest again.
- `PlayOptions.thinBeyond(blocks)` spawns fewer, larger particles when every viewer is further away.
  It is decided when a particle spawns, so a viewer who then comes close sees the thinned effect.
- `./gradlew benchmark` measures packets, server time and how true the client's picture is.

## What is supported

- **Emitter**: every rate (`manual` through `EffectHandle.emit(count)`), lifetime and shape, local
  space, initialization expressions, lifetime, timeline and travel-distance events.
- **Particle**: lifetime and expiration expressions, block expiration, kill plane, initial speed
  and spin, dynamic and parametric motion, collision, billboards, tinting, lighting, events.
- **Curves**: `linear`, `catmull_rom`, `bezier`, `bezier_chain`.
- **Events**: `particle_effect` (sub-emitters, up to 4 deep), `sound_effect`, `expression`, `sequence`, `randomize`.
- **Molang**: operators, `??`, assignments, `return`, `loop`, `break`, `continue`, the whole
  `math.*` library, and `query.*` through `PlayOptions.queryResolver`. Unknown names evaluate to 0
  and are listed in `ParticleEffect.warnings()`.
- **Variables** besides Bedrock's: `particle_count`, `particle_bounces`, `particle_speed`, `yaw`,
  `pitch`, `color_r/g/b/a`, and any set with `PlayOptions.variable` or `EffectHandle.setVariable`.

A new particle's expressions run in this order: `creation_expression`, `max_lifetime`, `alt_when`,
shape, initial speed and spin. A value assigned early (`v.part = ...`) can drive the rest.

## Limitations

- Vanilla particles cannot be recalled once sent; use `text_display` if `stop()` must clear them.
- `particle_with_velocity` sub-emitters start at the particle but do not inherit its velocity.
- Molang `for_each`, arrays and structs are not supported.
- Effects run slow or fast if the server does not tick at 20 TPS.
