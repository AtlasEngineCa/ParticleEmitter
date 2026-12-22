package net.worldseed.particleemitter;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.DestroyEntitiesPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.EntityPositionSyncPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a 26.4 client shows for the text displays it is sent: the arithmetic of its {@code Display},
 * {@code TextDisplay} and {@code LinearInterpolationHandler}. That includes opacity being
 * interpolated as a signed byte, so that a fade from 255 to 60 runs from -1 up to 60.
 */
final class ClientModel {
    /** One display, and what it looks like at some moment between two ticks. */
    static final class Shown {
        private Vec from, at, target;
        private int stepsLeft, moveTicks;

        private final Map<Integer, Object> data = new LinkedHashMap<>();
        private boolean restart, newDuration, changed, fresh = true;
        private int age, start = Integer.MIN_VALUE / 2, duration;
        private float progress = 1;
        private Vec translation0, translation1, scale0, scale1;
        private float[] turn0, turn1;
        private int opacity0, opacity1;

        /** Set by {@link #look}: the entity's place, the sprite's transformation, and its colour with alpha from 0 to 1. */
        Vec position, translation, scale;
        float[] turn;
        double alpha;
        int rgb;
        String glyph = "";

        private <T> T get(MetadataDef.Entry<?> entry, T fallback) {
            @SuppressWarnings("unchecked") T value = (T) data.get(entry.index());
            return value == null ? fallback : value;
        }

        private void receive(Map<Integer, Metadata.Entry<?>> entries) {
            entries.forEach((index, entry) -> data.put(index, entry.value() instanceof Point p ? new Vec(p.x(), p.y(), p.z()) : entry.value()));
            restart |= entries.containsKey(MetadataDef.Display.INTERPOLATION_DELAY.index());
            newDuration |= entries.containsKey(MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index());
            moveTicks = get(MetadataDef.Display.POSITION_ROTATION_INTERPOLATION_DURATION, 0);
            for (var entry : List.of(MetadataDef.Display.TRANSLATION, MetadataDef.Display.SCALE, MetadataDef.Display.ROTATION_LEFT,
                    MetadataDef.TextDisplay.TEXT, MetadataDef.TextDisplay.TEXT_OPACITY, MetadataDef.TextDisplay.BACKGROUND_COLOR)) {
                changed |= entries.containsKey(entry.index());
            }
        }

        private void move(Point to) {
            Vec end = new Vec(to.x(), to.y(), to.z());
            if (moveTicks == 0) {
                from = at = end;
                stepsLeft = 0;
            } else if (stepsLeft == 0 || !end.equals(target)) {
                target = end;
                stepsLeft = moveTicks;
            }
        }

        private void tick() {
            age++;
            from = at;
            if (stepsLeft > 0) at = at.add(target.sub(at).mul(1.0 / stepsLeft--));
            if (restart) start = age + get(MetadataDef.Display.INTERPOLATION_DELAY, 0);
            if (newDuration) duration = get(MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION, 0);
            if (changed) {
                boolean interpolate = duration != 0 && !fresh;
                translation0 = interpolate ? lerp(translation0, translation1, progress) : null;
                scale0 = interpolate ? lerp(scale0, scale1, progress) : null;
                turn0 = interpolate ? slerp(turn0, turn1, progress) : null;
                opacity0 = opacity0 + (int) Math.floor(progress * (opacity1 - opacity0));
                translation1 = get(MetadataDef.Display.TRANSLATION, Vec.ZERO);
                scale1 = get(MetadataDef.Display.SCALE, Vec.ONE);
                turn1 = get(MetadataDef.Display.ROTATION_LEFT, new float[]{0, 0, 0, 1});
                opacity1 = this.<Byte>get(MetadataDef.TextDisplay.TEXT_OPACITY, (byte) -1);
                if (!interpolate) {
                    translation0 = translation1;
                    scale0 = scale1;
                    turn0 = turn1;
                    opacity0 = opacity1;
                }
                fresh = false;
            }
            restart = newDuration = changed = false;
        }

        /** Works out the picture {@code partial} of a tick after the last one. */
        void look(double partial) {
            progress = duration <= 0 ? 1 : (float) Math.clamp((age - start + partial) / duration, 0, 1);
            position = lerp(from, at, partial);
            translation = lerp(translation0, translation1, progress);
            scale = lerp(scale0, scale1, progress);
            turn = slerp(turn0, turn1, progress);
            Component text = get(MetadataDef.TextDisplay.TEXT, Component.empty());
            glyph = ((TextComponent) text).content();
            rgb = text.color() == null ? 0xFFFFFF : text.color().value();
            // The shader discards what is fainter than a tenth.
            int opacity = opacity0 + (int) Math.floor(progress * (opacity1 - opacity0)) & 0xFF;
            alpha = glyph.isEmpty() || opacity < 26 ? 0 : opacity / 255.0;
        }

        /** Where the centre of the sprite is drawn, relative to the entity, if it is {@code centre} in the unscaled text. */
        Vec centre(Vec centre) {
            Vec v = new Vec(centre.x() * scale.x(), centre.y() * scale.y(), 0), axis = new Vec(turn[0], turn[1], turn[2]);
            Vec t = axis.cross(v).mul(2);
            return translation.add(v).add(t.mul(turn[3])).add(axis.cross(t));
        }
    }

    /** Every display ever spawned, in order; the ones that have gone are null. */
    final Map<Integer, Shown> displays = new LinkedHashMap<>();
    int spawned;

    void receive(SendablePacket packet) {
        switch (packet) {
            case SpawnEntityPacket spawn -> {
                Shown shown = new Shown();
                shown.from = shown.at = new Vec(spawn.position().x(), spawn.position().y(), spawn.position().z());
                displays.put(spawn.entityId(), shown);
                spawned++;
            }
            case EntityMetaDataPacket meta -> displays.get(meta.entityId()).receive(meta.entries());
            case EntityPositionSyncPacket sync -> displays.get(sync.entityId()).move(sync.position().endPosition());
            case DestroyEntitiesPacket destroy -> destroy.entityIds().forEach(id -> displays.put(id, null));
            default -> {
            }
        }
    }

    void tick() {
        for (Shown shown : displays.values()) if (shown != null) shown.tick();
    }

    private static Vec lerp(Vec a, Vec b, double f) {
        return a.add(b.sub(a).mul(f));
    }

    private static float[] slerp(float[] a, float[] b, double f) {
        double dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3], sign = dot < 0 ? -1 : 1;
        double angle = Math.acos(Math.min(1, Math.abs(dot))), s = Math.sin(angle);
        double p = s < 1e-6 ? 1 - f : Math.sin((1 - f) * angle) / s, q = sign * (s < 1e-6 ? f : Math.sin(f * angle) / s);
        float[] out = new float[4];
        for (int i = 0; i < 4; i++) out[i] = (float) (a[i] * p + b[i] * q);
        return out;
    }
}
