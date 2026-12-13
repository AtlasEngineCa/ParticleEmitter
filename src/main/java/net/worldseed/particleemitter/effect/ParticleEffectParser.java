package net.worldseed.particleemitter.effect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.worldseed.particleemitter.molang.MolangCurve;
import net.worldseed.particleemitter.molang.MolangException;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.molang.MolangParser;
import net.worldseed.particleemitter.molang.MolangVariables;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Reads the Snowstorm / Bedrock {@code format_version 1.10.0} particle format. */
final class ParticleEffectParser {
    private final MolangVariables variables = new MolangVariables();
    private final List<String> warnings = new ArrayList<>();
    private String component = "";

    private ParticleEffectParser() {
    }

    static ParticleEffect parse(JsonObject root) {
        return new ParticleEffectParser().read(root);
    }

    private ParticleEffect read(JsonObject root) {
        JsonObject effect = object(root, "particle_effect");
        if (effect == null) throw new IllegalArgumentException("Missing 'particle_effect'");
        JsonObject description = object(effect, "description");
        String identifier = description != null && description.has("identifier") ? description.get("identifier").getAsString() : "unnamed";
        JsonObject components = object(effect, "components");
        if (components == null) components = new JsonObject();

        try {
            JsonObject curves = object(effect, "curves");
            if (curves != null) readCurves(curves);

            component = "emitter_local_space";
            JsonObject ls = comp(components, "emitter_local_space");
            LocalSpace localSpace = ls == null ? LocalSpace.WORLD
                    : new LocalSpace(bool(ls, "position"), bool(ls, "rotation"), bool(ls, "velocity"));

            component = "emitter_initialization";
            JsonObject init = comp(components, "emitter_initialization");
            MolangExpression creation = init == null ? MolangExpression.ZERO : expr(init.get("creation_expression"), 0);
            MolangExpression update = init == null ? MolangExpression.ZERO : expr(init.get("per_update_expression"), 0);

            EmitterRate rate = readRate(components);
            EmitterLifetime lifetime = readLifetime(components);
            EmitterShape shape = readShape(components);

            component = "particle_initialization";
            JsonObject pinit = comp(components, "particle_initialization");
            MolangExpression pUpdate = pinit == null ? MolangExpression.ZERO : expr(pinit.get("per_update_expression"), 0);
            MolangExpression pRender = pinit == null ? MolangExpression.ZERO : expr(pinit.get("per_render_expression"), 0);

            component = "particle_lifetime_expression";
            JsonObject life = comp(components, "particle_lifetime_expression");
            MolangExpression maxLifetime = null, expiration = null;
            if (life != null) {
                if (life.has("max_lifetime")) maxLifetime = expr(life.get("max_lifetime"), 1);
                if (life.has("expiration_expression")) expiration = expr(life.get("expiration_expression"), 0);
            }
            if (maxLifetime == null && expiration == null) maxLifetime = MolangExpression.ONE;

            ParticleMotion motion = readMotion(components);

            component = "particle_appearance_tinting";
            JsonObject tinting = comp(components, "particle_appearance_tinting");
            ParticleTint tint = tinting == null || !tinting.has("color") ? ParticleTint.WHITE : readTint(tinting.get("color"));

            component = "particle_appearance_billboard";
            JsonObject billboard = comp(components, "particle_appearance_billboard");
            MolangExpression size = MolangExpression.constant(0.1);
            if (billboard != null && billboard.has("size")) {
                JsonElement s = billboard.get("size");
                size = s.isJsonArray() ? expr(s.getAsJsonArray().get(0), 0.1) : expr(s, 0.1);
            }

            component = "description.minestom";
            JsonObject minestom = description == null ? null : object(description, "minestom");
            RenderSettings render = readRender(minestom);
            MolangExpression altWhen = minestom != null && minestom.has("alt_when") ? expr(minestom.get("alt_when"), 0) : null;
            if (render.altParticle() != null) net.worldseed.particleemitter.render.ParticleBackend.of(render.altParticle()); // validate

            return new ParticleEffect(identifier, variables, warnings, localSpace, creation, update, rate, lifetime, shape,
                    pUpdate, pRender, maxLifetime, expiration, motion, tint, size, render, altWhen);
        } catch (MolangException e) {
            throw new MolangException("Failed to parse " + component + " of " + identifier + ": " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Failed to parse " + component + " of " + identifier + ": " + e, e);
        }
    }

    // ------------------------------------------------------------------ components

    private void readCurves(JsonObject curves) {
        for (Map.Entry<String, JsonElement> entry : curves.entrySet()) {
            component = "curves." + entry.getKey();
            JsonObject c = entry.getValue().getAsJsonObject();
            String name = net.worldseed.particleemitter.molang.MolangContext.stripPrefix(entry.getKey());
            MolangCurve.Type type = MolangCurve.Type.of(c.has("type") ? c.get("type").getAsString() : "linear");
            MolangExpression input = expr(c.get("input"), 0);
            MolangExpression range = expr(c.get("horizontal_range"), 1);
            List<MolangExpression> nodes = new ArrayList<>();
            List<MolangCurve.ChainKey> chain = new ArrayList<>();
            JsonElement n = c.get("nodes");
            if (n != null && n.isJsonArray()) {
                for (JsonElement e : n.getAsJsonArray()) nodes.add(expr(e, 0));
            } else if (n != null && n.isJsonObject()) {
                TreeMap<Double, JsonObject> sorted = new TreeMap<>();
                for (Map.Entry<String, JsonElement> k : n.getAsJsonObject().entrySet())
                    sorted.put(Double.parseDouble(k.getKey()), k.getValue().getAsJsonObject());
                for (Map.Entry<Double, JsonObject> k : sorted.entrySet()) {
                    JsonObject key = k.getValue();
                    MolangExpression value = expr(key.get("value"), 0);
                    MolangExpression slope = expr(key.get("slope"), 0);
                    chain.add(new MolangCurve.ChainKey(k.getKey(),
                            key.has("left_value") ? expr(key.get("left_value"), 0) : value,
                            key.has("right_value") ? expr(key.get("right_value"), 0) : value,
                            key.has("left_slope") ? expr(key.get("left_slope"), 0) : slope,
                            key.has("right_slope") ? expr(key.get("right_slope"), 0) : slope));
                }
                type = MolangCurve.Type.BEZIER_CHAIN;
            }
            variables.bindCurve(name, new MolangCurve(type, input, range, nodes, chain));
        }
    }

    private EmitterRate readRate(JsonObject components) {
        JsonObject o;
        if ((o = comp(components, "emitter_rate_instant")) != null) {
            component = "emitter_rate_instant";
            return new EmitterRate.Instant(expr(o.get("num_particles"), 10));
        }
        if ((o = comp(components, "emitter_rate_steady")) != null) {
            component = "emitter_rate_steady";
            return new EmitterRate.Steady(expr(o.get("spawn_rate"), 1), expr(o.get("max_particles"), 50));
        }
        if ((o = comp(components, "emitter_rate_manual")) != null) {
            component = "emitter_rate_manual";
            return new EmitterRate.Manual(expr(o.get("max_particles"), 50));
        }
        return new EmitterRate.Instant(MolangExpression.constant(10));
    }

    private EmitterLifetime readLifetime(JsonObject components) {
        JsonObject o;
        if ((o = comp(components, "emitter_lifetime_once")) != null) {
            component = "emitter_lifetime_once";
            return new EmitterLifetime.Once(expr(o.get("active_time"), 10));
        }
        if ((o = comp(components, "emitter_lifetime_looping")) != null) {
            component = "emitter_lifetime_looping";
            return new EmitterLifetime.Looping(expr(o.get("active_time"), 10), expr(o.get("sleep_time"), 0));
        }
        if ((o = comp(components, "emitter_lifetime_expression")) != null) {
            component = "emitter_lifetime_expression";
            return new EmitterLifetime.Expression(expr(o.get("activation_expression"), 1), expr(o.get("expiration_expression"), 0));
        }
        return new EmitterLifetime.Looping(MolangExpression.ONE, MolangExpression.ZERO);
    }

    private EmitterShape readShape(JsonObject components) {
        JsonObject o;
        if ((o = comp(components, "emitter_shape_point")) != null) {
            component = "emitter_shape_point";
            return new EmitterShape.Point(vec(o.get("offset")), o.has("direction") ? vec(o.get("direction")) : null);
        }
        if ((o = comp(components, "emitter_shape_custom")) != null) {
            component = "emitter_shape_custom";
            return new EmitterShape.Point(vec(o.get("offset")), o.has("direction") ? vec(o.get("direction")) : null);
        }
        if ((o = comp(components, "emitter_shape_sphere")) != null) {
            component = "emitter_shape_sphere";
            return new EmitterShape.Sphere(vec(o.get("offset")), expr(o.get("radius"), 1), bool(o, "surface_only"), direction(o));
        }
        if ((o = comp(components, "emitter_shape_box")) != null) {
            component = "emitter_shape_box";
            return new EmitterShape.Box(vec(o.get("offset")), vec(o.get("half_dimensions")), bool(o, "surface_only"), direction(o));
        }
        if ((o = comp(components, "emitter_shape_disc")) != null) {
            component = "emitter_shape_disc";
            Vec3Expression normal = null;
            JsonElement p = o.get("plane_normal");
            if (p != null) {
                if (p.isJsonPrimitive() && p.getAsJsonPrimitive().isString()) {
                    normal = switch (p.getAsString().toLowerCase(Locale.ROOT)) {
                        case "x" -> new Vec3Expression(MolangExpression.ONE, MolangExpression.ZERO, MolangExpression.ZERO);
                        case "z" -> new Vec3Expression(MolangExpression.ZERO, MolangExpression.ZERO, MolangExpression.ONE);
                        default -> null;
                    };
                } else normal = vec(p);
            }
            return new EmitterShape.Disc(vec(o.get("offset")), expr(o.get("radius"), 1), normal, bool(o, "surface_only"), direction(o));
        }
        if ((o = comp(components, "emitter_shape_entity_aabb")) != null) {
            component = "emitter_shape_entity_aabb";
            return new EmitterShape.EntityAabb(bool(o, "surface_only"), direction(o));
        }
        return new EmitterShape.Point(Vec3Expression.ZERO, null);
    }

    private EmitterShape.Direction direction(JsonObject o) {
        JsonElement d = o.get("direction");
        if (d == null) return EmitterShape.Direction.OUTWARDS;
        if (d.isJsonArray()) return new EmitterShape.Direction(EmitterShape.DirectionMode.CUSTOM, vec(d));
        return switch (d.getAsString().toLowerCase(Locale.ROOT)) {
            case "inwards" -> new EmitterShape.Direction(EmitterShape.DirectionMode.INWARDS, null);
            default -> EmitterShape.Direction.OUTWARDS;
        };
    }

    private ParticleMotion readMotion(JsonObject components) {
        component = "particle_initial_speed";
        JsonElement speed = components.get("minecraft:particle_initial_speed");
        MolangExpression scalar = MolangExpression.ZERO;
        Vec3Expression velocity = null;
        if (speed != null) {
            if (speed.isJsonArray()) velocity = vec(speed);
            else scalar = expr(speed, 0);
        }
        component = "particle_motion_dynamic";
        JsonObject dyn = comp(components, "particle_motion_dynamic");
        Vec3Expression accel = Vec3Expression.ZERO;
        MolangExpression drag = MolangExpression.ZERO;
        if (dyn != null) {
            if (dyn.has("linear_acceleration")) accel = vec(dyn.get("linear_acceleration"));
            drag = expr(dyn.get("linear_drag_coefficient"), 0);
        }
        component = "particle_motion_parametric";
        JsonObject par = comp(components, "particle_motion_parametric");
        Vec3Expression relative = par != null && par.has("relative_position") ? vec(par.get("relative_position")) : null;
        return new ParticleMotion(scalar, velocity, accel, drag, relative);
    }

    private ParticleTint readTint(JsonElement color) {
        if (color.isJsonArray()) return solid(color);
        if (color.isJsonPrimitive()) return hex(color.getAsString());
        JsonObject o = color.getAsJsonObject();
        MolangExpression interpolant = expr(o.get("interpolant"), 0);
        TreeMap<Double, ParticleTint.Solid> stops = new TreeMap<>();
        JsonElement gradient = o.has("gradient") ? o.get("gradient") : o;
        if (gradient.isJsonArray()) {
            JsonArray arr = gradient.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++)
                stops.put(arr.size() == 1 ? 0 : (double) i / (arr.size() - 1), solid(arr.get(i)));
        } else {
            for (Map.Entry<String, JsonElement> e : gradient.getAsJsonObject().entrySet()) {
                if (e.getKey().equals("interpolant")) continue;
                stops.put(Double.parseDouble(e.getKey()), solid(e.getValue()));
            }
        }
        return new ParticleTint.Gradient(interpolant, stops);
    }

