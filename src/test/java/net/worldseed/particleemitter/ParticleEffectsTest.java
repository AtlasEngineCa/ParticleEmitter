package net.worldseed.particleemitter;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.Instance;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.runtime.EffectAnchor;
import net.worldseed.particleemitter.runtime.EffectHandle;
import net.worldseed.particleemitter.runtime.ParticleEffects;
import net.worldseed.particleemitter.runtime.PlayOptions;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static net.worldseed.particleemitter.TestEffects.effect;
import static org.junit.jupiter.api.Assertions.*;

/** The runtime that ticks playing effects, against a real instance. */
class ParticleEffectsTest {
    private static final ParticleEffect LOOPING = effect("""
            "minecraft:emitter_rate_steady": {"spawn_rate": 10, "max_particles": 100},
            "minecraft:emitter_lifetime_looping": {"active_time": 1}
            """);
    private static Instance instance;

    private final ParticleEffects fx = new ParticleEffects(null);

    @BeforeAll
    static void startServer() {
        MinecraftServer.init();
        instance = MinecraftServer.getInstanceManager().createInstanceContainer();
    }

    @AfterAll
    static void stopServer() {
        MinecraftServer.stopCleanly();
    }

    @Test
    void effectRunsToItsEndAndCompletesOnce() {
        ParticleEffect burst = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 4},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 0.2}
                """, "\"minestom\": {\"particle\": \"text_display\"}");
        AtomicInteger completed = new AtomicInteger();
        EffectHandle handle = fx.play(burst, instance, new Pos(0, 64, 0), PlayOptions.create().onComplete(completed::incrementAndGet));
        fx.tick();
        assertTrue(handle.isAlive());
        assertEquals(4, handle.aliveParticles());
        assertEquals(0, completed.get());

        for (int i = 0; i < 6; i++) fx.tick();
        assertFalse(handle.isAlive());
        assertEquals(1, completed.get());
        assertEquals(0, fx.activeCount());
    }

    @Test
    void effectsEndWhenStoppedTimedOutOrLeftWithoutAPlace() {
        Pos pos = new Pos(0, 64, 0);
        EffectHandle stopped = fx.play(LOOPING, instance, pos, PlayOptions.create());
        EffectHandle timed = fx.play(LOOPING, instance, pos, PlayOptions.create().timeoutTicks(3));
        EffectHandle orphan = fx.play(LOOPING, EffectAnchor.following(instance, () -> null), PlayOptions.create());
        EffectHandle left = fx.play(LOOPING, instance, pos, PlayOptions.create());
        fx.tick();
        assertFalse(orphan.isAlive());
        stopped.stop();
        for (int i = 0; i < 2; i++) fx.tick();
        assertFalse(stopped.isAlive());
        assertTrue(timed.isAlive());
        fx.tick();
        assertFalse(timed.isAlive());

        assertTrue(left.isAlive());
        fx.stopInInstance(instance);
        fx.tick();
        assertFalse(left.isAlive());
        assertEquals(0, fx.activeCount());
    }

    @Test
    void anEffectThatKeepsFailingIsStopped() {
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
        EffectHandle bad = fx.play(LOOPING, broken, PlayOptions.create());
        for (int i = 0; i < 10; i++) assertDoesNotThrow(fx::tick);
        assertFalse(bad.isAlive());
        assertEquals(0, fx.activeCount());
    }

    @Test
    void boundSubEmitterTurnsWithTheAnchor() {
        fx.register("child", ParticleEffect.parse("""
                {"particle_effect": {
                  "description": {"identifier": "test:child"},
                  "events": {"born": {"sound_effect": {"event_name": "born"}}},
                  "components": {
                    "minecraft:emitter_local_space": {"position": true, "rotation": true},
                    "minecraft:emitter_rate_instant": {"num_particles": 1},
                    "minecraft:emitter_shape_point": {"offset": [0, 0, 1]},
                    "minecraft:particle_lifetime_events": {"creation_event": "born"}
                  }}}
                """));
        ParticleEffect parent = ParticleEffect.parse("""
                {"particle_effect": {
                  "description": {"identifier": "test:parent"},
                  "events": {"spawn": {"particle_effect": {"effect": "child", "type": "emitter_bound"}}},
                  "components": {"minecraft:emitter_lifetime_events": {"creation_event": "spawn"}}}}
                """);
        List<Pos> born = new ArrayList<>();
        fx.setSoundHandler((where, sound, x, y, z, distance) -> born.add(new Pos(x, y, z)));
        fx.play(parent, EffectAnchor.following(instance, () -> new Pos(10, 64, 10), () -> 90), PlayOptions.create());
        for (int i = 0; i < 2; i++) fx.tick();
        assertEquals(9, born.getFirst().x(), 1e-9, "yaw 90 faces -X");
        assertEquals(10, born.getFirst().z(), 1e-9);
    }
}
