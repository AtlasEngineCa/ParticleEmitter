package net.worldseed.particleemitter.runtime;

import net.worldseed.particleemitter.effect.GpuEffect;
import net.worldseed.particleemitter.effect.GpuEffect.Type;

/**
 * How far a burst's particles get from its display, in blocks. The client skips a display whose box is off screen; it
 * draws one without a box wherever the player looks. These are the bounds of the motion in {@code vertex_body.glsl}.
 *
 * @param side to each side, along x and along z
 */
record BurstBox(double side, double up, double down) {
    private static final double TURNED = Math.sqrt(0.5);

    /**
     * @param unit   a pixel, in blocks, as the shader has it
     * @param high   how high above the floor the burst is, in pixels, as the shader gets it
     * @param longer length over width
     */
    static BurstBox of(GpuEffect.Layer layer, double unit, int high, double longer) {
        int[] head = layer.glyph().pixels();
        double side, up, down;
        if (layer.type() == Type.RIBBON) {
            side = up = down = 0;
            int width = layer.glyph().width();
            for (int i = 0; i < b(head[7], 16) * 4; i += 2) {
                int whole = head[2 * width + i], rest = head[2 * width + i + 1];
                double[] p = new double[3];
                for (int axis = 0; axis < 3; axis++) p[axis] = (b(whole, 16 - 8 * axis) * 256 + b(rest, 16 - 8 * axis)) / 64.0 - 512;
                side = Math.max(side, Math.hypot(p[0], p[2] * longer));
                up = Math.max(up, p[1]);
                down = Math.max(down, -p[1]);
            }
        } else if (layer.type() == Type.RING) {
            side = b(head[5], 0) + 3;
            up = down = 0;
        } else if (layer.type() == Type.PIT) {
            side = b(head[5], 0) * 1.75 + 9;
            up = b(head[5], 0) * 1.5;
            down = 0;
        } else {
            int kind = b(head[1], 8), flags = b(head[3], 16);
            boolean flat = (flags & 1) != 0, roll = (flags & 2) != 0;
            double life = Math.max(b(head[2], 16), b(head[2], 8)) / 50.0, size = b(head[6], 0) / 16.0 * (kind == 6 ? 1 : 1.3);
            double sprite = Math.max(b(head[6], 16), b(head[6], 8)) / 50.0 * size * TURNED;
            double speed = b(head[5], 16) * 2 * ((flags & 32) != 0 ? 1 : 1.2) * Math.max(1, longer), gravity = b(head[4], 16);
            double start = size * 2.2;
            side = b(head[5], 0) * 1.04 + start + sprite; // the outermost of a rim are a little outside
            up = start + sprite + 3; // the shader lifts what would be in the floor
            down = start + sprite;
            if (gravity > 0) {
                double bounce = b(head[4], 8) / 100.0, peak = speed * speed / (2 * gravity);
                side += speed * life;
                up += Math.min(speed * life, peak) + Math.max(0, (bounce * bounce - 1) * (peak + high + start));
                down += high;
            } else {
                double drag = Math.max(0.001, b(head[3], 8) / 20.0), far = (1 - Math.exp(-drag * life)) / drag;
                double lift = roll ? 5.5 : b(head[3], 0) - 128, rise = lift / drag * (life - far);
                side += speed * far + b(head[4], 0) / 10.0;
                up += speed * far + Math.max(0, rise);
                down += speed * far + Math.max(0, -rise);
                if (flat || roll) down += high; // starts on the floor
                if (kind < 4) down = Math.min(down, high + sprite); // stays above it
            }
        }
        // A little more, as the client moves the display between two ticks.
        return new BurstBox(side * unit + 0.25, up * unit + 0.25, down * unit + 0.25);
    }

    private static int b(int pixel, int shift) {
        return pixel >> shift & 255;
    }
}
