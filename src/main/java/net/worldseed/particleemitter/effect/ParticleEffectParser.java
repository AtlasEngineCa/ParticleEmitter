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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Reads the Snowstorm / Bedrock {@code format_version 1.10.0+} particle format. */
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
        String formatVersion = root.has("format_version") && root.get("format_version").isJsonPrimitive()
                ? root.get("format_version").getAsString() : "1.10.0";
        JsonObject effect = object(root, "particle_effect");
        if (effect == null) throw new IllegalArgumentException("Missing 'particle_effect'");
        JsonObject description = object(effect, "description");
        String identifier = description != null && description.has("identifier") ? description.get("identifier").getAsString() : "unnamed";
        JsonObject components = object(effect, "components");
        if (components == null) components = new JsonObject();

        try {
            component = "description.basic_render_parameters";
            RenderParameters renderParameters = readRenderParameters(description);

            JsonObject curves = object(effect, "curves");
            if (curves != null) readCurves(curves);

            Map<String, ParticleEvent.Action> events = readEvents(object(effect, "events"));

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
            ParticleEvent.EmitterEvents emitterEvents = readEmitterEvents(components);

            component = "particle_initialization";
            JsonObject pinit = comp(components, "particle_initialization");
            MolangExpression pCreate = pinit == null ? MolangExpression.ZERO : expr(pinit.get("creation_expression"), 0);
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

            ParticleEvent.ParticleEvents particleEvents = readParticleEvents(components);
            Set<String> expireInBlocks = readBlockSet(components, "particle_expire_if_in_blocks");
            Set<String> expireNotInBlocks = readBlockSet(components, "particle_expire_if_not_in_blocks");
            ParticleKillPlane killPlane = readKillPlane(components);

            ParticleMotion motion = readMotion(components);
            ParticleCollision collision = readCollision(components);
            ParticleBillboard billboard = readBillboard(components);

            component = "particle_appearance_tinting";
            JsonObject tinting = comp(components, "particle_appearance_tinting");
            ParticleTint tint = tinting == null || !tinting.has("color") ? ParticleTint.WHITE : readTint(tinting.get("color"));

            component = "particle_appearance_lighting";
            boolean lit = components.has("minecraft:particle_appearance_lighting");

            component = "description.minestom";
            JsonObject minestom = description == null ? null : object(description, "minestom");
            RenderSettings render = readRender(minestom);
            MolangExpression altWhen = minestom != null && minestom.has("alt_when") ? expr(minestom.get("alt_when"), 0) : null;
            if (render.altParticle() != null) net.worldseed.particleemitter.render.ParticleBackend.of(render.altParticle());

            return new ParticleEffect(identifier, formatVersion, renderParameters, variables, warnings,
                    localSpace, creation, update, rate, lifetime, shape, emitterEvents,
                    pCreate, pUpdate, pRender, maxLifetime, expiration, particleEvents,
                    expireInBlocks, expireNotInBlocks, killPlane, motion, collision,
                    billboard, tint, lit, events, render, altWhen);
        } catch (MolangException e) {
            throw new MolangException("Failed to parse " + component + " of " + identifier + ": " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Failed to parse " + component + " of " + identifier + ": " + e, e);
        }
    }

    // ------------------------------------------------------------------ description & curves

    private RenderParameters readRenderParameters(@Nullable JsonObject description) {
        JsonObject brp = description == null ? null : object(description, "basic_render_parameters");
        if (brp == null) return RenderParameters.DEFAULT;
        String material = brp.has("material") && brp.get("material").isJsonPrimitive()
                ? brp.get("material").getAsString() : RenderParameters.DEFAULT.material();
        String texture = brp.has("texture") && brp.get("texture").isJsonPrimitive()
                ? brp.get("texture").getAsString() : RenderParameters.DEFAULT.texture();
        return new RenderParameters(material, texture);
    }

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

    // ------------------------------------------------------------------ events

    private Map<String, ParticleEvent.Action> readEvents(@Nullable JsonObject eventsObj) {
        if (eventsObj == null) return Map.of();
        Map<String, ParticleEvent.Action> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : eventsObj.entrySet()) {
            component = "events." + entry.getKey();
            if (!entry.getValue().isJsonObject()) continue;
            ParticleEvent.Action action = readEventAction(entry.getValue().getAsJsonObject());
            if (action != null) result.put(entry.getKey(), action);
        }
        return result;
    }

    private @Nullable ParticleEvent.Action readEventAction(JsonObject obj) {
        List<ParticleEvent.Action> actions = new ArrayList<>();
        if (obj.has("sequence") && obj.get("sequence").isJsonArray()) {
            List<ParticleEvent.Action> seq = new ArrayList<>();
            for (JsonElement el : obj.getAsJsonArray("sequence")) {
                if (el.isJsonObject()) {
                    ParticleEvent.Action a = readEventAction(el.getAsJsonObject());
                    if (a != null) seq.add(a);
                }
            }
            if (!seq.isEmpty()) actions.add(new ParticleEvent.Action.Sequence(seq));
        }
        if (obj.has("randomize") && obj.get("randomize").isJsonArray()) {
            List<ParticleEvent.Action.WeightedOption> opts = new ArrayList<>();
            for (JsonElement el : obj.getAsJsonArray("randomize")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                double weight = o.has("weight") && o.get("weight").isJsonPrimitive() ? o.get("weight").getAsDouble() : 1.0;
                ParticleEvent.Action a = readEventAction(o);
                if (a != null) opts.add(new ParticleEvent.Action.WeightedOption(Math.max(0, weight), a));
            }
            if (!opts.isEmpty()) actions.add(new ParticleEvent.Action.Randomize(opts));
        }
        if (obj.has("particle_effect") && obj.get("particle_effect").isJsonObject()) {
            JsonObject pe = obj.getAsJsonObject("particle_effect");
            String effectId = pe.has("effect") ? pe.get("effect").getAsString() : "";
            ParticleEvent.SpawnType type = ParticleEvent.SpawnType.of(
                    pe.has("type") && pe.get("type").isJsonPrimitive() ? pe.get("type").getAsString() : null);
            MolangExpression pre = pe.has("pre_effect_expression") ? expr(pe.get("pre_effect_expression"), 0) : null;
            if (!effectId.isBlank()) actions.add(new ParticleEvent.Action.SpawnParticle(effectId, type, pre));
        }
        if (obj.has("sound_effect") && obj.get("sound_effect").isJsonObject()) {
            JsonObject se = obj.getAsJsonObject("sound_effect");
            String sound = se.has("event_name") ? se.get("event_name").getAsString() : "";
            if (!sound.isBlank()) actions.add(new ParticleEvent.Action.PlaySound(sound));
        }
        if (obj.has("expression")) {
            actions.add(new ParticleEvent.Action.RunExpression(expr(obj.get("expression"), 0)));
        } else if (obj.has("node_expression")) {
            actions.add(new ParticleEvent.Action.RunExpression(expr(obj.get("node_expression"), 0)));
        }
        if (actions.isEmpty()) return null;
        return actions.size() == 1 ? actions.getFirst() : new ParticleEvent.Action.Sequence(actions);
    }

    private ParticleEvent.EmitterEvents readEmitterEvents(JsonObject components) {
        JsonObject o = comp(components, "emitter_lifetime_events");
        if (o == null) return ParticleEvent.EmitterEvents.EMPTY;
        component = "emitter_lifetime_events";
        List<String> creation = readStringList(o.get("creation_event"));
        List<String> expiration = readStringList(o.get("expiration_event"));
        TreeMap<Double, List<String>> timeline = readEventMap(object(o, "timeline"));
        TreeMap<Double, List<String>> travel = readEventMap(object(o, "travel_distance_events"));
        List<ParticleEvent.LoopingTravelEvent> loopingTravel = new ArrayList<>();
        if (o.has("looping_travel_distance_events") && o.get("looping_travel_distance_events").isJsonArray()) {
            for (JsonElement el : o.getAsJsonArray("looping_travel_distance_events")) {
                if (!el.isJsonObject()) continue;
                JsonObject lo = el.getAsJsonObject();
                double dist = lo.has("distance") && lo.get("distance").isJsonPrimitive() ? lo.get("distance").getAsDouble() : 0;
                List<String> evs = readStringList(lo.get("effects"));
                if (dist > 0 && !evs.isEmpty()) loopingTravel.add(new ParticleEvent.LoopingTravelEvent(dist, evs));
            }
        }
        return new ParticleEvent.EmitterEvents(creation, expiration, timeline, travel, loopingTravel);
    }

    private ParticleEvent.ParticleEvents readParticleEvents(JsonObject components) {
        JsonObject o = comp(components, "particle_lifetime_events");
        if (o == null) return ParticleEvent.ParticleEvents.EMPTY;
        component = "particle_lifetime_events";
        List<String> creation = readStringList(o.get("creation_event"));
        List<String> expiration = readStringList(o.get("expiration_event"));
        TreeMap<Double, List<String>> timeline = readEventMap(object(o, "timeline"));
        return new ParticleEvent.ParticleEvents(creation, expiration, timeline);
    }

    private static List<String> readStringList(@Nullable JsonElement el) {
        if (el == null || el.isJsonNull()) return List.of();
        if (el.isJsonPrimitive()) return List.of(el.getAsString());
        if (el.isJsonArray()) {
            List<String> out = new ArrayList<>();
            for (JsonElement e : el.getAsJsonArray()) {
                if (e.isJsonPrimitive()) out.add(e.getAsString());
            }
            return out;
        }
        return List.of();
    }

    private static TreeMap<Double, List<String>> readEventMap(@Nullable JsonObject obj) {
        TreeMap<Double, List<String>> map = new TreeMap<>();
        if (obj == null) return map;
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            double key = Double.parseDouble(e.getKey());
            List<String> list = readStringList(e.getValue());
            if (!list.isEmpty()) map.put(key, list);
        }
        return map;
    }

    // ------------------------------------------------------------------ emitter components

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
            return new EmitterShape.Point(vec(o.get("offset")), o.has("direction") && o.get("direction").isJsonArray() ? vec(o.get("direction")) : null);
        }
        if ((o = comp(components, "emitter_shape_custom")) != null) {
            component = "emitter_shape_custom";
            return new EmitterShape.Point(vec(o.get("offset")), o.has("direction") && o.get("direction").isJsonArray() ? vec(o.get("direction")) : null);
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

    // ------------------------------------------------------------------ particle components

    private Set<String> readBlockSet(JsonObject components, String compName) {
        JsonElement el = components.get("minecraft:" + compName);
        if (el == null || !el.isJsonArray()) return Set.of();
        component = compName;
        Set<String> set = new LinkedHashSet<>();
        for (JsonElement item : el.getAsJsonArray()) {
            if (item.isJsonPrimitive()) {
                set.add(normalizeBlockId(item.getAsString()));
            } else if (item.isJsonObject() && item.getAsJsonObject().has("name")) {
                set.add(normalizeBlockId(item.getAsJsonObject().get("name").getAsString()));
            }
        }
        return set;
    }

    static String normalizeBlockId(String id) {
        String s = id.trim().toLowerCase(Locale.ROOT);
        return s.contains(":") ? s : "minecraft:" + s;
    }

    private @Nullable ParticleKillPlane readKillPlane(JsonObject components) {
        JsonElement el = components.get("minecraft:particle_kill_plane");
        if (el == null || !el.isJsonArray()) return null;
        component = "particle_kill_plane";
        JsonArray a = el.getAsJsonArray();
        if (a.size() < 4) return null;
        return new ParticleKillPlane(
                a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble(), a.get(3).getAsDouble());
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

        component = "particle_initial_spin";
        JsonObject spin = comp(components, "particle_initial_spin");
        MolangExpression initialRot = spin == null ? MolangExpression.ZERO : expr(spin.get("rotation"), 0);
        MolangExpression initialRotRate = spin == null ? MolangExpression.ZERO : expr(spin.get("rotation_rate"), 0);

        component = "particle_motion_dynamic";
        JsonObject dyn = comp(components, "particle_motion_dynamic");
        Vec3Expression accel = Vec3Expression.ZERO;
        MolangExpression drag = MolangExpression.ZERO;
        MolangExpression rotAccel = MolangExpression.ZERO;
        MolangExpression rotDrag = MolangExpression.ZERO;
        if (dyn != null) {
            if (dyn.has("linear_acceleration")) accel = vec(dyn.get("linear_acceleration"));
            drag = expr(dyn.get("linear_drag_coefficient"), 0);
            rotAccel = expr(dyn.get("rotation_acceleration"), 0);
            rotDrag = expr(dyn.get("rotation_drag_coefficient"), 0);
        }

        component = "particle_motion_parametric";
        JsonObject par = comp(components, "particle_motion_parametric");
        Vec3Expression relative = par != null && par.has("relative_position") ? vec(par.get("relative_position")) : null;
        Vec3Expression parDir = par != null && par.has("direction") ? vec(par.get("direction")) : null;
        MolangExpression parRot = par != null && par.has("rotation") ? expr(par.get("rotation"), 0) : null;

        return new ParticleMotion(scalar, velocity, accel, drag, relative,
                initialRot, initialRotRate, rotAccel, rotDrag, parDir, parRot);
    }

    private @Nullable ParticleCollision readCollision(JsonObject components) {
        JsonObject o = comp(components, "particle_motion_collision");
        if (o == null) return null;
        component = "particle_motion_collision";
        MolangExpression enabled = o.has("enabled") ? expr(o.get("enabled"), 1) : MolangExpression.ONE;
        double drag = number(o, "collision_drag", 0);
        double restitution = number(o, "coefficient_of_restitution", 0);
        double radius = number(o, "collision_radius", 0.1);
        boolean expire = bool(o, "expire_on_contact");
        List<ParticleCollision.CollisionEvent> events = new ArrayList<>();
        JsonElement evEl = o.get("events");
        if (evEl != null) {
            if (evEl.isJsonArray()) {
                for (JsonElement e : evEl.getAsJsonArray()) readCollisionEvent(e, events);
            } else if (evEl.isJsonObject()) {
                readCollisionEvent(evEl, events);
            }
        }
        return new ParticleCollision(enabled, drag, restitution, radius, expire, events);
    }

    private static void readCollisionEvent(JsonElement e, List<ParticleCollision.CollisionEvent> out) {
        if (!e.isJsonObject()) return;
        JsonObject o = e.getAsJsonObject();
        if (!o.has("event") || !o.get("event").isJsonPrimitive()) return;
        String name = o.get("event").getAsString();
        double minSpeed = number(o, "min_speed", 0);
        out.add(new ParticleCollision.CollisionEvent(name, minSpeed));
    }

    private ParticleBillboard readBillboard(JsonObject components) {
        component = "particle_appearance_billboard";
        JsonObject b = comp(components, "particle_appearance_billboard");
        if (b == null) return ParticleBillboard.DEFAULT;

        MolangExpression sx = MolangExpression.constant(0.1), sy = MolangExpression.constant(0.1);
        if (b.has("size")) {
            JsonElement s = b.get("size");
            if (s.isJsonArray()) {
                JsonArray a = s.getAsJsonArray();
                sx = expr(a.size() > 0 ? a.get(0) : null, 0.1);
                sy = expr(a.size() > 1 ? a.get(1) : null, 0.1);
            } else {
                sx = sy = expr(s, 0.1);
            }
        }

        ParticleBillboard.FacingMode facing = ParticleBillboard.FacingMode.of(
                b.has("facing_camera_mode") && b.get("facing_camera_mode").isJsonPrimitive()
                        ? b.get("facing_camera_mode").getAsString() : null);

        ParticleBillboard.DirectionSpec dirSpec = ParticleBillboard.DirectionSpec.DEFAULT;
        JsonObject dirObj = object(b, "direction");
        if (dirObj != null) {
            String modeStr = dirObj.has("mode") && dirObj.get("mode").isJsonPrimitive()
                    ? dirObj.get("mode").getAsString().toLowerCase(Locale.ROOT) : "derive_from_velocity";
            ParticleBillboard.DirectionMode mode = modeStr.equals("custom_direction")
                    ? ParticleBillboard.DirectionMode.CUSTOM_DIRECTION
                    : ParticleBillboard.DirectionMode.DERIVE_FROM_VELOCITY;
            double threshold = number(dirObj, "min_speed_threshold", 0.01);
            Vec3Expression customDir = dirObj.has("custom_direction") ? vec(dirObj.get("custom_direction")) : null;
            dirSpec = new ParticleBillboard.DirectionSpec(mode, threshold, customDir);
        }

        ParticleBillboard.UvSpec uvSpec = null;
        JsonObject uv = object(b, "uv");
        if (uv != null) {
            int texW = (int) Math.max(1, Math.round(number(uv, "texture_width", 16)));
            int texH = (int) Math.max(1, Math.round(number(uv, "texture_height", 16)));
            ParticleBillboard.FlipbookUv flipbook = null;
            ParticleBillboard.StaticUv staticUv = null;
            JsonObject fb = object(uv, "flipbook");
            if (fb != null) {
                MolangExpression baseU = MolangExpression.ZERO, baseV = MolangExpression.ZERO;
                if (fb.has("base_UV") && fb.get("base_UV").isJsonArray()) {
                    JsonArray a = fb.getAsJsonArray("base_UV");
                    baseU = expr(a.size() > 0 ? a.get(0) : null, 0);
                    baseV = expr(a.size() > 1 ? a.get(1) : null, 0);
                }
                double sizeU = texW, sizeV = texH;
                if (fb.has("size_UV") && fb.get("size_UV").isJsonArray()) {
                    JsonArray a = fb.getAsJsonArray("size_UV");
                    if (a.size() > 0) sizeU = a.get(0).getAsDouble();
                    if (a.size() > 1) sizeV = a.get(1).getAsDouble();
                }
                double stepU = 0, stepV = 0;
                if (fb.has("step_UV") && fb.get("step_UV").isJsonArray()) {
                    JsonArray a = fb.getAsJsonArray("step_UV");
                    if (a.size() > 0) stepU = a.get(0).getAsDouble();
                    if (a.size() > 1) stepV = a.get(1).getAsDouble();
                }
                double fps = number(fb, "frames_per_second", 1);
                MolangExpression maxFrame = expr(fb.get("max_frame"), 1);
                boolean stretch = bool(fb, "stretch_to_lifetime");
                boolean loop = bool(fb, "loop");
                flipbook = new ParticleBillboard.FlipbookUv(baseU, baseV, sizeU, sizeV, stepU, stepV, fps, maxFrame, stretch, loop);
            } else if (uv.has("uv") || uv.has("uv_size")) {
                MolangExpression u = MolangExpression.ZERO, v = MolangExpression.ZERO;
                MolangExpression su = MolangExpression.constant(texW), sv = MolangExpression.constant(texH);
                if (uv.has("uv") && uv.get("uv").isJsonArray()) {
                    JsonArray a = uv.getAsJsonArray("uv");
                    u = expr(a.size() > 0 ? a.get(0) : null, 0);
                    v = expr(a.size() > 1 ? a.get(1) : null, 0);
                }
                if (uv.has("uv_size") && uv.get("uv_size").isJsonArray()) {
                    JsonArray a = uv.getAsJsonArray("uv_size");
                    su = expr(a.size() > 0 ? a.get(0) : null, texW);
                    sv = expr(a.size() > 1 ? a.get(1) : null, texH);
                }
                staticUv = new ParticleBillboard.StaticUv(u, v, su, sv);
            }
            uvSpec = new ParticleBillboard.UvSpec(texW, texH, staticUv, flipbook);
        }

        return new ParticleBillboard(sx, sy, facing, dirSpec, uvSpec);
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
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() && e.getAsString().trim().startsWith("#"))
            return hex(e.getAsString());
        if (e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            return new ParticleTint.Solid(
                    expr(a.size() > 0 ? a.get(0) : null, 1),
                    expr(a.size() > 1 ? a.get(1) : null, 1),
                    expr(a.size() > 2 ? a.get(2) : null, 1),
                    expr(a.size() > 3 ? a.get(3) : null, 1));
        }
        return hex(e.getAsString());
    }

    static ParticleTint.Solid hex(String s) {
        s = s.trim();
        if (s.startsWith("#")) s = s.substring(1);
        double a = 1.0;
        if (s.length() == 8) {
            a = Integer.parseInt(s.substring(0, 2), 16) / 255.0;
            s = s.substring(2); // AARRGGBB
        }
        if (s.length() != 6) throw new IllegalArgumentException("Bad colour '" + s + "'");
        int rgb = Integer.parseInt(s, 16);
        return new ParticleTint.Solid(
                MolangExpression.constant(((rgb >> 16) & 0xFF) / 255.0),
                MolangExpression.constant(((rgb >> 8) & 0xFF) / 255.0),
                MolangExpression.constant((rgb & 0xFF) / 255.0),
                MolangExpression.constant(a));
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

    private static double number(JsonObject o, String key, double fallback) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : fallback;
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
