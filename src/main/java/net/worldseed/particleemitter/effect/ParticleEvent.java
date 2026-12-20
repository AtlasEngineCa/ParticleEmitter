package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangExpression;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Snowstorm event actions ({@code particle_effect.events}) and lifetime/travel event hooks
 * ({@code minecraft:emitter_lifetime_events} and {@code minecraft:particle_lifetime_events}).
 */
public final class ParticleEvent {
    private ParticleEvent() {
    }

    public enum SpawnType {
        EMITTER,
        EMITTER_BOUND,
        PARTICLE,
        PARTICLE_WITH_VELOCITY;

        public static SpawnType of(@Nullable String raw) {
            if (raw == null || raw.isBlank()) return EMITTER;
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "emitter_bound" -> EMITTER_BOUND;
                case "particle" -> PARTICLE;
                case "particle_with_velocity" -> PARTICLE_WITH_VELOCITY;
                default -> EMITTER;
            };
        }
    }

    public sealed interface Action {
        record SpawnParticle(String effect, SpawnType type, @Nullable MolangExpression preEffectExpression) implements Action {
        }

        record PlaySound(String soundEvent) implements Action {
        }

        record RunExpression(MolangExpression expression) implements Action {
        }

        record Sequence(List<Action> actions) implements Action {
            public Sequence {
                actions = List.copyOf(actions);
            }
        }

        record WeightedOption(double weight, Action action) {
        }

        record Randomize(List<WeightedOption> options) implements Action {
            public Randomize {
                options = List.copyOf(options);
            }
        }
    }

    public record LoopingTravelEvent(double distance, List<String> events) {
        public LoopingTravelEvent {
            events = List.copyOf(events);
        }
    }

    public record EmitterEvents(
            List<String> creationEvents,
            List<String> expirationEvents,
            NavigableMap<Double, List<String>> timeline,
            NavigableMap<Double, List<String>> travelDistanceEvents,
            List<LoopingTravelEvent> loopingTravelDistanceEvents
    ) {
        public static final EmitterEvents EMPTY = new EmitterEvents(
                List.of(), List.of(), Collections.emptyNavigableMap(), Collections.emptyNavigableMap(), List.of());

        public EmitterEvents {
            creationEvents = List.copyOf(creationEvents);
            expirationEvents = List.copyOf(expirationEvents);
            timeline = copyNavigable(timeline);
            travelDistanceEvents = copyNavigable(travelDistanceEvents);
            loopingTravelDistanceEvents = List.copyOf(loopingTravelDistanceEvents);
        }

        public boolean isEmpty() {
            return creationEvents.isEmpty() && expirationEvents.isEmpty() && timeline.isEmpty()
                    && travelDistanceEvents.isEmpty() && loopingTravelDistanceEvents.isEmpty();
        }
    }

    public record ParticleEvents(
            List<String> creationEvents,
            List<String> expirationEvents,
            NavigableMap<Double, List<String>> timeline
    ) {
        public static final ParticleEvents EMPTY = new ParticleEvents(
                List.of(), List.of(), Collections.emptyNavigableMap());

        public ParticleEvents {
            creationEvents = List.copyOf(creationEvents);
            expirationEvents = List.copyOf(expirationEvents);
            timeline = copyNavigable(timeline);
        }

        public boolean isEmpty() {
            return creationEvents.isEmpty() && expirationEvents.isEmpty() && timeline.isEmpty();
        }
    }

    private static NavigableMap<Double, List<String>> copyNavigable(NavigableMap<Double, List<String>> map) {
        if (map.isEmpty()) return Collections.emptyNavigableMap();
        TreeMap<Double, List<String>> copy = new TreeMap<>();
        map.forEach((k, v) -> copy.put(k, List.copyOf(v)));
        return Collections.unmodifiableNavigableMap(copy);
    }
}
