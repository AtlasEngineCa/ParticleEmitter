package net.worldseed.particleemitter.effect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minestom.server.coordinate.Vec;
import net.worldseed.particleemitter.effect.GpuEffect.Layer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the layers of a {@link GpuEffect} into Snowstorm effects for the server to simulate, with the motion of
 * {@code vertex_body.glsl} as Molang. Left out: sprites, {@code wobble}, {@code spin}, the lean of
 * {@code "direction": "outward"}, and that particles do not all start in one point.
 */
final class PlainLayer {
    /** The most particles of one effect that are alive at a time, over all its layers; a layer has at least one. */
    static final int MOST = 48;
    /** Particles for a ring, a pit or a ribbon, which are not made of any. */
    private static final int SHAPE = 24;
    private static final String LONG = "v." + GpuEffect.LENGTH;

    private PlainLayer() {
    }

    /** @param keys what each layer's preset and file say */
    static List<Layer> add(List<Layer> layers, List<JsonObject> keys, JsonObject description) {
        double all = 0;
        for (int i = 0; i < layers.size(); i++) all += alive(layers.get(i), keys.get(i));
        double share = Math.min(1, MOST / all);
        var out = new ArrayList<Layer>();
        for (int i = 0; i < layers.size(); i++)
            out.add(layers.get(i).with(ParticleEffect.parse(effect(layers.get(i), keys.get(i), share, description))));
        return out;
    }

    private static double alive(Layer layer, JsonObject o) {
        if (layer.type() != GpuEffect.Type.PARTICLES) return SHAPE;
        double[] life = GpuEffect.pair(o, "life", 1);
        double duration = GpuEffect.number(o, "duration", 0), longest = Math.max(life[0], life[1]);
        return layer.count() * (duration > longest ? longest / duration : 1);
    }

    private static JsonObject effect(Layer layer, JsonObject o, double share, JsonObject description) {
        double[] life = GpuEffect.pair(o, "life", 1), grow = GpuEffect.pair(o, "grow", 1);
        double duration = GpuEffect.number(o, "duration", 0), radius = GpuEffect.number(o, "radius", 0) / 16, size = GpuEffect.number(o, "size", 2);
        double lift = GpuEffect.number(o, "lift", 0), drag = GpuEffect.number(o, "drag", 0), gravity = GpuEffect.number(o, "gravity", 0);
        int count = layer.count(), colours = 8, first = 0;
        String create, x = "0", y = "0", z = "0"; // where a particle starts, besides the layer's offset
        JsonObject components = new JsonObject(), curves = new JsonObject();
        switch (layer.type()) {
            case PARTICLES -> create = particles(layer, o);
            case RING -> {
                count = SHAPE;
                colours = 5;
                duration = drag = gravity = lift = 0;
                life[1] = life[0];
                size = 2;
                String speed = n(radius / life[0]);
                radius = 0;
                create = "v.ph=math.random(0,360);v.sx=math.cos(v.ph)*" + speed + ";v.sy=0;v.sz=math.sin(v.ph)*" + speed + ";";
            }
            case PIT -> { // the light of its rim
                count = (int) Math.max(SHAPE, SHAPE * duration * 2);
                colours = 5;
                first = 6;
                drag = gravity = lift = 0;
                life = new double[]{0.3, 0.6};
                size = 3;
                create = "v.ph=math.random(0,360);v.q=" + n(radius) + ";v.sx=0;v.sy=math.random(0.3,1);v.sz=0;";
            }
            default -> { // a ribbon: points between both ends of the edge, where it is at that moment
                count = SHAPE;
                colours = 5;
                drag = gravity = lift = 0;
                life = new double[]{0.15, 0.15};
                size = 2;
                JsonArray path = o.getAsJsonArray("path");
                var place = new String[3];
                for (int axis = 0; axis < 3; axis++) {
                    for (int end = 0; end < 2; end++) {
                        JsonObject curve = new JsonObject();
                        JsonArray nodes = new JsonArray();
                        for (var step : path) nodes.add(step.getAsJsonArray().get(end * 3 + axis).getAsDouble() / 16);
                        curve.addProperty("type", "linear");
                        curve.addProperty("input", "v.emitter_age-" + n(layer.start()));
                        curve.addProperty("horizontal_range", duration);
                        curve.add("nodes", nodes);
                        curves.add("variable.p" + axis + end, curve);
                    }
                    place[axis] = "(v.p" + axis + "0+(v.p" + axis + "1-v.p" + axis + "0)*v.particle_random_1)";
                }
                x = place[0];
                y = place[1];
                z = place[2] + "*" + LONG;
                create = "v.sx=0;v.sy=0;v.sz=0;";
            }
        }
        if (create.contains("v.q=")) {
            x = "math.cos(v.ph)*v.q";
            z = "math.sin(v.ph)*v.q";
        }
        count = Math.max(1, (int) (count * share));

        component(components, "particle_initialization").addProperty("creation_expression", create);
        double end = layer.start() + Math.max(duration, 0.05) - 0.001;
        JsonObject when = component(components, "emitter_lifetime_expression");
        when.addProperty("activation_expression", "v.emitter_age>=" + n(layer.start() - 0.001));
        when.addProperty("expiration_expression", "v.emitter_age>=" + n(end));
        if (duration > 0) {
            JsonObject rate = component(components, "emitter_rate_steady");
            rate.addProperty("spawn_rate", (count + 0.5) / duration);
            rate.addProperty("max_particles", Math.max(1, (int) (alive(layer, o) * share)));
        } else component(components, "emitter_rate_instant").addProperty("num_particles", count);
        Vec offset = layer.offset().div(16);
        component(components, "emitter_shape_point").add("offset", vector(x + "+" + n(offset.x()), y + "+" + n(offset.y()), z + "+" + n(offset.z()) + "*" + LONG));
        component(components, "emitter_local_space").addProperty("rotation", true);
        components.add("minecraft:particle_initial_speed", vector("v.sx", "v.sy", "v.sz"));
        component(components, "particle_lifetime_expression").addProperty("max_lifetime", "math.random(" + n(life[0]) + "," + n(life[1]) + ")");
        if (gravity > 0) {
            JsonObject collision = component(components, "particle_motion_collision");
            collision.addProperty("coefficient_of_restitution", GpuEffect.number(o, "bounce", 0));
            collision.addProperty("collision_drag", 8);
            collision.addProperty("collision_radius", 0.03);
        }
        JsonObject motion = component(components, "particle_motion_dynamic");
        motion.add("linear_acceleration", vector("0", n((gravity > 0 ? -gravity : GpuEffect.flag(o, "roll") ? 3.5 : lift) / 16), "0"));
        motion.addProperty("linear_drag_coefficient", gravity > 0 ? 0 : drag);
        String half = n(size / 32) + "*(" + n(grow[0]) + "+" + n(grow[1] - grow[0]) + "*v.particle_age/v.particle_lifetime)";
        JsonObject billboard = component(components, "particle_appearance_billboard");
        billboard.add("size", vector(half, half));
        billboard.addProperty("facing_camera_mode", "lookat_xyz");
        JsonObject tint = new JsonObject();
        JsonArray gradient = new JsonArray();
        for (int i = 0; i < colours; i++) gradient.add("#%06x".formatted(layer.glyph().pixels()[layer.glyph().width() + first + i] & 0xFFFFFF));
        tint.addProperty("interpolant", "v.particle_age/v.particle_lifetime");
        tint.add("gradient", gradient);
        component(components, "particle_appearance_tinting").add("color", tint);

        JsonObject own = description.deepCopy(), effect = new JsonObject(), root = new JsonObject();
        for (String key : List.of("gpu", "alt_particle", "alt_when")) own.getAsJsonObject("minestom").remove(key);
        effect.add("description", own);
        effect.add("curves", curves);
        effect.add("components", components);
        root.add("particle_effect", effect);
        return root;
    }

