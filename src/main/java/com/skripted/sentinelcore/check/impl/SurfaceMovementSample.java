package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Server-observed surface-interaction context for one movement update: whether the
 * player is pressed against a horizontal obstruction, submerged in fluid, or touching
 * a legitimate climbable block. Feeds {@link com.skripted.sentinelcore.check.impl}
 * checks that look for illegitimate wall-climbing, liquid-walking, or step-height abuse
 * rather than raw travel distance.
 */
public record SurfaceMovementSample(
        UUID playerId,
        long timestamp,
        long elapsedMillis,
        double verticalDelta,
        boolean collidedHorizontally,
        boolean onGround,
        boolean wasOnGroundBefore,
        boolean inFluid,
        boolean touchingClimbable,
        boolean sneaking,
        boolean sprinting,
        boolean swimming
) implements CheckSample {
}
