package net.worldseed.particleemitter;

import com.sun.management.ThreadMXBean;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.PacketVanilla;
import net.minestom.server.network.packet.PacketWriting;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.DestroyEntitiesPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.EntityPositionSyncPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import net.worldseed.particleemitter.runtime.EffectAnchor;
import net.worldseed.particleemitter.runtime.EmitterInstance;
import net.worldseed.particleemitter.runtime.ParticleEffects;
import net.worldseed.particleemitter.runtime.PlayOptions;

import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Plays a battle's worth of effects to counting viewers, then measures how far what a client shows
 * is from the simulation. {@code ./gradlew benchmark}; it uses only the public API, so it also runs
 * against an older build of the library.
 */
final class ParticleBenchmark {
    /** How much goes on at once; at 9 there are about as many displays as in a battle of 400 models. */
    private static final int CROWD = Integer.getInteger("crowd", 9);
    private static final int WARMUP = 4000, TICKS = 2000;
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    /** Where the client draws the middle of an unscaled 8 pixel glyph, in blocks from the display's origin. */
    private static Vec centre = new Vec(0.0125, 0.125, 0);

    public static void main(String[] args) throws Exception {
        MinecraftServer.init();
        ParticleFontAtlas atlas = atlas();
        load(atlas, 1);
        load(atlas, 4);
        fidelity(atlas);
        MinecraftServer.stopCleanly();
        System.exit(0);
    }

    static ParticleFontAtlas atlas() {
        var builder = BattleEffects.atlas();
        try { // builds before centred sprites do not have this
            builder.getClass().getMethod("centered", boolean.class).invoke(builder, !Boolean.getBoolean("legacyAtlas"));
            if (!Boolean.getBoolean("legacyAtlas")) centre = new Vec(0.0125, 0, 0);
        } catch (ReflectiveOperationException ignored) {
        }
        return builder.build();
    }

    // ------------------------------------------------------------------ load

