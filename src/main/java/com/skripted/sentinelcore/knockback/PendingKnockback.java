package com.skripted.sentinelcore.knockback;

import org.bukkit.util.Vector;

/**
 * Mutable per-hit accumulator tracked between the server applying knockback
 * velocity and {@link KnockbackTracker} finishing its physics window. Package-
 * private: callers only ever see the finished {@code KnockbackSample}.
 */
final class PendingKnockback {
    final double expectedHorizontal;
    final double expectedVertical;
    final double directionX;
    final double directionZ;
    final long registeredAtMillis;

    boolean windowOpen;
    long windowOpenAtMillis;
    int ticksObserved;
    double accumulatedHorizontal;
    double accumulatedVertical;

    boolean touchedWallInKbDirection;
    boolean inLiquid;
    boolean climbing;
    boolean inVehicle;

    PendingKnockback(Vector expected, long now) {
        this.expectedHorizontal = Math.hypot(expected.getX(), expected.getZ());
        this.expectedVertical = expected.getY();
        this.registeredAtMillis = now;
        double length = this.expectedHorizontal;
        this.directionX = length > 1.0E-6D ? expected.getX() / length : 0.0D;
        this.directionZ = length > 1.0E-6D ? expected.getZ() / length : 0.0D;
    }
}
