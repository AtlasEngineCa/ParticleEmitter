<div align="center">
  <img src=".github/icon.png" alt="" width="180" height="180">
  <h1>ParticleEmitter</h1>
  <img src=".github/demo.gif" alt="Demo" width="720" height="404">
</div>

Plays [Snowstorm](https://snowstorm.app/) (Bedrock) particle effects on a
[Minestom](https://github.com/Minestom/Minestom) server, for unmodified clients.

Requires Java 25 and Minestom `2026.12.17a-26.4.1` (Minecraft 26.4.1).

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

## Particles on the graphics card

An effect can have a `gpu` section. The player's graphics card then moves and draws every particle, and a whole
burst is one text entity. 40 flames cost 4 packets for each player. The server simulates nothing, as long as
everyone near has the resource pack.

```json
"description": {
  "identifier": "mygame:soul_burst",
  "minestom": {"gpu": {
    "palettes": {"fire": ["#fffbe0", "#ffc93c", "#f26a12", "#5a1c10"]},
    "layers": [
      {"preset": "soul", "count": 40, "size": 3, "spread": 0.8},
      {"preset": "gloom", "duration": 1.5, "rate": 12, "radius": 10},
      {"type": "ring", "radius": 24}
    ]
  }}
}
```

```java
fx.play("soul_burst", instance, center, PlayOptions.create().palette("fire"));   // the same effect in other colours
```

**Layers.** A `preset` fills in everything, and any key next to it changes one part: `steam`, `smoke`, `gloom`,
`dust`, `spark`, `ember`, `flash`, `chips`, `bones`, `soul`. Lengths are pixels (1/16 block), times are seconds.

| Keys | |
|---|---|
| `count`, or `duration` with `rate` | one burst, or a stream sent in pieces of `interval` seconds |
| `life`, `speed`, `spread`, `size`, `grow`, `spin` | `life` and `grow` (size at the start and the end) are pairs |
| `drag`, `lift`, `gravity`, `bounce`, `wobble` | motion; particles with `gravity` land on a flat floor (see Limits) |
| `radius`, `rim`, `ground`, `roll` | start in a disc, only at its edge, along the ground, or rolling outward |
| `direction` | `[x, y, z]` with +Z forward, or `"outward"`; `aim` names a locator to fly to |
| `start`, `offset` | when and where the layer begins |
| `stretch` | the particles fly further if the effect is played longer than wide (see Length and width) |

Three more types are shapes rather than particles: `ring` (a shock wave), `pit` (a glowing hole in the ground)
and `ribbon` (the trail of a blade, from a `path` of `[x, y, z, x, y, z]` edges).

**Length and width.** `PlayOptions.scale(length, width)` scales what points forward by `length` and everything else by
`width`. `scale(s)` is `scale(s, s)`.

- `length` counts for each `offset` and the `path` of a `ribbon`, along +Z, and for how far the particles of a layer with
  `"stretch": true` fly along its `direction` or towards its `aim`.
- `width` is the size of the particles, which stay square, how far they spread, rise and start from the middle, and the
  size of a `ring` or a `pit`, which stay round.
- `stretch` needs a `direction` or an `aim`. It does not go with `gravity`, `ground` or `roll`. Such a layer does not know
  the floor.
- The count does not change, so a longer stream is a thinner one.

```java
fx.play("hyper_beam", instance, muzzle, PlayOptions.create().yaw(yaw).scale(2, 1));   // twice as long
fx.play("hyper_beam", instance, muzzle, PlayOptions.create().yaw(yaw).scale(1, 3));   // three times as thick
```

[hyper_beam](src/test/resources/particles/hyper_beam.particle.json) is one of the bundled examples. A simulated effect
that has `components` is stretched as a whole along its yaw, and a sphere in it becomes an oval.

**Palettes.** Sprites hold no colours, only numbers into a palette. A palette is a list of `#rrggbb` colours,
bright to dark. There are three ways to recolour an effect:

- `"palette": [...]` on a layer changes that layer. It always wins over the two below.
- `"palette": [...]` next to `layers` changes every layer.
- `"palettes": {"fire": [...]}` names more palettes. Pick one with `PlayOptions.palette("fire")`. A name the effect
  does not have gives the normal colours.

Particles use up to 8 colours, `ring` and `ribbon` up to 5. Give at least 2. If there are fewer than the layer
uses, the last one is repeated. A `pit` needs all 15 of its colours, because each belongs to one part of it. Give
it a `palette` of its own if the effect has other palettes. Every palette is stored in the pack, so build the
pack again after a change.

Your own sprite is 8 pixels wide and high. Its rows are split by `|`, a digit is a colour of the palette and `.`
is clear:

```json
{"sprite": {"frames": ["..01....|.0112...|01223...|.1233...|..33...."]}, "palette": ["#ffffff", "#7fd0ff", "#2060c0", "#102040"], "count": 12}
```

**The resource pack.** Build this once, with the version of the client your players use:

```java
GpuParticleAtlas atlas = GpuParticleAtlas.of(Key.key("mygame", "fx"), effects);
atlas.writeResourcePack(pack);                              // font, textures and the pieces of shader
GpuParticleAtlas.writeShaders(pack, Path.of("client.jar")); // Minecraft's text shader with the particles added
atlas.saveManifest(Path.of("build/gpu_atlas.json"));

// At runtime:
fx.setGpuAtlas(GpuParticleAtlas.loadManifest(Path.of("build/gpu_atlas.json")));
fx.setGpuViewers(player -> hasPack(player));                // the others get the simulated effect
```

If your pack already changes `text.vsh`, use `GpuParticleAtlas.merge` on your own copy instead of `writeShaders`.
[WorldSeed Entity Engine](https://github.com/AtlasEngineCa/WorldSeedEntityEngine) does this for you.

**Players without the pack** get a simulated effect, drawn as described under [Backends](#backends). It comes from one
of two places:

- The `components` of the file, a Snowstorm effect of its own. Nothing compares it with the layers: a change to one has
  to be made to the other too.
- The layers, with `"gpu": {"simulate": true, "layers": [...]}` and no `components`. Speed, spread, drag, lift, gravity,
  life, size, palette and `stretch` are the layer's. There are no sprites, `wobble` or `spin`, `outward` goes straight up,
  and a `ring`, `pit` or `ribbon` is drawn with particles. At most 48 particles are alive at a time, over all layers; if
  there would be more, every layer has fewer, but at least one.

Who gets which is decided for each player with `setGpuViewers`. Without that call the library takes
it that everyone has the pack, and players who do not have it see nothing.

- The server simulates the effect only once such a player is near. If they come later, they see the particles that
  are alive at that moment.
- If the pack does not have the effect as it is in the file now, everyone gets the simulated effect. The log says
  so once.
- `palette` changes a simulated effect only if that comes from the layers. Set `PlayOptions.color` too if `components`
  should match.
- An effect with a `gpu` section, no `simulate` and empty `components` shows these players nothing. With any component
  in it, the effect is simulated, and what is missing has Snowstorm's defaults: 10 particles every second until you
  stop it.

To turn the bursts off for everyone, call `fx.setGpuAtlas(null)`. A play with its own `backend` or `particle` is
always simulated.

**Limits**

- Particles touch no blocks. They only know a flat floor, at the height of the effect itself. An `EffectAnchor` can
  return another height from `floor()`.
- A burst cannot change once it has started. `stop()` removes it. Variables, `color` and a new position do nothing
  to it. Only a `ribbon` follows its anchor.
- Only players who are near when a burst starts see it. A stream is sent in pieces, so they see its next piece.
- The layers play once. If the Snowstorm effect loops, only players without the pack see it loop. Its events (sounds
  and other effects) belong to the simulation and do not come with the layers.
- There is no additive glow. Particles are drawn like text: they cover what is behind them and do not brighten it.
- A piece is on screen for 5 seconds at most. The width works from 0.25 to 4, and the length from a sixteenth of the
  width to 16 times the width.
- The shader is made for Minecraft 26.4.1. It has run on NVIDIA cards and on Intel Arc, not yet on AMD, older Intel
  graphics or a Mac.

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