    private ParticleTint.Solid solid(JsonElement e) {
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() && e.getAsString().trim().startsWith("#")) return hex(e.getAsString());
        if (e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            return new ParticleTint.Solid(expr(a.get(0), 1), expr(a.size() > 1 ? a.get(1) : null, 1), expr(a.size() > 2 ? a.get(2) : null, 1));
        }
        return hex(e.getAsString());
    }

    static ParticleTint.Solid hex(String s) {
        s = s.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 8) s = s.substring(2); // AARRGGBB
        if (s.length() != 6) throw new IllegalArgumentException("Bad colour '" + s + "'");
        int rgb = Integer.parseInt(s, 16);
        return new ParticleTint.Solid(
                MolangExpression.constant(((rgb >> 16) & 0xFF) / 255.0),
                MolangExpression.constant(((rgb >> 8) & 0xFF) / 255.0),
                MolangExpression.constant((rgb & 0xFF) / 255.0));
    }

    private RenderSettings readRender(@Nullable JsonObject o) {
        RenderSettings d = RenderSettings.DEFAULT;
        if (o == null) return d;
        return new RenderSettings(
                o.has("particle") ? o.get("particle").getAsString() : d.particle(),
                o.has("segment_ticks") ? o.get("segment_ticks").getAsInt() : d.segmentTicks(),
                o.has("refresh_ticks") ? o.get("refresh_ticks").getAsInt() : d.refreshTicks(),
                o.has("max_packets_per_tick") ? o.get("max_packets_per_tick").getAsInt() : d.maxPacketsPerTick(),
                o.has("max_alive") ? o.get("max_alive").getAsInt() : d.maxAlive(),
                o.has("view_distance") ? o.get("view_distance").getAsDouble() : d.viewDistance(),
                o.has("alt_particle") ? o.get("alt_particle").getAsString() : null);
    }

    // ------------------------------------------------------------------ primitives

    private static @Nullable JsonObject object(JsonObject parent, String key) {
        JsonElement e = parent.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static @Nullable JsonObject comp(JsonObject components, String name) {
        JsonElement e = components.get("minecraft:" + name);
        if (e == null) return null;
        return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && (e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : e.getAsDouble() != 0);
    }

    private MolangExpression expr(@Nullable JsonElement e, double fallback) {
        if (e == null || e.isJsonNull()) return MolangExpression.constant(fallback);
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isNumber()) return MolangExpression.constant(p.getAsDouble());
            if (p.isBoolean()) return p.getAsBoolean() ? MolangExpression.ONE : MolangExpression.ZERO;
            String s = p.getAsString();
            if (s.isBlank()) return MolangExpression.constant(fallback);
            return MolangParser.parse(s, variables, warnings::add);
        }
        throw new IllegalArgumentException("Expected a number or Molang string but got " + e);
    }

    private Vec3Expression vec(@Nullable JsonElement e) {
        if (e == null || e.isJsonNull()) return Vec3Expression.ZERO;
        if (!e.isJsonArray()) {
            MolangExpression v = expr(e, 0);
            return new Vec3Expression(v, v, v);
        }
        JsonArray a = e.getAsJsonArray();
        return new Vec3Expression(expr(a.size() > 0 ? a.get(0) : null, 0), expr(a.size() > 1 ? a.get(1) : null, 0), expr(a.size() > 2 ? a.get(2) : null, 0));
    }
}
