package net.worldseed.particleemitter.render;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.color.Color;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.network.packet.server.play.DestroyEntitiesPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.EntityPositionSyncPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.minestom.server.network.packet.server.play.data.PositionPath;
import net.worldseed.particleemitter.effect.ParticleBillboard;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Packet-level {@code TextDisplay} custom particle renderer.
 * <p>
 * Renders particles with full Snowstorm appearance parity: custom font-atlas bitmap sprites and
 * flipbook frames (or a zero-resource-pack solid RGBA quad when no atlas entry is present),
 * arbitrary RGBA tinting & alpha fade, non-uniform 2D sizing, centered 2D spin & 3D directional /
 * emitter-plane orientation, world vs full-bright lighting, and client-side interpolation of position
 * and appearance.
 */
public final class TextDisplayRenderer {
    /** 1 font pixel = 1/40 block at scale 1. */
    private static final double BLOCKS_PER_FONT_PX = 0.025;
    /** The background of a single space, in blocks at scale 1 (6 px wide, 10 px tall). */
    private static final double SPACE_WIDTH_BLOCKS = 6.0 * BLOCKS_PER_FONT_PX;
    private static final double SPACE_HEIGHT_BLOCKS = 10.0 * BLOCKS_PER_FONT_PX;
    /** Minecraft TextDisplay treats text_opacity < 26 strangely (forces opaque when <= 3); clamp visible opacity to 26..255. */
    public static final int MIN_VISIBLE_TEXT_OPACITY = 26;
    private static final int FULL_BRIGHT = (15 << 4) | (15 << 20);

    private TextDisplayRenderer() {
    }

    /** Complete snapshot of a TextDisplay particle's visual state. */
    public record ParticleVisual(
            double relX, double relY, double relZ,
            double halfWidth, double halfHeight,
            double spinDegrees,
            ParticleBillboard.FacingMode facingMode,
            double dirX, double dirY, double dirZ,
            double emitterYawDegrees,
            double r, double g, double b, double a,
            @Nullable ParticleFontAtlas atlas,
            @Nullable ParticleFontAtlas.Glyph glyph,
            boolean lit,
            double viewDistance
    ) {
    }

    public static SpawnEntityPacket spawnPacket(int entityId, UUID uuid, double x, double y, double z) {
        return new SpawnEntityPacket(entityId, uuid, EntityType.TEXT_DISPLAY, new Pos(x, y, z), 0f, 0, Vec.ZERO);
    }

    public static DestroyEntitiesPacket destroyPacket(List<Integer> entityIds) {
        return new DestroyEntitiesPacket(entityIds);
    }

    /**
     * Full metadata packet sent on spawn or to a late-joining viewer.
     *
     * @param interpolationTicks ticks the client takes over the move that follows the spawn
     */
    public static EntityMetaDataPacket fullMetaPacket(int entityId, ParticleVisual v, int interpolationTicks) {
        return fullMetaPacket(entityId, v, appearance(v), interpolationTicks);
    }

    /** The same, with an {@link #appearance} already worked out. */
    public static EntityMetaDataPacket fullMetaPacket(int entityId, ParticleVisual v, Map<Integer, Metadata.Entry<?>> appearance,
                                                      int interpolationTicks) {
        return fullMetaPacket(entityId, v, appearance, interpolationTicks, interpolationTicks);
    }

    /**
     * The same, with separate interpolation times for the look and for the move that follows. Leaves out
     * what a new TextDisplay has anyway: no shadow, centred text, no delay.
     */
    public static EntityMetaDataPacket fullMetaPacket(int entityId, ParticleVisual v, Map<Integer, Metadata.Entry<?>> appearance,
                                                      int lookTicks, int moveTicks) {
        Map<Integer, Metadata.Entry<?>> entries = new HashMap<>();
        entries.put(MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(Math.max(0, lookTicks)));
        entries.put(MetadataDef.Display.POSITION_ROTATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(Math.max(0, moveTicks)));
        entries.put(MetadataDef.Display.BILLBOARD_CONSTRAINTS.index(), Metadata.Byte((byte) billboardConstraint(v.facingMode()).ordinal()));
        entries.put(MetadataDef.Display.BRIGHTNESS_OVERRIDE.index(), Metadata.VarInt(v.lit() ? -1 : FULL_BRIGHT));
        entries.put(MetadataDef.Display.VIEW_RANGE.index(), Metadata.Float((float) Math.max(0.5, v.viewDistance() / 64.0)));
        entries.putAll(appearance);
        return new EntityMetaDataPacket(entityId, entries);
    }

