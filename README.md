<div id="top"></div>

<!-- PROJECT SHIELDS -->
<!--
*** I'm using markdown "reference style" links for readability.
*** Reference links are enclosed in brackets [ ] instead of parentheses ( ).
*** See the bottom of this document for the declaration of the reference variables
*** for contributors-url, forks-url, etc. This is an optional, concise syntax you may use.
*** https://www.markdownguide.org/basic-syntax/#reference-style-links
-->
[![Contributors][contributors-shield]][contributors-url]
[![Forks][forks-shield]][forks-url]
[![Stargazers][stars-shield]][stars-url]
[![Issues][issues-shield]][issues-url]
[![APACHE-2.0 License][license-shield]][license-url]

<!-- PROJECT LOGO -->
<br />
<div align="center">
  <a href="https://github.com/WorldSeedGames/ParticleEmitter">
    <img src=".github/icon.png" alt="Logo" width="180" height="180">
  </a>

<h3 align="center">ParticleEmitter</h3>
  <p align="center">
    <a href="https://github.com/WorldSeedGames/ParticleEmitter/issues">Report Bug</a>
    ·
    <a href="https://github.com/WorldSeedGames/ParticleEmitter/issues">Request Feature</a>
  </p>
</div>

<!-- ABOUT THE PROJECT -->
## About The Project
<div align="center">
  <a href="https://github.com/WorldSeedGames/ParticleEmitter">
    <img src=".github/demo.gif" alt="Logo" width="720" height="404">
  </a>
  </div>

With this library, you can design particle animations with [snowstorm](https://snowstorm.app/) and draw them in a Minecraft world.

Currently only [Minestom](https://github.com/Minestom/Minestom) is supported.

<!-- GETTING STARTED -->
## Getting Started

Requires Java 25 and Minestom `2026.12.08a-26.4` (Minecraft 26.4). No JVM flags are needed.

A runnable demo server is in [`src/test/java/Demo.java`](src/test/java/Demo.java):
`./gradlew runDemo -Pport=25565` (offline mode), then `/fx help` in game.
Example effects are in [`src/test/resources/particles`](src/test/resources/particles).

### Adding as a dependency

```kotlin
repositories {
    maven("https://reposilite.atlasengine.ca/public")
}

dependencies {
    implementation("net.worldseed.particleemitter:ParticleEmitter:<version>")
}
```

### Playing effects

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

Packets go only to players within the effect's view distance (default 64 blocks). Each effect is
ticked inside its own try/catch; an exception never cancels the scheduler task, and an effect that
fails 5 ticks in a row is stopped and logged.

## How it works

Effects are simulated server side with the Snowstorm model at 20 Hz (emitter lifetime, rate, shape,
particle lifetime, motion, tint), then drawn with vanilla particles. Vanilla particles cannot be
moved or recoloured after they spawn, so each particle is drawn by a backend:

| backend (`description.minestom.particle`) | colour | lifetime | motion |
|---|---|---|---|
| `trail` (default) | exact | exact | straight segments along the simulated path (one packet per `segment_ticks`), still particles re-drawn every `refresh_ticks` |
| `dust`, `dust_color_transition` | yes (client darkens it randomly) | client-random | re-spawned along the path every `segment_ticks` |
| any other particle key | `entity_effect` only | client | sent once with its exact velocity |

`alt_particle` + `alt_when` (Molang, particle scope) let one effect mix backends, e.g. chunky dust
outlines with exact trail sparks. Every emitter has a packet budget (`max_packets_per_tick`, default 96;
spawns over budget are dropped) and a cap on simulated particles (`max_alive`).

```json
"description": {
  "identifier": "mobai:telegraph_ring",
  "minestom": {"particle": "trail", "alt_particle": "dust", "alt_when": "v.part == 1",
               "segment_ticks": 3, "refresh_ticks": 20, "max_packets_per_tick": 64, "view_distance": 64}
}
```

Snowstorm ignores the `minestom` object, so files still open in the editor.

## Features

- Own Molang implementation: arithmetic, comparisons, `&& || !`, ternary and binary `?`, `??`,
  assignments to `variable./v./temp./t.`, multi-statement programs with `return`, the `math.*`
  library (trig in degrees, `random`, `random_integer`, `die_roll`, `lerp`, `lerprotate`, `clamp`,
  `hermite_blend`, easing functions...). Unknown queries/functions evaluate to 0 and are reported in
  `ParticleEffect.warnings()`.
- Variables set from code per play (`PlayOptions.variable`) and live (`EffectHandle.setVariable`).
  Built-ins: `emitter_age`, `emitter_lifetime`, `emitter_random_1-4`, `particle_age`,
  `particle_lifetime`, `particle_random_1-4`, `particle_count`, plus `variable.yaw` (emitter yaw) and
  `variable.color_r/g/b` (colour override).
- Curves: `linear`, `catmull_rom`, `bezier`, `bezier_chain`.
- Emitter: local space (position/rotation), initialization expressions, rate instant/steady/manual,
  lifetime once/looping/expression, shapes point/custom/sphere/box/disc/entity_aabb.
- Particle: initialization expressions, lifetime (`max_lifetime`, `expiration_expression`), initial
  speed (scalar along the shape direction, or a velocity vector), `particle_motion_dynamic`
  (acceleration, drag), `particle_motion_parametric` (`relative_position`), tinting (solid,
  gradients), billboard size (dust scale).

Expressions of a new particle are evaluated in this order: `max_lifetime`, `alt_when`, shape,
initial speed, so a value assigned in `max_lifetime` (e.g. `v.part = ...`) can drive the rest.

Yaw follows Minecraft (0 faces +Z, 90 faces -X). In local space +Z is forward. The library rotates
an effect by its yaw only when `emitter_local_space.rotation` is true; otherwise the file can use
`variable.yaw` itself.

## Limitations

- No custom textures, billboard facing, flipbooks or particle collision; size only affects dust.
- `trail` particles are small fixed-size dots; `dust` lifetime and shading are chosen by the client.
- Already-sent particles cannot be removed: `stop()` stops sending, and what is on screen fades
  within one segment/refresh interval (or the dust's own lifetime).
- Molang `loop`, `for_each`, arrays, structs and most `query.*` are not supported.
- Server TPS other than 20 changes effect timing (clients always run particles at 20 Hz).

<p align="right">(<a href="#top">back to top</a>)</p>

<!-- MARKDOWN LINKS & IMAGES -->
<!-- https://www.markdownguide.org/basic-syntax/#reference-style-links -->
[contributors-shield]: https://img.shields.io/github/contributors/WorldSeedGames/ParticleEmitter.svg?style=for-the-badge
[contributors-url]: https://github.com/WorldSeedGames/ParticleEmitter/graphs/contributors
[forks-shield]: https://img.shields.io/github/forks/WorldSeedGames/ParticleEmitter.svg?style=for-the-badge
[forks-url]: https://github.com/othneildrew/Best-README-Template/network/members
[stars-shield]: https://img.shields.io/github/stars/WorldSeedGames/ParticleEmitter.svg?style=for-the-badge
[stars-url]: https://github.com/WorldSeedGames/ParticleEmitter/stargazers
[issues-shield]: https://img.shields.io/github/issues/WorldSeedGames/ParticleEmitter.svg?style=for-the-badge
[issues-url]: https://github.com/WorldSeedGames/ParticleEmitter/issues
[license-shield]: https://img.shields.io/github/license/WorldSeedGames/ParticleEmitter?style=for-the-badge
[license-url]: https://github.com/WorldSeedGames/ParticleEmitter/blob/master/LICENSE
