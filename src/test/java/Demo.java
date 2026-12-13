import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.block.Block;
import net.minestom.server.particle.Particle;
import net.minestom.server.timer.TaskSchedule;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.runtime.EffectAnchor;
import net.worldseed.particleemitter.runtime.EffectHandle;
import net.worldseed.particleemitter.runtime.ParticleEffects;
import net.worldseed.particleemitter.runtime.PlayOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Demo server: {@code ./gradlew runDemo -Pport=25572 [-Pfx=/dir/with/effects]}.
 * <p>
 * Join with any 26.4 client (offline mode) and use {@code /fx help}. Effects are loaded from
 * {@code src/test/resources/particles}, {@code ../MobAI/assets/particles} (if present) and any extra
 * directories given as arguments. The stage centre is (0, 40, 0); a caster mob stands at (0, 40, 4)
 * and a target dummy at (4.5, 40, -1).
 */
public class Demo {
    static final Pos CENTER = new Pos(0, 40, 0);
    static final List<EffectHandle> running = new CopyOnWriteArrayList<>();
    static ParticleEffects fx;
    static InstanceContainer world;
    static LivingEntity caster, target;
    static Integer colour = null;
    static Particle particleOverride = null;
    static double casterAngle = Double.NaN;
    static volatile long tick;

    static final Map<String, String> ALIASES = Map.of(
            "ring", "telegraph_ring", "arc", "telegraph_arc", "trail", "projectile_trail", "spark", "hit_spark");

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 25565;
        MinecraftServer server = MinecraftServer.init();

        world = MinecraftServer.getInstanceManager().createInstanceContainer();
        world.setGenerator(unit -> {
            unit.modifier().fillHeight(0, 39, Block.STONE);
            unit.modifier().fillHeight(39, 40, Block.GRASS_BLOCK);
        });
        world.setChunkSupplier(LightingChunk::new);
        world.setTime(6000);

        fx = new ParticleEffects();
        for (int i = 1; i < args.length; i++) dirs.add(Path.of(args[i]));
        loadEffects();

        caster = new LivingEntity(EntityType.VINDICATOR);
        caster.setInstance(world, new Pos(0, 40, 4, 180, 0));
        target = new LivingEntity(EntityType.ZOMBIE);
        target.setInstance(world, new Pos(4.5, 40, -1, 90, 0));

