package net.worldseed.particleemitter;

import net.kyori.adventure.key.Key;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.DestroyEntitiesPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.EntityTeleportPacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import net.minestom.server.particle.Particle;
import net.kyori.adventure.text.Component;
import net.worldseed.particleemitter.effect.GpuEffect;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.render.GpuParticleAtlas;
import net.worldseed.particleemitter.runtime.EffectAnchor;
import net.worldseed.particleemitter.runtime.ParticleEffects;
import net.worldseed.particleemitter.runtime.PlayOptions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;

import static net.worldseed.particleemitter.TestEffects.effect;
import static org.junit.jupiter.api.Assertions.*;

/** Effects that the client's graphics card draws. */
class GpuParticleTest {
    /** Both ways to draw it: 40 flames in one display, or three simulated particles. */
    private static final ParticleEffect SOULS = gpu("""
            {"palettes": {"fire": ["#ffffff", "#ff8800", "#441100"]}, "layers": [{"preset": "soul", "count": 40, "life": [0.5, 1]}]}""");
    private static Instance instance;

    private final ParticleEffects fx = new ParticleEffects(null);
    private final List<Player> players = new ArrayList<>();

    private static ParticleEffect gpu(String gpu) {
        return effect("""
                "minecraft:emitter_rate_instant": {"num_particles": 3},
                "minecraft:emitter_lifetime_once": {"active_time": 0}
                """, "\"minestom\": {\"particle\": \"text_display\", \"gpu\": " + gpu + "}");
    }

    private static GpuParticleAtlas atlas(ParticleEffect... effects) {
        return GpuParticleAtlas.of(Key.key("test", "fx"), List.of(effects));
    }

    @BeforeAll
    static void startServer() {
        MinecraftServer.init();
        instance = MinecraftServer.getInstanceManager().createInstanceContainer();
    }

    @AfterAll
    static void stopServer() {
        MinecraftServer.stopCleanly();
    }

