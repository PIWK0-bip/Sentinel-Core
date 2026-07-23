package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Validates that movement packets contain plausible spatial deltas and
 * filters out-of-bounds or impossible position data before they reach
 * other movement checks.
 */
public final class BadPacketCheck extends AbstractEvidenceCheck {

    /** Maximum plausible horizontal delta per tick (100 blocks) */
    private static final double MAX_HORIZONTAL_DELTA = 100.0D;

    public BadPacketCheck(ConfigManager configManager) {
        super("badpackets", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.FILTER;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof MovementSample;
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof MovementSample movement)) {
            return CheckOutcome.pass(id());
        }

        if (movement.predictedLimit() <= 0.0D) {
            // No prediction available — likely exempt or flying
            return CheckOutcome.pass(id());
        }

        double observed = movement.observedDistance();
        double predicted = movement.predictedLimit();

        // Impossible horizontal delta
        if (observed > MAX_HORIZONTAL_DELTA || observed < -MAX_HORIZONTAL_DELTA) {
            String detail = String.format("impossible=%.3f predicted=%.3f", observed, predicted);
            return new CheckOutcome(id(), 10.0D, true, true, detail);
        }

        // Massive deviation from prediction (100x+) suggests corrupted packet
        if (predicted > 0.01D && observed > predicted * 100.0D) {
            String detail = String.format("outlier=%.3f predicted=%.3f ratio=%.0f",
                    observed, predicted, observed / predicted);
            return new CheckOutcome(id(), 5.0D, true, true, detail);
        }

        return CheckOutcome.pass(id());
    }
}