    private static void load(ParticleFontAtlas atlas, int viewers) {
        Instance instance = MinecraftServer.getInstanceManager().createInstanceContainer();
        List<SendablePacket> received = new ArrayList<>();
        List<Player> players = new ArrayList<>();
        for (int i = 0; i < viewers; i++) players.add(viewer(instance, i == 0 ? received : null));
        ParticleEffects fx = new ParticleEffects(null);
        PlayOptions options = PlayOptions.create().textDisplay().fontAtlas(atlas).timeoutTicks(0);
        if (Integer.getInteger("thin") != null) options.thinBeyond(Integer.getInteger("thin"));
        Random random = new Random(42);
        long[] now = {0};

        for (int i = 0; i < 3 * CROWD; i++) fx.play(BattleEffects.CHIMNEY, instance, place(random), options);
        for (int i = 0; i < CROWD; i++) fx.play(BattleEffects.MOTES, instance, new Pos(0, 66, 0), options);
        for (int i = 0; i < 2 * CROWD; i++) {
            double phase = i;
            fx.play(BattleEffects.FLAME, EffectAnchor.following(instance, () ->
                    new Pos(20 * Math.cos(now[0] * 0.03 + phase), 74, 20 * Math.sin(now[0] * 0.03 + phase))), options);
        }

        Map<String, Integer> counts = new TreeMap<>();
        NetworkBuffer buffer = NetworkBuffer.resizableBuffer(1 << 20, MinecraftServer.process());
        long serverNanos = 0, encodeNanos = 0, allocated = 0, bytes = 0, alive = 0, packets = 0;
        long[] tickNanos = new long[TICKS];
        int peak = 0, live = 0, peakPackets = 0;
        for (int t = 0; t < WARMUP + TICKS; t++, now[0]++) {
            for (int i = 0; i < CROWD; i++) {
                int beat = t + i * 7;
                play(fx, instance, BattleEffects.CLASH, random, options);
                if (beat % 5 == 0) play(fx, instance, BattleEffects.PUFF, random, options);
                if (beat % 20 == 0) {
                    Pos at = place(random);
                    for (ParticleEffect layer : BattleEffects.IMPACT) fx.play(layer, instance, at, options);
                    if (beat % 40 == 0) fx.play(BattleEffects.DUST_RING, instance, at, options);
                }
                if (beat % 100 == 0) play(fx, instance, BattleEffects.BREATH, random, options);
                if (beat % 200 == 0) play(fx, instance, BattleEffects.HELIX, random, options);
            }

            received.clear();
            long heap = THREADS.getCurrentThreadAllocatedBytes(), start = System.nanoTime();
            fx.tick();
            long nanos = System.nanoTime() - start;
            heap = THREADS.getCurrentThreadAllocatedBytes() - heap;

            for (SendablePacket packet : received) {
                switch (plain(packet)) {
                    case SpawnEntityPacket _ -> live++;
                    case DestroyEntitiesPacket gone -> live -= gone.entityIds().size();
                    default -> {
                    }
                }
            }
            if (t < WARMUP) continue;
            serverNanos += nanos;
            tickNanos[t - WARMUP] = nanos;
            allocated += heap;
            alive += live;
            peak = Math.max(peak, live);
            packets += received.size();
            peakPackets = Math.max(peakPackets, received.size());
            for (SendablePacket packet : received) counts.merge(plain(packet).getClass().getSimpleName(), 1, Integer::sum);
            start = System.nanoTime();
            for (SendablePacket packet : received) {
                buffer.clear();
                PacketWriting.writeFramedPacket(buffer, PacketVanilla.SERVER_PACKET_PARSER, ConnectionState.PLAY, plain(packet), 256);
                bytes += buffer.writeIndex();
            }
            encodeNanos += System.nanoTime() - start;
        }
        fx.close();
        players.forEach(Player::remove);
        Arrays.sort(tickNanos);
        System.out.printf("%n%d viewer(s), %d ticks%n", viewers, TICKS);
        System.out.printf("  displays alive       %.0f (peak %d)%n", alive / (double) TICKS, peak);
        System.out.printf("  packets per tick     %.0f (peak %d) for each viewer%n", packets / (double) TICKS, peakPackets);
        counts.forEach((name, n) -> System.out.printf("    %-28s %.1f%n", name, n / (double) TICKS));
        System.out.printf("  KiB per tick         %.1f for each viewer%n", bytes / 1024.0 / TICKS);
        System.out.printf("  server ms per tick   %.3f mean, %.3f p99, plus %.3f encoding for one viewer%n", serverNanos / 1e6 / TICKS,
                tickNanos[TICKS * 99 / 100] / 1e6, encodeNanos / 1e6 / TICKS);
        System.out.printf("  KiB allocated a tick %.0f%n", allocated / 1024.0 / TICKS);
    }

    private static void play(ParticleEffects fx, Instance instance, ParticleEffect effect, Random random, PlayOptions options) {
        fx.play(effect, instance, place(random), options);
    }

    private static Pos place(Random random) {
        return new Pos(random.nextDouble(-26, 26), 65, random.nextDouble(-26, 26));
    }

    private static ServerPacket plain(SendablePacket packet) {
        return SendablePacket.extractServerPacket(ConnectionState.PLAY, packet);
    }

