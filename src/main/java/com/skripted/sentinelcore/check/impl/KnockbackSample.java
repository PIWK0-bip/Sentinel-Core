package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * One finished knockback observation: the server-applied recoil vs. what the
 * client actually did with it over the post-sync physics window, plus every
 * safety-filter flag {@link com.skripted.sentinelcore.knockback.KnockbackTracker}
 * collected while the window was open. {@link KnockbackCheck} trusts these
 * flags at face value and exempts on any of them rather than re-deriving them,
 * since they were sampled continuously across the window and the check only
 * sees the final snapshot.
 *
 * @param expectedHorizontal horizontal magnitude of the server-applied knockback vector
 * @param expectedVertical   vertical (Y) component of the server-applied knockback vector
 * @param actualHorizontal   realized displacement projected onto the knockback's own horizontal
 *                           direction, summed over the window (negative clamped to 0 by the tracker)
 * @param actualVertical     realized vertical displacement summed over the window
 * @param ticksObserved      how many post-sync ticks were actually accumulated
 * @param directionX         unit X component of the expected knockback's horizontal direction
 * @param directionZ         unit Z component of the expected knockback's horizontal direction
 * @param touchedWallInKbDirection true if the player was horizontally collided at any point in the window
 * @param inLiquid           true if the player was in water/lava/a bubble column at any point in the window
 * @param climbing           true if the player was on a climbable block at any point in the window
 * @param inVehicle          true if the player was in a vehicle at any point in the window
 * @param conflictingDamage  true if a second, differently-caused damage event landed near the triggering hit
 * @param highPing           true if ping at window-close exceeded the configured safe threshold
 * @param highJitter         true if ping swung more than the configured jitter threshold during the window
 */
public record KnockbackSample(
        UUID playerId,
        long timestamp,
        double expectedHorizontal,
        double expectedVertical,
        double actualHorizontal,
        double actualVertical,
        int ticksObserved,
        double directionX,
        double directionZ,
        boolean touchedWallInKbDirection,
        boolean inLiquid,
        boolean climbing,
        boolean inVehicle,
        boolean conflictingDamage,
        boolean highPing,
        boolean highJitter
) implements CheckSample {
}
