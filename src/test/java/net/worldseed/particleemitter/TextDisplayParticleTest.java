package net.worldseed.particleemitter;

import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.coordinate.Point;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.DestroyEntitiesPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.EntityPositionSyncPacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.worldseed.particleemitter.effect.ParticleBillboard;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import net.worldseed.particleemitter.render.TextDisplayRenderer;
import net.worldseed.particleemitter.runtime.EmitterInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import static net.worldseed.particleemitter.TestEffects.effect;
import static org.junit.jupiter.api.Assertions.*;

/** Verifies the TextDisplay custom particle backend, font atlas resource pack export,
 *  flipbook animation, RGBA/opacity handling, non-uniform scaling, centered 2D spin,
 *  facing modes, lighting, and full entity lifecycle cleanup. */
class TextDisplayParticleTest {

    private static byte[] pngBytes(int w, int h, int argb) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) img.setRGB(x, y, argb);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void solidQuadLifecycleSpawnUpdateAndDestroyOnExpireAndStop() {
        ParticleEffect fx = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 2},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"direction": [1, 0, 0]},
                "minecraft:particle_initial_speed": 2,
                "minecraft:particle_lifetime_expression": {"max_lifetime": 0.25},
                "minecraft:particle_appearance_billboard": {"size": [0.3, 0.15]},
                "minecraft:particle_appearance_tinting": {"color": [1, 0.5, 0, 0.5]}
                """, "\"minestom\": {\"particle\": \"text_display\", \"segment_ticks\": 2}");

        EmitterInstance em = new EmitterInstance(fx, Map.of(), 1, null, null, null, fx.render(), true, new SplittableRandom(1));
        em.setFrame(10, 64, 20, 0);

        List<SendablePacket> tick0 = em.tickPackets();
        List<SpawnEntityPacket> spawns = tick0.stream().filter(SpawnEntityPacket.class::isInstance).map(SpawnEntityPacket.class::cast).toList();
        List<EntityMetaDataPacket> metas = tick0.stream().filter(EntityMetaDataPacket.class::isInstance).map(EntityMetaDataPacket.class::cast).toList();
        assertEquals(2, spawns.size());
        assertEquals(2, metas.size());
        for (SpawnEntityPacket sp : spawns) {
            assertEquals(EntityType.TEXT_DISPLAY, sp.type());
            assertEquals(10, sp.position().x(), 1e-6);
            assertEquals(64, sp.position().y(), 1e-6);
        }
        // Check RGBA background color encoding (alpha 0.5 -> 128, r=255, g=128, b=0)
        int bg = (Integer) metas.getFirst().entries().get(MetadataDef.TextDisplay.BACKGROUND_COLOR.index()).value();
        assertEquals(128, (bg >>> 24) & 0xFF);
        assertEquals(255, (bg >>> 16) & 0xFF);
        assertEquals(128, (bg >>> 8) & 0xFF);
        assertEquals(0, bg & 0xFF);

        // Non-uniform scale: width (0.6 / 0.15 = 4.0) != height (0.3 / 0.25 = 1.2)
        Point scale = (Point) metas.getFirst().entries().get(MetadataDef.Display.SCALE.index()).value();
        assertEquals(4.0, scale.x(), 1e-5);
        assertEquals(1.2, scale.y(), 1e-5);

        // Run until particles expire (0.25s = 5 ticks) -> must emit DestroyEntitiesPacket for both IDs
        List<Integer> destroyed = new ArrayList<>();
        for (int t = 1; t < 10; t++) {
            for (SendablePacket pkt : em.tickPackets()) {
                if (pkt instanceof DestroyEntitiesPacket dep) destroyed.addAll(dep.entityIds());
            }
        }
        assertTrue(em.isFinished());
        assertEquals(2, destroyed.size());
        assertTrue(destroyed.contains(spawns.get(0).entityId()));
        assertTrue(destroyed.contains(spawns.get(1).entityId()));

        // Verify instant stop() also destroys live entities
        EmitterInstance em2 = new EmitterInstance(fx, Map.of(), 1, null, null, null, fx.render(), true, new SplittableRandom(2));
        em2.setFrame(0, 0, 0, 0);
        em2.tickPackets();
        assertEquals(2, em2.aliveParticles());
        em2.stop();
        List<SendablePacket> afterStop = em2.tickPackets();
        DestroyEntitiesPacket stopDestroy = afterStop.stream()
                .filter(DestroyEntitiesPacket.class::isInstance).map(DestroyEntitiesPacket.class::cast).findFirst().orElseThrow();
        assertEquals(2, stopDestroy.entityIds().size());
    }

    @Test
    void customFontAtlasFlipbookExportAndManifestRoundTrip(@TempDir Path tempDir) throws IOException {
        ParticleEffect fx = ParticleEffect.parse("""
                {
                  "format_version": "1.10.0",
                  "particle_effect": {
                    "description": {
                      "identifier": "demo:flip_flame",
                      "basic_render_parameters": {
                        "material": "particles_alpha",
                        "texture": "textures/particle/flame_strip"
                      },
                      "minestom": {"particle": "auto"}
                    },
                    "components": {
                      "minecraft:emitter_rate_instant": {"num_particles": 1},
                      "minecraft:emitter_lifetime_once": {"active_time": 0},
                      "minecraft:particle_lifetime_expression": {"max_lifetime": 0.4},
                      "minecraft:particle_initial_spin": {"rotation": 0, "rotation_rate": 180},
                      "minecraft:particle_appearance_billboard": {
                        "size": [0.2, 0.2],
                        "facing_camera_mode": "rotate_xyz",
                        "uv": {
                          "texture_width": 64,
                          "texture_height": 16,
                          "flipbook": {
                            "base_UV": [0, 0],
                            "size_UV": [16, 16],
                            "step_UV": [16, 0],
                            "frames_per_second": 10,
                            "max_frame": 4,
                            "stretch_to_lifetime": true,
                            "loop": false
                          }
                        }
                      },
                      "minecraft:particle_appearance_tinting": {
                        "color": {
                          "interpolant": "v.particle_age / v.particle_lifetime",
                          "gradient": {"0.0": "#FFFFFFFF", "1.0": "#00FFFFFF"}
                        }
                      }
                    }
                  }
                }
                """);

        // Build resource pack + manifest
        byte[] strip = pngBytes(64, 16, 0xFFFF8800);
        ParticleFontAtlas atlas = ParticleFontAtlas.builder()
                .namespace("customfx")
                .fontName("sprites")
                .glyphHeight(8)
                .addEffect(fx, strip)
                .build();

        Path rpRoot = tempDir.resolve("resourcepack");
        atlas.writeResourcePack(rpRoot);
        Path fontJson = rpRoot.resolve("assets/customfx/font/sprites.json");
        assertTrue(Files.exists(fontJson));
        assertEquals(4, atlas.resolve(fx).frames().size());
        for (var g : atlas.resolve(fx).frames()) {
            assertTrue(Files.exists(rpRoot.resolve("assets/customfx/textures/particle/" + g.spriteFile())));
        }

        // Manifest save/load round-trip
        Path manifest = tempDir.resolve("particle_atlas.json");
        atlas.saveManifest(manifest);
        ParticleFontAtlas reloaded = ParticleFontAtlas.loadManifest(manifest);
        assertEquals(atlas.fontKey(), reloaded.fontKey());
        assertEquals(4, reloaded.resolve(fx).frames().size());

        // Auto backend picks TextDisplay when atlas has the effect, Trail when atlas is null
        EmitterInstance withAtlas = new EmitterInstance(fx, Map.of(), 1, null, null, reloaded, fx.render(), true, new SplittableRandom(1));
        assertInstanceOf(ParticleBackend.TextDisplay.class, withAtlas.backend());

        EmitterInstance withoutAtlas = new EmitterInstance(fx, Map.of(), 1, null, null, null, fx.render(), true, new SplittableRandom(1));
        assertInstanceOf(ParticleBackend.Trail.class, withoutAtlas.backend());
        assertInstanceOf(ParticlePacket.class, withoutAtlas.tickPackets().getFirst());

        // Advance flipbook through lifetime and verify distinct PUA codepoints and valid opacity clamping
        withAtlas.setFrame(0, 0, 0, 0);
        List<String> seenGlyphs = new ArrayList<>();
        List<Integer> seenOpacities = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            for (SendablePacket pkt : withAtlas.tickPackets()) {
                if (pkt instanceof EntityMetaDataPacket meta) {
                    // An update carries only what changed since the last one.
                    if (!meta.entries().containsKey(MetadataDef.TextDisplay.TEXT.index())
                            || !meta.entries().containsKey(MetadataDef.TextDisplay.TEXT_OPACITY.index())) continue;
                    Component text = (Component) meta.entries().get(MetadataDef.TextDisplay.TEXT.index()).value();
                    byte opByte = (Byte) meta.entries().get(MetadataDef.TextDisplay.TEXT_OPACITY.index()).value();
                    int op = Byte.toUnsignedInt(opByte);
                    seenOpacities.add(op);
                    if (text instanceof TextComponent tc && !tc.content().isEmpty()) {
                        seenGlyphs.add(tc.content());
                    }
                    // Opacity must always be >= MIN_VISIBLE_TEXT_OPACITY to avoid Minecraft's low-alpha opaque bug
                    assertTrue(op >= TextDisplayRenderer.MIN_VISIBLE_TEXT_OPACITY, "opacity must be >= 26, got " + op);
                }
            }
        }
        assertTrue(seenGlyphs.stream().distinct().count() >= 3, "flipbook must advance across multiple frames: " + seenGlyphs);
        assertTrue(seenOpacities.getFirst() > seenOpacities.getLast(), "alpha fades over lifetime: " + seenOpacities);
    }

    @Test
    void billboardFacingModesLightingAndViewerJoinLeaveSync() {
        assertEquals(AbstractDisplayMeta.BillboardConstraints.CENTER,
                TextDisplayRenderer.billboardConstraint(ParticleBillboard.FacingMode.ROTATE_XYZ));
        assertEquals(AbstractDisplayMeta.BillboardConstraints.VERTICAL,
                TextDisplayRenderer.billboardConstraint(ParticleBillboard.FacingMode.ROTATE_Y));
        assertEquals(AbstractDisplayMeta.BillboardConstraints.FIXED,
                TextDisplayRenderer.billboardConstraint(ParticleBillboard.FacingMode.EMITTER_TRANSFORM_XZ));
        assertEquals(AbstractDisplayMeta.BillboardConstraints.FIXED,
                TextDisplayRenderer.billboardConstraint(ParticleBillboard.FacingMode.DIRECTION_Z));

        // Verify lit vs full-bright brightness override
        var unlit = new TextDisplayRenderer.ParticleVisual(0, 0, 0, 0.2, 0.2, 45,
                ParticleBillboard.FacingMode.EMITTER_TRANSFORM_XZ, 0, 0, 1, 0, 1, 1, 1, 1, null, null, false, 64);
        var lit = new TextDisplayRenderer.ParticleVisual(0, 0, 0, 0.2, 0.2, 45,
                ParticleBillboard.FacingMode.EMITTER_TRANSFORM_XZ, 0, 0, 1, 0, 1, 1, 1, 1, null, null, true, 64);
        assertEquals((15 << 4) | (15 << 20),
                TextDisplayRenderer.fullMetaPacket(1, unlit, 0).entries().get(MetadataDef.Display.BRIGHTNESS_OVERRIDE.index()).value());
        assertEquals(-1,
                TextDisplayRenderer.fullMetaPacket(1, lit, 0).entries().get(MetadataDef.Display.BRIGHTNESS_OVERRIDE.index()).value());

        // Verify late-joiner and viewer-leave packets
        ParticleEffect fx = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 3},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 2}
                """, "\"minestom\": {\"particle\": \"text_display\"}");
        EmitterInstance em = new EmitterInstance(fx);
        em.setFrame(5, 10, 15, 0);
        em.tickPackets();

        List<SendablePacket> join = new ArrayList<>();
        em.writeViewerJoinPackets(join);
        assertEquals(9, join.size(), "3 spawns, 3 full metadata packets and 3 first moves for a late joiner");

        List<SendablePacket> leave = new ArrayList<>();
        em.writeViewerLeavePackets(leave);
        assertEquals(1, leave.size(), "single batched DestroyEntitiesPacket on viewer leave");
        assertEquals(3, assertInstanceOf(DestroyEntitiesPacket.class, leave.getFirst()).entityIds().size());
    }

    /**
     * The client turns a camera-facing display before applying its transformation, so a
     * translation there is in the camera's frame. A moving billboard particle must travel by
     * moving its entity, in world space, with its translation left alone.
     */
    @Test
    void billboardParticleMovesItsEntityInWorldSpace() {
        ParticleEffect fx = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"direction": [-1, 0, 0]},
                "minecraft:particle_initial_speed": 10,
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1.0},
                "minecraft:particle_appearance_billboard": {"size": [0.2, 0.2], "facing_camera_mode": "rotate_xyz"},
                "minecraft:particle_appearance_tinting": {"color": [1, 1, 1, 1]}
                """, "\"minestom\": {\"particle\": \"text_display\", \"segment_ticks\": 2}");
        EmitterInstance em = new EmitterInstance(fx, Map.of(), 1, null, null, null, fx.render(), true, new SplittableRandom(3));
        em.setFrame(10, 64, 20, 0);

        // The first step starts at once, aimed ahead: 2 ticks at 10 blocks a second is 1 block.
        List<SendablePacket> first = em.tickPackets();
        EntityPositionSyncPacket start = first.stream().filter(EntityPositionSyncPacket.class::isInstance)
                .map(EntityPositionSyncPacket.class::cast).findFirst().orElseThrow();
        assertEquals(9, start.position().endPosition().x(), 1e-6);
        EntityMetaDataPacket meta = first.stream().filter(EntityMetaDataPacket.class::isInstance)
                .map(EntityMetaDataPacket.class::cast).findFirst().orElseThrow();
        assertEquals(2, meta.entries().get(MetadataDef.Display.POSITION_ROTATION_INTERPOLATION_DURATION.index()).value());

        // A viewer who arrives now gets the same spawn and the same first step.
        List<SendablePacket> join = new ArrayList<>();
        em.writeViewerJoinPackets(join);
        assertEquals(3, join.size());
        assertEquals(9, ((EntityPositionSyncPacket) join.getLast()).position().endPosition().x(), 1e-6);

        Point last = start.position().endPosition();
        int updates = 0;
        while (!em.isFinished()) {
            for (SendablePacket pkt : em.tickPackets()) {
                if (pkt instanceof EntityPositionSyncPacket move) last = move.position().endPosition();
                // Nothing about how it looks changes, so nothing about how it looks is sent.
                if (pkt instanceof EntityMetaDataPacket) updates++;
            }
        }
        assertEquals(0, updates);
        // It arrives where its lifetime says: 1 second at 10 blocks a second.
        assertEquals(0, last.x(), 1e-6);
        assertEquals(64, last.y(), 1e-6);
        assertEquals(20, last.z(), 1e-6);
    }
}
