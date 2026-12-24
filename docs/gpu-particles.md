# GPU particles

An effect with a `gpu` section is drawn by the player's graphics card. The server sends the start of a burst, and a
shader in your resource pack moves and draws every particle.

- [Write an effect](#write-an-effect)
- [Build the resource pack](#build-the-resource-pack)
- [Layers](#layers)
- [Colors](#colors)
- [Your own sprites](#your-own-sprites)
- [Length and width](#length-and-width)
- [Players without the pack](#players-without-the-pack)
- [Limits](#limits)

## Write an effect

```json
{
  "format_version": "1.10.0",
  "particle_effect": {
    "description": {
      "identifier": "mygame:soul_burst",
      "minestom": {
        "gpu": {
          "simulate": true,
          "layers": [
            {"preset": "soul", "count": 40, "size": 3, "spread": 0.8},
            {"preset": "gloom", "duration": 1.5, "rate": 12, "radius": 10},
            {"type": "ring", "radius": 24}
          ]
        }
      }
    }
  }
}
```

An effect is made of layers that play together: here a burst of soul flames, dark smoke on the ground and a shock wave.
Play it like any other effect:

```java
fx.play("soul_burst", world, position, PlayOptions.create());
```

## Build the resource pack

Build it once, with the client version your players use:

```java
Path pack = Path.of("build/resourcepack");
GpuParticleAtlas atlas = GpuParticleAtlas.of(Key.key("mygame", "fx"), effects);

atlas.writeResourcePack(pack);                              // font, textures and parts of the shader
GpuParticleAtlas.writeShaders(pack, Path.of("client.jar")); // Minecraft's text shader with the particles added
atlas.saveManifest(Path.of("build/gpu_atlas.json"));        // tells the server what is in the pack
```

Then load the manifest when the server starts:

```java
fx.setGpuAtlas(GpuParticleAtlas.loadManifest(Path.of("build/gpu_atlas.json")));
fx.setGpuViewers(player -> hasPack(player));   // your own check
```

Without `setGpuViewers`, every player counts as having the pack, and players who don't have it see nothing.

Build the pack again when you change an effect. Until then, everyone gets the simulated version, and the log says so once.

If your pack already changes `text.vsh`, call `GpuParticleAtlas.merge` on your copy instead of `writeShaders`. With
[WSEE](https://github.com/AtlasEngineCa/WorldSeedEntityEngine/blob/master/docs/api.md#draw-particles-on-the-gpu), its
Gradle plugin adds the particles to the shader.

## Layers

```json
{"preset": "smoke", "count": 20, "size": 4, "life": [0.5, 1.2]}
```

A preset fills in every key. A key next to it changes that one. Lengths are in pixels (1/16 of a block), times in seconds.

Presets: `steam`, `smoke`, `gloom`, `dust`, `spark`, `ember`, `flash`, `chips`, `bones`, `soul`.

| Keys | What they set |
| --- | --- |
| `count` | The number of particles in one burst |
| `duration` with `rate` | A stream instead of a burst. It is sent in pieces of `interval` seconds. |
| `life`, `grow` | Lifetime, and the size at the start and the end. Both are pairs. |
| `speed`, `spread`, `size`, `spin` | How the particles start |
| `drag`, `lift`, `gravity`, `bounce`, `wobble` | How they move. With `gravity` they land on a flat floor. |
| `radius`, `rim`, `ground`, `roll` | Start in a disc, only at its edge, along the ground, or rolling outward |
| `direction` | `[x, y, z]` with +Z forward, or `"outward"` |
| `aim` | The name of a locator to fly to |
| `start`, `offset` | When and where the layer begins |
| `stretch` | Fly further when the effect is played longer ([Length and width](#length-and-width)) |

### Shapes

```json
{"type": "ring", "radius": 24}
```

| Type | What it draws |
| --- | --- |
| `ring` | A shock wave |
| `pit` | A glowing hole in the ground |
| `ribbon` | The trail of a blade, from a `path` of `[x, y, z, x, y, z]` edges |

## Colors

```json
"gpu": {
  "palettes": {"fire": ["#fffbe0", "#ffc93c", "#f26a12", "#5a1c10"]},
  "layers": [{"preset": "soul", "count": 40}]
}
```

```java
fx.play("soul_burst", world, position, PlayOptions.create().palette("fire"));
```

A palette is a list of colors from bright to dark. `palettes` gives an effect more versions to choose from in code. A name
that the effect doesn't have gives the normal colors.

You can also change the normal colors:

- `"palette": [...]` next to `layers` changes every layer.
- `"palette": [...]` in a layer changes that layer, whatever else is chosen.

| | Colors |
| --- | --- |
| Particles | 2 to 8 |
| `ring`, `ribbon` | 2 to 5 |
| `pit` | 15, one for each part of it |

If a palette has fewer colors than the layer uses, the last one is repeated. A `pit` in an effect with other palettes needs
its own `palette`.

## Your own sprites

```json
{
  "sprite": {"frames": ["..01....|.0112...|01223...|.1233...|..33...."]},
  "palette": ["#ffffff", "#7fd0ff", "#2060c0", "#102040"],
  "count": 12
}
```

A frame is 8 pixels wide and high. `|` separates the rows, a digit is a color of the palette and `.` is transparent.

## Length and width

```java
PlayOptions.create().yaw(yaw).scale(2, 1);   // twice as long
PlayOptions.create().yaw(yaw).scale(1, 3);   // three times as thick
```

`scale(s)` is the same as `scale(s, s)`.

- **Length** counts for every `offset`, for the `path` of a `ribbon`, and for how far a layer with `"stretch": true` flies.
- **Width** counts for everything else: the size of the particles, how far they spread, and rings and pits.

`stretch` needs a `direction` or an `aim`, and doesn't work with `gravity`, `ground` or `roll`. The number of particles
stays the same, so a longer stream is thinner. [`hyper_beam`](../src/test/resources/particles/hyper_beam.particle.json) is
an example.

## Players without the pack

They get a simulated effect, in a [render mode](effects.md#render-modes) that needs no shader. There are two ways to
provide it:

| | Set | What players without the pack see |
| --- | --- | --- |
| From the layers | `"simulate": true`, no `components` | The layers without sprites, `wobble` and `spin`. At most 48 particles at a time. |
| Your own | `components`, made in Snowstorm | That Snowstorm effect. Change it along with the layers. |

An effect with neither shows them nothing.

- The effect is simulated only while such a player is near.
- `palette` changes the simulated effect only when it comes from the layers. For `components`, set `PlayOptions.color` too.
- As soon as `components` is not empty, missing parts have Snowstorm's defaults: 10 particles a second until you stop it.

`fx.setGpuAtlas(null)` turns GPU particles off for everyone. A play with its own `backend` or `particle` is always
simulated.

## Limits

- The shader is made for Minecraft 26.4.1. It was tested on NVIDIA and Intel Arc, not yet on AMD, older Intel graphics
  or Macs.
- Particles pass through blocks. They only know a flat floor at the height of the effect. An `EffectAnchor` can return
  another height from `floor()`.
- A burst can't change after it starts. Variables, `color` and a new position do nothing to it, `stop()` removes it. Only a
  `ribbon` follows its anchor.
- Players who come near after a burst started don't see it. They see the next piece of a stream.
- The layers play once, also when the Snowstorm effect loops. Its events, such as sounds, only play for the simulated
  effect.
- Particles don't glow: they cover what is behind them, like text does.
- A piece is on screen for at most 5 seconds.
- The width can be 0.25 to 4, and the length 1/16 to 16 times the width.
