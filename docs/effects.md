# Effect reference

- [Play options](#play-options)
- [Render modes](#render-modes)
- [Custom sprites](#custom-sprites)
- [Packet limits](#packet-limits)
- [Supported Snowstorm features](#supported-snowstorm-features)
- [Limitations](#limitations)

## Play options

```java
PlayOptions.create()
        .variable("radius", 4)   // variable.radius in the effect
        .color(0xFF4422)
        .scale(2)
        .yaw(90)                 // 0 faces +Z, 90 faces -X
        .viewDistance(32)        // blocks, 64 by default
        .viewerFilter(player -> player.getTeam() == team);
```

An effect turns with `yaw` only when `emitter_local_space.rotation` is on in Snowstorm. Otherwise it can read
`variable.yaw`.

### Follow a moving point

```java
fx.play("trail", EffectAnchor.following(world, () -> projectile.getPosition()), PlayOptions.create());
```

Return `null` from the function to end the effect.

## Render modes

```json
"description": {
  "identifier": "mygame:telegraph_ring",
  "minestom": {
    "particle": "trail",
    "segment_ticks": 3,
    "refresh_ticks": 20
  }
}
```

Effects are simulated on the server 20 times a second. `particle` sets how they are drawn. To choose it for one play, use
`PlayOptions.backend`.

| `particle` | Color | Size and spin | Motion |
| --- | --- | --- | --- |
| `trail` (default) | RGB | Fixed dot | Straight steps of `segment_ticks`. A still particle is sent again every `refresh_ticks`. |
| `dust`, `dust_color_transition` | RGB, darkened at random by the client | One size for width and height | A new particle every `segment_ticks`. The client picks its lifetime. |
| `text_display` | RGB and transparency | Width, height and spin | Smooth |
| `auto` | | | `text_display` if your sprites include the effect's, `trail` if not |
| Any other particle | Vanilla, except `entity_effect` | Vanilla | Sent once with its velocity |

### Two modes in one effect

```json
"minestom": {"particle": "trail", "alt_particle": "dust", "alt_when": "v.part == 1"}
```

Particles for which `alt_when` is true use `alt_particle`. It is a Molang expression, evaluated for each particle.

## Custom sprites

Build the font for your resource pack:

```java
ParticleFontAtlas atlas = ParticleFontAtlas.builder()
        .namespace("mygame")
        .fontName("particles")
        .centered(true)   // sprites spin around their middle
        .addEffect(sparkEffect, Files.readAllBytes(Path.of("textures/spark_strip.png")))
        .build();

atlas.writeResourcePack(Path.of("build/resourcepack"));
atlas.saveManifest(Path.of("build/particle_atlas.json"));
```

Then load the manifest when the server starts:

```java
fx.setFontAtlas(ParticleFontAtlas.loadManifest(Path.of("build/particle_atlas.json")));
fx.play("spark", world, position, PlayOptions.create().textDisplay());
```

Flipbook animations work too.

## Packet limits

```json
"minestom": {"max_packets_per_tick": 64, "max_alive": 200, "view_distance": 48}
```

| Setting | Default | |
| --- | --- | --- |
| `max_packets_per_tick` | 96 | Particles over it are dropped, with one warning per effect. |
| `max_alive` | 512 | The most particles alive at a time |
| `view_distance` | 64 | Players further away get nothing. |

### Cost of a text display

Each particle is one entity, plus a packet for every straight step of its movement. The library looks up to two seconds
ahead and makes each step as long as possible while it stays within `max_error` blocks of the real path (0.03 by default,
or a twentieth of the particle's size if that is more).

These make every step as short as `segment_ticks`, which costs more packets:

- a `per_update_expression` or an expiration expression
- timeline events, block expiration, or a position in local space
- a `query.*` or an emitter variable that is read while a particle is alive

Particle variables that are set at creation don't.

```java
PlayOptions.create().thinBeyond(32);
```

`thinBeyond` spawns fewer, larger particles when every player is further away than this.

`./gradlew benchmark` measures packets, server time and accuracy.

## Supported Snowstorm features

- **Emitter:** all rates, lifetimes and shapes, local space, expressions, and events by lifetime, timeline and distance.
  For the `manual` rate, call `EffectHandle.emit(count)`.
- **Particle:** lifetime, expiration, blocks, kill plane, speed, spin, dynamic and parametric motion, collision,
  billboards, tinting, lighting and events.
- **Curves:** `linear`, `catmull_rom`, `bezier`, `bezier_chain`.
- **Events:** `particle_effect` (up to 4 deep), `sound_effect`, `expression`, `sequence`, `randomize`.
- **Molang:** operators, `??`, assignments, `return`, `loop`, `break`, `continue`, all of `math.*`, and `query.*` through
  `PlayOptions.queryResolver`. Unknown names are 0 and are listed in `ParticleEffect.warnings()`.
- **Extra variables:** `particle_count`, `particle_bounces`, `particle_speed`, `yaw`, `pitch`, `color_r`, `color_g`,
  `color_b`, `color_a`.

The expressions of a new particle run in this order: `creation_expression`, `max_lifetime`, `alt_when`, shape, speed and
spin. A value set early can be used later.

## Limitations

- `stop()` can't remove vanilla particles that were already sent. Text displays disappear at once.
- Sub-effects of the type `particle_with_velocity` don't take over the velocity.
- Molang `for_each`, arrays and structs are not supported.
- Effects run slower or faster if the server doesn't tick 20 times a second.
- An effect that fails 5 ticks in a row is stopped and logged.
