package net.worldseed.particleemitter.runtime;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.CachedPacket;
import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.DestroyEntitiesPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.EntityTeleportPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.worldseed.particleemitter.effect.GpuEffect;
import net.worldseed.particleemitter.effect.GpuEffect.Type;
import net.worldseed.particleemitter.render.GpuParticleAtlas;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

/**
 * Plays a {@link GpuEffect}. A burst is one text display with a character for each particle: the glyph holds the
 * motion, the character's colour the particle's seed and heading, and the display's opacity, which the client
 * interpolates, is the clock. That is three packets and a removal, whatever the number of particles.
 */
final class GpuPlayback implements EffectHandle {
    private static final System.Logger LOGGER = System.getLogger(GpuPlayback.class.getName());
    /** Characters in one display; the shader tells this many apart. */
    private static final int BURST = 64;
    private static final double PIXEL = 1 / 16.0;

    private record Due(long tick, GpuEffect.Layer layer, String glyph, int count) {
    }

    private static final class Burst {
        final int id;
        final long end;
        final List<Player> viewers;
        final boolean follows;
        final int ticks;
        final long born;
        /** How much lower the display is than what it shows. */
        final double drop;
        Point last;
        /** When the display had certainly been sent, then 0 once its clock runs. */
        long sent = -1;

        Burst(int id, long born, int ticks, List<Player> viewers, boolean follows, double drop, Point last) {
            this.id = id;
            this.born = born;
            this.ticks = ticks;
            this.end = born + ticks + 1;
            this.viewers = viewers;
            this.follows = follows;
            this.drop = drop;
            this.last = last;
        }

        /**
         * The packet that starts the clock, once it is time. The client only animates a display it has already drawn: if
         * both arrive within one of its ticks, the burst jumps to its end and is never seen. So there are two ticks
         * between them, three for what stays longer, and more while the server catches up on late ticks. The delay is
         * negative by what was waited, so nothing plays later for it.
         */
        @Nullable ServerPacket clock(long age, long now) {
            if (sent == 0 || age <= born) return null;
            if (sent == -1) sent = now;
            long waited = age - born;
            if (waited < (ticks < 40 ? 2 : 3) || now - sent < 45_000_000L * (waited > 5 ? 0 : 1)) return null;
            sent = 0;
            return new EntityMetaDataPacket(id, Map.of(
                    MetadataDef.Display.INTERPOLATION_DELAY.index(), Metadata.VarInt((int) (1 - waited)),
                    MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(ticks),
                    MetadataDef.TextDisplay.TEXT_OPACITY.index(), Metadata.Byte((byte) -1)));
        }
    }

    final EffectAnchor anchor;
    private final Key font;
    private final double scale, length, viewDistance;
    private final int timeoutTicks;
    private final @Nullable Predicate<Player> viewerFilter;
    private final List<Due> due = new ArrayList<>();
    private final List<Burst> bursts = new ArrayList<>();
    private final ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<>(), callbacks = new ConcurrentLinkedQueue<>();
    private volatile boolean stopped, done;
    private volatile long age, packets;
    private volatile int alive;
    private double yaw;
    private @Nullable Point moved;
    @Nullable Instance lastInstance;

    GpuPlayback(List<GpuEffect.Layer> layers, List<String> glyphs, GpuParticleAtlas atlas, EffectAnchor anchor, double yaw, double viewDistance, PlayOptions options, @Nullable Predicate<Player> have) {
        this.anchor = anchor;
        this.font = atlas.font();
        this.scale = options.scale;
        this.length = options.length;
        this.viewDistance = viewDistance;
        this.timeoutTicks = options.timeoutTicks;
        Predicate<Player> wanted = options.viewerFilter;
        this.viewerFilter = have == null || wanted == null ? wanted == null ? have : wanted : have.and(wanted);
        this.yaw = yaw;
        for (int l = 0; l < layers.size(); l++) {
            var layer = layers.get(l);
            for (int i = 0; i < layer.chunks(); i++) {
                int count = layer.count() * (i + 1) / layer.chunks() - layer.count() * i / layer.chunks();
                for (int left = count; left > 0; left -= BURST)
                    due.add(new Due(options.gpuDelay + Math.round((layer.start() + i * layer.interval()) * 20), layer, glyphs.get(l), Math.min(BURST, left)));
            }
        }
    }

