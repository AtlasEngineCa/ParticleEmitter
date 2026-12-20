package net.worldseed.particleemitter;

import net.minestom.server.coordinate.Point;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.runtime.EffectAnchor;
import net.worldseed.particleemitter.runtime.EffectHandle;
import net.worldseed.particleemitter.runtime.EmitterInstance;
import net.worldseed.particleemitter.runtime.ParticleEffects;
import net.worldseed.particleemitter.runtime.PlayOptions;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import static net.worldseed.particleemitter.TestEffects.effect;
import static org.junit.jupiter.api.Assertions.*;

class EmitterTest {
    private static EmitterInstance emitter(ParticleEffect e, Map<String, Double> vars) {
        EmitterInstance em = new EmitterInstance(e, vars, 1, null, null, e.render(), true, new SplittableRandom(7));
        em.setFrame(0, 0, 0, 0);
        return em;
    }

    private static List<List<ParticlePacket>> run(EmitterInstance em, int ticks) {
        List<List<ParticlePacket>> out = new ArrayList<>();
        for (int i = 0; i < ticks; i++) out.add(em.tick());
        return out;
    }

    private static Particle.Trail trail(ParticlePacket p) {
        return assertInstanceOf(Particle.Trail.class, p.particle());
    }

    @Test
    void steadyRateIsParticlesPerSecondSpreadOverTicks() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_steady": {"spawn_rate": 30, "max_particles": 1000},
                "minecraft:emitter_lifetime_once": {"active_time": 2},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 5}
                """);
        EmitterInstance em = emitter(e, Map.of());
        long before = 0;
        for (int i = 0; i < 40; i++) {
            em.tick();
            long spawnedThisTick = em.spawnedParticles() - before;
            before = em.spawnedParticles();
            // 1.5 particles per tick -> alternating 1 and 2, never bunched up
            assertTrue(spawnedThisTick == 1 || spawnedThisTick == 2, "tick " + i + ": " + spawnedThisTick);
        }
        assertEquals(60, em.spawnedParticles(), "30/s for 2 s");
    }

    @Test
    void highSteadyRateEmitsManyPerTick() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_steady": {"spawn_rate": 400, "max_particles": 10000},
                "minecraft:emitter_lifetime_once": {"active_time": 1},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 0.2}
                """);
        EmitterInstance em = emitter(e, Map.of());
        var ticks = run(em, 20);
        assertEquals(20, ticks.getFirst().size());
        assertEquals(400, em.spawnedParticles());
    }

    @Test
    void steadyRespectsMaxParticles() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_steady": {"spawn_rate": 200, "max_particles": 15},
                "minecraft:emitter_lifetime_looping": {"active_time": 10},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 3}
                """);
        EmitterInstance em = emitter(e, Map.of());
        run(em, 20);
        assertEquals(15, em.aliveParticles());
    }

    @Test
    void instantIsOneBurstAndOnceFinishesWhenParticlesDie() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 25},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 0.5}
                """);
        EmitterInstance em = emitter(e, Map.of());
        var first = em.tick();
        assertEquals(25, first.size());
        assertEquals(25, em.spawnedParticles());
        int t = 1;
        while (!em.isFinished() && t < 100) {
            em.tick();
            t++;
        }
        assertTrue(em.isFinished());
        assertEquals(25, em.spawnedParticles());
        assertEquals(11, t, "0.5 s particle lifetime = visible for ticks 0..9, removed on tick 10");
    }

    @Test
    void loopingRefiresInstantBurst() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 4},
                "minecraft:emitter_lifetime_looping": {"active_time": 0.5, "sleep_time": 0.5},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 0.1}
                """);
        EmitterInstance em = emitter(e, Map.of());
        run(em, 41);
        assertEquals(12, em.spawnedParticles(), "bursts at t=0, 1 s and 2 s");
    }

    @Test
    void packetBudgetCapsAnEffect() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 500},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """, "\"minestom\": {\"max_packets_per_tick\": 64}");
        EmitterInstance em = emitter(e, Map.of());
        var ticks = run(em, 30);
        for (var t : ticks) assertTrue(t.size() <= 64);
        assertEquals(64, ticks.getFirst().size());
        assertEquals(436, em.droppedSpawns());
    }

    @Test
    void variablesDriveShapeSize() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 50},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_disc": {"radius": "variable.radius", "surface_only": true},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """);
        for (double radius : new double[]{1.5, 4}) {
            EmitterInstance em = emitter(e, Map.of("radius", radius));
            for (ParticlePacket p : em.tick()) {
                assertEquals(radius, Math.hypot(p.x(), p.z()), 1e-6);
                assertEquals(0, p.y(), 1e-9);
            }
        }
    }

    @Test
    void movingTrailIsAChainOfExactSegments() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"direction": [1, 0, 0]},
                "minecraft:particle_initial_speed": 2,
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """);
        EmitterInstance em = emitter(e, Map.of());
        var ticks = run(em, 25);
        List<ParticlePacket> all = ticks.stream().flatMap(List::stream).toList();
        // 20 ticks of life, 3-tick segments -> 7 segments (3+3+3+3+3+3+2)
        assertEquals(7, all.size());
        double x = 0;
        for (ParticlePacket p : all) {
            Particle.Trail t = trail(p);
            assertEquals(x, p.x(), 1e-9, "segment starts where the previous one ended");
            int ticksMoved = t.duration() - 1;
            x += 2 * 0.05 * ticksMoved;
            assertEquals(x, t.target().x(), 1e-9);
            assertEquals(0, p.particleCount(), "count 0 = exact position, no spread");
        }
        assertEquals(2, x, 1e-9, "2 blocks/s for 1 s");
        assertEquals(3, ticks.get(3).size() + ticks.get(0).size() + ticks.get(6).size());
    }

    @Test
    void stillTrailIsRedrawnOnlyEveryRefresh() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 10},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """, "\"minestom\": {\"refresh_ticks\": 10}");
        EmitterInstance em = emitter(e, Map.of());
        run(em, 30);
        assertEquals(20, em.totalPackets(), "drawn at tick 0 and 10");
    }

    @Test
    void gravityCurvesThePath() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"direction": [0, 1, 0]},
                "minecraft:particle_initial_speed": 5,
                "minecraft:particle_motion_dynamic": {"linear_acceleration": [0, -10, 0]},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """, "\"minestom\": {\"segment_ticks\": 1}");
        EmitterInstance em = emitter(e, Map.of());
        double maxY = 0, lastY = 0;
        for (var t : run(em, 20)) {
            for (var p : t) {
                lastY = trail(p).target().y();
                maxY = Math.max(maxY, lastY);
            }
        }
        assertTrue(maxY > 1.1 && maxY < 1.4, "apex ~1.25: " + maxY);
        assertTrue(Math.abs(lastY) < 0.3, "lands back near 0: " + lastY);
    }

    @Test
    void yawRotatesLocalSpaceWhenRotationIsLocal() {
        String comps = """
                "minecraft:emitter_local_space": {"position": true, "rotation": %s},
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"offset": [0, 0, 1]},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """;
        EmitterInstance rotated = emitter(effect(comps.formatted("true")), Map.of());
        rotated.setFrame(10, 5, 10, 90);
        ParticlePacket p = rotated.tick().getFirst();
        assertEquals(9, p.x(), 1e-9, "yaw 90 faces -X");
        assertEquals(10, p.z(), 1e-9);

        EmitterInstance fixed = emitter(effect(comps.formatted("false")), Map.of());
        fixed.setFrame(10, 5, 10, 90);
        ParticlePacket q = fixed.tick().getFirst();
        assertEquals(10, q.x(), 1e-9);
        assertEquals(11, q.z(), 1e-9);
    }

    @Test
    void yawIsExposedAsVariable() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"offset": ["-math.sin(variable.yaw) * 2", 0, "math.cos(variable.yaw) * 2"]},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """);
        EmitterInstance em = emitter(e, Map.of());
        em.setFrame(0, 0, 0, 90);
        ParticlePacket p = em.tick().getFirst();
        assertEquals(-2, p.x(), 1e-9);
        assertEquals(0, p.z(), 1e-9);
    }

    @Test
    void localPositionFollowsTheEmitter() {
        ParticleEffect e = effect("""
                "minecraft:emitter_local_space": {"position": true},
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 2}
                """, "\"minestom\": {\"segment_ticks\": 2}");
        EmitterInstance em = emitter(e, Map.of());
        double z = 0;
        List<ParticlePacket> packets = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            em.setFrame(0, 0, z, 0);
            packets.addAll(em.tick());
            z += 0.5;
        }
        ParticlePacket last = packets.getLast();
        assertTrue(last.z() > 3, "particle moved with the emitter: " + last.z());
        assertTrue(trail(last).target().z() > last.z(), "segment extrapolates the emitter's motion");
    }

    @Test
    void worldSpaceParticlesStayBehind() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_steady": {"spawn_rate": 20, "max_particles": 100},
                "minecraft:emitter_lifetime_looping": {"active_time": 10},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """);
        EmitterInstance em = emitter(e, Map.of());
        List<Double> spawnZ = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            em.setFrame(0, 0, i, 0);
            for (var p : em.tick()) spawnZ.add(p.z());
        }
        for (int i = 0; i < 10; i++) assertEquals(i, spawnZ.get(i), 1e-9);
    }

    @Test
    void parametricMotionReadsLiveVariables() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_motion_parametric": {"relative_position": ["variable.radius * (1 - variable.progress)", 0, 0]},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 2}
                """, "\"minestom\": {\"segment_ticks\": 1}");
        EmitterInstance em = emitter(e, Map.of("radius", 4.0, "progress", 0.0));
        ParticlePacket first = em.tick().getFirst();
        assertEquals(4, first.x(), 1e-9);
        em.setVariable("progress", 0.5);
        ParticlePacket next = em.tick().getFirst();
        assertEquals(2, trail(next).target().x(), 1e-9);
    }

    @Test
    void colourOverrideReplacesTintOrFlowsThroughVariables() {
        String plain = """
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_appearance_tinting": {"color": [1, 1, 1, 1]}
                """;
        ParticleEffect e = effect(plain);
        EmitterInstance em = new EmitterInstance(e, Map.of(), 1, new double[]{1, 0, 0}, null, e.render(), true, new SplittableRandom());
        var color = trail(em.tick().getFirst()).color();
        assertEquals(255, color.red());
        assertEquals(0, color.green());

        ParticleEffect v = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_appearance_tinting": {"color": ["variable.color_r * 0.5", "variable.color_g ?? 1", 0, 1]}
                """);
        EmitterInstance em2 = new EmitterInstance(v, Map.of(), 1, new double[]{1, 0.2, 0}, null, v.render(), true, new SplittableRandom());
        var c2 = trail(em2.tick().getFirst()).color();
        assertEquals(128, c2.red());
        assertEquals(51, c2.green());
    }

    @Test
    void oneShotParticlesCarryExactVelocity() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"direction": [0, 0, 1]},
                "minecraft:particle_initial_speed": 4
                """, "\"minestom\": {\"particle\": \"end_rod\"}");
        EmitterInstance em = emitter(e, Map.of());
        ParticlePacket p = em.tick().getFirst();
        assertEquals(Particle.END_ROD.key(), p.particle().key());
        assertEquals(0, p.particleCount());
        // velocity = maxSpeed * dist per axis, in blocks/tick
        assertEquals(0.2, p.maxSpeedZ() * p.offsetZ(), 1e-6);
        assertEquals(0, p.maxSpeedX() * p.offsetX(), 1e-9);
    }

    @Test
    void dustBackendUsesBillboardSize() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_appearance_billboard": {"size": ["variable.size ?? 0.15", 0.15]}
                """);
        EmitterInstance em = new EmitterInstance(e, Map.of("size", 0.2), 1, null, ParticleBackend.of("dust"), e.render(), true, new SplittableRandom());
        Particle.Dust dust = assertInstanceOf(Particle.Dust.class, em.tick().getFirst().particle());
        assertEquals(2.0f, dust.scale(), 1e-6);
    }

    @Test
    void altParticleIsChosenPerParticle() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 200},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": "v.edge = v.particle_random_1 < 0.25; return 1;"}
                """, "\"minestom\": {\"particle\": \"trail\", \"alt_particle\": \"dust\", \"alt_when\": \"v.edge\", \"max_packets_per_tick\": 500}");
        EmitterInstance em = emitter(e, Map.of());
        List<ParticlePacket> packets = em.tick();
        long dust = packets.stream().filter(p -> p.particle() instanceof Particle.Dust).count();
        long trail = packets.stream().filter(p -> p.particle() instanceof Particle.Trail).count();
        assertEquals(200, dust + trail);
        assertTrue(dust > 25 && dust < 75, "about a quarter dust: " + dust);
    }

    @Test
    void runtimeSurvivesExceptionsAndStopsFailingEffects() {
        ParticleEffects fx = new ParticleEffects(null);
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_steady": {"spawn_rate": 10, "max_particles": 100},
                "minecraft:emitter_lifetime_looping": {"active_time": 1}
                """);
        EffectAnchor broken = new EffectAnchor() {
            @Override
            public @Nullable Instance instance() {
                throw new IllegalStateException("boom");
            }

            @Override
            public @Nullable Point position() {
                return null;
            }
        };
        EffectHandle bad = fx.play(e, broken, PlayOptions.create());
        for (int i = 0; i < 10; i++) assertDoesNotThrow(fx::tick);
        assertFalse(bad.isAlive());
        assertEquals(0, fx.activeCount());
    }

    @Test
    void handleStopAndVariables() {
        ParticleEffects fx = new ParticleEffects(null);
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_steady": {"spawn_rate": 10, "max_particles": 100},
                "minecraft:emitter_lifetime_looping": {"active_time": 1}
                """);
        EffectAnchor nowhere = EffectAnchor.following(null, () -> null);
        EffectHandle h = fx.play(e, nowhere, PlayOptions.create());
        fx.tick();
        assertFalse(h.isAlive(), "anchor without instance ends the effect");

        EffectHandle timed = fx.play(e, new EffectAnchor.Fixed(null, null), PlayOptions.create().timeoutTicks(3));
        timed.stop();
        fx.tick();
        assertFalse(timed.isAlive());
        assertEquals(0, fx.activeCount());
    }

    @Test
    void settingsClamp() {
        RenderSettings s = new RenderSettings("trail", 0, -1, 0, 0, 10);
        assertEquals(1, s.segmentTicks());
        assertEquals(1, s.refreshTicks());
        assertEquals(1, s.maxPacketsPerTick());
    }

    @Test
    void particleEffectsRuntimePlaysTicksCompletesAndStopsInInstance() {
        net.minestom.server.MinecraftServer.init();
        try {
            var instance = net.minestom.server.MinecraftServer.getInstanceManager().createInstanceContainer();
            ParticleEffects fx = new ParticleEffects(null);
            ParticleEffect e = effect("""
                    "minecraft:emitter_rate_instant": {"num_particles": 4},
                    "minecraft:emitter_lifetime_once": {"active_time": 0},
                    "minecraft:particle_lifetime_expression": {"max_lifetime": 0.2}
                    """, "\"minestom\": {\"particle\": \"text_display\"}");
            fx.register("burst", e);

            var completed = new java.util.concurrent.atomic.AtomicBoolean();
            EffectHandle handle = fx.play("burst", instance, new net.minestom.server.coordinate.Pos(0, 64, 0),
                    PlayOptions.create().onComplete(() -> completed.set(true)));
            fx.tick();
            assertTrue(handle.isAlive(), "effect must stay alive on first tick in a real instance");
            assertEquals(4, handle.aliveParticles());
            assertFalse(completed.get());

            for (int i = 0; i < 6; i++) fx.tick();
            assertFalse(handle.isAlive(), "effect finishes after particle lifetime");
            assertTrue(completed.get(), "onComplete callback must fire on finish");
            assertEquals(0, fx.activeCount());

            // Test stopInInstance
            EffectHandle loop = fx.play(effect("""
                    "minecraft:emitter_rate_steady": {"spawn_rate": 10, "max_particles": 20},
                    "minecraft:emitter_lifetime_looping": {"active_time": 10},
                    "minecraft:particle_lifetime_expression": {"max_lifetime": 2}
                    """), instance, new net.minestom.server.coordinate.Pos(0, 64, 0), PlayOptions.create());
            fx.tick();
            assertTrue(loop.isAlive());
            fx.stopInInstance(instance);
            fx.tick();
            assertFalse(loop.isAlive());
            assertEquals(0, fx.activeCount());
        } finally {
            net.minestom.server.MinecraftServer.stopCleanly();
        }
    }
}
