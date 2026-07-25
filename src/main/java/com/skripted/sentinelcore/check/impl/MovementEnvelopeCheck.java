package com.skripted.sentinelcore.check.impl;

import com.skripted.sentinelcore.check.AbstractEvidenceCheck;
import com.skripted.sentinelcore.check.CheckOutcome;
import com.skripted.sentinelcore.check.CheckSample;
import com.skripted.sentinelcore.check.CheckStage;
import com.skripted.sentinelcore.check.PlayerContext;
import com.skripted.sentinelcore.config.ConfigManager;

/**
 * Detects sustained movement that exceeds a player-specific simulated travel envelope.
 */
public final class MovementEnvelopeCheck extends AbstractEvidenceCheck {
    public MovementEnvelopeCheck(ConfigManager configManager) {
        super("movement", configManager);
    }

    @Override
    public CheckStage stage() {
        return CheckStage.EXPENSIVE;
    }

    @Override
    protected boolean supports(CheckSample sample) {
        return sample instanceof MovementSample;
    }

    protected double cancelConfidence() {
        return this.configManager.movementCancelConfidence();
    }

    @Override
    protected double cancelViolations() {
        return this.configManager.movementCancelViolations();
    }

    @Override
    protected double alertConfidence() {
        return this.configManager.movementAlertConfidence();
    }

    @Override
    protected double alertViolations() {
        return this.configManager.movementAlertViolations();
    }

    protected int minConsecutiveFlags() {
        return this.configManager.movementMinConsecutiveFlags();
    }

    @Override
    protected long consecutiveWindowMillis() {
        return this.configManager.movementConsecutiveWindowMillis();
    }

    @Override
    protected CheckOutcome evaluate(PlayerContext context, CheckSample sample) {
        if (!(sample instanceof MovementSample movement)) {
            return CheckOutcome.pass(id());
        }

        if (movement.predictedLimit() <= 0.0D) {
            return CheckOutcome.pass(id());
        }

        double ratio = movement.observedDistance() / movement.predictedLimit();

        // Timer abuse penalty: when tickMultiplier is high the player covers
        // 3× the distance in 1 server tick, which is suspicious for ground movement.
        // Scale the ratio by how much of the predicted limit is from tick-scaling.
        double predictedLimit = movement.predictedLimit();

        double adaptiveAllowance = context.profile().getMovementRatios().size() < 20
                ? 1.0D
                : 1.0D + Math.min(0.04D, Math.min(0.5D, context.profile().getMovementRatios().standardDeviation() * 0.25D));
        double permittedRatio = this.configManager.movementTolerance() * adaptiveAllowance;

        // Phase detection: movement inside solid blocks without flying
        boolean insideBlock = !context.player().isFlying()
                && context.player().getEyeLocation().getBlock().getType().isSolid()
                && context.player().getEyeLocation().getBlock().getBoundingBox().overlaps(context.player().getBoundingBox());
        if (insideBlock) {
            permittedRatio = Math.max(permittedRatio, this.configManager.movementTolerance());
        }

        double recentVelocity = context.profile().recentHorizontalVelocity(movement.timestamp(), this.configManager.movementVelocityWindowMillis());
        if (recentVelocity >= this.configManager.movementVelocityMinimum()) {
            permittedRatio = Math.max(permittedRatio, 1.0D + recentVelocity * this.configManager.movementVelocityBoostFactor());
        }

        // Climbing (ladders/vines/scaffolding) produces bursty lateral pop-off
        // and direction-reversal motion at the top/bottom of a climb that the
        // steady-state 0.35x climb multiplier in MovementSimulator doesn't
        // fully cover on any single tick.
        boolean climbing = MovementSimulator.isClimbing(context.player());
        if (climbing) {
            permittedRatio = Math.max(permittedRatio, this.configManager.movementClimbingToleranceMultiplier());
        }

        // Liquids (water, bubble columns, riptide) produce current-driven,
        // buffety motion that a pure steady-state speed model under-predicts
        // on any single tick, independent of the dedicated riptide handling
        // in MovementSimulator.
        boolean inLiquid = MovementSimulator.isInLiquid(context.player());
        if (inLiquid) {
            permittedRatio = Math.max(permittedRatio, this.configManager.movementLiquidToleranceMultiplier());
        }

        if (ratio <= permittedRatio) {
            if (ratio <= this.configManager.movementTolerance() * 1.08D) {
                context.profile().getMovementRatios().add(ratio);
            }
            return CheckOutcome.pass(id());
        }

        double evidence = (ratio - permittedRatio) * this.configManager.movementEvidenceScale();
        String detail = String.format("travel=%.3f predicted=%.3f ratio=%.2f insideBlock=%s climbing=%s inLiquid=%s",
                movement.observedDistance(), predictedLimit, ratio, insideBlock, climbing, inLiquid);
        return new CheckOutcome(id(), evidence, true, true, detail);
    }
}