    /** What a particle looks like, as metadata: the entries that can change from one step to the next. */
    public static Map<Integer, Metadata.Entry<?>> appearance(ParticleVisual v) {
        Map<Integer, Metadata.Entry<?>> entries = new HashMap<>();
        boolean customGlyph = v.atlas() != null && v.glyph() != null;
        double fullW = Math.max(0.0, v.halfWidth() * 2.0);
        double fullH = Math.max(0.0, v.halfHeight() * 2.0);

        // Size and centre of the unscaled glyph.
        double width = SPACE_WIDTH_BLOCKS, height = SPACE_HEIGHT_BLOCKS;
        if (customGlyph) {
            height = v.atlas().glyphHeight() * BLOCKS_PER_FONT_PX;
            width = height * v.glyph().aspectRatio();
        }
        double sx = width > 0 ? fullW / width : 0;
        double sy = height > 0 ? fullH / height : 0;
        double cx = -0.5 * BLOCKS_PER_FONT_PX, cy = 0.5 * height;
        if (customGlyph) {
            cx = v.atlas().centreX() * BLOCKS_PER_FONT_PX;
            cy = v.atlas().centreY() * BLOCKS_PER_FONT_PX;
        }

        float[] quat = computeRotation(v.facingMode(), v.spinDegrees(), v.dirX(), v.dirY(), v.dirZ(), v.emitterYawDegrees());

        // Shift translation so the visual center (cx*sx, cy*sy, 0) lands at (relX, relY, relZ) under any rotation/scale.
        double[] center = rotateByQuat(quat, cx * sx, cy * sy, 0);
        Vec translation = new Vec(v.relX() - center[0], v.relY() - center[1], v.relZ() - center[2]);

        entries.put(MetadataDef.Display.TRANSLATION.index(), Metadata.Vector3(translation));
        entries.put(MetadataDef.Display.SCALE.index(), Metadata.Vector3(new Vec(sx, sy, 1.0)));
        entries.put(MetadataDef.Display.ROTATION_LEFT.index(), Metadata.Quaternion(quat));

        Color color = ParticleBackend.color(v.r(), v.g(), v.b());
        double alpha = Double.isFinite(v.a()) ? Math.clamp(v.a(), 0, 1) : 0;

        if (customGlyph) {
            entries.put(MetadataDef.TextDisplay.BACKGROUND_COLOR.index(), Metadata.VarInt(0));
            if (alpha <= 0.02) {
                entries.put(MetadataDef.TextDisplay.TEXT.index(), Metadata.Component(Component.empty()));
                entries.put(MetadataDef.TextDisplay.TEXT_OPACITY.index(), Metadata.Byte((byte) MIN_VISIBLE_TEXT_OPACITY));
            } else {
                int op = Math.max(MIN_VISIBLE_TEXT_OPACITY, (int) Math.round(alpha * 255.0));
                Component text = Component.text(v.glyph().asString())
                        .font(v.atlas().fontKey())
                        .color(TextColor.color(color));
                entries.put(MetadataDef.TextDisplay.TEXT.index(), Metadata.Component(text));
                entries.put(MetadataDef.TextDisplay.TEXT_OPACITY.index(), Metadata.Byte((byte) op));
            }
        } else {
            // Zero-resource-pack mode: solid RGBA quad via TextDisplay background box on a single space.
            int aByte = (int) Math.round(alpha * 255.0);
            int argb = (aByte << 24) | color.asRGB();
            entries.put(MetadataDef.TextDisplay.BACKGROUND_COLOR.index(), Metadata.VarInt(argb));
            entries.put(MetadataDef.TextDisplay.TEXT.index(), Metadata.Component(aByte == 0 ? Component.empty() : Component.text(" ")));
            entries.put(MetadataDef.TextDisplay.TEXT_OPACITY.index(), Metadata.Byte((byte) 4));
        }
        return entries;
    }

