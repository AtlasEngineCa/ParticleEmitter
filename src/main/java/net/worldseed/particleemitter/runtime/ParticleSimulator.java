package net.worldseed.particleemitter.runtime;

import net.worldseed.particleemitter.effect.ParticleCollision;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleKillPlane;
import net.worldseed.particleemitter.effect.ParticleMotion;
import net.worldseed.particleemitter.molang.MolangContext;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

import static net.worldseed.particleemitter.molang.MolangVariables.PARTICLE_AGE;
import static net.worldseed.particleemitter.molang.MolangVariables.PARTICLE_BOUNCES;
import static net.worldseed.particleemitter.runtime.EmitterInstance.DT;

/** Moves particles: velocity, spin, collision and the kill plane. The particle's Molang scope must be active. */
final class ParticleSimulator {
    private final MolangContext ctx;
    private final EmitterFrame frame;
    private final EmitterEvents events;
    private final ParticleMotion motion;
    private final @Nullable ParticleCollision collision;
    private final @Nullable ParticleKillPlane killPlane;
    private final Set<String> expireInBlocks;
    private final Set<String> expireNotInBlocks;
    private final double[] tmp = new double[3], from = new double[3];
    CollisionWorld world = CollisionWorld.EMPTY;

    ParticleSimulator(ParticleEffect effect, MolangContext ctx, EmitterFrame frame, EmitterEvents events) {
        this.ctx = ctx;
        this.frame = frame;
        this.events = events;
        this.motion = effect.motion();
        this.collision = effect.collision();
        this.killPlane = effect.killPlane();
        this.expireInBlocks = effect.expireIfInBlocks();
        this.expireNotInBlocks = effect.expireIfNotInBlocks();
    }

    /**
     * Integrates the particle's local position and spin up to {@code targetAge}.
     *
     * @return true if the particle expired on the way (kill plane or expire_on_contact)
     */
    boolean advance(SimParticle p, double targetAge) {
        double dt = targetAge - p.simAge;
        if (dt <= 1e-9) return false;
        double x = p.lx, y = p.ly, z = p.lz;
        if (motion.relativePosition() != null) {
            p.set(PARTICLE_AGE, targetAge);
            motion.relativePosition().evaluate(ctx, tmp);
            spin(p, dt);
            p.set(PARTICLE_AGE, p.age);
            p.lx = tmp[0];
            p.ly = tmp[1];
            p.lz = tmp[2];
            p.simAge = targetAge;
            return crossedKillPlane(p, x, y, z);
        }

        boolean collides = collision != null && collision.enabled().evaluate(ctx) != 0;
        if (!motion.dynamic() && !motion.dynamicRotation() && !collides && killPlane == null) {
            p.lx += p.vx * dt;
            p.ly += p.vy * dt;
            p.lz += p.vz * dt;
            spin(p, dt);
            p.simAge = targetAge;
            return false;
        }

        boolean expired = false;
        while (!expired && p.simAge + 1e-9 < targetAge) {
            expired = tick(p, collides);
        }
        p.set(PARTICLE_AGE, p.age);
        return expired;
    }

    private boolean tick(SimParticle p, boolean collides) {
        double x = p.lx, y = p.ly, z = p.lz;
        p.simAge += DT;
        p.set(PARTICLE_AGE, p.simAge);
        if (motion.dynamic()) {
            motion.acceleration().evaluate(ctx, tmp);
            double drag = motion.drag().evaluate(ctx);
            p.vx += (tmp[0] - drag * p.vx) * DT;
            p.vy += (tmp[1] - drag * p.vy) * DT;
            p.vz += (tmp[2] - drag * p.vz) * DT;
        }
        spin(p, DT);

        boolean expired = false;
        if (collides) {
            expired = moveAndCollide(p);
        } else {
            p.lx += p.vx * DT;
            p.ly += p.vy * DT;
            p.lz += p.vz * DT;
        }
        p.updateSpeed();
        return expired || crossedKillPlane(p, x, y, z);
    }

    private void spin(SimParticle p, double dt) {
        if (motion.parametricRotation() != null) {
            p.rot = motion.parametricRotation().evaluate(ctx);
            return;
        }
        if (motion.dynamicRotation()) {
            p.rotRate += (motion.rotationAcceleration().evaluate(ctx) - motion.rotationDrag().evaluate(ctx) * p.rotRate) * dt;
        }
        p.rot += p.rotRate * dt;
    }

    private boolean crossedKillPlane(SimParticle p, double fromX, double fromY, double fromZ) {
        if (killPlane == null) return false;
        frame.scaled(p, fromX, fromY, fromZ, from);
        frame.scaled(p, p.lx, p.ly, p.lz, tmp);
        return killPlane.crossed(from[0], from[1], from[2], tmp[0], tmp[1], tmp[2]);
    }

    /** Moves one tick, an axis at a time; an axis that hits a block bounces and stays where it was. */
    private boolean moveAndCollide(SimParticle p) {
        double nx = p.lx + p.vx * DT, ny = p.ly + p.vy * DT, nz = p.lz + p.vz * DT;
        double bounce = -collision.restitution();
        double slide = Math.max(0, 1 - Math.max(0, collision.collisionDrag()) * DT);
        boolean hit = false;
        double impactSpeed = 0;

        if (hitsBlock(p, nx, p.ly, p.lz)) {
            hit = true;
            impactSpeed = Math.abs(p.vx);
            nx = p.lx;
            p.vx *= bounce;
            p.vy *= slide;
            p.vz *= slide;
        }
        if (hitsBlock(p, nx, ny, p.lz)) {
            hit = true;
            impactSpeed = Math.max(impactSpeed, Math.abs(p.vy));
            ny = p.ly;
            p.vx *= slide;
            p.vy *= bounce;
            p.vz *= slide;
        }
        if (hitsBlock(p, nx, ny, nz)) {
            hit = true;
            impactSpeed = Math.max(impactSpeed, Math.abs(p.vz));
            nz = p.lz;
            p.vx *= slide;
            p.vy *= slide;
            p.vz *= bounce;
        }
        p.lx = nx;
        p.ly = ny;
        p.lz = nz;
        if (!hit) return false;

        p.set(PARTICLE_BOUNCES, ++p.bounces);
        for (ParticleCollision.CollisionEvent event : collision.events()) {
            if (impactSpeed >= event.minSpeed()) events.fire(List.of(event.eventName()), p);
        }
        return collision.expireOnContact();
    }

    private boolean hitsBlock(SimParticle p, double lx, double ly, double lz) {
        frame.toWorld(p, lx, ly, lz, 0, tmp);
        double r = collision.radius();
        int maxX = floor(tmp[0] + r), maxY = floor(tmp[1] + r), maxZ = floor(tmp[2] + r);
        for (int x = floor(tmp[0] - r); x <= maxX; x++) {
            for (int y = floor(tmp[1] - r); y <= maxY; y++) {
                for (int z = floor(tmp[2] - r); z <= maxZ; z++) {
                    if (world.isSolid(x, y, z)) return true;
                }
            }
        }
        return false;
    }

    /** {@code particle_expire_if_in_blocks} and {@code particle_expire_if_not_in_blocks}. */
    boolean expiresInBlock(SimParticle p) {
        if (expireInBlocks.isEmpty() && expireNotInBlocks.isEmpty()) return false;
        frame.toWorld(p, tmp);
        String block = world.blockId(floor(tmp[0]), floor(tmp[1]), floor(tmp[2]));
        if (block == null) return false;
        return expireInBlocks.contains(block) || (!expireNotInBlocks.isEmpty() && !expireNotInBlocks.contains(block));
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
