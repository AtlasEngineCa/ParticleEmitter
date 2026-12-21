package net.worldseed.particleemitter.render;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.worldseed.particleemitter.effect.ParticleBillboard;
import net.worldseed.particleemitter.effect.ParticleEffect;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Resource-pack custom font atlas for rendering completely custom Snowstorm particle textures and
 * flipbooks via Minecraft {@code TextDisplay} entities.
 * <p>
 * Each unique sprite frame is assigned a Private Use Area codepoint ({@code U+E000+}) inside a
 * custom font ({@code assets/<namespace>/font/<fontName>.json}) and exported as a cropped PNG under
 * {@code assets/<namespace>/textures/particle/}. At runtime, {@link TextDisplayRenderer} renders
 * each particle as a single-character {@link net.kyori.adventure.text.Component} styled with this
 * font and tinted with exact RGB/alpha.
 */
public final class ParticleFontAtlas {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int DEFAULT_GLYPH_HEIGHT = 8;
    private static final int PUA_START = 0xE000;

    /** One sprite frame mapped to a custom font glyph. */
    public record Glyph(char codepoint, String spriteFile, double aspectRatio) {
        public String asString() {
            return String.valueOf(codepoint);
        }
    }

    /** Frame sequence for one effect (length 1 for static sprites, N for flipbooks). */
    public record SpriteEntry(String key, List<Glyph> frames) {
        public SpriteEntry {
            frames = List.copyOf(frames);
        }

        public Glyph frame(int index) {
            if (frames.isEmpty()) throw new IllegalStateException("Empty sprite entry: " + key);
            int clamped = Math.max(0, Math.min(frames.size() - 1, index));
            return frames.get(clamped);
        }
    }

    private final Key fontKey;
    private final int glyphHeight;
    private final Map<String, SpriteEntry> entries;
    private final Map<String, byte[]> spritePngs;

    private ParticleFontAtlas(Key fontKey, int glyphHeight,
                              Map<String, SpriteEntry> entries,
                              Map<String, byte[]> spritePngs) {
        this.fontKey = fontKey;
        this.glyphHeight = glyphHeight;
        this.entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        this.spritePngs = Collections.unmodifiableMap(new LinkedHashMap<>(spritePngs));
    }

    public static Builder builder() {
        return new Builder();
    }

    public Key fontKey() {
        return fontKey;
    }

    public int glyphHeight() {
        return glyphHeight;
    }

    public @Nullable SpriteEntry resolve(ParticleEffect effect) {
        SpriteEntry byId = entries.get(effect.identifier());
        if (byId != null) return byId;
        return entries.get(normalizeTextureKey(effect.renderParameters().texture()));
    }

    public @Nullable SpriteEntry get(String key) {
        SpriteEntry direct = entries.get(key);
        if (direct != null) return direct;
        return entries.get(normalizeTextureKey(key));
    }

    public Map<String, SpriteEntry> entries() {
        return entries;
    }

    public Map<String, byte[]> spritePngs() {
        return spritePngs;
    }

