import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.block.Block;
import net.minestom.server.timer.TaskSchedule;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.runtime.ParticleEffects;
import net.worldseed.particleemitter.runtime.PlayOptions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Demo server: {@code ./gradlew runDemo [-Pport=25565] [-Pfx=/dir/with/effects,/another]}.
 * Join with any 26.4 client (offline mode) and use {@code /fx}.
 */
public class Demo {
    private static final String HELP = """
            /fx <effect> [name=value ...]        play in front of you
            /fx mob <effect> [name=value ...]    play on a mob that walks in a circle
            /fx list | stop | reload
            Values: backend=trail|dust|text_display|..., color=ff8800, scale=2, yaw=90, or any variable of the effect""";

    public static void main(String[] args) throws IOException {
        List<Path> dirs = new ArrayList<>(List.of(Path.of("src/test/resources/particles")));
        for (int i = 1; i < args.length; i++) dirs.add(Path.of(args[i]));
        MinecraftServer server = MinecraftServer.init();

        InstanceContainer world = MinecraftServer.getInstanceManager().createInstanceContainer();
        world.setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.STONE));
        world.setChunkSupplier(LightingChunk::new);

        ParticleEffects fx = new ParticleEffects();
        load(fx, dirs);

        Entity mob = new Entity(EntityType.VINDICATOR);
        mob.setInstance(world, new Pos(3, 40, 8)).join();
        MinecraftServer.getSchedulerManager().buildTask(() -> {
            double a = Math.toRadians(mob.getAliveTicks() * 2);
            mob.teleport(new Pos(Math.cos(a) * 3, 40, 8 + Math.sin(a) * 3).withDirection(new Vec(-Math.sin(a), 0, Math.cos(a))));
        }).repeat(TaskSchedule.nextTick()).schedule();

        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerConfigurationEvent.class, event -> {
            event.setSpawningInstance(world);
            event.getPlayer().setRespawnPoint(new Pos(0, 42, 0));
            event.getPlayer().setGameMode(GameMode.CREATIVE);
        });

        Command command = new Command("fx");
        command.setDefaultExecutor((sender, ctx) -> sender.sendMessage(Component.text(HELP)));
        command.addSyntax((sender, ctx) -> {
            String[] words = ctx.get("args");
            try {
                switch (words[0]) {
                    case "list" -> sender.sendMessage(Component.text(String.join(", ", fx.ids().stream().sorted().toList())));
                    case "stop" -> fx.stopAll();
                    case "reload" -> load(fx, dirs);
                    case "mob" -> fx.playOn(words[1], mob, new Vec(0, 1, 0.5), options(words, 2));
                    default -> {
                        Pos eye = ((Entity) sender).getPosition().add(0, 1.6, 0);
                        fx.play(words[0], world, eye.add(eye.direction().mul(5)), options(words, 1));
                    }
                }
            } catch (Exception e) {
                sender.sendMessage(Component.text("error: " + e.getMessage()));
            }
        }, ArgumentType.StringArray("args"));
        MinecraftServer.getCommandManager().register(command);

        int port = args.length > 0 ? Integer.parseInt(args[0]) : 25565;
        server.start("0.0.0.0", port);
        System.out.println("Demo listening on " + port + "; use /fx in game");
    }

    private static void load(ParticleEffects fx, List<Path> dirs) throws IOException {
        for (Path dir : dirs) {
            fx.loadDirectory(dir).forEach((id, effect) -> effect.warnings().forEach(w -> System.out.println(id + ": " + w)));
        }
    }

    private static PlayOptions options(String[] words, int from) {
        PlayOptions options = PlayOptions.create();
        for (String word : Arrays.asList(words).subList(from, words.length)) {
            String[] pair = word.split("=", 2);
            if (pair.length < 2) throw new IllegalArgumentException("expected name=value, not '" + word + "'");
            switch (pair[0]) {
                case "backend" -> options.backend(ParticleBackend.of(pair[1]));
                case "color" -> options.color(Integer.parseInt(pair[1], 16));
                case "scale" -> options.scale(Double.parseDouble(pair[1]));
                case "yaw" -> options.yaw(Double.parseDouble(pair[1]));
                default -> options.variable(pair[0], Double.parseDouble(pair[1]));
            }
        }
        return options;
    }
}
