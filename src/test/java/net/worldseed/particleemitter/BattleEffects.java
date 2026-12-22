package net.worldseed.particleemitter;

import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.render.ParticleFontAtlas;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/** The kinds of sprite effect a big battle plays: bursts, smoke, flames, streaks and winding paths. */
final class BattleEffects {
    private static final String GROW = "variable.particle_age / variable.particle_lifetime", FADE = "(1.0 - " + GROW + ")";
    private static final String FIRE = "\"0.0\": \"#FFFFF6CC\", \"0.2\": \"#FFFFC83C\", \"0.55\": \"#F0F0501C\", \"1.0\": \"#005A0A24\"";
    private static final String DUST = "\"0.0\": \"#D0CFC6B4\", \"0.5\": \"#90A89C88\", \"1.0\": \"#00807868\"";
    private static final String COGS = "\"0.0\": \"#FFFFF0B8\", \"0.15\": \"#FFF0B848\", \"0.8\": \"#FFB87430\", \"1.0\": \"#00805020\"";
    private static final String SOOT = "\"0.0\": \"#E0403A38\", \"0.5\": \"#904C4644\", \"1.0\": \"#00484444\"";
    private static final String BRIGHT = "\"0.0\": \"#FFFFF0C0\", \"0.4\": \"#FFFFAA3C\", \"1.0\": \"#FFF0601C\"";
    private static final String TUMBLE = "{\"rotation\": \"math.random(0, 360)\", \"rotation_rate\": \"math.random(-40, 40)\"}";
    private static final String LEAN = "{\"rotation\": \"math.random(-25, 25)\", \"rotation_rate\": \"math.random(-60, 60)\"}";
    private static final String TWIRL = "{\"rotation\": \"math.random(0, 360)\", \"rotation_rate\": \"math.random(-420, 420)\"}";

    static final ParticleEffect
            FLASH = thrown("flash", instant(1), point(), "0.28", "0", "[0, 0, 0]", 0, "{\"rotation\": 10, \"rotation_rate\": 60}",
            "3.6 * math.sin(30 + 150 * " + GROW + ")", FIRE),
            GLOW = thrown("glow", instant(6), ball(0.6), "math.random(0.25, 0.45)", "math.random(0.5, 3.0)", "[0, 1, 0]", 1.5, TUMBLE,
                    "0.6 + (0.6 + 0.8 * variable.particle_random_3) * " + FADE, FIRE),
            GEARS = thrown("gears", instant(9), ball(0.7), "math.random(0.9, 1.5)", "math.random(4.0, 11.0)", "[0, -15, 0]", 0.5, TWIRL,
                    "0.2 + 0.34 * variable.particle_random_4", COGS),
            SMOKE = thrown("smoke", instant(7), ball(1.2), "math.random(0.9, 1.8)", "math.random(0.6, 3.2)", "[0, 1.6, 0]", 1.4, TUMBLE,
                    "0.5 + (0.6 + 0.7 * variable.particle_random_4) * " + GROW, SOOT),
            STEAM = thrown("steam", instant(7), ball(0.5), "math.random(0.5, 1.0)", "math.random(4.0, 9.0)", "[0, 5, 0]", 3.2, TUMBLE,
                    "0.25 + 0.9 * " + GROW, DUST),
            DUST_RING = thrown("dust_ring", instant(60),
                    "\"minecraft:emitter_shape_disc\": {\"radius\": 1.0, \"plane_normal\": [0, 1, 0], \"surface_only\": true, \"direction\": \"outwards\"}",
                    "math.random(0.7, 1.4)", "math.random(7.0, 15.0)", "[0, 0.9, 0]", 2.6, TUMBLE,
                    "0.3 + (0.5 + 0.5 * variable.particle_random_4) * " + GROW, DUST),
            PUFF = thrown("puff", instant(7), ball(0.6), "math.random(0.5, 0.9)", "math.random(0.5, 2.0)", "[0, 1.2, 0]", 1.5, TUMBLE,
                    "0.25 + (0.3 + 0.3 * variable.particle_random_4) * " + GROW, DUST),
            CLASH = thrown("clash", instant(3), ball(0.25), "math.random(0.5, 0.8)", "math.random(3.0, 7.0)", "[0, -9, 0]", 1.5, TWIRL,
                    "(0.12 + 0.12 * variable.particle_random_4) * (0.4 + 0.6 * " + FADE + ")", COGS),
            CHIMNEY = thrown("chimney", steady(16, 40), ball(0.15), "math.random(1.3, 2.1)", "math.random(0.2, 0.7)", "[0.9, 2.4, 0]", 0.8, TUMBLE,
                    "0.3 + (0.8 + 0.5 * variable.particle_random_4) * " + GROW, SOOT),
            MOTES = thrown("motes", steady(26, 160), "\"minecraft:emitter_shape_box\": {\"half_dimensions\": [26, 6, 20], \"direction\": [0, 1, 0]}",
                    "math.random(3.5, 6.0)", "math.random(0.1, 0.6)",
                    "[\"math.sin(variable.particle_age * 90 + variable.particle_random_2 * 360) * 0.7\", 0.1, \"math.cos(variable.particle_age * 70 + variable.particle_random_3 * 360) * 0.7\"]",
                    0.3, "{\"rotation\": 0, \"rotation_rate\": 200}", "(0.05 + 0.09 * variable.particle_random_4) * math.sin(180 * " + GROW + ")", FIRE),
            /** Pushed about at random every tick, so no two runs match. */
            FLAME = thrown("flame", steady(40, 40) + ", \"minecraft:emitter_local_space\": {\"position\": false, \"rotation\": false, \"velocity\": true}", ball(0.1),
                    "math.random(0.3, 0.45)", "math.random(0.2, 0.5)", "[\"math.random(-0.5, 0.5)\", 4, \"math.random(-0.5, 0.5)\"]", 1.0, LEAN,
                    "0.06 + (0.26 + 0.08 * variable.particle_random_4) * " + FADE, FIRE),
            BREATH = thrown("breath", "\"minecraft:emitter_rate_steady\": {\"spawn_rate\": 150, \"max_particles\": 200}, \"minecraft:emitter_lifetime_once\": {\"active_time\": 1.3}",
                    "\"minecraft:emitter_shape_point\": {\"direction\": [0.8, -0.2, 0.5]}", "math.random(0.7, 0.9)", "math.random(14, 18)",
                    "[\"math.random(-5, 5)\", 1.5, \"math.random(-5, 5)\"]", 0.25, LEAN, "0.12 + 0.75 * " + GROW, FIRE),
            STREAKS = effect("streaks", 2, instant(20), "\"minecraft:emitter_shape_custom\": {\"offset\": [0, 0, 0], \"direction\": [\"-math.cos(variable.particle_random_1 * 360)\", \"math.sin(variable.particle_random_1 * 360)\", 0.1]}",
                    "math.random(0.2, 0.5)", "\"minecraft:particle_initial_speed\": \"math.random(7, 21)\", \"minecraft:particle_motion_dynamic\": {\"linear_drag_coefficient\": 3.5}, \"minecraft:particle_initial_spin\": {\"rotation\": \"variable.particle_random_1 * 360\"}",
                    "1.1 * (0.5 + variable.particle_random_3) * (0.25 + 0.75 * " + FADE + ")", FIRE),
            HELIX = effect("helix", 1, "\"minecraft:emitter_rate_steady\": {\"spawn_rate\": 340, \"max_particles\": 400}, \"minecraft:emitter_lifetime_once\": {\"active_time\": 0.5}", point(), "0.7",
                    "\"minecraft:particle_motion_parametric\": {\"relative_position\": [\"24 * variable.particle_age\", \"(0.4 + 1.3 * variable.particle_age) * math.cos(variable.particle_age * 620 + math.floor(variable.particle_random_2 * 3) * 120)\", \"(0.4 + 1.3 * variable.particle_age) * math.sin(variable.particle_age * 620 + math.floor(variable.particle_random_2 * 3) * 120)\"]}",
                    "0.2 + 0.2 * variable.particle_random_4", BRIGHT);