    /** Builds the Minecraft custom font JSON ({@code assets/<ns>/font/<name>.json}). */
    public JsonObject buildFontJson() {
        JsonArray providers = new JsonArray();
        Map<Character, Glyph> unique = new LinkedHashMap<>();
        for (SpriteEntry entry : entries.values()) {
            for (Glyph g : entry.frames()) unique.putIfAbsent(g.codepoint(), g);
        }
        int ascent = Math.max(1, glyphHeight - 1);
        for (Glyph g : unique.values()) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "bitmap");
            p.addProperty("file", fontKey.namespace() + ":particle/" + g.spriteFile());
            p.addProperty("ascent", ascent);
            p.addProperty("height", glyphHeight);
            JsonArray chars = new JsonArray();
            chars.add(g.asString());
            p.add("chars", chars);
            providers.add(p);
        }
        JsonObject root = new JsonObject();
        root.add("providers", providers);
        return root;
    }

    /** Writes the font JSON and all cropped sprite PNGs into a Minecraft resource pack root directory. */
    public void writeResourcePack(Path resourcePackRoot) throws IOException {
        Path fontPath = resourcePackRoot.resolve("assets")
                .resolve(fontKey.namespace())
                .resolve("font")
                .resolve(fontKey.value() + ".json");
        Path texDir = resourcePackRoot.resolve("assets")
                .resolve(fontKey.namespace())
                .resolve("textures")
                .resolve("particle");
        Files.createDirectories(fontPath.getParent());
        Files.createDirectories(texDir);
        Files.writeString(fontPath, GSON.toJson(buildFontJson()), StandardCharsets.UTF_8);
        for (Map.Entry<String, byte[]> e : spritePngs.entrySet()) {
            Files.write(texDir.resolve(e.getKey()), e.getValue());
        }
    }

    /** Serializes the runtime lookup table (without PNG bytes) so a server can load it cleanly at startup. */
    public JsonObject toManifestJson() {
        JsonObject root = new JsonObject();
        root.addProperty("font", fontKey.asString());
        root.addProperty("glyph_height", glyphHeight);
        JsonObject map = new JsonObject();
        for (SpriteEntry entry : entries.values()) {
            JsonArray frames = new JsonArray();
            for (Glyph g : entry.frames()) {
                JsonObject fo = new JsonObject();
                fo.addProperty("codepoint", (int) g.codepoint());
                fo.addProperty("file", g.spriteFile());
                fo.addProperty("aspect", g.aspectRatio());
                frames.add(fo);
            }
            map.add(entry.key(), frames);
        }
        root.add("entries", map);
        return root;
    }

    public void saveManifest(Path file) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(toManifestJson()), StandardCharsets.UTF_8);
    }

    public static ParticleFontAtlas fromManifestJson(JsonObject root) {
        Key fontKey = Key.key(root.get("font").getAsString());
        int height = root.has("glyph_height") ? root.get("glyph_height").getAsInt() : DEFAULT_GLYPH_HEIGHT;
        Map<String, SpriteEntry> entries = new LinkedHashMap<>();
        JsonObject map = root.getAsJsonObject("entries");
        if (map != null) {
            for (Map.Entry<String, JsonElement> e : map.entrySet()) {
                List<Glyph> frames = new ArrayList<>();
                for (JsonElement fe : e.getValue().getAsJsonArray()) {
                    JsonObject fo = fe.getAsJsonObject();
                    char cp = (char) fo.get("codepoint").getAsInt();
                    String file = fo.get("file").getAsString();
                    double aspect = fo.has("aspect") ? fo.get("aspect").getAsDouble() : 1.0;
                    frames.add(new Glyph(cp, file, aspect));
                }
                entries.put(e.getKey(), new SpriteEntry(e.getKey(), frames));
            }
        }
        return new ParticleFontAtlas(fontKey, height, entries, Map.of());
    }

    public static ParticleFontAtlas loadManifest(Path file) throws IOException {
        return fromManifestJson(JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject());
    }

    static String normalizeTextureKey(String tex) {
        String s = tex.replace('\\', '/').trim();
        if (s.endsWith(".png")) s = s.substring(0, s.length() - 4);
        return s;
    }

    public static final class Builder {
        private String namespace = "worldseed";
        private String fontName = "particles";
        private int glyphHeight = DEFAULT_GLYPH_HEIGHT;
        private int nextCodepoint = PUA_START;
        private final Map<String, SpriteEntry> entries = new LinkedHashMap<>();
        private final Map<String, Glyph> dedup = new LinkedHashMap<>();
        private final Map<String, byte[]> spritePngs = new LinkedHashMap<>();

        public Builder namespace(String namespace) {
            this.namespace = Objects.requireNonNull(namespace);
            return this;
        }

        public Builder fontName(String fontName) {
            this.fontName = Objects.requireNonNull(fontName);
            return this;
        }

        public Builder glyphHeight(int height) {
            if (height < 1) throw new IllegalArgumentException("glyphHeight must be >= 1");
            this.glyphHeight = height;
            return this;
        }

        /** Registers a single full-texture sprite under {@code key} (effect id or texture path). */
        public Builder addSprite(String key, byte[] pngBytes) throws IOException {
            BufferedImage img = decodePng(pngBytes, key);
            Glyph glyph = registerCrop(key, img, 0, 0, img.getWidth(), img.getHeight());
            entries.put(key, new SpriteEntry(key, List.of(glyph)));
            return this;
        }

        /** Registers a pre-sliced flipbook sequence under {@code key}. */
        public Builder addFlipbook(String key, List<byte[]> framePngs) throws IOException {
            List<Glyph> glyphs = new ArrayList<>(framePngs.size());
            for (int i = 0; i < framePngs.size(); i++) {
                BufferedImage img = decodePng(framePngs.get(i), key + "[" + i + "]");
                glyphs.add(registerCrop(key + "_" + i, img, 0, 0, img.getWidth(), img.getHeight()));
            }
            entries.put(key, new SpriteEntry(key, glyphs));
            return this;
        }

        /**
         * Extracts every static or flipbook frame required by a {@link ParticleEffect} from its
         * source PNG resolved via {@code textureResolver} (given {@code effect.renderParameters().texture()}).
         */
        public Builder addEffect(ParticleEffect effect, Function<String, byte @Nullable []> textureResolver) throws IOException {
            String tex = effect.renderParameters().texture();
            byte[] png = textureResolver.apply(tex);
            if (png == null) png = textureResolver.apply(normalizeTextureKey(tex));
            if (png == null && !tex.endsWith(".png")) png = textureResolver.apply(tex + ".png");
            if (png == null) return this;
            return addEffect(effect, png);
        }

        /** Extracts every static or flipbook frame required by a {@link ParticleEffect} from the given PNG bytes. */
        public Builder addEffect(ParticleEffect effect, byte[] pngBytes) throws IOException {
            BufferedImage img = decodePng(pngBytes, effect.identifier());
            String texKey = normalizeTextureKey(effect.renderParameters().texture());
            ParticleBillboard.UvSpec uv = effect.billboard().uv();
            List<Glyph> frames = new ArrayList<>();

            if (uv == null) {
                frames.add(registerCrop(texKey, img, 0, 0, img.getWidth(), img.getHeight()));
            } else {
                double sx = img.getWidth() / (double) Math.max(1, uv.textureWidth());
                double sy = img.getHeight() / (double) Math.max(1, uv.textureHeight());
                if (uv.flipbook() != null) {
                    ParticleBillboard.FlipbookUv fb = uv.flipbook();
                    double baseU = fb.baseU().isConstant() ? fb.baseU().evaluate(null) : 0;
                    double baseV = fb.baseV().isConstant() ? fb.baseV().evaluate(null) : 0;
                    int count = fb.staticFrameCount();
                    for (int f = 0; f < count; f++) {
                        int x = clampCoord((int) Math.round((baseU + fb.stepU() * f) * sx), 0, img.getWidth() - 1);
                        int y = clampCoord((int) Math.round((baseV + fb.stepV() * f) * sy), 0, img.getHeight() - 1);
                        int w = clampSize((int) Math.round(fb.sizeU() * sx), img.getWidth() - x);
                        int h = clampSize((int) Math.round(fb.sizeV() * sy), img.getHeight() - y);
                        frames.add(registerCrop(texKey + ":" + x + "," + y + "," + w + "," + h, img, x, y, w, h));
                    }
                } else if (uv.staticUv() != null) {
                    ParticleBillboard.StaticUv su = uv.staticUv();
                    double u0 = su.u().isConstant() ? su.u().evaluate(null) : 0;
                    double v0 = su.v().isConstant() ? su.v().evaluate(null) : 0;
                    double uw = su.sizeU().isConstant() ? su.sizeU().evaluate(null) : uv.textureWidth();
                    double vh = su.sizeV().isConstant() ? su.sizeV().evaluate(null) : uv.textureHeight();
                    int x = clampCoord((int) Math.round(u0 * sx), 0, img.getWidth() - 1);
                    int y = clampCoord((int) Math.round(v0 * sy), 0, img.getHeight() - 1);
                    int w = clampSize((int) Math.round(uw * sx), img.getWidth() - x);
                    int h = clampSize((int) Math.round(vh * sy), img.getHeight() - y);
                    frames.add(registerCrop(texKey + ":" + x + "," + y + "," + w + "," + h, img, x, y, w, h));
                } else {
                    frames.add(registerCrop(texKey, img, 0, 0, img.getWidth(), img.getHeight()));
                }
            }

            entries.put(effect.identifier(), new SpriteEntry(effect.identifier(), frames));
            return this;
        }

        private Glyph registerCrop(String dedupKey, BufferedImage img, int x, int y, int w, int h) throws IOException {
            Glyph existing = dedup.get(dedupKey);
            if (existing != null) return existing;
            if (nextCodepoint > 0xF8FF) throw new IllegalStateException("Exceeded Unicode Private Use Area capacity (6400 sprites)");
            char cp = (char) nextCodepoint++;
            String file = "sprite_" + Integer.toHexString(cp) + ".png";
            BufferedImage cropped = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            boolean edge = false;
            for (int py = 0; py < h; py++)
                for (int px = 0; px < w; px++) {
                    int argb = img.getRGB(x + px, y + py);
                    cropped.setRGB(px, py, argb);
                    edge |= px == w - 1 && argb >>> 24 != 0;
                }
            // The client takes a glyph's width from its last column that is not fully transparent and
            // centres the text by it, so a sprite with an empty right edge would be drawn off its
            // centre. An alpha of 1/255 holds the full width and is too faint for the shader to draw.
            if (!edge) cropped.setRGB(w - 1, 0, 0x01FFFFFF);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(cropped, "png", out);
            spritePngs.put(file, out.toByteArray());
            Glyph glyph = new Glyph(cp, file, h == 0 ? 1.0 : (double) w / h);
            dedup.put(dedupKey, glyph);
            return glyph;
        }

        public ParticleFontAtlas build() {
            return new ParticleFontAtlas(Key.key(namespace, fontName), glyphHeight, entries, spritePngs);
        }

        private static BufferedImage decodePng(byte[] bytes, String label) throws IOException {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null) throw new IOException("Could not decode PNG for particle sprite '" + label + "'");
            return img;
        }

        private static int clampCoord(int v, int lo, int hi) {
            return Math.max(lo, Math.min(hi, v));
        }

        private static int clampSize(int v, int max) {
            return Math.max(1, Math.min(max, v));
        }
    }
}