    /** @return false when finished */
    boolean tick() {
        for (Runnable command; (command = commands.poll()) != null; ) command.run();
        Instance instance = anchor.instance();
        Point at = moved != null && anchor instanceof EffectAnchor.Fixed ? moved : anchor.position();
        if (stopped || timeoutTicks > 0 && age >= timeoutTicks || lastInstance != null && lastInstance != instance) {
            clear();
            return false;
        }
        lastInstance = instance;
        if (instance == null || at == null) due.clear(); // what is on screen plays to its end
        long now = System.nanoTime();
        for (int i = 0; i < bursts.size(); i++) {
            Burst burst = bursts.get(i);
            ServerPacket clock = burst.clock(age, now);
            if (clock != null) send(burst.viewers, List.of(clock));
            if (burst.end <= age) {
                bursts.remove(i--);
                send(burst.viewers, List.of(new DestroyEntitiesPacket(burst.id)));
            } else if (burst.follows && at != null && at.distanceSquared(burst.last) > 1e-4) {
                burst.last = at;
                send(burst.viewers, List.of(new EntityTeleportPacket(burst.id, new Pos(at.x(), at.y() - burst.drop, at.z()), Vec.ZERO, 0, false)));
            }
        }
        for (int i = 0; i < due.size(); i++) {
            if (due.get(i).tick > age) continue;
            Due next = due.remove(i--);
            spawn(next, instance, at);
        }
        age++;
        alive = bursts.size();
        return !due.isEmpty() || !bursts.isEmpty();
    }

    private void spawn(Due next, Instance instance, Point at) {
        var viewers = new ArrayList<Player>();
        for (Player player : instance.getPlayers())
            if (player.getPosition().distanceSquared(at) <= viewDistance * viewDistance && (viewerFilter == null || viewerFilter.test(player))) viewers.add(player);
        if (viewers.isEmpty()) return;
        var layer = next.layer;
        double turned = Double.isNaN(anchor.yaw()) ? yaw : anchor.yaw(), unit = scale * PIXEL, size = Math.log(scale * 4) / Math.log(2) / 4;
        Vec offset = layer.offset();
        if (length != scale) offset = offset.withZ(offset.z() * length / scale);
        Point from = at.add(turn(offset, turned).mul(unit));
        var random = ThreadLocalRandom.current();
        int bits = 0, extra, above = 0;
        if (layer.type() == Type.PARTICLES) {
            Point floor = anchor.floor();
            int high = (int) Math.clamp(Math.round((from.y() - (floor == null ? at : floor).y()) / unit), 0, 127);
            extra = (int) Math.clamp(Math.round(size * 31), 0, 31);
            above = high;
            if (layer.stretch()) high = longer(extra / 31.0);
            extra |= high >> 4 << 5;
            bits = (high & 15) << 20 | (layer.scattered() ? random.nextInt(1 << 14) : heading(layer, from, floor, turned, unit, random));
        } else {
            extra = (int) Math.clamp(Math.round(size * 255), 0, 255);
            if (layer.type() == Type.RIBBON) bits = (int) Math.floorMod(Math.round(turned / 360 * 4096), 4096L) | longer(extra / 255.0) << 17;
        }
        int first = random.nextInt(BURST), step = random.nextInt(BURST / 2) * 2 + 1;
        var letters = new ArrayList<Component>(next.count);
        for (int i = 0; i < next.count; i++)
            letters.add(Component.text(next.glyph, TextColor.color(switch (layer.type()) {
                case PARTICLES -> bits | (first + i * step & BURST - 1) << 14;
                case RIBBON -> bits | i << 12;
                case RING, PIT -> i;
            })));

        int id = Entity.generateId();
        // Just off the ground, so that a flat one does not flicker against it.
        double lift = layer.type() == Type.RING || layer.type() == Type.PIT ? 0.03 : 0;
        // The box starts at the display and goes up, so the display goes down to the lowest particle. It stays in its chunk
        // section: whether that is in sight decides about the display too. What gets lower than that has no box.
        var box = BurstBox.of(layer, 0.25 * Math.pow(2, layer.type() == Type.PARTICLES ? (extra & 31) * 4 / 31.0 : extra * 4 / 255.0) * PIXEL,
                above, length == scale ? 1 : 1.1 * length / scale);
        double y = from.y() + lift;
        boolean boxed = y - box.down() >= Math.floor(y / 16) * 16;
        double drop = boxed ? box.down() : 0;
        var look = new HashMap<Integer, Metadata.Entry<?>>();
        // Nothing of the text itself shows: the shader opens each character out from this one point.
        look.put(MetadataDef.Display.SCALE.index(), Metadata.Vector3(new Vec(1e-5, 1e-5, 1e-5)));
        if (boxed) {
            look.put(MetadataDef.Display.TRANSLATION.index(), Metadata.Vector3(new Vec(0, drop, 0)));
            look.put(MetadataDef.Display.WIDTH.index(), Metadata.Float((float) (2 * box.side())));
            look.put(MetadataDef.Display.HEIGHT.index(), Metadata.Float((float) (box.up() + drop)));
        }
        look.put(MetadataDef.Display.BRIGHTNESS_OVERRIDE.index(), Metadata.VarInt((extra & 15) << 4 | (extra >> 4) << 20));
        look.put(MetadataDef.Display.VIEW_RANGE.index(), Metadata.Float((float) Math.max(1, viewDistance / 64)));
        look.put(MetadataDef.TextDisplay.TEXT.index(), Metadata.Component(Component.empty().font(font).append(letters)));
        look.put(MetadataDef.TextDisplay.LINE_WIDTH.index(), Metadata.VarInt(100_000));
        look.put(MetadataDef.TextDisplay.BACKGROUND_COLOR.index(), Metadata.VarInt(0));
        look.put(MetadataDef.TextDisplay.TEXT_OPACITY.index(), Metadata.Byte((byte) -128));
        boolean follows = layer.type() == Type.RIBBON;
        if (follows) look.put(MetadataDef.Display.POSITION_ROTATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(1));
        send(viewers, List.of(new SpawnEntityPacket(id, UUID.randomUUID(), EntityType.TEXT_DISPLAY, new Pos(from.x(), y - drop, from.z()), 0f, 0, Vec.ZERO),
                new EntityMetaDataPacket(id, look)));
        bursts.add(new Burst(id, age, layer.ticks(), List.copyOf(viewers), follows, drop, from));
    }