    /** The entries of {@code appearance} that differ from the last one sent. */
    public static Map<Integer, Metadata.Entry<?>> changes(Map<Integer, Metadata.Entry<?>> appearance, Map<Integer, Metadata.Entry<?>> last) {
        Map<Integer, Metadata.Entry<?>> entries = new HashMap<>();
        for (var entry : appearance.entrySet()) {
            if (!same(entry.getValue(), last.get(entry.getKey()))) entries.put(entry.getKey(), entry.getValue());
        }
        return entries;
    }

    /**
     * The metadata for one interpolated step, holding only what differs from the last step sent.
     *
     * @return null when nothing changed
     */
    public static @Nullable EntityMetaDataPacket updatePacket(int entityId, Map<Integer, Metadata.Entry<?>> appearance,
                                                             Map<Integer, Metadata.Entry<?>> last, int ticks, int lastTicks) {
        Map<Integer, Metadata.Entry<?>> entries = changes(appearance, last);
        // The client restarts its interpolation each time it receives the delay.
        if (!entries.isEmpty()) entries.put(MetadataDef.Display.INTERPOLATION_DELAY.index(), Metadata.VarInt(0));
        if (ticks != lastTicks) {
            entries.put(MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(ticks));
            entries.put(MetadataDef.Display.POSITION_ROTATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(ticks));
        }
        return entries.isEmpty() ? null : new EntityMetaDataPacket(entityId, entries);
    }

    private static boolean same(Metadata.Entry<?> a, Metadata.@Nullable Entry<?> b) {
        if (b == null) return false;
        return a.value() instanceof float[] x && b.value() instanceof float[] y ? Arrays.equals(x, y) : a.equals(b);
    }

    /**
     * Moves a particle, over the interpolation time last sent. Particles always travel by moving
     * the entity, never through the display's translation: the client applies the billboard
     * rotation before the transformation, so on a camera-facing display a translation is in the
     * camera's frame and the particle would travel in screen space.
     */
    public static EntityPositionSyncPacket movePacket(int entityId, double x, double y, double z) {
        return new EntityPositionSyncPacket(entityId, new PositionPath.Linear(new Pos(x, y, z)), 0f, 0f, 0f, false);
    }

    public static AbstractDisplayMeta.BillboardConstraints billboardConstraint(ParticleBillboard.FacingMode mode) {
        return switch (mode) {
            case ROTATE_XYZ, LOOKAT_XYZ -> AbstractDisplayMeta.BillboardConstraints.CENTER;
            case ROTATE_Y, LOOKAT_Y -> AbstractDisplayMeta.BillboardConstraints.VERTICAL;
            case LOOKAT_DIRECTION, DIRECTION_X, DIRECTION_Y, DIRECTION_Z,
                 EMITTER_TRANSFORM_XY, EMITTER_TRANSFORM_XZ, EMITTER_TRANSFORM_YZ ->
                    AbstractDisplayMeta.BillboardConstraints.FIXED;
        };
    }

    /** Computes the display {@code left_rotation} quaternion (x, y, z, w) for the given Snowstorm facing mode and spin. */
    public static float[] computeRotation(ParticleBillboard.FacingMode mode, double spinDegrees,
                                          double dx, double dy, double dz, double emitterYawDegrees) {
        float[] spin = axisAngle(0, 0, 1, Math.toRadians(spinDegrees));
        float[] yaw = axisAngle(0, 1, 0, Math.toRadians(-emitterYawDegrees));
        return switch (mode) {
            case ROTATE_XYZ, LOOKAT_XYZ, ROTATE_Y, LOOKAT_Y -> spin;
            case EMITTER_TRANSFORM_XY -> mulQuat(yaw, spin);
            case EMITTER_TRANSFORM_XZ -> mulQuat(mulQuat(yaw, axisAngle(1, 0, 0, -Math.PI / 2)), spin);
            case EMITTER_TRANSFORM_YZ -> mulQuat(mulQuat(yaw, axisAngle(0, 1, 0, Math.PI / 2)), spin);
            case DIRECTION_Z, LOOKAT_DIRECTION -> mulQuat(alignAxis(0, 0, 1, dx, dy, dz), spin);
            case DIRECTION_X -> mulQuat(alignAxis(1, 0, 0, dx, dy, dz), spin);
            case DIRECTION_Y -> mulQuat(alignAxis(0, 1, 0, dx, dy, dz), spin);
        };
    }