    private static Player viewer(Instance instance, List<SendablePacket> received) {
        PlayerConnection connection = new PlayerConnection() {
            @Override
            public void sendPacket(SendablePacket packet) {
                if (received != null) received.add(packet);
            }

            @Override
            public SocketAddress getRemoteAddress() {
                return new InetSocketAddress(0);
            }
        };
        connection.setServerState(ConnectionState.PLAY);
        Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "viewer"));
        player.setInstance(instance, new Pos(0, 72, 30)).join();
        return player;
    }

    // ------------------------------------------------------------------ fidelity

    /** A particle as simulated, by tick of its life. */
    private static final class Truth {
        int born;
        final List<Vec> places = new ArrayList<>();
        final List<Look> looks = new ArrayList<>();
    }

    private record Look(Vec scale, float[] turn, double alpha, int rgb) {
    }

    private static void fidelity(ParticleFontAtlas atlas) {
        System.out.printf("%nWhat a client shows against the simulation, as mean / 95th percentile%n");
        System.out.printf("  %-10s %15s %15s %15s %15s %15s %8s%n", "", "place, blocks", "size, blocks", "spin, degrees", "alpha, /255", "colour, /255", "packets");
        List<double[]> all = new ArrayList<>();
        for (ParticleEffect effect : BattleEffects.REPEATABLE) {
            List<double[]> errors = new ArrayList<>();
            double packets = 0;
            for (int seed = 0; seed < 8; seed++) packets += compare(effect, atlas, seed, errors);
            all.addAll(errors);
            print(effect.identifier().substring(7), errors, packets);
        }
        print("all", all, Double.NaN);
    }

    private static void print(String name, List<double[]> errors, double packets) {
        StringBuilder line = new StringBuilder("  %-10s".formatted(name));
        for (int column = 0; column < 5; column++) {
            int c = column;
            double[] sorted = errors.stream().mapToDouble(e -> e[c]).sorted().toArray();
            line.append(" %15s".formatted((c < 2 ? "%.3f / %.3f" : "%.1f / %.1f").formatted(Arrays.stream(sorted).average().orElse(0), sorted[sorted.length * 95 / 100])));
        }
        System.out.println(line + " %8.1f".formatted(packets));
    }

    /** Adds a row of errors for every moment of every particle. @return packets a particle, as a share of eight runs */
    static double compare(ParticleEffect effect, ParticleFontAtlas atlas, int seed, List<double[]> errors) {
        int ticks = 80;
        List<Truth> truths = truth(effect, atlas, seed, ticks);
        EmitterInstance emitter = emitter(effect, effect.render(), atlas, seed);
        ClientModel client = new ClientModel();
        int packets = 0;
        for (int t = 0; t < ticks; t++) {
            List<SendablePacket> sent = emitter.tickPackets();
            packets += sent.size();
            sent.forEach(client::receive);
            client.tick();
            int i = 0;
            for (ClientModel.Shown shown : client.displays.values()) {
                Truth truth = truths.get(i++);
                int age = t - truth.born;
                if (shown == null) continue;
                for (double partial : new double[]{0.5, 1}) {
                    shown.look(partial);
                    if (age + 1 < truth.places.size() && age + 1 < truth.looks.size()) errors.add(error(shown, truth, age, partial));
                }
            }
        }
        return packets / 8.0 / Math.max(1, client.spawned);
    }

    private static double[] error(ClientModel.Shown shown, Truth truth, int age, double partial) {
        Vec place = truth.places.get(age).add(truth.places.get(age + 1).sub(truth.places.get(age)).mul(partial));
        Look a = truth.looks.get(age), b = truth.looks.get(age + 1);
        double alpha = mix(a.alpha, b.alpha, partial), colour = 0;
        if (alpha < 0.102) alpha = 0; // too faint for the client's shader
        for (int shift = 0; shift < 24; shift += 8) {
            colour = Math.max(colour, Math.abs((shown.rgb >> shift & 255) - mix(a.rgb >> shift & 255, b.rgb >> shift & 255, partial)));
        }
        double apart = shown.position.distance(place), off = shown.centre(centre).length();
        double spin = Math.abs(roll(shown.turn) - roll(b.turn) + (partial == 1 ? 0 : angle(roll(b.turn) - roll(a.turn)) * (1 - partial)));
        return new double[]{Math.sqrt(apart * apart + off * off), 0.2 * Math.abs(shown.scale.x() - mix(a.scale.x(), b.scale.x(), partial)),
                Math.abs(angle(spin)), 255 * Math.abs(shown.alpha - alpha), colour * alpha};
    }

    private static double mix(double a, double b, double f) {
        return a + (b - a) * f;
    }

    private static double roll(float[] turn) {
        return Math.toDegrees(2 * Math.atan2(turn[2], turn[3]));
    }

    private static double angle(double degrees) {
        return degrees - 360 * Math.round(degrees / 360);
    }

    /** The same run drawn in steps of one tick, which puts every tick's state in the packets. */
    private static List<Truth> truth(ParticleEffect effect, ParticleFontAtlas atlas, int seed, int ticks) {
        RenderSettings r = effect.render();
        RenderSettings exact = new RenderSettings(r.particle(), 1, r.refreshTicks(), r.maxPacketsPerTick(), r.maxAlive(), r.viewDistance(), r.altParticle());
        try { // builds before error-bounded steps do not have this
            exact = (RenderSettings) RenderSettings.class.getMethod("withMaxError", double.class).invoke(exact, 0);
        } catch (ReflectiveOperationException ignored) {
        }
        EmitterInstance emitter = emitter(effect, exact, atlas, seed);
        List<Truth> all = new ArrayList<>();
        Map<Integer, Truth> live = new TreeMap<>();
        for (int t = 0; t < ticks; t++) {
            for (SendablePacket packet : emitter.tickPackets()) {
                switch (packet) {
                    case SpawnEntityPacket spawn -> {
                        Truth truth = new Truth();
                        truth.born = t;
                        truth.places.add(vec(spawn.position()));
                        all.add(truth);
                        live.put(spawn.entityId(), truth);
                    }
                    case EntityMetaDataPacket meta -> {
                        Truth truth = live.get(meta.entityId());
                        truth.looks.add(look(meta.entries(), truth.looks.isEmpty() ? null : truth.looks.getLast()));
                    }
                    case EntityPositionSyncPacket move -> live.get(move.entityId()).places.add(vec(move.position().endPosition()));
                    case DestroyEntitiesPacket gone -> gone.entityIds().forEach(live::remove);
                    default -> {
                    }
                }
            }
            for (Truth truth : live.values()) {
                int age = t - truth.born;
                while (truth.places.size() < age + 2) truth.places.add(truth.places.getLast());
                while (truth.looks.size() < age + 2) truth.looks.add(truth.looks.getLast());
                // The first tick's look is not sent: halfway from the one at birth to the second tick's.
                if (age == 1) {
                    Look first = truth.looks.getFirst(), second = truth.looks.get(2);
                    truth.looks.set(1, new Look(first.scale.add(second.scale).mul(0.5), half(first.turn, second.turn),
                            (first.alpha + second.alpha) / 2, first.rgb));
                }
            }
        }
        return all;
    }

    private static Vec vec(Point p) {
        return new Vec(p.x(), p.y(), p.z());
    }

    private static float[] half(float[] a, float[] b) {
        double middle = Math.toRadians(roll(a) + angle(roll(b) - roll(a)) / 2) / 2;
        return new float[]{0, 0, (float) Math.sin(middle), (float) Math.cos(middle)};
    }

    private static Look look(Map<Integer, Metadata.Entry<?>> entries, Look last) {
        var scale = entries.get(MetadataDef.Display.SCALE.index());
        var turn = entries.get(MetadataDef.Display.ROTATION_LEFT.index());
        var text = entries.get(MetadataDef.TextDisplay.TEXT.index());
        var opacity = entries.get(MetadataDef.TextDisplay.TEXT_OPACITY.index());
        double alpha = opacity == null ? last.alpha : Byte.toUnsignedInt((Byte) opacity.value()) / 255.0;
        int rgb = last == null ? 0xFFFFFF : last.rgb;
        if (text != null) {
            var component = (net.kyori.adventure.text.TextComponent) text.value();
            if (component.content().isEmpty()) alpha = 0;
            else if (component.color() != null) rgb = component.color().value();
        } else if (last != null && last.alpha == 0) alpha = 0;
        return new Look(scale == null ? last.scale : vec((Point) scale.value()),
                turn == null ? last.turn : (float[]) turn.value(), alpha, rgb);
    }

    private static EmitterInstance emitter(ParticleEffect effect, RenderSettings settings, ParticleFontAtlas atlas, int seed) {
        EmitterInstance emitter = new EmitterInstance(effect, Map.of(), 1, null, null, atlas, settings, true, new SplittableRandom(seed));
        emitter.setFrame(0, 64, 0, 0);
        return emitter;
    }

    private ParticleBenchmark() {
    }
}
