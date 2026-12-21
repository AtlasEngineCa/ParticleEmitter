package net.worldseed.particleemitter;

import net.minestom.server.particle.Particle;
import net.worldseed.particleemitter.effect.ParticleBillboard;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleEvent;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.runtime.CollisionWorld;
import net.worldseed.particleemitter.runtime.EmitterInstance;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

import static net.worldseed.particleemitter.TestEffects.effect;
import static org.junit.jupiter.api.Assertions.*;

/** Covers modern Snowstorm components: collision, kill plane, block expiration, spin, manual rate,
 *  local-space velocity, events (timeline/creation/expiration/travel/sequence/randomize), RGBA tint,
 *  billboard facing/UV/flipbook, lighting, and render parameters. */
class SnowstormParityTest {

    @Test
    void parsesAllModernSnowstormComponents() {
        ParticleEffect e = ParticleEffect.parse("""
                {
                  "format_version": "1.10.0",
                  "particle_effect": {
                    "description": {
                      "identifier": "test:full_snowstorm",
                      "basic_render_parameters": {
                        "material": "particles_blend",
                        "texture": "textures/particle/custom_spark"
                      }
                    },
                    "events": {
                      "on_hit": {
                        "sequence": [
                          {"sound_effect": {"event_name": "minecraft:block.stone.hit"}},
                          {"particle_effect": {"effect": "test:sub_spark", "type": "particle", "pre_effect_expression": "v.power = 2;"}},
                          {"expression": "v.hits = v.hits + 1;"}
                        ]
                      }
                    },
                    "components": {
                      "minecraft:emitter_local_space": {"position": false, "rotation": true, "velocity": true},
                      "minecraft:emitter_rate_manual": {"max_particles": 20},
                      "minecraft:emitter_lifetime_once": {"active_time": 5},
                      "minecraft:emitter_lifetime_events": {
                        "creation_event": "on_hit",
                        "expiration_event": ["on_hit"],
                        "timeline": {"0.5": "on_hit"},
                        "travel_distance_events": {"2.0": "on_hit"},
                        "looping_travel_distance_events": [{"distance": 1.0, "effects": ["on_hit"]}]
                      },
                      "minecraft:emitter_shape_point": {},
                      "minecraft:particle_initialization": {
                        "creation_expression": "v.born = 1;",
                        "per_update_expression": "v.age2 = v.particle_age * 2;",
                        "per_render_expression": "v.rend = 1;"
                      },
                      "minecraft:particle_lifetime_expression": {"max_lifetime": 2},
                      "minecraft:particle_lifetime_events": {
                        "creation_event": "on_hit",
                        "expiration_event": "on_hit",
                        "timeline": {"0.25": "on_hit"}
                      },
                      "minecraft:particle_expire_if_in_blocks": ["minecraft:water", "lava"],
                      "minecraft:particle_expire_if_not_in_blocks": ["minecraft:air"],
                      "minecraft:particle_kill_plane": [0, 1, 0, -5],
                      "minecraft:particle_initial_speed": 4,
                      "minecraft:particle_initial_spin": {"rotation": 30, "rotation_rate": 90},
                      "minecraft:particle_motion_dynamic": {
                        "linear_acceleration": [0, -9.8, 0],
                        "linear_drag_coefficient": 0.5,
                        "rotation_acceleration": 10,
                        "rotation_drag_coefficient": 0.2
                      },
                      "minecraft:particle_motion_collision": {
                        "enabled": 1,
                        "collision_drag": 2.0,
                        "coefficient_of_restitution": 0.6,
                        "collision_radius": 0.15,
                        "expire_on_contact": false,
                        "events": [{"event": "on_hit", "min_speed": 1.0}]
                      },
                      "minecraft:particle_appearance_billboard": {
                        "size": [0.25, 0.5],
                        "facing_camera_mode": "emitter_transform_xz",
                        "direction": {"mode": "custom_direction", "custom_direction": [0, 1, 0]},
                        "uv": {
                          "texture_width": 64,
                          "texture_height": 16,
                          "flipbook": {
                            "base_UV": [0, 0],
                            "size_UV": [16, 16],
                            "step_UV": [16, 0],
                            "frames_per_second": 8,
                            "max_frame": 4,
                            "stretch_to_lifetime": true,
                            "loop": true
                          }
                        }
                      },
                      "minecraft:particle_appearance_tinting": {
                        "color": {
                          "interpolant": "v.particle_age / v.particle_lifetime",
                          "gradient": {"0.0": "#80FF0000", "1.0": "#FF0000FF"}
                        }
                      },
                      "minecraft:particle_appearance_lighting": {}
                    }
                  }
                }
                """);

        assertEquals("test:full_snowstorm", e.identifier());
        assertEquals("particles_blend", e.renderParameters().material());
        assertEquals("textures/particle/custom_spark", e.renderParameters().texture());
        assertTrue(e.localSpace().velocity());
        assertTrue(e.lit());
        assertEquals(Set.of("minecraft:water", "minecraft:lava"), e.expireIfInBlocks());
        assertEquals(Set.of("minecraft:air"), e.expireIfNotInBlocks());
        assertNotNull(e.killPlane());
        assertNotNull(e.collision());
        assertEquals(0.6, e.collision().restitution(), 1e-9);
        assertEquals(ParticleBillboard.FacingMode.EMITTER_TRANSFORM_XZ, e.billboard().facingMode());
        assertTrue(e.billboard().uv().isFlipbook());
        assertEquals(4, e.billboard().uv().flipbook().staticFrameCount());
        assertTrue(e.events().containsKey("on_hit"));
        assertTrue(e.warnings().isEmpty(), e.warnings().toString());

        // Verify 4-channel RGBA gradient interpolation (alpha from 0x80/255 to 1.0)
        MolangContext ctx = new MolangContext(e.variables());
        ctx.setEmitter(net.worldseed.particleemitter.molang.MolangVariables.PARTICLE_AGE, 1.0);
        ctx.setEmitter(net.worldseed.particleemitter.molang.MolangVariables.PARTICLE_LIFETIME, 2.0);
        double[] rgba = new double[4];
        e.tint().evaluate(ctx, rgba);
        assertEquals(0.5, rgba[0], 1e-6);
        assertEquals(0.0, rgba[1], 1e-6);
        assertEquals(0.5, rgba[2], 1e-6);
        assertEquals((128.0 / 255.0 + 1.0) / 2.0, rgba[3], 1e-6);
    }