    static final ParticleEffect[] IMPACT = {SMOKE, STEAM, GLOW, GEARS, STREAKS, FLASH};
    /** Effects that roll no dice after a particle is born, so the same seed gives the same particles. */
    static final ParticleEffect[] REPEATABLE = {FLASH, GLOW, GEARS, SMOKE, STEAM, DUST_RING, PUFF, CLASH, CHIMNEY, MOTES, STREAKS, HELIX};

    static ParticleFontAtlas.Builder atlas() {
        try {
            var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < 256; i++) image.setRGB(i % 16, i / 16, -1);
            var png = new ByteArrayOutputStream();
            ImageIO.write(image, "png", png);
            return ParticleFontAtlas.builder().namespace("battle").fontName("sprites").addSprite("battle/sprite", png.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String instant(int count) {
        return "\"minecraft:emitter_rate_instant\": {\"num_particles\": " + count + "}, \"minecraft:emitter_lifetime_once\": {\"active_time\": 0.1}";
    }

    private static String steady(int rate, int max) {
        return "\"minecraft:emitter_rate_steady\": {\"spawn_rate\": " + rate + ", \"max_particles\": " + max + "}, \"minecraft:emitter_lifetime_looping\": {\"active_time\": 1}";
    }

    private static String point() {
        return "\"minecraft:emitter_shape_point\": {}";
    }

    private static String ball(double radius) {
        return "\"minecraft:emitter_shape_sphere\": {\"radius\": " + radius + ", \"direction\": \"outwards\"}";
    }

    private static ParticleEffect thrown(String name, String emitter, String shape, String lifetime, String speed, String acceleration,
                                         double drag, String spin, String size, String gradient) {
        return effect(name, 3, emitter, shape, lifetime, "\"minecraft:particle_initial_speed\": \"" + speed
                + "\", \"minecraft:particle_motion_dynamic\": {\"linear_acceleration\": " + acceleration + ", \"linear_drag_coefficient\": " + drag
                + "}, \"minecraft:particle_initial_spin\": " + spin, size, gradient);
    }

    private static ParticleEffect effect(String name, int segmentTicks, String emitter, String shape, String lifetime, String motion,
                                         String size, String gradient) {
        return ParticleEffect.parse(json(name, "\"segment_ticks\": " + segmentTicks, String.join(", ", emitter, shape,
                "\"minecraft:particle_lifetime_expression\": {\"max_lifetime\": \"" + lifetime + "\"}", motion,
                "\"minecraft:particle_appearance_billboard\": {\"size\": [\"" + size + "\", \"" + size + "\"], \"facing_camera_mode\": \"rotate_xyz\"}",
                "\"minecraft:particle_appearance_tinting\": {\"color\": {\"interpolant\": \"" + GROW + "\", \"gradient\": {" + gradient + "}}}")));
    }

    private static String json(String name, String minestom, String components) {
        return """
                {"format_version": "1.10.0", "particle_effect": {
                  "description": {"identifier": "battle:%s",
                    "basic_render_parameters": {"material": "particles_blend", "texture": "battle/sprite"},
                    "minestom": {"particle": "text_display", "max_packets_per_tick": 1200, %s}},
                  "components": {%s}}}""".formatted(name, minestom, components);
    }

    private BattleEffects() {
    }
}
