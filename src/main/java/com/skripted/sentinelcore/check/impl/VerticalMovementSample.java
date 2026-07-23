package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.CheckSample;

import java.util.UUID;

/**
 * Captures a server-observed upward movement delta after environmental exemptions
 * and elapsed-time normalization have been applied.
 */
public record VerticalMovementSample(
        UUID playerId,
        long timestamp,
        double upwardDistance,
        double predictedLimit,
        boolean environmentExempt
) implements CheckSample {
}