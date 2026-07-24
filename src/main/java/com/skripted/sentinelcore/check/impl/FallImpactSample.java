package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * One fall-damage event: the distance SentinelCore tracked the player descending
 * versus the damage the server actually applied, plus the negating effects that can
 * legitimately explain a mismatch.
 */
public record FallImpactSample(
        UUID playerId,
        long timestamp,
        double trackedFallDistance,
        double damageTaken,
        boolean hasSlowFalling,
        boolean hasLevitation,
        boolean hasFeatherFalling
) implements CheckSample {
}