        // Walk the caster in a circle while casterAngle is set (shows attached effects following a mover).
        MinecraftServer.getSchedulerManager().submitTask(() -> {
            tick++;
            if (!Double.isNaN(casterAngle)) {
                casterAngle += 4;
                double a = Math.toRadians(casterAngle);
                Pos p = new Pos(Math.cos(a) * 3, 40, 4 + Math.sin(a) * 3);
                Vec dir = new Vec(-Math.sin(a), 0, Math.cos(a));
                caster.teleport(p.withDirection(dir).withPitch(0));
            }
            return TaskSchedule.nextTick();
        });

        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerConfigurationEvent.class, event -> {
            Player player = event.getPlayer();
            event.setSpawningInstance(world);
            player.setRespawnPoint(view("stage"));
            player.setPermissionLevel(4);
            player.setGameMode(GameMode.SPECTATOR);
        });

        Command command = new Command("fx");
        command.setDefaultExecutor((sender, ctx) -> sender.sendMessage(Component.text(HELP)));
        command.addSyntax((sender, ctx) -> {
            String[] a = ctx.get("args");
            try {
                run(sender instanceof Player p ? p : null, a);
            } catch (Exception e) {
                sender.sendMessage(Component.text("error: " + e.getMessage()));
                e.printStackTrace();
            }
        }, ArgumentType.StringArray("args"));
        MinecraftServer.getCommandManager().register(command);

        server.start("0.0.0.0", port);
        System.out.println("[fx] demo listening on " + port + " — /fx help");
    }

    static final List<Path> dirs = new ArrayList<>(List.of(Path.of("src/test/resources/particles"), Path.of("../MobAI/assets/particles")));

    static void loadEffects() throws java.io.IOException {
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) continue;
            Map<String, ParticleEffect> loaded = fx.loadDirectory(dir);
            loaded.forEach((id, e) -> e.warnings().forEach(w -> System.out.println("[fx] " + id + ": " + w)));
            System.out.println("[fx] loaded " + loaded.keySet() + " from " + dir);
        }
    }

    static final String HELP = """
            /fx <effect> [radius] [n]  play at the stage centre (ring arc charge trail impact zone pull summon spark, or any loaded id)
            /fx combo [radius]         charge -> ring telegraph -> impact + zone
            /fx shoot [radius]         projectile from caster to target, then impact + spark
            /fx walk                   caster walks in a circle with a charge in its hand
            /fx gallery                every effect at once in a grid
            /fx ex <n>                 bundled example n
            /fx color <rrggbb|off>     colour override   /fx mode <trail|dust|default>
            /fx view <stage|close|top|grid|side>   /fx stop   /fx list   /fx reload""";

    static double num(String[] a, int i, double def) {
        return a.length > i ? Double.parseDouble(a[i]) : def;
    }

    static PlayOptions opts() {
        PlayOptions o = PlayOptions.create();
        if (colour != null) o.color(colour);
        if (particleOverride != null) o.particle(particleOverride);
        return o;
    }

    static EffectHandle play(String id, Point at, PlayOptions o) {
        EffectHandle h = fx.play(ALIASES.getOrDefault(id, id), world, at, o);
        running.add(h);
        return h;
    }

    static void later(int ticks, Runnable r) {
        MinecraftServer.getSchedulerManager().buildTask(r).delay(TaskSchedule.tick(ticks)).schedule();
    }

    /** Runs {@code each} every tick for {@code ticks} ticks with t going 0..1. */
    static void animate(int ticks, Consumer<Double> each) {
        int[] n = {0};
        MinecraftServer.getSchedulerManager().submitTask(() -> {
            each.accept(Math.min(1.0, n[0] / (double) ticks));
            return ++n[0] > ticks ? TaskSchedule.stop() : TaskSchedule.nextTick();
        });
    }

    static Pos view(String name) {
        return switch (name) {
            case "top" -> lookAt(new Vec(0, 56, -1), CENTER);
            case "grid" -> lookAt(new Vec(0, 62, -26), new Vec(0, 40, 2));
            case "side" -> lookAt(new Vec(11, 44.5, 0), CENTER.add(0, 1, 0));
            case "close" -> lookAt(new Vec(0, 43.5, -6.5), CENTER.add(0, 0.5, 0));
            case "caster" -> lookAt(new Vec(3, 42.6, -1.5), new Vec(0, 41.2, 4));
            default -> lookAt(new Vec(0, 47, -11), CENTER);
        };
    }

    static Vec vec(Point p) {
        return new Vec(p.x(), p.y(), p.z());
    }

    static Pos lookAt(Vec eye, Point target) {
        Vec d = vec(target).sub(eye);
        // Pos stores the feet; spectator eye height is 1.62
        return new Pos(eye.x(), eye.y() - 1.62, eye.z()).withDirection(d);
    }

    static void run(Player player, String[] a) {
        if (a.length == 0) return;
        String cmd = a[0].toLowerCase(Locale.ROOT);
        Pos ground = CENTER.add(0, 0.02, 0);
        switch (cmd) {
            case "help" -> player.sendMessage(Component.text(HELP));
            case "reload" -> {
                try {
                    loadEffects();
                    player.sendMessage(Component.text("reloaded " + fx.ids().size() + " effects"));
                } catch (Exception e) {
                    player.sendMessage(Component.text("reload failed: " + e.getMessage()));
                }
            }
            case "list" ->player.sendMessage(Component.text(String.join(", ", fx.ids().stream().sorted().toList())));
            case "stop" -> {
                running.forEach(EffectHandle::stop);
                running.clear();
                casterAngle = Double.NaN;
            }
            case "view" -> player.teleport(view(a.length > 1 ? a[1] : "stage"));
            case "color" -> colour = a.length < 2 || a[1].equals("off") ? null : Integer.parseInt(a[1], 16);
            case "mode" -> particleOverride = a.length < 2 ? null : switch (a[1]) {
                case "dust" -> Particle.DUST;
                case "trail" -> Particle.TRAIL;
                default -> null;
            };
            case "ex" -> {
                List<String> ids = fx.ids().stream().filter(id -> !id.startsWith("telegraph") && !List.of("charge", "projectile_trail", "impact", "zone", "pull", "summon", "hit_spark").contains(id)).sorted().toList();
                int n = (int) num(a, 1, 0);
                player.sendMessage(Component.text("example " + n + ": " + ids.get(n % ids.size())));
                running.add(fx.play(ids.get(n % ids.size()), world, CENTER.add(0, 5, 6), opts().particle(particleOverride != null ? particleOverride : Particle.DUST)));
            }
            case "ring" -> {
                // Live progress driven from code, as a mob wind-up would.
                double r = num(a, 1, 4), secs = num(a, 2, 1.5);
                EffectHandle ring = play("ring", ground, opts().variable("radius", r).variable("progress", 0));
                int ticks = (int) (secs * 20);
                animate(ticks, t -> ring.setVariable("progress", t));
                later(ticks, () -> {
                    ring.stop();
                    play("impact", ground, opts().variable("radius", r));
                });
            }
            case "arc" -> {
                double r = num(a, 1, 5), half = num(a, 2, 40), secs = num(a, 3, 1.5);
                double yaw = caster.getPosition().yaw();
                EffectHandle arc = play("arc", caster.getPosition().add(0, 0.02, 0),
                        opts().variable("radius", r).variable("half_angle", half).variable("duration", secs).yaw(yaw));
            }
            case "charge" -> {
                double secs = num(a, 1, 1.5);
                running.add(fx.playOn("charge", caster, new Vec(-0.35, 1.45, 0.45), opts().variable("duration", secs)));
            }
            case "walk" -> {
                casterAngle = 0;
                running.add(fx.playOn("charge", caster, new Vec(-0.35, 1.45, 0.45), opts().variable("duration", 6)));
                later(120, () -> casterAngle = Double.NaN);
            }
            case "shoot" -> shoot(num(a, 1, 0.35), num(a, 2, 2.5));
            case "combo" -> {
                double r = num(a, 1, 4);
                running.add(fx.playOn("charge", caster, new Vec(-0.35, 1.45, 0.45), opts().variable("duration", 1.0)));
                EffectHandle ring = play("ring", ground, opts().variable("radius", r).variable("progress", 0));
                animate(30, t -> ring.setVariable("progress", t));
                later(30, () -> {
                    ring.stop();
                    play("impact", ground, opts().variable("radius", r));
                    play("zone", ground, opts().variable("radius", r).variable("duration", 3));
                });
            }
            case "gallery" -> gallery();
            default -> {
                String id = ALIASES.getOrDefault(cmd, cmd);
                PlayOptions o = opts();
                if (a.length > 1) o.variable("radius", num(a, 1, 1));
                if (a.length > 2) o.variable("duration", num(a, 2, 1));
                Point at = switch (id) {
                    case "hit_spark" -> hitPoint();
                    case "charge" -> CENTER.add(0, 1.5, 0);
                    case "summon" -> ground;
                    default -> ground;
                };
                if (id.equals("telegraph_ring") || id.equals("telegraph_arc")) o.variable("duration", num(a, 2, 1.5));
                if (id.equals("projectile_trail")) {
                    shoot(num(a, 1, 0.35), 2.5);
                    return;
                }
                play(id, at, o);
            }
        }
    }

    /** Surface of the target dummy facing the caster, where a hit lands. */
    static Pos hitPoint() {
        Vec toCaster = vec(caster.getPosition().sub(target.getPosition())).withY(0).normalize();
        return target.getPosition().add(0, 1.3, 0).add(toCaster.mul(0.45));
    }

    /** A projectile travelling from the caster's hand to the target dummy at 10 blocks/s. */
    static void shoot(double radius, double impactRadius) {
        Vec from = vec(caster.getPosition().add(0, 1.5, 0));
        Vec to = vec(target.getPosition().add(0, 1.0, 0));
        double dist = from.distance(to);
        int ticks = (int) Math.ceil(dist / 0.5);
        long start = tick;
        EffectHandle trail = fx.play("projectile_trail", EffectAnchor.following(world, () -> {
            double t = Math.min(1, (tick - start) / (double) ticks);
            // slight arc so the path reads as a lob
            return from.lerp(to, t).add(0, Math.sin(t * Math.PI) * 0.8, 0);
        }), opts().variable("radius", radius));
        running.add(trail);
        later(ticks, () -> {
            trail.stopEmitting();
            play("impact", target.getPosition().add(0, 0.02, 0), opts().variable("radius", impactRadius));
            play("hit_spark", hitPoint(), opts());
        });
    }

    /** Every effect at once, laid out on a grid, re-triggering the one-shots. */
    static void gallery() {
        double s = 9;
        Pos ringAt = new Pos(-s, 40.02, s), arcAt = new Pos(0, 40.02, s - 3), chargeAt = new Pos(s, 41.5, s);
        Pos trailAt = new Pos(-s, 41.5, 0), impactAt = new Pos(0, 40.02, 0), zoneAt = new Pos(s, 40.02, 0);
        Pos pullAt = new Pos(-s, 40.02, -s), summonAt = new Pos(0, 40.02, -s), sparkAt = new Pos(s, 41.2, -s);
        EffectHandle ring = play("ring", ringAt, opts().variable("radius", 3.5).variable("progress", 0));
        play("arc", arcAt, opts().variable("radius", 5).variable("half_angle", 35).variable("progress", 0.5).yaw(0));
        play("charge", chargeAt, opts().variable("progress", 0.7));
        long start = tick;
        running.add(fx.play("projectile_trail", EffectAnchor.following(world, () -> {
            double a = (tick - start) * 0.15;
            return trailAt.add(Math.cos(a) * 2.5, 0.5 + Math.sin(a * 2) * 0.3, Math.sin(a) * 2.5);
        }), opts().variable("radius", 0.35)));
        play("zone", zoneAt, opts().variable("radius", 3));
        play("pull", pullAt, opts().variable("radius", 4));
        int[] n = {0};
        MinecraftServer.getSchedulerManager().submitTask(() -> {
            if (running.isEmpty()) return TaskSchedule.stop();
            int i = n[0]++;
            ring.setVariable("progress", (i % 40) / 40.0);
            if (i % 30 == 0) play("impact", impactAt, opts().variable("radius", 3));
            if (i % 40 == 0) play("summon", summonAt, opts());
            if (i % 10 == 0) play("hit_spark", sparkAt, opts());
            return TaskSchedule.nextTick();
        });
    }
}
