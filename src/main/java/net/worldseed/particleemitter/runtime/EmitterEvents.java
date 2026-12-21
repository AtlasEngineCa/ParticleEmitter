package net.worldseed.particleemitter.runtime;

import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleEvent;
import net.worldseed.particleemitter.molang.MolangContext;

import java.util.List;
import java.util.NavigableMap;

/** Fires an effect's Snowstorm events, at the emitter or at one of its particles. */
final class EmitterEvents {
    private final ParticleEffect effect;
    private final MolangContext ctx;
    private final EmitterFrame frame;
    /** Distance at which each looping travel event fires next. */
    private final double[] loopingTravelNext;
    private final double[] pos = new double[3];
    private double travelDistance;
    EmitterInstance.EventSink sink = EmitterInstance.EventSink.NO_OP;

    EmitterEvents(ParticleEffect effect, MolangContext ctx, EmitterFrame frame) {
        this.effect = effect;
        this.ctx = ctx;
        this.frame = frame;
        this.loopingTravelNext = effect.emitterEvents().loopingTravelDistanceEvents().stream()
                .mapToDouble(ParticleEvent.LoopingTravelEvent::distance).toArray();
    }

    void fire(List<String> names) {
        for (String name : names) run(effect.events().get(name), frame.x, frame.y, frame.z, 0, 0, 0);
    }

    void fire(List<String> names, SimParticle p) {
        if (names.isEmpty()) return;
        frame.toWorld(p, pos);
        double x = pos[0], y = pos[1], z = pos[2];
        for (String name : names) run(effect.events().get(name), x, y, z, p.vx, p.vy, p.vz);
    }

    /** Fires the emitter timeline's events after {@code from} up to {@code to} seconds. */
    void fireTimeline(double from, double to) {
        for (List<String> names : between(effect.emitterEvents().timeline(), from, to)) fire(names);
    }

    /** Fires the particle timeline's events after {@code from} up to {@code to} seconds. */
    void fireTimeline(double from, double to, SimParticle p) {
        for (List<String> names : between(effect.particleEvents().timeline(), from, to)) fire(names, p);
    }

    private static Iterable<List<String>> between(NavigableMap<Double, List<String>> timeline, double from, double to) {
        return timeline.isEmpty() ? List.of() : timeline.subMap(from, false, to + 1e-9, true).values();
    }

    void travelled(double distance) {
        double before = travelDistance;
        travelDistance += distance;
        var once = effect.emitterEvents().travelDistanceEvents();
        if (!once.isEmpty()) once.subMap(before, false, travelDistance, true).values().forEach(this::fire);

        var looping = effect.emitterEvents().loopingTravelDistanceEvents();
        for (int i = 0; i < looping.size(); i++) {
            var event = looping.get(i);
            int guard = 0;
            while (travelDistance >= loopingTravelNext[i] - 1e-9 && guard++ < 64) {
                loopingTravelNext[i] += event.distance();
                fire(event.events());
            }
        }
    }

    private void run(ParticleEvent.Action action, double x, double y, double z, double vx, double vy, double vz) {
        switch (action) {
            case null -> { // an event name the file does not define
            }
            case ParticleEvent.Action.RunExpression expr -> expr.expression().evaluate(ctx);
            case ParticleEvent.Action.PlaySound sound -> sink.onPlaySound(sound.soundEvent(), x, y, z);
            case ParticleEvent.Action.SpawnParticle spawn -> sink.onSpawnParticle(spawn.effect(), spawn.type(),
                    x, y, z, vx, vy, vz, frame.yaw, spawn.preEffectExpression(), ctx);
            case ParticleEvent.Action.Sequence seq -> {
                for (ParticleEvent.Action child : seq.actions()) run(child, x, y, z, vx, vy, vz);
            }
            case ParticleEvent.Action.Randomize random -> run(pick(random.options()), x, y, z, vx, vy, vz);
        }
    }

    /** A weighted random choice, or null if no option has any weight. */
    private ParticleEvent.Action pick(List<ParticleEvent.Action.WeightedOption> options) {
        double total = 0;
        for (var option : options) total += option.weight();
        if (total <= 0) return null;
        double left = ctx.random().nextDouble() * total;
        for (var option : options) {
            left -= option.weight();
            if (left <= 0) return option.action();
        }
        return options.getLast().action();
    }
}
