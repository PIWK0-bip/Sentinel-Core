package com.skripted.sentinelcore.packet;

/**
 * One raw client-reported position update, exactly as received in the packet -
 * before Bukkit applies any of its own smoothing, clamping, or event
 * cancellation logic on top of it.
 *
 * <p>Captured on the Netty decode thread ({@link PacketMovementListener}), so
 * this class is intentionally an immutable value: it gets handed off to the
 * main thread through {@code PlayerProfile#drainRawMovement()} rather than
 * mutated in place, since main-thread checks must never read a packet object
 * that a network thread could still be writing to.
 *
 * @param x        client-reported X
 * @param y        client-reported Y
 * @param z        client-reported Z
 * @param yaw      client-reported yaw, degrees
 * @param pitch    client-reported pitch, degrees
 * @param onGround client-reported ground flag - this is a claim, not a fact;
 *                 the prediction engine must verify it independently against
 *                 real block collisions rather than trusting it, since a
 *                 falsified onGround flag is itself one of the classic
 *                 flight-check bypasses.
 * @param hasPos   true if this packet actually carried a position (some
 *                 flying-packet variants only update look or onGround)
 * @param hasLook  true if this packet actually carried a look/rotation
 * @param nanoTime {@code System.nanoTime()} at capture, for tick-window bucketing
 */
public record RawMovementState(
        double x, double y, double z,
        float yaw, float pitch,
        boolean onGround,
        boolean hasPos,
        boolean hasLook,
        long nanoTime
) {
}
