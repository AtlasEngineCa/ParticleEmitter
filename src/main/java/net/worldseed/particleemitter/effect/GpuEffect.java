package net.worldseed.particleemitter.effect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minestom.server.coordinate.Vec;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * An effect the client's graphics card plays by itself, read from {@code description.minestom.gpu}. Each layer is a set
 * of pixel sprites, a palette and a motion, packed into one glyph of a font; a whole burst is then one text display.
 * Lengths are in pixels (1/16 block) and times in seconds.
 *
 * @param layers   what the effect draws
 * @param palettes the same layers in the effect's other palettes, by name
 */
public record GpuEffect(List<Layer> layers, Map<String, List<Layer>> palettes) {
    private static final JsonObject SPRITES, PRESETS;
    /** In the expressions of a {@link Layer#plain} layer: how much longer than wide the effect is played. */
    public static final String LENGTH = "gpu_length";
    private static final List<String> STYLES = List.of("puff", "", "", "", "spark", "ember", "flash", "tumble", "", "flame");

    static {
        try (var in = new InputStreamReader(Objects.requireNonNull(GpuEffect.class.getResourceAsStream("/net/worldseed/particleemitter/gpu/presets.json")), StandardCharsets.UTF_8)) {
            JsonObject o = JsonParser.parseReader(in).getAsJsonObject();
            SPRITES = o.getAsJsonObject("sprites");
            PRESETS = o.getAsJsonObject("presets");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public enum Type { PARTICLES, RIBBON, RING, PIT }

    /**
     * One text display's worth of an effect.
     *
     * @param glyph     sprites, palette and motion as the shader reads them
     * @param count     particles, over all chunks
     * @param ticks     how long a chunk is on screen
     * @param chunks    how many displays follow each other, {@code interval} seconds apart
     * @param start     seconds until the first one
     * @param offset    from the anchor, in pixels, turned by the yaw
     * @param direction where the particles go, turned by the yaw; null for up
     * @param outward   they go up and away from the anchor's floor point instead
     * @param aim       they go towards this locator instead ({@code EffectAnchor.locator})
     * @param scattered the layer has no heading of its own (on the ground, or rolling)
     * @param stretch   the particles fly further if the effect is played longer than wide
     * @param plain     the layer as the server simulates it, if the effect asks for that ({@code "simulate": true})
     */
    public record Layer(Type type, Glyph glyph, int count, int ticks, int chunks, double interval, double start,
                        Vec offset, @Nullable Vec direction, boolean outward, @Nullable String aim, boolean scattered,
                        boolean stretch, @Nullable ParticleEffect plain) {
        Layer with(ParticleEffect plain) {
            return new Layer(type, glyph, count, ticks, chunks, interval, start, offset, direction, outward, aim, scattered, stretch, plain);
        }
    }

    /** ARGB pixels, row by row. */
    public record Glyph(int width, int height, int[] pixels) {
    }

    public GpuEffect {
        layers = List.copyOf(layers);
        palettes = Map.copyOf(palettes);
    }

    /** The layers in the named palette, or as they are if there is no such palette. */
    public List<Layer> layers(@Nullable String palette) {
        return palette == null ? layers : palettes.getOrDefault(palette, layers);
    }

    /** The effect's layers also describe what the server simulates. */
    static boolean simulated(JsonElement json) {
        return json.isJsonObject() && flag(json.getAsJsonObject(), "simulate");
    }

    /**
     * Reads a {@code gpu} object, or an array of layers.
     *
     * @param description of the effect, for {@link #simulated} layers
     */
    static GpuEffect parse(JsonElement json, JsonObject description) {
        JsonObject o = json.isJsonObject() ? json.getAsJsonObject() : new JsonObject();
        JsonArray layers = json.isJsonArray() ? json.getAsJsonArray() : o.getAsJsonArray("layers");
        if (layers == null || layers.isEmpty()) throw new IllegalArgumentException("gpu needs layers");
        var palettes = new LinkedHashMap<String, List<Layer>>();
        JsonObject plain = simulated(json) ? description : null;
        if (o.has("palettes")) o.getAsJsonObject("palettes").entrySet().forEach(e -> palettes.put(e.getKey(), read(layers, e.getValue(), plain)));
        return new GpuEffect(read(layers, o.get("palette"), plain), palettes);
    }

    private static List<Layer> read(JsonArray layers, @Nullable JsonElement palette, @Nullable JsonObject plain) {
        var out = new ArrayList<Layer>();
        var keys = new ArrayList<JsonObject>();
        for (JsonElement e : layers) {
            JsonObject own = e.getAsJsonObject(), all = new JsonObject();
            String type = own.has("type") ? own.get("type").getAsString() : "particles";
            String preset = own.has("preset") ? own.get("preset").getAsString() : type.equals("particles") ? null : type;
            if (preset != null) {
                if (!PRESETS.has(preset)) throw new IllegalArgumentException("Unknown preset '" + preset + "', expected one of " + PRESETS.keySet());
                PRESETS.getAsJsonObject(preset).entrySet().forEach(x -> all.add(x.getKey(), x.getValue()));
            }
            if (palette != null) all.add("palette", palette);
            own.entrySet().forEach(x -> all.add(x.getKey(), x.getValue()));
            keys.add(all);
            out.add(switch (type) {
                case "particles" -> particles(all);
                case "ring" -> {
                    double life = number(all, "life", 0.45);
                    int ticks = (int) Math.ceil(life * 20) + 2;
                    int[][] head = {{2, 0, ticks}, {of(life, 50, "life"), 0, 0}, {}, {}, {0, 0, of(number(all, "radius", 16), 1, "radius")}};
                    yield still(Type.RING, all, glyph(head, palette(all, 2, 5), null, 0, 0), 1, ticks);
                }
                case "pit" -> { // its colours are for its parts, not from bright to dark, so it needs them all
                    double life = number(all, "duration", 2);
                    int ticks = Math.min(100, (int) Math.ceil(life * 20) + 2);
                    int[][] head = {{3, 0, ticks}, {}, {}, {}, {0, 0, of(number(all, "radius", 14), 1, "radius")}, {}, {0, of(life, 50, "duration"), 0}};
                    yield still(Type.PIT, all, glyph(head, palette(all, 15, 15), null, 0, 0), 21, ticks);
                }
                case "ribbon" -> ribbon(all);
                default -> throw new IllegalArgumentException("Unknown layer type '" + type + "'");
            });
        }
        return plain == null ? out : PlainLayer.add(out, keys, plain);
    }

    private static Layer still(Type type, JsonObject o, Glyph glyph, int count, int ticks) {
        return new Layer(type, glyph, count, ticks, 1, 0, number(o, "start", 0), vector(o, "offset", Vec.ZERO), null, false, null, false, false, null);
    }

    private static Layer particles(JsonObject o) {
        JsonElement named = o.get("sprite");
        if (named == null) throw new IllegalArgumentException("A layer needs a preset or a sprite");
        JsonObject sprite = named.isJsonObject() ? named.getAsJsonObject() : SPRITES.getAsJsonObject(named.getAsString());
        if (sprite == null) throw new IllegalArgumentException("Unknown sprite " + named + ", expected one of " + SPRITES.keySet());
        String style = sprite.has("style") ? sprite.get("style").getAsString() : "tumble";
        int kind = style.isEmpty() ? -1 : STYLES.indexOf(style);
        if (kind < 0) throw new IllegalArgumentException("Unknown sprite style '" + style + "'");
        JsonArray frames = sprite.getAsJsonArray("frames");
        int size = kind == 6 ? 16 : 8, columns = kind == 0 ? 8 : frames.size(), expected = switch (kind) { case 0 -> 32; case 4, 6 -> 4; case 5 -> 3; case 9 -> 6; default -> 0; };
        if (expected > 0 ? frames.size() != expected : frames.isEmpty() || frames.size() > 31)
            throw new IllegalArgumentException("Style '" + style + "' takes " + (expected > 0 ? expected : "1 to 31") + " frames, not " + frames.size());
        int rows = (frames.size() + columns - 1) / columns;
        int[] art = new int[columns * size * rows * size];
        for (int f = 0; f < frames.size(); f++) {
            String[] lines = frames.get(f).getAsString().split("\\|");
            for (int y = 0; y < Math.min(size, lines.length); y++)
                for (int x = 0; x < Math.min(size, lines[y].length()); x++) {
                    int shade = lines[y].charAt(x) - '0';
                    if (shade < 0) continue; // '.' and ' ' are clear
                    if (shade > 7) throw new IllegalArgumentException("A sprite's pixels are 0 to 7 or '.', not '" + lines[y].charAt(x) + "'");
                    art[(f / columns * size + y) * columns * size + f % columns * size + x] = 0xFF000000 | shade * 0x010101;
                }
        }

        double[] life = pair(o, "life", 1), grow = pair(o, "grow", 1);
        double duration = number(o, "duration", 0);
        boolean stream = duration > 0 && o.has("rate"), ground = flag(o, "ground"), roll = flag(o, "roll"), stretch = flag(o, "stretch");
        String aim = o.has("aim") ? o.get("aim").getAsString() : null;
        boolean outward = o.has("direction") && o.get("direction").isJsonPrimitive() && o.get("direction").getAsString().equals("outward");
        Vec direction = outward || !o.has("direction") ? null : vector(o, "direction", Vec.ZERO).normalize();
        boolean headed = direction != null || aim != null;
        // The shader reads the length from the bits that otherwise say how high above the floor the burst is.
        if (stretch && (!headed || ground || roll || number(o, "gravity", 0) > 0))
            throw new IllegalArgumentException("A layer with stretch needs a direction or an aim, and no gravity, ground or roll");
        int count = Math.max(1, stream ? (int) Math.round(duration * number(o, "rate", 20)) : (int) number(o, "count", 8));
        int chunks = !stream ? 1 : Math.min(count, Math.max(1, (int) Math.round(duration / number(o, "interval", aim == null ? 0.8 : 0.15))));
        double interval = stream ? duration / chunks : 0, delay = stream ? interval : duration;
        int ticks = Math.min(100, (int) Math.ceil((delay + Math.max(life[0], life[1])) * 20) + 2);
        int flags = (ground ? 1 : 0) | (roll ? 2 : 0) | (flag(o, "rim") ? 4 : 0) | (stream ? 8 : 0) | (headed ? 16 : 0) | (flag(o, "same_speed") ? 32 : 0) | (stretch ? 64 : 0);
        int[][] head = {{0, kind, ticks},
                {of(life[0], 50, "life"), of(life[1], 50, "life"), of(delay, 50, "duration")},
                {flags, of(number(o, "drag", 0), 20, "drag"), of(number(o, "lift", 0) + 128, 1, "lift")},
                {of(number(o, "gravity", 0), 1, "gravity"), of(number(o, "bounce", 0), 100, "bounce"), of(number(o, "wobble", 0), 20, "wobble")},
                {of(number(o, "speed", 0), 0.5, "speed"), of(number(o, "spread", 0), 100, "spread"), of(number(o, "radius", 0), 1, "radius")},
                {of(grow[0], 50, "grow"), of(grow[1], 50, "grow"), of(number(o, "size", 2), 16, "size")},
                {kind == 7 ? frames.size() : 0, 0, of(number(o, "spin", 0), 1, "spin")}};
        return new Layer(Type.PARTICLES, glyph(head, palette(o, 2, 8), art, columns * size, rows * size), count, ticks, chunks, interval,
                number(o, "start", 0), vector(o, "offset", Vec.ZERO), direction, outward, aim, roll || ground && !headed, stretch, null);
    }

    /** A blade's trail: {@code path} holds both ends of the edge at even steps through {@code duration}. */
    private static Layer ribbon(JsonObject o) {
        JsonArray path = o.getAsJsonArray("path");
        if (path == null || path.size() < 2 || path.size() > 60) throw new IllegalArgumentException("A ribbon needs a path of 2 to 60 steps");
        double duration = number(o, "duration", 0.3);
        int[] art = new int[path.size() * 4];
        for (int i = 0; i < path.size(); i++) {
            JsonArray step = path.get(i).getAsJsonArray();
            if (step.size() != 6) throw new IllegalArgumentException("A step of a ribbon's path is x, y, z of one end and of the other");
            for (int end = 0; end < 2; end++) {
                int high = 0, low = 0;
                for (int axis = 0; axis < 3; axis++) {
                    // The shader turns model space, which faces -Z, the way the anchor faces.
                    double v = step.get(end * 3 + axis).getAsDouble() * (axis == 1 ? 1 : -1);
                    int bits = (int) Math.rint((v + 512) * 64);
                    if (bits < 0 || bits > 65535) throw new IllegalArgumentException("A ribbon stays within 512 pixels of its anchor, not " + v);
                    high = high << 8 | bits >> 8;
                    low = low << 8 | bits & 255;
                }
                art[i * 4 + end * 2] = 0xFF000000 | high;
                art[i * 4 + end * 2 + 1] = 0xFF000000 | low;
            }
        }
        int ticks = (int) Math.ceil((duration + 0.15) * 20) + 2;
        int[][] head = {{1, 0, ticks}, {}, {}, {}, {}, {}, {path.size(), of(duration, 100, "duration"), 0}};
        return still(Type.RIBBON, o, glyph(head, palette(o, 2, 5), art, art.length, 1), 28, ticks);
    }

    /** Size markers in the corners, the motion in the first row, the palette in the second and the art below. */
    private static Glyph glyph(int[][] head, int[] palette, int @Nullable [] art, int artWidth, int artHeight) {
        int w = Math.max(Math.max(10, artWidth), palette.length > 10 ? palette.length + 1 : 0), h = 3 + artHeight;
        int[] pixels = new int[w * h];
        for (int i = 0; i < head.length; i++) {
            int[] p = head[i];
            pixels[1 + i] = p.length == 0 ? 0xFF000000 : 0xFF000000 | p[0] << 16 | p[1] << 8 | p[2];
        }
        for (int i = 0; i < palette.length; i++) pixels[w + i] = 0xFF000000 | palette[i];
        for (int y = 0; y < artHeight; y++) for (int x = 0; x < artWidth; x++) pixels[(y + 2) * w + x] = art[y * artWidth + x];
        for (int corner : new int[]{0, w - 1, (h - 1) * w, h * w - 1}) pixels[corner] = 0xFD << 24 | w << 16 | h << 8 | 167;
        return new Glyph(w, h, pixels);
    }

    // ------------------------------------------------------------------ primitives

    private static int of(double value, double unit, String name) {
        long v = (long) Math.rint(value * unit);
        if (v < 0 || v > 255) throw new IllegalArgumentException(name + " is out of range: " + value);
        return (int) v;
    }

    static double number(JsonObject o, String key, double fallback) {
        return o.has(key) ? o.get(key).getAsDouble() : fallback;
    }

    static boolean flag(JsonObject o, String key) {
        return o.has(key) && o.get(key).getAsBoolean();
    }

    static double[] pair(JsonObject o, String key, double fallback) {
        if (!o.has(key)) return new double[]{fallback, fallback};
        JsonElement e = o.get(key);
        if (!e.isJsonArray()) return new double[]{e.getAsDouble(), e.getAsDouble()};
        return new double[]{e.getAsJsonArray().get(0).getAsDouble(), e.getAsJsonArray().get(1).getAsDouble()};
    }

    private static Vec vector(JsonObject o, String key, Vec fallback) {
        if (!o.has(key)) return fallback;
        JsonArray a = o.getAsJsonArray(key);
        return new Vec(a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble());
    }

    /** Colours from young and lit to old and dark. A shorter palette ends in its last colour. */
    private static int[] palette(JsonObject o, int least, int size) {
        JsonArray a = o.getAsJsonArray("palette");
        if (a == null || a.size() < least) throw new IllegalArgumentException("A palette here needs at least " + least + " colours");
        int[] out = new int[size];
        for (int i = 0; i < size; i++) {
            String hex = a.get(Math.min(i, a.size() - 1)).getAsString();
            out[i] = Integer.parseInt(hex.startsWith("#") ? hex.substring(1) : hex, 16) & 0xFFFFFF;
        }
        return out;
    }
}
