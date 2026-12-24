package net.worldseed.particleemitter.render;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.worldseed.particleemitter.effect.GpuEffect;
import net.worldseed.particleemitter.effect.ParticleEffect;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.zip.ZipFile;

/**
 * The font that holds {@link GpuEffect}s, and the text shader that draws them. Build it once with the resource pack,
 * and give the server the manifest ({@code ParticleEffects.setGpuAtlas}).
 */
public final class GpuParticleAtlas {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String CORE = "assets/minecraft/shaders/core/text.";
    private static final List<String> PIECES = List.of("vertex_head", "vertex_body", "vertex_main", "fragment_body");

    private final Key font;
    /** Character by glyph hash, so a file changed after the pack was built is noticed instead of drawn wrong. */
    private final Map<String, String> characters;
    private final Map<String, GpuEffect.Glyph> glyphs;
    private final Map<GpuEffect.Glyph, String> hashes = Collections.synchronizedMap(new WeakHashMap<>());

    private GpuParticleAtlas(Key font, Map<String, String> characters, Map<String, GpuEffect.Glyph> glyphs) {
        this.font = font;
        this.characters = characters;
        this.glyphs = glyphs;
    }

    /** Holds every effect given that has a {@code gpu} section. */
    public static GpuParticleAtlas of(Key font, Iterable<ParticleEffect> effects) {
        var glyphs = new TreeMap<String, GpuEffect.Glyph>();
        for (ParticleEffect effect : effects) {
            if (effect.gpu() == null) continue;
            for (var layer : effect.gpu().layers()) glyphs.put(hash(layer.glyph()), layer.glyph());
            for (var layers : effect.gpu().palettes().values()) for (var layer : layers) glyphs.put(hash(layer.glyph()), layer.glyph());
        }
        if (glyphs.size() > 6400) throw new IllegalArgumentException("Too many different layers for one font: " + glyphs.size());
        var characters = new TreeMap<String, String>();
        for (String hash : glyphs.keySet()) characters.put(hash, String.valueOf((char) (0xE000 + characters.size())));
        return new GpuParticleAtlas(font, characters, glyphs);
    }

    public Key font() {
        return font;
    }

    /** The character that draws a layer, or null if the pack was built without it. */
    public @Nullable String character(GpuEffect.Layer layer) {
        return characters.get(hashes.computeIfAbsent(layer.glyph(), GpuParticleAtlas::hash));
    }

    // ------------------------------------------------------------------ resource pack