    private Player viewer(List<ServerPacket> received) {
        PlayerConnection connection = new PlayerConnection() {
            @Override
            public void sendPacket(SendablePacket packet) {
                received.add(SendablePacket.extractServerPacket(ConnectionState.PLAY, packet));
            }

            @Override
            public SocketAddress getRemoteAddress() {
                return new InetSocketAddress(0);
            }
        };
        connection.setServerState(ConnectionState.PLAY);
        Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "viewer"));
        player.setInstance(instance, new Pos(0, 64, 0)).join();
        players.add(player);
        received.clear();
        return player;
    }

    private static Component text(ServerPacket look) {
        return (Component) ((EntityMetaDataPacket) look).entries().get(MetadataDef.TextDisplay.TEXT.index()).value();
    }

    private static <T> long count(Class<T> type, List<ServerPacket> packets) {
        return packets.stream().filter(type::isInstance).count();
    }

    @Test
    void aBurstIsOneDisplayAndFourPackets() {
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);
        received.clear();
        fx.setGpuAtlas(atlas(SOULS));
        var done = new int[1];
        var handle = fx.play(SOULS, instance, new Pos(0, 64, 0), PlayOptions.create().onComplete(() -> done[0]++));
        fx.tick();
        assertEquals(2, received.size());
        assertInstanceOf(SpawnEntityPacket.class, received.getFirst());
        assertEquals(40, text(received.get(1)).children().size(), "a character for each particle");
        assertEquals(40, Set.copyOf(text(received.get(1)).children().stream().map(c -> c.color()).toList()).size(), "each with its own seed");
        fx.tick();
        assertEquals(2, received.size(), "the client may not have drawn the display yet");
        LockSupport.parkNanos(50_000_000);
        fx.tick();
        assertEquals(3, received.size(), "the clock starts once the client has the display");
        assertEquals(-1, clock(received), "and makes up for the wait");
        int ticks = SOULS.gpu().layers().getFirst().ticks();
        for (int i = 0; i < ticks - 1; i++) fx.tick();
        assertEquals(4, received.size());
        assertInstanceOf(DestroyEntitiesPacket.class, received.getLast());
        assertFalse(handle.isAlive());
        assertEquals(1, done[0]);
        assertEquals(0, fx.activeCount());
        player.remove();
    }

    /** A client that gets display and clock within one of its ticks jumps to the end and shows nothing. */
    /** Without a box the client draws a display even behind the camera. */
    @Test
    void aBurstHasABoxInItsOwnChunkSection() {
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);
        fx.setGpuAtlas(atlas(SOULS));
        for (double y : new double[]{72, 64}) {
            received.clear();
            fx.play(SOULS, instance, new Pos(0, y, 0), PlayOptions.create());
            fx.tick();
            var spawn = received.stream().filter(SpawnEntityPacket.class::isInstance).map(SpawnEntityPacket.class::cast).findFirst().orElseThrow();
            var look = received.stream().filter(EntityMetaDataPacket.class::isInstance).map(EntityMetaDataPacket.class::cast)
                    .filter(m -> m.entityId() == spawn.entityId()).findFirst().orElseThrow().entries();
            if (y == 72) {
                Point up = (Point) look.get(MetadataDef.Display.TRANSLATION.index()).value();
                assertTrue(up.y() > 0 && spawn.position().y() >= 64);
                assertEquals(72, spawn.position().y() + up.y(), 1e-6, "seen where it was");
                assertTrue((float) look.get(MetadataDef.Display.WIDTH.index()).value() > 0 && (float) look.get(MetadataDef.Display.HEIGHT.index()).value() > up.y());
            } else {
                assertEquals(64, spawn.position().y());
                assertNull(look.get(MetadataDef.Display.WIDTH.index()), "its box would begin in the section below");
            }
        }
        player.remove();
    }

    @Test
    void theClockWaitsWhileTheServerCatchesUp() {
        ParticleEffect pit = gpu("[{\"type\": \"pit\", \"duration\": 4}]");
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);
        fx.setGpuAtlas(atlas(pit));
        fx.play(pit, instance, new Pos(0, 64, 0), PlayOptions.create());
        for (int i = 0; i < 5; i++) fx.tick(); // all at once, after a long one
        assertEquals(2, received.size());
        LockSupport.parkNanos(50_000_000);
        fx.tick();
        assertEquals(3, received.size());
        assertEquals(-4, clock(received), "the hole closes on time all the same");
        player.remove();
    }

    private static int clock(List<ServerPacket> received) {
        return (int) ((EntityMetaDataPacket) received.getLast()).entries().get(MetadataDef.Display.INTERPOLATION_DELAY.index()).value();
    }

    @Test
    void stoppingRemovesABurstAtOnce() {
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);
        fx.setGpuAtlas(atlas(SOULS));
        var handle = fx.play(SOULS, instance, new Pos(0, 64, 0), PlayOptions.create());
        fx.tick();
        received.clear();
        handle.stop();
        fx.tick();
        assertEquals(1, received.size());
        assertInstanceOf(DestroyEntitiesPacket.class, received.getFirst());
        player.remove();
    }

    @Test
    void playersWithoutThePackGetTheSimulation() {
        List<ServerPacket> with = new ArrayList<>(), without = new ArrayList<>();
        Player a = viewer(with), b = viewer(without);
        with.clear();
        fx.setGpuAtlas(atlas(SOULS));
        fx.setGpuViewers(player -> player == a);
        fx.play(SOULS, instance, new Pos(0, 64, 0), PlayOptions.create());
        fx.tick();
        assertEquals(1, count(SpawnEntityPacket.class, with));
        assertEquals(3, count(SpawnEntityPacket.class, without));

        for (var received : List.of(with, without)) received.clear();
        fx.setGpuAtlas(atlas()); // a pack from before the effect was added
        fx.play(SOULS, instance, new Pos(0, 64, 0), PlayOptions.create());
        fx.tick();
        assertEquals(3, count(SpawnEntityPacket.class, with), "an effect the pack does not have is simulated for everybody");
        a.remove();
        b.remove();
    }

    /** Without components of its own an effect would send ten particles a second and never end. */
    @Test
    void anEffectWithoutComponentsIsNotSimulated() {
        String gpu = "\"minestom\": {\"particle\": \"text_display\", \"gpu\": [{\"preset\": \"soul\", \"count\": 4, \"life\": 0.5}]}";
        ParticleEffect only = effect("", gpu), rateOnly = effect("\"minecraft:emitter_rate_instant\": {\"num_particles\": 3}", gpu), neither = effect("", "");
        List<ServerPacket> with = new ArrayList<>(), without = new ArrayList<>();
        Player a = viewer(with), b = viewer(without);
        fx.setGpuAtlas(atlas(only, rateOnly));
        fx.setGpuViewers(player -> player == a);
        with.clear();
        without.clear();
        var handle = fx.play(only, instance, new Pos(0, 64, 0), PlayOptions.create());
        fx.tick();
        assertEquals(1, count(SpawnEntityPacket.class, with), "the player with the pack sees it");
        fx.tick();
        assertEquals(1, fx.activeCount(), "the emitter for the other player is over by the second tick");
        for (int i = 0; i < 40; i++) fx.tick();
        assertEquals(1, count(SpawnEntityPacket.class, with));
        assertEquals(1, count(DestroyEntitiesPacket.class, with));
        assertEquals(List.of(), without);
        assertFalse(handle.isAlive());
        assertEquals(0, fx.activeCount());

        // One component is enough to be simulated as before, and so is an effect without a gpu section.
        for (ParticleEffect simulated : List.of(rateOnly, neither)) {
            without.clear();
            handle = fx.play(simulated, instance, new Pos(0, 64, 0), PlayOptions.create());
            for (int i = 0; i < 40; i++) fx.tick();
            assertFalse(without.isEmpty());
            assertTrue(handle.isAlive(), "it loops until it is stopped");
            handle.stop();
            fx.tick();
        }
        assertEquals(0, fx.activeCount());
        a.remove();
        b.remove();
    }

    @Test
    void theSimulationWaitsUntilAPlayerNeedsIt() {
        // One particle a tick, each alive for ten, next to a stream of the same length.
        ParticleEffect stream = effect("""
                "minecraft:emitter_rate_steady": {"spawn_rate": 20, "max_particles": 50},
                "minecraft:emitter_lifetime_once": {"active_time": 2},
                "minecraft:particle_lifetime_expression": {"max_lifetime": 0.5}
                """, "\"minestom\": {\"particle\": \"text_display\", \"gpu\": [{\"preset\": \"smoke\", \"duration\": 2, \"rate\": 10, \"interval\": 2}]}");
        List<ServerPacket> with = new ArrayList<>(), late = new ArrayList<>();
        Player a = viewer(with);
        with.clear();
        fx.setGpuAtlas(atlas(stream));
        fx.setGpuViewers(player -> player == a);
        var handle = fx.play(stream, instance, new Pos(0, 64, 0), PlayOptions.create());
        for (int i = 0; i < 15; i++) fx.tick();
        assertEquals(1, fx.activeCount(), "nobody needs the simulation");
        assertEquals(1, count(SpawnEntityPacket.class, with));

        Player b = viewer(late);
        with.clear();
        late.clear();
        fx.tick();
        assertEquals(2, fx.activeCount());
        assertEquals(10, count(SpawnEntityPacket.class, late), 1, "the particles that are alive by now, not a new start");
        assertEquals(0, count(SpawnEntityPacket.class, with), "and not for the player who has the pack");
        handle.stop();
        fx.tick();
        assertFalse(handle.isAlive());
        assertEquals(0, fx.activeCount());
        a.remove();
        b.remove();
    }

    @Test
    void aMixedEffectIsOverOnceForEverybody() {
        // The three particles live for a second, the display for a little longer.
        List<ServerPacket> with = new ArrayList<>(), without = new ArrayList<>();
        Player a = viewer(with), b = viewer(without);
        fx.setGpuAtlas(atlas(SOULS));
        for (boolean everybody : new boolean[]{false, true}) {
            fx.setGpuViewers(player -> everybody || player == a);
            int[] done = new int[2];
            var handle = fx.play(SOULS, instance, new Pos(0, 64, 0), PlayOptions.create().onComplete(() -> done[0]++));
            handle.onComplete(() -> done[1]++);
            handle.onComplete(() -> {
                throw new IllegalStateException("a callback's mistake stays its own");
            });
            fx.tick();
            assertTrue(handle.isAlive());
            assertArrayEquals(new int[]{0, 0}, done);
            handle.setPosition(new Pos(0, 65, 0));
            handle.stopEmitting();
            for (int i = 0; i < 20 * 700 && handle.isAlive(); i++) {
                assertArrayEquals(new int[]{0, 0}, done);
                fx.tick();
            }
            fx.tick();
            assertFalse(handle.isAlive());
            assertArrayEquals(new int[]{1, 1}, done);
            assertEquals(0, fx.activeCount());
        }
        a.remove();
        b.remove();
    }

    @Test
    void aTimeoutEndsABurstForEverybody() {
        List<ServerPacket> with = new ArrayList<>(), without = new ArrayList<>();
        Player a = viewer(with), b = viewer(without);
        fx.setGpuAtlas(atlas(SOULS));
        fx.setGpuViewers(player -> player == a);
        var handle = fx.play(SOULS, instance, new Pos(0, 64, 0), PlayOptions.create().timeoutTicks(5));
        for (int i = 0; i < 6; i++) fx.tick();
        assertFalse(handle.isAlive());
        assertInstanceOf(DestroyEntitiesPacket.class, with.getLast());
        assertInstanceOf(DestroyEntitiesPacket.class, without.getLast());
        a.remove();
        b.remove();
    }

    @Test
    void aStreamComesInPiecesAndARibbonFollows() {
        ParticleEffect stream = gpu("[{\"preset\": \"smoke\", \"duration\": 2, \"rate\": 10, \"interval\": 0.5}]");
        var layer = stream.gpu().layers().getFirst();
        assertEquals(20, layer.count());
        assertEquals(4, layer.chunks());
        ParticleEffect ribbon = gpu("[{\"type\": \"ribbon\", \"duration\": 0.2, \"path\": [[0, 8, 0, 0, 24, 0], [8, 8, 8, 8, 24, 8]]}]");
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);
        fx.setGpuAtlas(atlas(stream, ribbon));
        fx.play(stream, instance, new Pos(0, 64, 0), PlayOptions.create());
        for (int i = 0; i < 31; i++) fx.tick();
        assertEquals(4, count(SpawnEntityPacket.class, received));
        fx.stopAll();
        fx.tick();

        received.clear();
        Pos[] at = {new Pos(0, 64, 0)};
        fx.play(ribbon, EffectAnchor.following(instance, () -> at[0]), PlayOptions.create());
        fx.tick();
        at[0] = new Pos(1, 64, 0);
        fx.tick();
        fx.tick();
        assertEquals(1, count(EntityTeleportPacket.class, received), "only when the anchor moved");
        player.remove();
    }

    @Test
    void anAimedLayerNeedsItsLocator() {
        ParticleEffect aimed = gpu("[{\"preset\": \"spark\", \"aim\": \"muzzle\"}]");
        fx.setGpuAtlas(atlas(aimed));
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);
        var asked = new ArrayList<String>();
        fx.play(aimed, new EffectAnchor() {
            @Override
            public Instance instance() {
                return instance;
            }

            @Override
            public Point position() {
                return new Pos(0, 65, 0);
            }

            @Override
            public Point floor() {
                return new Pos(0, 64, 0);
            }

            @Override
            public Point locator(String name) {
                asked.add(name);
                return new Pos(5, 65, 0);
            }
        }, PlayOptions.create());
        fx.tick();
        assertEquals(List.of("muzzle"), asked);
        int seed = text(received.get(1)).children().getFirst().color().value();
        assertEquals(126, (seed & 127) + (seed & 127) % 2, 1, "towards +X");
        assertEquals(63, seed >> 7 & 127, 1);
        player.remove();
    }

    /** The metadata of each layer's first display, played at this scale. */
    private List<EntityMetaDataPacket> looks(ParticleEffect effect, PlayOptions options, List<ServerPacket> received) {
        received.clear();
        fx.setGpuAtlas(atlas(effect));
        fx.play(effect, instance, new Pos(0, 64, 0), options);
        fx.tick();
        fx.stopAll();
        fx.tick();
        return received.stream().filter(EntityMetaDataPacket.class::isInstance).map(EntityMetaDataPacket.class::cast).toList();
    }

    private static int light(EntityMetaDataPacket look) {
        return (int) look.entries().get(MetadataDef.Display.BRIGHTNESS_OVERRIDE.index()).value();
    }

    /** The 7 bits of a particle that hold the height above the floor, or how much longer than wide a stretched one is. */
    private static int high(EntityMetaDataPacket look) {
        return text(look).children().getFirst().color().value() >> 20 & 15 | (light(look) >> 20 & 15) >> 1 << 4;
    }

    @Test
    void lengthAndWidthAreSentApart() {
        ParticleEffect beam = gpu("""
                [{"type": "ribbon", "duration": 0.2, "path": [[-4, 0, 0, 4, 0, 0], [-4, 0, 80, 4, 0, 80]]},
                 {"preset": "ember", "direction": [0, 0, 1], "stretch": true},
                 {"preset": "ember", "direction": [0, 0, 1], "offset": [16, 0, 32]},
                 {"type": "ring", "radius": 24}]""");
        assertEquals(List.of(false, true, false, false), beam.gpu().layers().stream().map(GpuEffect.Layer::stretch).toList());
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);

        var same = looks(beam, PlayOptions.create().scale(2), received);
        assertEquals(4, same.size());
        assertEquals(0, text(same.getFirst()).children().getFirst().color().value(), "one number says nothing about the length");
        assertEquals(0, high(same.get(1)));

        var longer = looks(beam, PlayOptions.create().scale(4, 2), received);
        assertEquals(4, longer.size(), "the same packets");
        int ribbon = text(longer.getFirst()).children().getFirst().color().value();
        assertEquals(64 + 63 / 4.0, ribbon >> 17, 1, "twice as long as wide");
        assertEquals(0, ribbon & (1 << 17) - 1, "yaw and piece as before");
        assertEquals(64 + 63 / 4.0, high(longer.get(1)), 2, "from the width as the shader rounds it");
        assertEquals(0, high(longer.get(2)), "a layer without stretch keeps its height");
        for (int i : new int[]{0, 2, 3}) assertEquals(light(same.get(i)), light(longer.get(i)), "the width");
        assertEquals(text(same.get(3)), text(longer.get(3)), "a ring is only as wide");
        var spawns = received.stream().filter(SpawnEntityPacket.class::isInstance).map(SpawnEntityPacket.class::cast).toList();
        assertEquals(2, spawns.get(2).position().x(), 1e-9, "16 pixels aside at a width of 2");
        assertEquals(8, spawns.get(2).position().z(), 1e-9, "32 pixels ahead at a length of 4");

        for (double[] bad : new double[][]{{1, 0}, {0, 1}, {-1, 1}, {Double.NaN, 1}})
            assertThrows(IllegalArgumentException.class, () -> PlayOptions.create().scale(bad[0], bad[1]));
        player.remove();
    }

    @Test
    void theLayersCanBeSimulatedToo() throws Exception {
        ParticleEffect beam = ParticleEffect.load(Path.of("src/test/resources/particles/hyper_beam.particle.json"));
        assertEquals(List.of(), beam.warnings());
        for (var layer : beam.gpu().layers()) assertEquals(List.of(), layer.plain().warnings());
        List<ServerPacket> with = new ArrayList<>(), without = new ArrayList<>();
        Player a = viewer(with), b = viewer(without);
        with.clear();
        fx.setGpuAtlas(atlas(beam));
        fx.setGpuViewers(player -> player == a);
        double[] reach = new double[2], side = new double[2];
        for (int i = 0; i < 2; i++) {
            without.clear();
            int[] done = new int[1];
            var handle = fx.play(beam, instance, new Pos(0, 64, 0), PlayOptions.create().scale(i + 1, 1).textDisplay().onComplete(() -> done[0]++));
            int most = 0, ticks = 0;
            for (; handle.isAlive() && ticks < 200; ticks++) {
                fx.tick();
                most = Math.max(most, handle.aliveParticles());
            }
            fx.tick();
            assertTrue(ticks < 80, "it ends by itself");
            assertTrue(most > 20 && most <= 48, "alive at a time: " + most);
            assertEquals(1, done[0]);
            assertEquals(0, fx.activeCount());
            for (ServerPacket packet : without)
                if (packet instanceof SpawnEntityPacket spawn) {
                    reach[i] = Math.max(reach[i], spawn.position().z());
                    side[i] = Math.max(side[i], spawn.position().x());
                }
        }
        assertEquals(10, reach[0], 1);
        assertEquals(20, reach[1], 2);
        assertEquals(side[0], side[1], 0.3, "not wider");

        // Only for the player without the pack, and over once for both.
        with.clear();
        without.clear();
        int[] done = new int[1];
        var handle = fx.play(beam, instance, new Pos(0, 64, 0), PlayOptions.create().onComplete(() -> done[0]++));
        for (int i = 0; i < 80; i++) fx.tick();
        assertFalse(handle.isAlive());
        assertEquals(1, done[0]);
        assertEquals(0, count(ParticlePacket.class, with));
        assertTrue(count(ParticlePacket.class, without) > 20);
        a.remove();
        b.remove();
    }

    @Test
    void aSimulatedLayerHasItsPaletteAndItsLocator() {
        ParticleEffect aimed = effect("", """
                "minestom": {"particle": "dust", "gpu": {"simulate": true, "palettes": {"fire": ["#ff0000", "#ff0000"]},
                    "layers": [{"preset": "ember", "aim": "target", "speed": 160, "same_speed": true, "spread": 0, "lift": 0, "drag": 0, "life": 1, "count": 4}]}}""");
        List<ServerPacket> received = new ArrayList<>();
        Player player = viewer(received);
        received.clear();
        fx.play(aimed, new EffectAnchor() {
            @Override
            public Instance instance() {
                return instance;
            }

            @Override
            public Point position() {
                return new Pos(0, 64, 0);
            }

            @Override
            public Point locator(String name) {
                return new Pos(-3, 68, 0);
            }
        }, PlayOptions.create().palette("fire"));
        for (int i = 0; i < 19; i++) fx.tick();
        var last = (ParticlePacket) received.getLast();
        assertEquals(-0.75, last.x() / (last.y() - 64), 0.01, "towards the locator");
        assertEquals(0, last.z(), 0.01);
        assertTrue(last.y() > 68);
        var colour = ((Particle.Dust) last.particle()).color();
        assertEquals(List.of(255, 0, 0), List.of(colour.red(), colour.green(), colour.blue()));
        for (int i = 0; i < 5; i++) fx.tick();
        assertEquals(0, fx.activeCount());
        player.remove();
    }

    @Test
    void palettesOnlyChangeTheColours() {
        GpuEffect gpu = SOULS.gpu();
        int[] cold = gpu.layers().getFirst().glyph().pixels(), fire = gpu.layers("fire").getFirst().glyph().pixels();
        int width = gpu.layers().getFirst().glyph().width();
        assertEquals(0xFFFF8800, fire[width + 1]);
        assertEquals(0xFF441100, fire[width + 7], "a short palette ends in its last colour");
        for (int i = 0; i < cold.length; i++) if (i / width != 1) assertEquals(cold[i], fire[i]);
        assertSame(gpu.layers(), gpu.layers("unknown"));
    }

    @Test
    void thePackHoldsEveryPaletteOnceAndTheManifestFindsThem(@TempDir Path dir) throws Exception {
        GpuParticleAtlas atlas = atlas(SOULS, SOULS);
        atlas.writeResourcePack(dir);
        atlas.saveManifest(dir.resolve("gpu_atlas.json"));
        var glyph = SOULS.gpu().layers().getFirst().glyph();
        var sheet = ImageIO.read(dir.resolve("assets/test/textures/fx/" + glyph.width() + "x" + glyph.height() + ".png").toFile());
        assertEquals(2 * glyph.height(), sheet.getHeight());
        assertTrue(Files.readString(dir.resolve("assets/test/font/fx.json")).contains("test:fx/"));

        GpuParticleAtlas loaded = GpuParticleAtlas.loadManifest(dir.resolve("gpu_atlas.json"));
        for (String palette : new String[]{null, "fire"}) {
            var layer = SOULS.gpu().layers(palette).getFirst();
            assertNotNull(loaded.character(layer));
            assertEquals(atlas.character(layer), loaded.character(layer));
        }
        assertNull(loaded.character(gpu("[{\"preset\": \"soul\", \"count\": 9, \"speed\": 99}]").gpu().layers().getFirst()));
    }

    @Test
    void theShaderGoesIntoATextShaderThatMayAlreadyBeChanged() {
        String vertex = "#include <minecraft:dynamictransforms.glsl>\nvoid main() {\n}\n";
        String fragment = "vec4 calculateFinalColor(vec4 color) {\n}\nvoid main() {\nvec4 color = texColor * vertexColor * ColorModulator;\n}\n";
        assertTrue(GpuParticleAtlas.merge(vertex, fragment).vertex().contains("uniform sampler2D Sampler0;"));
        String changed = GpuParticleAtlas.merge("uniform sampler2D Sampler0;\n" + vertex, fragment).vertex();
        assertEquals(changed.indexOf("uniform sampler2D Sampler0;"), changed.lastIndexOf("uniform sampler2D Sampler0;"));
        assertThrows(IllegalArgumentException.class, () -> GpuParticleAtlas.merge("void main() {}", fragment));
    }

    @Test
    void theBundledExampleHasBothLooks() throws Exception {
        ParticleEffect example = ParticleEffect.load(Path.of("src/test/resources/particles/soul_burst.particle.json"));
        assertEquals(List.of(), example.warnings());
        assertEquals(4, example.gpu().layers().size());
        assertEquals(12, example.gpu().layers("fire").getLast().count());
        assertArrayEquals(example.gpu().layers().getLast().glyph().pixels(), example.gpu().layers("fire").getLast().glyph().pixels(), "a layer's own palette stays");
    }

    @Test
    void mistakesAreNamed() {
        for (String[] bad : new String[][]{
                {"[]", "layers"},
                {"[{\"preset\": \"lava\"}]", "lava"},
                {"[{\"count\": 3}]", "sprite"},
                {"[{\"preset\": \"soul\", \"speed\": 9000}]", "speed"},
                {"[{\"type\": \"ribbon\"}]", "path"},
                {"[{\"preset\": \"soul\", \"stretch\": true}]", "stretch"},
                {"[{\"preset\": \"chips\", \"direction\": [0, 0, 1], \"stretch\": true}]", "stretch"},
                {"{\"simulate\": true, \"layers\": [{\"preset\": \"soul\"}]}", "components"},
                {"[{\"type\": \"pit\", \"palette\": [\"#fff\", \"#000\"]}]", "15 colours"},
                {"[{\"sprite\": {\"style\": \"flame\", \"frames\": [\"0\"]}, \"palette\": [\"#fff\", \"#000\"]}]", "frames"}}) {
            var error = assertThrows(IllegalArgumentException.class, () -> gpu(bad[0]));
            assertTrue(error.getMessage().contains(bad[1]), error.getMessage());
        }
    }
}
