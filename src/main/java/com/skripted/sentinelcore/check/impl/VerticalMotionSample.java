package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Server-observed vertical travel and environmental context for one movement update.
 *
 * @param physicalGroundContact server-side AABB collision test (footprint probed at
 *                               {@code y - 0.001}) — the ground truth {@code onGround}
 *                               is checked against for Ground Spoof detection.
 * @param touchingLadderOrWebOrWater true when the player occupies a ladder, vine,
 *                                   scaffolding, cobweb, or is in water/rain/bubble
 *                                   column — all legitimate reasons vertical motion
 *                                   can stall without hovering.
 * @param lastVerticalDelta previous tick's {@code verticalDelta}, i.e. vY(t-1), used to
 *                           project the expected vY(t) via vanilla vertical physics.
 * @param hasVerticalGrace true when a recent explosion/knockback, slime/bed bounce,
 *                          Riptide/Wind Charge impulse, or vehicle-exit/teleport grants
 *                          a temporary suspension of strict vY/ground scoring.
 */
public record VerticalMotionSample(
        UUID playerId,
        long timestamp,
        double verticalDelta,
        long elapsedMillis,
        boolean onGround,
        boolean flying,
        boolean gliding,
        boolean insideVehicle,
        boolean inFluid,
        boolean riptiding,
        boolean physicalGroundContact,
        boolean touchingLadderOrWebOrWater,
        double lastVerticalDelta,
        boolean hasVerticalGrace
) implements CheckSample {
}
