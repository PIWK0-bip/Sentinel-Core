package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Server-observed vertical travel and environmental context for one movement update.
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
        boolean riptiding
) implements CheckSample {
}