    @Test
    void manualRateEmitsOnDemand() {
        ParticleEffect e = effect("""
                "minecraft:emitter_rate_manual": {"max_particles": 5},
                "minecraft:emitter_lifetime_looping": {"active_time": 10},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 2}
                """);
        EmitterInstance em = new EmitterInstance(e);
        em.setFrame(0, 0, 0, 0);
        em.tick();
        assertEquals(0, em.aliveParticles());
        em.emit(3);
        em.tick();
        assertEquals(3, em.aliveParticles());
        em.emit(10); // capped by max_particles = 5
        em.tick();
        assertEquals(5, em.aliveParticles());
    }

    @Test
    void collisionBouncesFiresEventsAndExpiresOnContact() {
        ParticleEffect bounceFx = ParticleEffect.parse("""
                {
                  "format_version": "1.10.0",
                  "particle_effect": {
                    "description": {"identifier": "test:bounce", "minestom": {"particle": "text_display"}},
                    "events": {
                      "hit": {"sound_effect": {"event_name": "minecraft:block.stone.step"}}
                    },
                    "components": {
                      "minecraft:emitter_rate_instant": {"num_particles": 1},
                      "minecraft:emitter_lifetime_once": {"active_time": 0},
                      "minecraft:emitter_shape_point": {"offset": [0, 1.5, 0], "direction": [0, -1, 0]},
                      "minecraft:particle_initial_speed": 6,
                      "minecraft:particle_lifetime_expression": {"max_lifetime": 2},
                      "minecraft:particle_motion_dynamic": {"linear_acceleration": [0, -10, 0]},
                      "minecraft:particle_motion_collision": {
                        "enabled": 1,
                        "coefficient_of_restitution": 0.8,
                        "collision_radius": 0.1,
                        "expire_on_contact": false,
                        "events": [{"event": "hit", "min_speed": 1.0}]
                      }
                    }
                  }
                }
                """);
        CollisionWorld floorAtY0 = new CollisionWorld() {
            @Override
            public boolean isSolid(int x, int y, int z) {
                return y < 0;
            }

            @Override
            public @Nullable String blockId(int x, int y, int z) {
                return y < 0 ? "minecraft:stone" : "minecraft:air";
            }
        };

        List<String> sounds = new ArrayList<>();
        EmitterInstance em = new EmitterInstance(bounceFx);
        em.setCollisionWorld(floorAtY0);
        em.setEventSink(new EmitterInstance.EventSink() {
            @Override
            public void onSpawnParticle(String id, ParticleEvent.SpawnType type, double x, double y, double z,
                                        double vx, double vy, double vz, double yaw, MolangExpression pre, MolangContext src) {
            }

            @Override
            public void onPlaySound(String soundEvent, double x, double y, double z) {
                sounds.add(soundEvent);
            }
        });
        em.setFrame(0, 0, 0, 0);
        for (int i = 0; i < 15; i++) em.tickPackets();
        assertEquals(1, em.aliveParticles(), "bouncing particle stays alive");
        assertFalse(sounds.isEmpty(), "collision event should fire sound on floor impact");
        assertEquals("minecraft:block.stone.step", sounds.getFirst());

        // Expire on contact variant
        ParticleEffect expireFx = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"offset": [0, 0.5, 0], "direction": [0, -1, 0]},
                "minecraft:particle_initial_speed": 10,
                "minecraft:particle_lifetime_expression": {"max_lifetime": 5},
                "minecraft:particle_motion_collision": {"expire_on_contact": true, "collision_radius": 0.1}
                """, "\"minestom\": {\"particle\": \"text_display\"}");
        EmitterInstance em2 = new EmitterInstance(expireFx);
        em2.setCollisionWorld(floorAtY0);
        em2.setFrame(0, 0, 0, 0);
        for (int i = 0; i < 10; i++) em2.tickPackets();
        assertEquals(0, em2.aliveParticles(), "expire_on_contact must kill particle on floor hit");
    }

    @Test
    void collidingTrailIsDrawnAlongItsPath() {
        ParticleEffect fx = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"direction": [1, 0, 0]},
                "minecraft:particle_initial_speed": 2,
                "minecraft:particle_motion_collision": {"collision_radius": 0.1}
                """);
        EmitterInstance em = new EmitterInstance(fx);
        em.setFrame(0, 0, 0, 0);
        for (int i = 0; i < 5; i++) {
            var segment = em.tick().getFirst();
            assertEquals(i * 0.1, segment.x(), 1e-9);
            assertEquals((i + 1) * 0.1, ((Particle.Trail) segment.particle()).target().x(), 1e-9);
        }
    }

    @Test
    void killPlaneAndBlockExpirationKillParticles() {
        ParticleEffect planeFx = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"offset": [0, 1, 0], "direction": [0, -1, 0]},
                "minecraft:particle_initial_speed": 4,
                "minecraft:particle_lifetime_expression": {"max_lifetime": 5},
                "minecraft:particle_kill_plane": [0, 1, 0, 0]
                """, "\"minestom\": {\"particle\": \"text_display\"}");
        EmitterInstance em = new EmitterInstance(planeFx);
        em.setFrame(0, 0, 0, 0);
        for (int i = 0; i < 4; i++) em.tickPackets();
        assertEquals(1, em.aliveParticles(), "still above y=0");
        for (int i = 0; i < 5; i++) em.tickPackets();
        assertEquals(0, em.aliveParticles(), "expired after crossing y=0 plane");

        ParticleEffect waterFx = effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {"offset": [0, 0.5, 0], "direction": [0, -1, 0]},
                "minecraft:particle_initial_speed": 4,
                "minecraft:particle_lifetime_expression": {"max_lifetime": 5},
                "minecraft:particle_expire_if_in_blocks": ["water"]
                """, "\"minestom\": {\"particle\": \"text_display\"}");
        EmitterInstance emWater = new EmitterInstance(waterFx);
        emWater.setCollisionWorld(new CollisionWorld() {
            @Override
            public boolean isSolid(int x, int y, int z) {
                return false;
            }

            @Override
            public String blockId(int x, int y, int z) {
                return y < 0 ? "minecraft:water" : "minecraft:air";
            }
        });
        emWater.setFrame(0, 0, 0, 0);
        for (int i = 0; i < 10; i++) emWater.tickPackets();
        assertEquals(0, emWater.aliveParticles(), "expired upon entering water block");
    }

    @Test
    void emitterAndParticleEventsTimelineTravelAndRandomize() {
        ParticleEffect fx = ParticleEffect.parse("""
                {
                  "format_version": "1.10.0",
                  "particle_effect": {
                    "description": {"identifier": "test:events"},
                    "events": {
                      "e_create": {"sound_effect": {"event_name": "e_create"}},
                      "e_time": {"sound_effect": {"event_name": "e_time"}},
                      "e_travel": {"sound_effect": {"event_name": "e_travel"}},
                      "e_loop_travel": {"sound_effect": {"event_name": "e_loop_travel"}},
                      "e_expire": {"sound_effect": {"event_name": "e_expire"}},
                      "p_create": {"sound_effect": {"event_name": "p_create"}},
                      "p_expire": {"particle_effect": {"effect": "test:burst", "type": "particle"}},
                      "rand_ev": {
                        "randomize": [
                          {"weight": 3, "sound_effect": {"event_name": "branch_a"}},
                          {"weight": 1, "sound_effect": {"event_name": "branch_b"}}
                        ]
                      }
                    },
                    "components": {
                      "minecraft:emitter_rate_instant": {"num_particles": 1},
                      "minecraft:emitter_lifetime_once": {"active_time": 0.2},
                      "minecraft:emitter_lifetime_events": {
                        "creation_event": "e_create",
                        "expiration_event": "e_expire",
                        "timeline": {"0.1": ["e_time", "rand_ev"]},
                        "travel_distance_events": {"1.5": "e_travel"},
                        "looping_travel_distance_events": [{"distance": 1.0, "effects": ["e_loop_travel"]}]
                      },
                      "minecraft:particle_lifetime_expression": {"max_lifetime": 0.15},
                      "minecraft:particle_lifetime_events": {
                        "creation_event": "p_create",
                        "expiration_event": "p_expire"
                      }
                    }
                  }
                }
                """);
        List<String> sounds = new ArrayList<>();
        List<String> subSpawns = new ArrayList<>();
        EmitterInstance em = new EmitterInstance(fx, Map.of(), 1, null, null, fx.render(), true, new SplittableRandom(123));
        em.setEventSink(new EmitterInstance.EventSink() {
            @Override
            public void onSpawnParticle(String id, ParticleEvent.SpawnType type, double x, double y, double z,
                                        double vx, double vy, double vz, double yaw, MolangExpression pre, MolangContext src) {
                subSpawns.add(id + ":" + type);
            }

            @Override
            public void onPlaySound(String soundEvent, double x, double y, double z) {
                sounds.add(soundEvent);
            }
        });
        for (int i = 0; i < 15; i++) {
            em.setFrame(i * 0.5, 0, 0, 0);
            em.tickPackets();
        }
        assertTrue(em.isFinished());
        assertTrue(sounds.contains("e_create"));
        assertTrue(sounds.contains("p_create"));
        assertTrue(sounds.contains("e_time"));
        assertTrue(sounds.contains("e_travel"));
        assertTrue(sounds.contains("e_loop_travel"));
        assertTrue(sounds.contains("e_expire"));
        assertTrue(sounds.contains("branch_a") || sounds.contains("branch_b"));
        assertEquals(List.of("test:burst:PARTICLE"), subSpawns);
    }

    @Test
    void localSpaceVelocityInheritsEmitterSpeed() {
        ParticleEffect fx = effect("""
                "minecraft:emitter_local_space": {"position": false, "rotation": false, "velocity": true},
                "minecraft:emitter_rate_instant": {"num_particles": 1},
                "minecraft:emitter_lifetime_once": {"active_time": 0},
                "minecraft:emitter_shape_point": {},
                "minecraft:particle_initial_speed": 0,
                "minecraft:particle_lifetime_expression": {"max_lifetime": 1}
                """, "\"minestom\": {\"particle\": \"end_rod\"}");
        EmitterInstance em = new EmitterInstance(fx);
        em.setFrame(0, 0, 0, 0);
        em.setFrame(1.0, 0, 0, 0); // +1 block in 1 tick = +20 blocks/s = +1.0 block/tick
        var packets = em.tick();
        assertEquals(1, packets.size());
        assertEquals(1.0, packets.getFirst().maxSpeedX() * packets.getFirst().offsetX(), 1e-5);
    }
}
