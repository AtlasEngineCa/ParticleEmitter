package net.worldseed.particleemitter;

import net.worldseed.particleemitter.effect.EmitterLifetime;
import net.worldseed.particleemitter.effect.EmitterRate;
import net.worldseed.particleemitter.effect.EmitterShape;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.runtime.EmitterInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static net.worldseed.particleemitter.TestEffects.effect;
import static net.worldseed.particleemitter.TestEffects.effectWithCurves;
import static org.junit.jupiter.api.Assertions.*;

class ParticleParserTest {
    static Stream<Path> exampleFiles() throws IOException {
        Stream<Path> bundled = Files.list(Path.of("src/test/resources/particles"));
        // -Dparticles.extra=/path/to/dir also validates another effect folder (e.g. MobAI/assets/particles).
        String extra = System.getProperty("particles.extra");
        Stream<Path> more = extra == null || extra.isBlank() ? Stream.empty() : Files.list(Path.of(extra));
        return Stream.concat(bundled, more).filter(p -> p.toString().endsWith(".json")).sorted();
    }

    @ParameterizedTest
    @MethodSource("exampleFiles")
    void parsesAndRunsEveryExample(Path file) throws IOException {
        ParticleEffect effect = ParticleEffect.load(file);
        if (!file.startsWith(Path.of("src/test/resources/particles")))
            assertEquals(List.of(), effect.warnings(), file + " should use only supported Molang");
        EmitterInstance emitter = new EmitterInstance(effect);
        emitter.setFrame(0, 64, 0, 0);
        for (int i = 0; i < 100; i++) emitter.tick();
        assertTrue(emitter.totalPackets() > 0, file + " produced no packets");
    }

    @Test
    void readsComponents() {
        ParticleEffect e = effect("""
                "minecraft:emitter_local_space": {"position": true, "rotation": true},
                "minecraft:emitter_rate_steady": {"spawn_rate": "v.rate ?? 30", "max_particles": 100},
                "minecraft:emitter_lifetime_once": {"active_time": 2},
                "minecraft:emitter_shape_disc": {"radius": "variable.radius", "plane_normal": "y", "surface_only": true, "direction": "inwards"},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 0.5},
                "minecraft:particle_initial_speed": 3,
                "minecraft:particle_motion_dynamic": {"linear_acceleration": [0, -9.8, 0], "linear_drag_coefficient": 1},
                "minecraft:particle_appearance_tinting": {"color": {"interpolant": "v.particle_age / v.particle_lifetime", "gradient": {"0.0": "#FFFF0000", "1.0": "#0000FF"}}}
                """, "\"minestom\": {\"particle\": \"dust\", \"segment_ticks\": 2, \"max_packets_per_tick\": 40}");
        assertTrue(e.localSpace().position() && e.localSpace().rotation());
        assertInstanceOf(EmitterRate.Steady.class, e.rate());
        assertInstanceOf(EmitterLifetime.Once.class, e.lifetime());
        assertInstanceOf(EmitterShape.Disc.class, e.shape());
        assertTrue(e.motion().dynamic());
        assertEquals("dust", e.render().particle());
        assertEquals(2, e.render().segmentTicks());
        assertEquals(40, e.render().maxPacketsPerTick());
        assertTrue(e.variables().find("radius") >= 0);
        assertTrue(e.warnings().isEmpty(), e.warnings().toString());

        MolangContext ctx = new MolangContext(e.variables());
        double[] rgb = new double[3];
        e.tint().evaluate(ctx, rgb);
        assertArrayEquals(new double[]{1, 0, 0}, rgb, 1e-9);
    }

    @Test
    void reportsBadMolangWithComponentName() {
        Exception ex = assertThrows(RuntimeException.class, () -> effect("\"minecraft:emitter_rate_instant\": {\"num_particles\": \"1 +\"}"));
        assertTrue(ex.getMessage().contains("emitter_rate_instant"), ex.getMessage());
    }

    @Test
    void curves() {
        ParticleEffect e = effectWithCurves("""
                "variable.lin": {"type": "linear", "input": "v.t", "horizontal_range": 2, "nodes": [0, 10, 20]},
                "variable.cat": {"type": "catmull_rom", "input": "v.t", "horizontal_range": 1, "nodes": [0, 0, 1, 1]},
                "variable.bez": {"type": "bezier", "input": "v.t", "horizontal_range": 1, "nodes": [0, 0, 1, 1]},
                "variable.chain": {"type": "bezier_chain", "input": "v.t", "horizontal_range": 1,
                    "nodes": {"0.0": {"value": 0, "slope": 0}, "1.0": {"value": 4, "slope": 0}}}
                """, "\"minecraft:emitter_rate_instant\": {\"num_particles\": \"v.lin + v.cat + v.bez + v.chain\"}");
        MolangContext ctx = new MolangContext(e.variables());
        ctx.setVariable("t", 1);
        assertEquals(10, ctx.getVariable("lin"), 1e-9);  // 1/2 of the range -> middle node
        ctx.setVariable("t", 2);
        assertEquals(20, ctx.getVariable("lin"), 1e-9);
        ctx.setVariable("t", 0.5);
        assertEquals(0.5, ctx.getVariable("cat"), 1e-9);
        assertEquals(0.5, ctx.getVariable("bez"), 1e-9);
        assertEquals(2, ctx.getVariable("chain"), 1e-9);
        ctx.setVariable("t", 0.25);
        assertEquals(0.15625, ctx.getVariable("bez"), 1e-9);
        assertTrue(ctx.getVariable("chain") > 0 && ctx.getVariable("chain") < 1);
        ctx.setVariable("t", 0);
        assertEquals(0, ctx.getVariable("cat"), 1e-9);
    }

    @Test
    void legacyErrorExampleParsesWithWarning() throws IOException {
        ParticleEffect e = ParticleEffect.load(Path.of("src/test/resources/particles/error.particle.json"));
        assertFalse(e.warnings().isEmpty(), "Mth.random is not Molang and must be reported");
        assertEquals(List.of(), e.warnings().stream().filter(w -> !w.contains("mth.random")).toList());
    }
}