    /** How far the middle of a sprite is from the point it turns about, as a share of its height. */
    public static double pivotOffset(@Nullable ParticleFontAtlas atlas) {
        return atlas == null ? 0.5 : Math.hypot(atlas.centreX(), atlas.centreY()) / atlas.glyphHeight();
    }

    /** The angle in radians between {@code turn} and where a client is a fraction {@code f} of the way from {@code a} to {@code b}. */
    public static double angleFromStep(float[] a, float[] b, double f, float[] turn) {
        double cos = dot(a, b), sign = cos < 0 ? -1 : 1, angle = Math.acos(Math.min(1, Math.abs(cos))), sin = Math.sin(angle);
        double p = sin < 1e-6 ? 1 - f : Math.sin((1 - f) * angle) / sin, q = sign * (sin < 1e-6 ? f : Math.sin(f * angle) / sin);
        return 2 * Math.acos(Math.min(1, Math.abs(p * dot(a, turn) + q * dot(b, turn))));
    }

    private static double dot(float[] a, float[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3];
    }

    private static float[] alignAxis(double fx, double fy, double fz, double tx, double ty, double tz) {
        double len = Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (len < 1e-8 || !Double.isFinite(len)) return new float[]{0, 0, 0, 1};
        tx /= len;
        ty /= len;
        tz /= len;
        double dot = fx * tx + fy * ty + fz * tz;
        if (dot > 0.999999) return new float[]{0, 0, 0, 1};
        if (dot < -0.999999) {
            // 180-degree rotation around an orthogonal axis
            double ax = Math.abs(fy) < 0.9 ? 0 : 1;
            double ay = Math.abs(fy) < 0.9 ? 1 : 0;
            double az = 0;
            double cx = fy * az - fz * ay, cy = fz * ax - fx * az, cz = fx * ay - fy * ax;
            return axisAngle(cx, cy, cz, Math.PI);
        }
        double cx = fy * tz - fz * ty;
        double cy = fz * tx - fx * tz;
        double cz = fx * ty - fy * tx;
        double w = 1.0 + dot;
        double n = Math.sqrt(cx * cx + cy * cy + cz * cz + w * w);
        return new float[]{(float) (cx / n), (float) (cy / n), (float) (cz / n), (float) (w / n)};
    }

    private static float[] axisAngle(double ax, double ay, double az, double radians) {
        double len = Math.sqrt(ax * ax + ay * ay + az * az);
        if (len < 1e-12 || radians == 0) return new float[]{0, 0, 0, 1};
        double half = radians * 0.5;
        double s = Math.sin(half) / len;
        return new float[]{(float) (ax * s), (float) (ay * s), (float) (az * s), (float) Math.cos(half)};
    }

    private static float[] mulQuat(float[] a, float[] b) {
        double ax = a[0], ay = a[1], az = a[2], aw = a[3];
        double bx = b[0], by = b[1], bz = b[2], bw = b[3];
        return new float[]{
                (float) (aw * bx + ax * bw + ay * bz - az * by),
                (float) (aw * by - ax * bz + ay * bw + az * bx),
                (float) (aw * bz + ax * by - ay * bx + az * bw),
                (float) (aw * bw - ax * bx - ay * by - az * bz)
        };
    }

    private static double[] rotateByQuat(float[] q, double vx, double vy, double vz) {
        double qx = q[0], qy = q[1], qz = q[2], qw = q[3];
        double tx = 2.0 * (qy * vz - qz * vy);
        double ty = 2.0 * (qz * vx - qx * vz);
        double tz = 2.0 * (qx * vy - qy * vx);
        return new double[]{
                vx + qw * tx + (qy * tz - qz * ty),
                vy + qw * ty + (qz * tx - qx * tz),
                vz + qw * tz + (qx * ty - qy * tx)
        };
    }
}