    /** Sets v.ph and v.q (the angle and the distance it starts at) and v.sx, v.sy and v.sz (its velocity). */
    private static String particles(Layer layer, JsonObject o) {
        boolean ground = GpuEffect.flag(o, "ground"), roll = GpuEffect.flag(o, "roll");
        double radius = GpuEffect.number(o, "radius", 0) / 16;
        String create = "v.ph=math.random(0,360);v.az=math.random(0,360);v.q=math.sqrt(math.random(0,1));"
                + "v.q=" + n(radius) + (GpuEffect.flag(o, "rim") ? "*(0.82+0.22*v.q);" : "*v.q;")
                + "v.sp=" + n(GpuEffect.number(o, "speed", 0) / 16) + (GpuEffect.flag(o, "same_speed") ? ";" : "*math.random(0.45,1.2);");
        if (roll) return create + "v.sx=math.cos(v.ph)*v.sp;v.sy=0.08*v.sp;v.sz=math.sin(v.ph)*v.sp;";
        if (layer.scattered()) return create + "v.sx=math.cos(v.az)*v.sp;v.sy=math.random(0.1,0.32)*v.sp;v.sz=math.sin(v.az)*v.sp;";
        // Along the heading, and across it on two axes.
        String[] ahead, side, over;
        if (layer.aim() != null) { // the yaw is already the locator's
            ahead = new String[]{"0", "(-math.sin(v.pitch))", "math.cos(v.pitch)"};
            side = new String[]{"1", "0", "0"};
            over = new String[]{"0", "math.cos(v.pitch)", "math.sin(v.pitch)"};
        } else {
            Vec d = layer.direction() == null ? new Vec(0, 1, 0) : layer.direction();
            Vec s = d.cross(Math.abs(d.y()) > 0.99 ? new Vec(1, 0, 0) : new Vec(0, 1, 0)).normalize();
            ahead = numbers(d);
            side = numbers(s);
            over = numbers(d.cross(s));
        }
        create += "v.an=" + n(Math.toDegrees(1.75) * GpuEffect.number(o, "spread", 0)) + "*math.sqrt(math.random(0,1));"
                + "v.a=math.cos(v.an)*v.sp" + (layer.stretch() ? "*" + LONG : "") + ";v.b=math.cos(v.az)*math.sin(v.an)*v.sp;v.c=math.sin(v.az)*math.sin(v.an)*v.sp;";
        for (int axis = 0; axis < 3; axis++)
            create += "v.s" + "xyz".charAt(axis) + "=" + ahead[axis] + "*v.a+" + side[axis] + "*v.b+" + over[axis] + "*v.c;";
        return ground ? create + "v.sy=math.abs(v.sy)*0.4+0.08*v.sp;" : create;
    }

    private static JsonObject component(JsonObject components, String name) {
        JsonObject o = new JsonObject();
        components.add("minecraft:" + name, o);
        return o;
    }

    private static JsonArray vector(String... values) {
        JsonArray a = new JsonArray();
        for (String value : values) a.add(value);
        return a;
    }

    private static String[] numbers(Vec v) {
        return new String[]{n(v.x()), n(v.y()), n(v.z())};
    }

    /** A number for a Molang expression, which knows no exponents. */
    private static String n(double value) {
        String plain = BigDecimal.valueOf(value).setScale(5, RoundingMode.HALF_EVEN).toPlainString();
        return value < 0 ? "(" + plain + ")" : plain;
    }
}