    /**
     * Writes the font, its textures and the pieces of shader. The shader itself is a change to Minecraft's own text
     * shader: add it with {@link #writeShaders}, or with {@link #merge} if the pack already changes that shader.
     */
    public void writeResourcePack(Path root) throws IOException {
        Path assets = root.resolve("assets").resolve(font.namespace());
        var sheets = new TreeMap<String, List<String>>();
        glyphs.forEach((hash, glyph) -> sheets.computeIfAbsent(glyph.width() + "x" + glyph.height(), _ -> new ArrayList<>()).add(hash));
        Path textures = Files.createDirectories(assets.resolve("textures").resolve(font.value()));
        JsonArray providers = new JsonArray();
        for (var sheet : sheets.entrySet()) {
            GpuEffect.Glyph first = glyphs.get(sheet.getValue().getFirst());
            int w = first.width(), h = first.height();
            var image = new BufferedImage(w, h * sheet.getValue().size(), BufferedImage.TYPE_INT_ARGB);
            JsonArray chars = new JsonArray();
            for (int i = 0; i < sheet.getValue().size(); i++) {
                String hash = sheet.getValue().get(i);
                image.setRGB(0, i * h, w, h, glyphs.get(hash).pixels(), 0, w);
                chars.add(characters.get(hash));
            }
            ImageIO.write(image, "png", textures.resolve(sheet.getKey() + ".png").toFile());
            JsonObject provider = new JsonObject();
            provider.addProperty("type", "bitmap");
            provider.addProperty("file", font.namespace() + ":" + font.value() + "/" + sheet.getKey() + ".png");
            provider.addProperty("height", 8);
            provider.addProperty("ascent", 7);
            provider.add("chars", chars);
            providers.add(provider);
        }
        JsonObject json = new JsonObject();
        json.add("providers", providers);
        Path file = assets.resolve("font").resolve(font.value() + ".json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(json));
        Path pieces = Files.createDirectories(assets.resolve("gpu_particles"));
        for (String piece : PIECES) Files.writeString(pieces.resolve(piece + ".glsl"), piece(piece));
    }

    /** Writes the text shader into the pack, starting from the one in a Minecraft client jar of the version the players use. */
    public static void writeShaders(Path root, Path clientJar) throws IOException {
        String vertex, fragment;
        try (var jar = new ZipFile(clientJar.toFile())) {
            vertex = read(jar, CORE + "vsh");
            fragment = read(jar, CORE + "fsh");
        }
        Shaders merged = merge(vertex, fragment);
        Files.createDirectories(root.resolve(CORE).getParent());
        Files.writeString(root.resolve(CORE + "vsh"), merged.vertex());
        Files.writeString(root.resolve(CORE + "fsh"), merged.fragment());
    }

    public record Shaders(String vertex, String fragment) {
    }

    /** Puts the particles into Minecraft 26.4's {@code text.vsh} and {@code text.fsh}, which may already carry other changes. */
    public static Shaders merge(String vertex, String fragment) {
        String sampler = "uniform sampler2D Sampler0;\n", transforms = "#include <minecraft:dynamictransforms.glsl>", main = "void main() {",
                colour = "vec4 calculateFinalColor(vec4 color) {", shaded = "vec4 color = texColor * vertexColor * ColorModulator;";
        String head = vertex.contains(sampler.strip()) ? piece("vertex_head").replace(sampler, "") : piece("vertex_head");
        vertex = replace(vertex, transforms, head + transforms);
        vertex = replace(vertex, main, piece("vertex_body") + main);
        int end = vertex.lastIndexOf('}');
        vertex = vertex.substring(0, end) + piece("vertex_main") + vertex.substring(end);
        fragment = replace(fragment, colour, piece("fragment_body") + colour);
        fragment = replace(fragment, shaded, shaded + "\n    #ifdef GPU_PARTICLES\n    if(fxA.z>=0)color=fxColor();\n    #endif");
        return new Shaders(vertex, fragment);
    }

    private static String replace(String source, String old, String with) {
        int at = source.indexOf(old);
        if (at < 0 || source.indexOf(old, at + 1) >= 0) throw new IllegalArgumentException("This is not Minecraft 26.4's text shader: expected one \"" + old + "\"");
        return source.substring(0, at) + with + source.substring(at + old.length());
    }

    private static String piece(String name) {
        try (InputStream in = GpuParticleAtlas.class.getResourceAsStream("/net/worldseed/particleemitter/gpu/" + name + ".glsl")) {
            return new String(Objects.requireNonNull(in, name).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(ZipFile jar, String name) throws IOException {
        var entry = jar.getEntry(name);
        if (entry == null) throw new IOException("No " + name + " in " + jar.getName());
        try (InputStream in = jar.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------ manifest

    public void saveManifest(Path file) throws IOException {
        JsonObject json = new JsonObject(), map = new JsonObject();
        characters.forEach(map::addProperty);
        json.addProperty("font", font.asString());
        json.add("characters", map);
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(json));
    }

    public static GpuParticleAtlas loadManifest(Path file) throws IOException {
        JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var characters = new TreeMap<String, String>();
        json.getAsJsonObject("characters").entrySet().forEach(e -> characters.put(e.getKey(), e.getValue().getAsString()));
        return new GpuParticleAtlas(Key.key(json.get("font").getAsString()), characters, Map.of());
    }

    private static String hash(GpuEffect.Glyph glyph) {
        var bytes = ByteBuffer.allocate(8 + glyph.pixels().length * 4).putInt(glyph.width()).putInt(glyph.height());
        for (int pixel : glyph.pixels()) bytes.putInt(pixel);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array()), 0, 10);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
