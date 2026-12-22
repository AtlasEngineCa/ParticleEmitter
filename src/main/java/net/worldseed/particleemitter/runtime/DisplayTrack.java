package net.worldseed.particleemitter.runtime;

import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Metadata;
import net.worldseed.particleemitter.render.TextDisplayRenderer;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.UUID;

/** A particle's TextDisplay: the steps planned for it, and what its viewers hold. Times are ticks of the particle's life. */
final class DisplayTrack {
    record Move(int start, int end, double x, double y, double z) {
    }

    /**
     * @param ticks   how long the client takes over it; 0 to show it at once
     * @param changes what differs from the look before
     */
    record Look(int start, int ticks, Map<Integer, Metadata.Entry<?>> appearance, Map<Integer, Metadata.Entry<?>> changes) {
    }

    final int id = Entity.generateId();
    final UUID uuid = UUID.randomUUID();
    final ArrayDeque<Move> moves = new ArrayDeque<>(4);
    final ArrayDeque<Look> looks = new ArrayDeque<>(4);
    /** When the plan runs out. */
    int plannedTo;
    /** Where the last planned move ends. */
    double x, y, z;
    /** How the last planned look ends. */
    private Map<Integer, Metadata.Entry<?>> planned = Map.of();

    /** The appearance and the interpolation times the viewers hold, so a step sends only what changes. */
    Map<Integer, Metadata.Entry<?>> appearance = Map.of();
    int lookTicks, moveTicks;
    /** The move under way, and where it began. */
    Move move;
    double fromX, fromY, fromZ;

    DisplayTrack(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.move = new Move(0, 0, x, y, z);
    }

    /** Sets off on a move, {@code now} or a little late. */
    void begin(Move next, int now) {
        fromX = move.x();
        fromY = move.y();
        fromZ = move.z();
        move = new Move(now, Math.max(now + 1, next.end()), next.x(), next.y(), next.z());
    }

    /** What the display is spawned with. */
    void spawn(Map<Integer, Metadata.Entry<?>> look) {
        appearance = planned = look;
    }

    void addMove(int start, int end, double toX, double toY, double toZ) {
        double dx = toX - x, dy = toY - y, dz = toZ - z;
        if (dx * dx + dy * dy + dz * dz <= 1e-8) return;
        x = toX;
        y = toY;
        z = toZ;
        moves.add(new Move(start, end, toX, toY, toZ));
    }

    void addLook(int start, int ticks, Map<Integer, Metadata.Entry<?>> look) {
        Map<Integer, Metadata.Entry<?>> changes = TextDisplayRenderer.changes(look, planned);
        if (changes.isEmpty()) return;
        planned = look;
        looks.add(new Look(start, ticks, look, changes));
    }

    /** The next tick with something to do, from {@code now} on. */
    int next(int life) {
        int next = plannedTo < life ? plannedTo : SimParticle.NEVER;
        if (!moves.isEmpty()) next = Math.min(next, moves.peek().start());
        if (!looks.isEmpty()) next = Math.min(next, looks.peek().start());
        return next;
    }
}
