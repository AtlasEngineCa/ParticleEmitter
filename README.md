<div align="center">
  <img src=".github/icon.png" alt="ParticleEmitter logo" width="120" height="120">

  <h1>ParticleEmitter</h1>

  <p>
    <b>Snowstorm particle effects for Minestom</b>
  </p>

  <img src=".github/demo.gif" alt="A swirl of purple particles" width="720">

  <p>
    <a href="#install">Install</a> ·
    <a href="#quick-start">Quick start</a> ·
    <a href="docs/gpu-particles.md">GPU particles</a> ·
    <a href="docs/effects.md">Effect reference</a> ·
    <a href="https://github.com/AtlasEngineCa/ParticleEmitter/issues">Report a bug</a>
  </p>
</div>

ParticleEmitter is a Java library for [Minestom](https://github.com/Minestom/Minestom) servers. It plays effects made in
[Snowstorm](https://snowstorm.app), an editor for Bedrock particles, to vanilla Minecraft players.

## Major Features

- Particles drawn on the player's GPU, one entity for up to 64 particles
- Effects that follow entities and moving points
- Colors, size and variables set from code
- Custom sprites
- Molang support
- Sounds and particles from [Blockbench](https://www.blockbench.net) keyframes (with [WSEE](https://github.com/AtlasEngineCa/WorldSeedEntityEngine))

## Install

You need Java 25 and Minecraft 26.4.1. In `build.gradle.kts`:

```kotlin
repositories {
    mavenCentral()
    maven("https://reposilite.atlasengine.ca/public")
}

dependencies {
    implementation("net.minestom:minestom:2026.12.17a-26.4.1")
    implementation("net.worldseed.particleemitter:ParticleEmitter:2.1.0")
}
```

[All versions](https://reposilite.atlasengine.ca/#/public/net/worldseed/particleemitter/ParticleEmitter).

## Quick start

Copy [`loading.particle.json`](src/test/resources/particles/loading.particle.json), a spinning green circle, to a folder
named `particles`. Your own effects from Snowstorm go there too.

```java
ParticleEffects fx = new ParticleEffects();
fx.loadDirectory(Path.of("particles"));

fx.play("loading", world, new Pos(0, 44, 5), PlayOptions.create());
```

An effect's name is its file name without `.particle.json`. This needs no resource pack.

### Follow an entity

```java
fx.playOn("loading", mob, new Vec(0, 1.5, 0), PlayOptions.create());
```

The effect moves and turns with the mob. The `Vec` is the offset from its feet.

### Stop an effect

```java
EffectHandle circle = fx.play("loading", world, position, PlayOptions.create());

circle.stopEmitting();   // no new particles, the live ones finish
circle.stop();           // ends the effect now
```

### Change color and size

```java
fx.play("loading", world, position, PlayOptions.create().color(0xFF4422).scale(2));
```

### Pass values to an effect

```java
EffectHandle ring = fx.play("ring", world, position, PlayOptions.create().variable("radius", 4));
ring.setVariable("radius", 5);   // while it plays
```

In Snowstorm, write `variable.radius` in any field. The fields accept Molang, the formula language of Bedrock.

### Try the examples

```shell
./gradlew runDemo
```

Join `localhost` and type `/fx loading`. `/fx list` shows the other [examples](src/test/resources/particles).

## Particles on the graphics card

A burst of 40 particles, sent to one player:

| | On the GPU | Simulated, as text displays |
| --- | ---: | ---: |
| Entities | **1** | 40 |
| Packets | **4** | 315 |
| Data | **0.3 KB** | 18.3 KB |

Add a `gpu` section to the effect's `description`:

```json
"minestom": {
  "gpu": {
    "simulate": true,
    "layers": [
      {"preset": "soul", "count": 40},
      {"type": "ring", "radius": 24}
    ]
  }
}
```

The server sends the start of the burst, and a shader in your resource pack moves and draws the particles. `simulate`
gives players without the pack a simulated version.

See [GPU particles](docs/gpu-particles.md) for building the pack, all presets, palettes and your own sprites.

## Render modes

Effects without a `gpu` section are simulated on the server. `particle` decides how the player sees them:

```json
"minestom": {"particle": "text_display"}
```

| Mode | Color | Sprite | Resource pack |
| --- | --- | --- | --- |
| `trail` (default) | RGB | Small dot | Not needed |
| `dust` | RGB, slightly darkened by the client | Vanilla dust | Not needed |
| `text_display` | RGB and transparency | Your own, or a square | Only for your own sprites |
| Any other Minecraft particle | Vanilla | Vanilla | Not needed |

Snowstorm ignores the `minestom` section, so the file still opens in the editor. See
[Render modes](docs/effects.md#render-modes) for the other settings.

## Use it with WSEE

[WorldSeed Entity Engine](https://github.com/AtlasEngineCa/WorldSeedEntityEngine) (WSEE) adds Blockbench models to Minestom.
With both libraries installed, put your effects in the models folder. The particle keyframes of an animation then play
them. See [Sounds and particles](https://github.com/AtlasEngineCa/WorldSeedEntityEngine/blob/master/docs/api.md#sounds-and-particles).

## Docs

- **[GPU particles](docs/gpu-particles.md)**: resource pack, layers, palettes, sprites, limits
- **[Effect reference](docs/effects.md)**: render modes, custom sprites, packet limits, supported Snowstorm features
