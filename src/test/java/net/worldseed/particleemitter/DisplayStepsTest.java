package net.worldseed.particleemitter;

import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import net.worldseed.particleemitter.runtime.EmitterInstance;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import static net.worldseed.particleemitter.TestEffects.effect;
import static org.junit.jupiter.api.Assertions.*;

/** TextDisplay steps chosen by error: what a client makes of them, and when they must stay short. */
class DisplayStepsTest {
    private static final ParticleFontAtlas ATLAS = ParticleBenchmark.atlas();

    private static EmitterInstance emitter(ParticleEffect effect) {
        EmitterInstance emitter = new EmitterInstance(effect, Map.of(), 1, null, null, ATLAS, effect.render(), true, new SplittableRandom(1));
        emitter.setFrame(0, 64, 0, 0);
        return emitter;
    }

    /** One particle for a second, drawn with the battle atlas' sprite. */
    private static ParticleEffect single(String components) {
        return effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1},
                """ + components, "\"basic_render_parameters\": {\"texture\": \"battle/sprite\"}, \"minestom\": {\"particle\": \"text_display\"}");
    }

    @Test
    void longStepsStayTrueToTheSimulation() {
        for (ParticleEffect effect : List.of(BattleEffects.SMOKE, BattleEffects.CHIMNEY, BattleEffects.GEARS, BattleEffects.DUST_RING, BattleEffects.MOTES)) {
            List<double[]> errors = new ArrayList<>(), fixedErrors = new ArrayList<>();
            double packets = 0, fixed = 0;
            for (int seed = 0; seed < 8; seed++) packets += ParticleBenchmark.compare(effect, ATLAS, seed, errors);
            for (int seed = 0; seed < 8; seed++) fixed += ParticleBenchmark.compare(fixed(effect), ATLAS, seed, fixedErrors);
            String name = effect.identifier();
            assertTrue(packets < fixed, name + ": " + packets + " packets a particle, " + fixed + " in fixed steps");
            // A twentieth of the widest sprite here, 3.6 blocks, and what a sprite's middle is off its pivot by.
            assertTrue(errors.stream().allMatch(e -> e[0] < 0.2), name + " strays from its path");
            assertTrue(mean(errors, 1) <= mean(fixedErrors, 1) + 1e-6, name + " is the wrong size");
            assertTrue(mean(errors, 3) <= mean(fixedErrors, 3) + 1, name + " fades wrongly");
        }
    }

    private static ParticleEffect fixed(ParticleEffect e) {
        return new ParticleEffect(e.identifier(), e.formatVersion(), e.renderParameters(), e.variables(), e.warnings(), e.localSpace(),
                e.emitterCreation(), e.emitterUpdate(), e.rate(), e.lifetime(), e.shape(), e.emitterEvents(), e.particleCreation(),
                e.particleUpdate(), e.particleRender(), e.particleMaxLifetime(), e.particleExpiration(), e.particleEvents(),
                e.expireIfInBlocks(), e.expireIfNotInBlocks(), e.killPlane(), e.motion(), e.collision(), e.billboard(), e.tint(), e.lit(),
                e.events(), e.render().withMaxError(0), e.altWhen(), e.gpu());
    }

    private static double mean(List<double[]> errors, int column) {
        return errors.stream().mapToDouble(e -> e[column]).average().orElseThrow();
    }

    /** The client interpolates opacity as a signed byte, so a step across the middle would blink. */
    @Test
    void aFadeNeverBrightensOrBlinks() {
        for (String fade : List.of("\"0.0\": \"#FFFFFFFF\", \"1.0\": \"#00FFFFFF\"", "\"0.0\": \"#FFFFFFFF\", \"0.4\": \"#FFFFFFFF\", \"0.7\": \"#10FFFFFF\"")) {
            EmitterInstance emitter = emitter(single("""
                    "minecraft:particle_appearance_tinting": {"color": {"interpolant": "v.particle_age / v.particle_lifetime", "gradient": {%s}}}
                    """.formatted(fade)));
            ClientModel client = new ClientModel();
            double last = 1;
            for (int t = 0; t < 19; t++) {
                emitter.tickPackets().forEach(client::receive);
                client.tick();
                var shown = client.displays.values().iterator().next();
                for (double partial = 0.1; partial < 1.05; partial += 0.1) {
                    shown.look(partial);
                    assertTrue(shown.alpha <= last + 1e-9, "brighter at tick " + t + ": " + last + " to " + shown.alpha);
                    assertTrue(last - shown.alpha < 0.2, "a jump at tick " + t + ": " + last + " to " + shown.alpha);
                    last = shown.alpha;
                }
            }
        }
    }

    @Test
    void aLongMoveIsOnePacketAndLateViewersCatchItUp() {
        EmitterInstance emitter = emitter(single("""
                "minecraft:emitter_shape_point": {"direction": [1, 0, 0]},
                "minecraft:particle_initial_speed": 10
                """));
        ClientModel early = new ClientModel(), late = new ClientModel();
        int packets = 0;
        for (int t = 0; t < 19; t++) {
            List<SendablePacket> sent = emitter.tickPackets();
            packets += sent.size();
            sent.forEach(early::receive);
            if (t > 7) sent.forEach(late::receive);
            if (t == 7) {
                List<SendablePacket> join = new ArrayList<>();
                emitter.writeViewerJoinPackets(join);
                join.forEach(late::receive);
            }
            early.tick();
            late.tick();
            assertEquals(0.5 * (t + 1), at(early).x(), 1e-6);
            if (t >= 7) assertEquals(0.5 * (t + 1), at(late).x(), 1e-6);
        }
        assertEquals(3, packets, "a spawn, metadata and a single move");
    }

    private static Vec at(ClientModel client) {
        var shown = client.displays.values().iterator().next();
        shown.look(1);
        return shown.position;
    }

    /** A variable of the emitter's can be set at any time, so what depends on one is not planned far ahead. */
    @Test
    void liveVariablesShowWithinAStep() {
        EmitterInstance emitter = emitter(single("""
                "minecraft:particle_appearance_billboard": {"size": ["variable.size", "variable.size"]}
                """));
        emitter.setVariable("size", 1);
        for (int t = 0; t < 8; t++) emitter.tickPackets();
        emitter.setVariable("size", 2);
        boolean grown = false;
        for (int t = 0; t < 3; t++) {
            for (SendablePacket packet : emitter.tickPackets()) {
                grown |= packet instanceof EntityMetaDataPacket meta && meta.entries().containsKey(MetadataDef.Display.SCALE.index());
            }
        }
        assertTrue(grown);
    }

    @Test
    void farEffectsAreThinnedToFewerLargerParticles() {
        double[] width = new double[2];
        int[] alive = new int[2];
        for (int i = 0; i < 2; i++) {
            EmitterInstance emitter = emitter(BattleEffects.DUST_RING);
            emitter.setThinBeyond(20);
            emitter.setViewerDistance(i == 0 ? 20 : 80);
            ClientModel client = new ClientModel();
            emitter.tickPackets().forEach(client::receive);
            client.tick();
            alive[i] = emitter.aliveParticles();
            var shown = client.displays.values().iterator().next();
            shown.look(1);
            width[i] = shown.scale.x();
        }
        assertEquals(60, alive[0]);
        assertEquals(15, alive[1]);
        assertEquals(2, width[1] / width[0], 1e-6, "four times the area for a quarter of the particles");
    }

    @Test
    void centredSpritesTurnInPlace() {
        assertEquals(2, ATLAS.buildFontJson().getAsJsonArray("providers").get(0).getAsJsonObject().get("ascent").getAsInt());
        assertEquals(ATLAS.toManifestJson(), ParticleFontAtlas.fromManifestJson(ATLAS.toManifestJson()).toManifestJson());
        EmitterInstance emitter = emitter(single("""
                "minecraft:particle_initial_spin": {"rotation": 0, "rotation_rate": 400},
                "minecraft:particle_appearance_billboard": {"size": [1, 1]}
                """));
        ClientModel client = new ClientModel();
        for (int t = 0; t < 19; t++) {
            emitter.tickPackets().forEach(client::receive);
            client.tick();
            var shown = client.displays.values().iterator().next();
            shown.look(0.5);
            assertTrue(shown.centre(new Vec(0.0125, 0, 0)).length() < 0.1, "off its place at tick " + t);
            shown.look(1);
        }
    }
}