    /**
     * How much longer than wide, in 7 bits: 0 for not at all, else 64 + 63 / 4 steps for each doubling.
     *
     * @param size the width as the shader gets it, 0 to 1 for a quarter to four times
     */
    private int longer(double size) {
        if (length == scale) return 0;
        return (int) Math.clamp(Math.round(64 + (Math.log(length * 4) / Math.log(2) - size * 4) * 63 / 4), 1, 127);
    }

    /** The burst's direction, folded onto a square of 127 steps a side. */
    private int heading(GpuEffect.Layer layer, Point from, @Nullable Point floor, double turned, double unit, ThreadLocalRandom random) {
        Vec d = new Vec(0, 1, 0);
        Point aim = layer.aim() == null ? null : anchor.locator(layer.aim());
        if (aim != null && aim.distanceSquared(from) > 1e-9) d = aim.sub(from).asVec().normalize();
        else if (layer.direction() != null) d = turn(layer.direction(), turned);
        else if (layer.outward() && floor != null) {
            double x = (from.x() - floor.x()) / unit, z = (from.z() - floor.z()) / unit, length = Math.max(1, Math.hypot(x, z));
            d = new Vec(x / length * 0.45, 1, z / length * 0.45).normalize();
        }
        double sum = Math.abs(d.x()) + Math.abs(d.y()) + Math.abs(d.z()), x = d.x() / sum, z = d.z() / sum;
        if (d.y() < 0) {
            double fold = (1 - Math.abs(z)) * (x < 0 ? -1 : 1);
            z = (1 - Math.abs(x)) * (z < 0 ? -1 : 1);
            x = fold;
        }
        // Rounded at random, so that a stream does not favour the steps.
        return code(x, random) | code(z, random) << 7;
    }

    private static int code(double value, ThreadLocalRandom random) {
        return (int) Math.clamp(Math.floor((value + 1) * 63 + random.nextDouble()), 0, 126);
    }

    /** From the anchor's frame, +Z forward, into the world. */
    private static Vec turn(Vec v, double yaw) {
        double a = Math.toRadians(yaw), c = Math.cos(a), s = Math.sin(a);
        return new Vec(v.x() * c - v.z() * s, v.y(), v.x() * s + v.z() * c);
    }

    private void send(List<Player> viewers, List<ServerPacket> plain) {
        packets += plain.size();
        var shared = viewers.size() < 2 ? null : plain.stream().map(CachedPacket::new).toList(); // encoded once
        for (Player player : viewers) {
            if (!player.isOnline()) continue;
            if (shared == null) plain.forEach(player::sendPacket);
            else shared.forEach(player::sendPacket);
        }
    }

    void clear() {
        due.clear();
        for (Burst burst : bursts) send(burst.viewers, List.of(new DestroyEntitiesPacket(burst.id)));
        bursts.clear();
        alive = 0;
    }

    void finish() {
        done = true;
        for (Runnable callback; (callback = callbacks.poll()) != null; ) {
            try {
                callback.run();
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR, "Particle onComplete callback failed", t);
            }
        }
    }

    // ------------------------------------------------------------------ EffectHandle

    @Override
    public void stop() {
        stopped = true;
    }

    @Override
    public void stopEmitting() {
        commands.add(due::clear);
    }

    /** Nothing to change: the client already has the whole burst. */
    @Override
    public void setVariable(String name, double value) {
    }

    @Override
    public void setPosition(Point position) {
        commands.add(() -> moved = position);
    }

    @Override
    public void setYaw(double degrees) {
        commands.add(() -> yaw = degrees);
    }

    @Override
    public void onComplete(Runnable callback) {
        if (callback == null) return;
        callbacks.add(callback);
        if (done) finish();
    }

    @Override
    public boolean isAlive() {
        return !stopped && !done;
    }

    /** Bursts on screen, each one entity. */
    @Override
    public int aliveParticles() {
        return alive;
    }

    @Override
    public long ageTicks() {
        return age;
    }

    @Override
    public long packetsSent() {
        return packets;
    }
}
